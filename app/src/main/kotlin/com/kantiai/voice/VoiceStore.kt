package com.kantiai.voice

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.Properties

/** One updater per process. Only the process with the file lock may write.
 * A single rename commits the active signed envelope, previous envelope,
 * pending offer, crash marker and replay fence together. Files are immutable by digest. */
internal class VoiceStore(
    private val dir: File,
    private val key: ByteArray,
    private val fetch: (String, Int, File) -> Unit,
    private val stage: (ByteArray?, String?) -> Unit,
    private val activate: (Int) -> Unit,
    private val log: (String) -> Unit
) {
    private val state = File(dir, "state")
    private val part = File(dir, "download.part")
    private var inMemory = ""

    private fun read() = Properties().apply {
        if (state.exists()) state.inputStream().use { load(it) }
    }

    private fun save(p: Properties) {
        val tmp = File(dir, "state.part")
        FileOutputStream(tmp).use {
            p.store(it, null)
            it.fd.sync()
        }
        check(tmp.renameTo(state)) { "cannot commit voice state" }
    }

    private fun entry(envelope: String): VoiceFile {
        val voice = VoiceIndex.verify(envelope.toByteArray(), key).tiny ?: error("missing voice")
        voice.compatible()
        return voice
    }

    private fun blob(v: VoiceFile) = File(dir, v.sha + ".ktv")

    private fun checked(file: File, v: VoiceFile): ByteArray {
        require(file.length() == KTV_BYTES.toLong()) { "wrong voice length" }
        return file.readBytes().also(v::checkFile)
    }

    private fun restore(p: Properties) {
        val current = p.getProperty("current", "")
        if (inMemory == current) return
        if (current.isEmpty()) {
            stage(null, null)
            activate(BUILTIN)
        } else {
            val v = entry(current)
            check(!p.containsKey("bad.${v.version}")) { "quarantined voice" }
            stage(checked(blob(v), v), null)
            activate(v.version)
        }
        inMemory = current
    }

    private fun recover(p: Properties): Boolean {
        val interrupted = p.getProperty("trial") ?: return false
        p["bad.$interrupted"] = "1"
        p.remove("trial")
        val cur = p.getProperty("current", "")
        if (cur.isNotEmpty()) p["previous"] = cur else p.remove("previous")
        p.remove("current")
        val pending = p.getProperty("pending", "")
        if (pending.isNotEmpty() && runCatching { entry(pending).version.toString() }.getOrNull() == interrupted) {
            p.remove("pending")
        }
        save(p)
        log("interrupted trial $interrupted, using built-in")
        return true
    }

    private fun collect(p: Properties) {
        val keep = listOfNotNull(p.getProperty("current"), p.getProperty("previous"))
            .filter { it.isNotEmpty() }.mapNotNull { runCatching { blob(entry(it)) }.getOrNull() }
        dir.listFiles()?.filter { it.extension == "ktv" && it !in keep }?.forEach {
            if (!it.delete()) log("cannot delete old voice")
        }
    }

    private fun activeVersion(p: Properties): Int {
        val current = p.getProperty("current", "")
        if (current.isEmpty()) return BUILTIN
        return runCatching { entry(current).version }.getOrDefault(BUILTIN)
    }

    private fun snapshot(p: Properties): VoiceStatus {
        val active = activeVersion(p)
        val pendingRaw = p.getProperty("pending", "")
        var offer: VoiceOffer? = null
        var deferred = false
        if (pendingRaw.isNotEmpty()) {
            val v = runCatching { entry(pendingRaw) }.getOrNull()
            if (v != null && v.version != active && !p.containsKey("bad.${v.version}")) {
                offer = VoiceOffer(v.version, v.bytes)
                deferred = p.getProperty("dismissed") == v.version.toString()
            }
        }
        val current = p.getProperty("current", "")
        val previousVersion = if (p.containsKey("previous")) {
            val prev = p.getProperty("previous")!!
            when {
                prev == current -> null
                prev.isEmpty() -> if (active != BUILTIN) BUILTIN else null
                else -> runCatching { entry(prev) }.getOrNull()
                    ?.takeIf { !p.containsKey("bad.${it.version}") && blob(it).isFile }
                    ?.version
            }
        } else null
        return VoiceStatus(active, offer, deferred, previousVersion)
    }

    fun status(): VoiceStatus = snapshot(read())

    // Called on startup and on another process replacing state. A live
    // writer may be in a trial. Only a lock owner can infer a crash.
    // Network checks only fetch the signed index and never download a voice file.
    fun run(now: Long, checkNetwork: Boolean): VoiceStatus {
        RandomAccessFile(File(dir, "lock"), "rw").use { file ->
            val lock = file.channel.tryLock()
            val p = read()
            if (lock == null) {
                restore(p)
                return snapshot(p)
            }
            lock.use {
                val interrupted = recover(p)
                try {
                    restore(p)
                } catch (e: Exception) {
                    log("cached voice rejected: ${e.message}")
                }
                if (interrupted) collect(p)
                if (!checkNetwork) return snapshot(p)
                val last = p.getProperty("checked")?.toLong()
                if (last != null && now - last < 86_400_000L) return snapshot(p)
                p["checked"] = now.toString()
                save(p)
                try {
                    checkFeed(p)
                } finally {
                    if (part.exists() && !part.delete()) log("cannot delete partial file")
                    collect(p)
                }
                return snapshot(p)
            }
        }
    }

    private fun checkFeed(p: Properties) {
        fetch("index.json", INDEX_LIMIT, part)
        val raw = part.readBytes()
        val index = VoiceIndex.verify(raw, key)
        index.checkIssue(p.getProperty("issue", "0").toInt(), p.getProperty("digest", ""))
        p["issue"] = index.issue.toString()
        p["digest"] = index.digest
        save(p)
        val v = index.tiny ?: run {
            if (p.remove("pending") != null) save(p)
            return
        }
        v.compatible()
        require(!p.containsKey("bad.${v.version}")) { "quarantined voice ${v.version}" }
        val current = p.getProperty("current", "")
        val builtin = v.version == BUILTIN
        if (builtin) {
            require(v.sha == BUILTIN_SHA) { "wrong built-in identity" }
            if (current.isEmpty()) {
                if (p.remove("pending") != null) save(p)
                return
            }
        } else if (current.isNotEmpty()) {
            val active = entry(current)
            if (active.version == v.version) {
                require(active == v) { "version already used" }
                if (p.remove("pending") != null) save(p)
                return
            }
        }
        p["pending"] = String(raw, Charsets.US_ASCII)
        save(p)
        log("voice ${v.version} available, issue ${index.issue}")
    }

    // Explicit user action: download (if needed), verify, trial and activate the pending voice.
    fun install(): VoiceStatus {
        RandomAccessFile(File(dir, "lock"), "rw").use { file ->
            file.channel.lock().use {
                val p = read()
                val interrupted = recover(p)
                try {
                    restore(p)
                } catch (e: Exception) {
                    log("cached voice rejected: ${e.message}")
                }
                if (interrupted) collect(p)
                try {
                    val raw = p.getProperty("pending")?.takeIf { it.isNotEmpty() } ?: error("no pending voice")
                    val v = entry(raw)
                    require(!p.containsKey("bad.${v.version}")) { "quarantined voice ${v.version}" }
                    val current = p.getProperty("current", "")
                    val builtin = v.version == BUILTIN
                    if (builtin) {
                        require(v.sha == BUILTIN_SHA) { "wrong built-in identity" }
                        if (current.isEmpty()) {
                            p.remove("pending")
                            save(p)
                            return snapshot(p)
                        }
                    } else {
                        if (current.isNotEmpty()) {
                            val active = entry(current)
                            if (active.version == v.version) {
                                require(active == v) { "version already used" }
                                p.remove("pending")
                                save(p)
                                return snapshot(p)
                            }
                        }
                        val dest = blob(v)
                        if (!dest.isFile || dest.length() != v.bytes.toLong() || sha256(dest.readBytes()) != v.sha) {
                            fetch(dest.name, v.bytes, part)
                            checked(part, v)
                            check(part.renameTo(dest)) { "cannot install voice file" }
                        }
                    }

                    val data = if (builtin) null else checked(blob(v), v)
                    p["trial"] = v.version.toString()
                    save(p)
                    try {
                        stage(data, v.pcm)
                    } catch (e: Exception) {
                        p.remove("trial")
                        save(p)
                        throw e
                    }
                    p.remove("trial")
                    p["previous"] = current
                    val next = if (builtin) "" else raw
                    p["current"] = next
                    p.remove("pending")
                    if (p.getProperty("dismissed") == v.version.toString()) p.remove("dismissed")
                    save(p)
                    activate(v.version)
                    inMemory = next
                    log("activated voice ${v.version}")
                    return snapshot(p)
                } finally {
                    if (part.exists() && !part.delete()) log("cannot delete partial file")
                    collect(p)
                }
            }
        }
    }

    // Explicit user action: keep current voice and stop asking on Home for this version.
    fun defer(): VoiceStatus {
        RandomAccessFile(File(dir, "lock"), "rw").use { file ->
            file.channel.lock().use {
                val p = read()
                val raw = p.getProperty("pending")?.takeIf { it.isNotEmpty() }
                if (raw != null) {
                    val v = entry(raw)
                    p["dismissed"] = v.version.toString()
                    save(p)
                    log("deferred voice ${v.version}")
                }
                return snapshot(p)
            }
        }
    }

    // Explicit user action: restore the kept previous voice offline without downloading anything.
    fun rollback(): VoiceStatus {
        RandomAccessFile(File(dir, "lock"), "rw").use { file ->
            file.channel.lock().use {
                val p = read()
                val interrupted = recover(p)
                try {
                    restore(p)
                } catch (e: Exception) {
                    log("cached voice rejected: ${e.message}")
                }
                if (interrupted) collect(p)
                check(p.containsKey("previous")) { "no previous voice" }
                val prev = p.getProperty("previous")!!
                val cur = p.getProperty("current", "")
                if (prev == cur) {
                    p.remove("previous")
                    save(p)
                    return snapshot(p)
                }
                if (prev.isEmpty()) {
                    stage(null, null)
                    activate(BUILTIN)
                    inMemory = ""
                    p.remove("current")
                } else {
                    val pv = entry(prev)
                    check(!p.containsKey("bad.${pv.version}")) { "quarantined voice ${pv.version}" }
                    val data = checked(blob(pv), pv)
                    stage(data, null)
                    activate(pv.version)
                    inMemory = prev
                    p["current"] = prev
                }
                p.remove("previous")
                if (cur.isNotEmpty()) {
                    val curVoice = runCatching { entry(cur) }.getOrNull()
                    if (curVoice != null) {
                        p["dismissed"] = curVoice.version.toString()
                        if (p.getProperty("pending").isNullOrEmpty()) p["pending"] = cur
                    }
                }
                save(p)
                collect(p)
                log("restored previous voice ${activeVersion(p)}")
                return snapshot(p)
            }
        }
    }
}
