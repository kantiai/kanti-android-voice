package com.kantiai.voice

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.Properties

/** One updater per process. Only the process with the file lock may write.
 * A single rename commits the active signed envelope, previous envelope,
 * crash marker and replay fence together. Files are immutable by digest. */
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

    private fun collect(p: Properties) {
        val keep = listOfNotNull(p.getProperty("current"), p.getProperty("previous"))
            .filter { it.isNotEmpty() }.map { blob(entry(it)) }
        dir.listFiles()?.filter { it.extension == "ktv" && it !in keep }?.forEach {
            if (!it.delete()) log("cannot delete old voice")
        }
    }

    // Called on startup and on another process replacing state. A live
    // writer may be in a trial. Only a lock owner can infer a crash.
    fun run(now: Long, checkNetwork: Boolean) {
        RandomAccessFile(File(dir, "lock"), "rw").use { file ->
            val lock = file.channel.tryLock()
            val p = read()
            if (lock == null) {
                restore(p)
                return
            }
            lock.use {
                val interrupted = p.getProperty("trial")
                if (interrupted != null) {
                    p["bad.$interrupted"] = "1"
                    p.remove("trial")
                    p["previous"] = p.getProperty("current", "")
                    p.remove("current")
                    save(p)
                    log("interrupted trial $interrupted, using built-in")
                }
                try {
                    restore(p)
                } catch (e: Exception) {
                    log("cached voice rejected: ${e.message}")
                }
                if (interrupted != null) collect(p)
                if (!checkNetwork) return
                val last = p.getProperty("checked")?.toLong()
                if (last != null && now - last < 86_400_000L) return
                p["checked"] = now.toString()
                save(p)
                try {
                    update(p)
                } finally {
                    if (part.exists() && !part.delete()) log("cannot delete partial file")
                    collect(p)
                }
            }
        }
    }

    private fun update(p: Properties) {
        fetch("index.json", INDEX_LIMIT, part)
        val raw = part.readBytes()
        val index = VoiceIndex.verify(raw, key)
        index.checkIssue(p.getProperty("issue", "0").toInt(), p.getProperty("digest", ""))
        p["issue"] = index.issue.toString()
        p["digest"] = index.digest
        save(p)
        val v = index.tiny ?: return
        v.compatible()
        require(!p.containsKey("bad.${v.version}")) { "quarantined voice ${v.version}" }
        val current = p.getProperty("current", "")
        val builtin = v.version == BUILTIN
        if (builtin) {
            require(v.sha == "7b855dbedf130f40f896cea62fe1ca55df1ffcea4bdcaf53cf60ffd178ef273e") {
                "wrong built-in identity"
            }
            if (current.isEmpty()) return
        } else {
            if (current.isNotEmpty() && inMemory == current) {
                val active = entry(current)
                if (active.version == v.version) {
                    require(active == v) { "version already used" }
                    return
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
        val next = if (builtin) "" else String(raw, Charsets.US_ASCII)
        p["current"] = next
        save(p)
        activate(v.version)
        inMemory = next
        log("activated voice ${v.version}, issue ${index.issue}")
    }
}
