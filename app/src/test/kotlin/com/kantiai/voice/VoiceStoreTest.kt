package com.kantiai.voice

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class VoiceStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private lateinit var voice: ByteArray
    private lateinit var index: ByteArray
    private var time = 100000000L
    private var requests = 0
    private var downloads = 0
    private var trials = 0
    private var version = BUILTIN
    private var crash = false
    private var wrongAudio = false
    private var offline = false
    private val logs = mutableListOf<String>()

    private fun makeVoice(number: Int, salt: Int = 0): ByteArray {
        val buf = ByteBuffer.allocate(KTV_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            .put("KTV1".toByteArray()).putShort(1).putShort(1).put("tiny".toByteArray())
            .putInt(40, number).apply { position(44); put("en-US".toByteArray()) }
        val data = buf.array()
        data[100] = (number and 0xff).toByte()
        data[101] = salt.toByte()
        return data
    }

    private fun signEnvelope(issue: Int, number: Int, sha: String): ByteArray {
        val message = """{"issue":$issue,"voices":[{"id":"tiny","version":$number,"lang":"en-US","format":1,"layout":1,"bytes":238424,"sha256":"$sha","pcm":"${"c".repeat(64)}"}]}""".toByteArray()
        fun encode(data: ByteArray) = Base64.getEncoder().encodeToString(data)
        val signature = Signature.getInstance("SHA256withECDSA").run { initSign(key.private); update(message); sign() }
        return """{"payload":"${encode(message)}","signature":"${encode(signature)}"}""".toByteArray()
    }

    private fun serve(issue: Int, number: Int, shaOverride: String? = null) {
        voice = makeVoice(number)
        index = signEnvelope(issue, number, shaOverride ?: sha256(voice))
        time += 86400000L
    }

    private fun process() = VoiceStore(tmp.root, key.public.encoded, { name, _, file ->
        if (offline) throw IOException("no network")
        if (name == "index.json") { requests++; file.writeBytes(index) }
        else { downloads++; file.writeBytes(voice) }
    }, { _, expected ->
        if (expected != null) {
            trials++
            if (crash) throw AssertionError("process stopped")
            check(!wrongAudio)
        }
    }, { version = it }, logs::add)

    @Test fun firstInstallBundledVoiceNeedsNoQuestion() {
        val app = process()
        offline = true
        assertThrows(IOException::class.java) { app.run(time, true) }
        val offlineStatus = app.status()
        assertEquals(BUILTIN, offlineStatus.activeVersion)
        assertNull(offlineStatus.offer)
        assertNull(offlineStatus.previousVersion)
        assertEquals(0, downloads)

        offline = false
        serve(1, BUILTIN, BUILTIN_SHA)
        val status = app.run(time, true)
        assertEquals(BUILTIN, status.activeVersion)
        assertNull(status.offer)
        assertNull(status.previousVersion)
        assertEquals(1, requests)
        assertEquals(0, downloads)
        assertEquals(0, trials)
    }

    @Test fun dailyCheckOffersWithoutDownloadingAndAcceptInstalls() {
        serve(1, 10002)
        val app = process()
        val offered = app.run(time, true)
        assertEquals(BUILTIN, version)
        assertEquals(1, requests)
        assertEquals(0, downloads)
        assertEquals(0, trials)
        assertEquals(VoiceOffer(10002, KTV_BYTES), offered.offer)
        assertFalse(offered.deferred)
        assertNull(offered.previousVersion)

        // Second check within 24 hours does not hit network.
        val sameDay = app.run(time + 86399999, true)
        assertEquals(1, requests)
        assertEquals(0, downloads)
        assertEquals(VoiceOffer(10002, KTV_BYTES), sameDay.offer)

        // Restart still shows offer without downloading.
        val restarted = process().run(time + 1000, true)
        assertEquals(1, requests)
        assertEquals(0, downloads)
        assertEquals(BUILTIN, version)
        assertEquals(VoiceOffer(10002, KTV_BYTES), restarted.offer)

        // Explicit Update downloads, verifies, trials, activates and offers rollback.
        val installed = app.install()
        assertEquals(1, downloads)
        assertEquals(1, trials)
        assertEquals(10002, version)
        assertEquals(10002, installed.activeVersion)
        assertNull(installed.offer)
        assertEquals(BUILTIN, installed.previousVersion)
        assertFalse(File(tmp.root, "download.part").exists())

        // Restart loads updated voice and keeps rollback option.
        version = BUILTIN
        val afterRestart = process().run(time + 2000, true)
        assertEquals(10002, version)
        assertEquals(10002, afterRestart.activeVersion)
        assertNull(afterRestart.offer)
        assertEquals(BUILTIN, afterRestart.previousVersion)
    }

    @Test fun deferKeepsVoiceAcrossRestartsAndNextDayCheck() {
        serve(1, 10002)
        val app = process()
        app.run(time, true)
        val deferred = app.defer()
        assertEquals(BUILTIN, version)
        assertEquals(0, downloads)
        assertEquals(VoiceOffer(10002, KTV_BYTES), deferred.offer)
        assertTrue(deferred.deferred)

        // Restart keeps deferred flag and active voice.
        val restarted = process().run(time + 1000, true)
        assertEquals(BUILTIN, version)
        assertEquals(0, downloads)
        assertEquals(VoiceOffer(10002, KTV_BYTES), restarted.offer)
        assertTrue(restarted.deferred)

        // Next day with the same version does not re-prompt on Home.
        time += 86400000L
        val nextDay = app.run(time, true)
        assertEquals(2, requests)
        assertEquals(0, downloads)
        assertEquals(VoiceOffer(10002, KTV_BYTES), nextDay.offer)
        assertTrue(nextDay.deferred)

        // User can still install the deferred voice from voice settings.
        val installed = app.install()
        assertEquals(1, downloads)
        assertEquals(10002, version)
        assertEquals(10002, installed.activeVersion)
        assertNull(installed.offer)
        assertEquals(BUILTIN, installed.previousVersion)

        // A newer version shows on Home again.
        serve(2, 10003)
        val newer = app.run(time, true)
        assertEquals(VoiceOffer(10003, KTV_BYTES), newer.offer)
        assertFalse(newer.deferred)
    }

    @Test fun rollbackRestoresPreviousOfflineAndKeepsSinglePreviousFile() {
        val app = process()
        serve(1, 10002)
        app.run(time, true)
        app.install()
        assertEquals(10002, version)
        assertEquals(1, tmp.root.listFiles()!!.count { it.extension == "ktv" })

        // Roll back 10002 -> bundled 10001 completely offline.
        offline = true
        val rolledToBuiltin = app.rollback()
        assertEquals(BUILTIN, version)
        assertEquals(BUILTIN, rolledToBuiltin.activeVersion)
        assertNull(rolledToBuiltin.previousVersion)
        assertEquals(VoiceOffer(10002, KTV_BYTES), rolledToBuiltin.offer)
        assertTrue(rolledToBuiltin.deferred)
        assertEquals(0, tmp.root.listFiles()!!.count { it.extension == "ktv" })

        // Restart preserves rolled-back voice and keeps 10002 deferred.
        val afterRestart = process().run(time, false)
        assertEquals(BUILTIN, afterRestart.activeVersion)
        assertNull(afterRestart.previousVersion)
        assertTrue(afterRestart.deferred)

        // Update through 10002 -> 10003 -> 10004; only current + 1 previous file kept.
        offline = false
        app.install()
        assertEquals(10002, version)
        serve(2, 10003)
        app.run(time, true)
        app.install()
        assertEquals(10003, version)
        serve(3, 10004)
        app.run(time, true)
        val at10004 = app.install()
        assertEquals(10004, version)
        assertEquals(10003, at10004.previousVersion)
        assertEquals(2, tmp.root.listFiles()!!.count { it.extension == "ktv" })

        // Roll back 10004 -> 10003 completely offline using the kept file.
        offline = true
        val rolledTo10003 = app.rollback()
        assertEquals(10003, version)
        assertEquals(10003, rolledTo10003.activeVersion)
        assertNull(rolledTo10003.previousVersion)
        assertEquals(VoiceOffer(10004, KTV_BYTES), rolledTo10003.offer)
        assertTrue(rolledTo10003.deferred)
        assertEquals(1, tmp.root.listFiles()!!.count { it.extension == "ktv" })
    }

    @Test fun badDownloadStillAdvancesIssueAndPreservesCurrent() {
        serve(9, 10002)
        val app = process()
        app.run(time, true)
        assertEquals(BUILTIN, version)
        assertEquals(0, downloads)

        // Replay of older issue 8 is rejected even before any download.
        serve(8, 10003)
        assertThrows(Exception::class.java) { app.run(time, true) }

        // Corrupt voice bytes: install rejects broken file and keeps built-in voice.
        serve(9, 10002)
        voice[9000]++
        assertThrows(Exception::class.java) { app.install() }
        assertEquals(1, downloads)
        assertEquals(0, trials)
        assertEquals(BUILTIN, version)
        assertFalse(File(tmp.root, "download.part").exists())
        assertEquals(VoiceOffer(10002, KTV_BYTES), app.status().offer)

        // Once valid bytes are served, retrying install succeeds.
        voice[9000]--
        app.install()
        assertEquals(10002, version)
    }

    @Test fun noNetworkOnInstallPreservesCurrentVoice() {
        serve(1, 10002)
        val app = process()
        app.run(time, true)
        offline = true
        assertThrows(IOException::class.java) { app.install() }
        assertEquals(BUILTIN, version)
        assertEquals(VoiceOffer(10002, KTV_BYTES), app.status().offer)
        assertFalse(app.status().deferred)
    }

    @Test fun trialErrorPreservesCurrent() {
        serve(1, 10002)
        val app = process()
        app.run(time, true)
        app.install()
        serve(2, 10003)
        app.run(time, true)
        wrongAudio = true
        assertThrows(Exception::class.java) { app.install() }
        process().run(time, false)
        assertEquals(10002, version)
    }

    @Test fun crashResetsAndQuarantinesAcrossIssues() {
        serve(1, 10002)
        val app = process()
        app.run(time, true)
        app.install()
        serve(2, 10003)
        app.run(time, true)
        crash = true
        assertThrows(AssertionError::class.java) { process().install() }
        crash = false
        val recovered = app.run(time, false)
        assertEquals(1, tmp.root.listFiles()!!.count { it.extension == "ktv" })
        assertEquals(BUILTIN, version)
        assertNull(recovered.offer)
        assertEquals(10002, recovered.previousVersion)
        serve(3, 10003)
        assertThrows(Exception::class.java) { app.run(time, true) }
        assertEquals(2, trials)
        assertEquals(BUILTIN, version)
    }

    @Test fun systemServiceNeverDownloadsOrChecksNetwork() {
        serve(1, 10002)
        val service = process()
        service.run(time, false)
        assertEquals(0, requests)
        assertEquals(0, downloads)
        assertEquals(BUILTIN, version)

        // Main app checks and installs; service picks up local state with checkNetwork = false.
        val app = process()
        app.run(time, true)
        assertEquals(1, requests)
        assertEquals(0, downloads)
        app.install()
        assertEquals(1, downloads)

        version = BUILTIN
        service.run(time, false)
        assertEquals(1, requests)
        assertEquals(1, downloads)
        assertEquals(10002, version)
    }

    @Test fun localSignedHttpFeedEndToEnd() {
        val paths = CopyOnWriteArrayList<String>()
        val servedIndex = java.util.concurrent.atomic.AtomicReference(ByteArray(0))
        val servedBlobs = ConcurrentHashMap<String, ByteArray>()
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val loop = thread(isDaemon = true, name = "test-feed") {
            while (!server.isClosed) {
                val sock = try { server.accept() } catch (_: IOException) { break }
                sock.use { s ->
                    val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.US_ASCII))
                    val line = reader.readLine() ?: return@use
                    while (true) {
                        val h = reader.readLine() ?: break
                        if (h.isEmpty()) break
                    }
                    val path = line.split(" ").getOrNull(1)?.removePrefix("/") ?: ""
                    paths.add(path)
                    val body = if (path == "index.json") servedIndex.get() else servedBlobs[path]
                    val out = s.getOutputStream()
                    if (body == null) {
                        out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    } else {
                        out.write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        out.write(body)
                    }
                    out.flush()
                }
            }
        }
        try {
            val base = "http://127.0.0.1:${server.localPort}/"
            fun httpGet(name: String, limit: Int, file: File) {
                val c = URL(base + name).openConnection() as HttpURLConnection
                try {
                    c.instanceFollowRedirects = false
                    c.useCaches = false
                    c.setRequestProperty("User-Agent", "KantiVoice")
                    check(c.responseCode == 200) { "HTTP ${c.responseCode}" }
                    val length = c.contentLengthLong
                    require(length <= limit) { "response too large" }
                    c.inputStream.use { input ->
                        FileOutputStream(file).use { out ->
                            val buf = ByteArray(8192)
                            var total = 0
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                total += n
                                require(total <= limit) { "response too large" }
                                out.write(buf, 0, n)
                            }
                            require(length < 0 || total.toLong() == length) { "truncated" }
                        }
                    }
                } finally {
                    c.disconnect()
                }
            }

            var active = BUILTIN
            fun client() = VoiceStore(tmp.root, key.public.encoded, ::httpGet, { _, _ -> }, { active = it }, logs::add)

            val v2 = makeVoice(10002)
            val sha2 = sha256(v2)
            servedIndex.set(signEnvelope(1, 10002, sha2))
            // Serve corrupted v2 first to verify broken-file rejection over HTTP.
            val brokenV2 = v2.copyOf().also { it[5000] = (it[5000] + 1).toByte() }
            servedBlobs["$sha2.ktv"] = brokenV2

            val app = client()
            val offered = app.run(time, true)
            assertEquals(listOf("index.json"), paths)
            assertEquals(BUILTIN, active)
            assertEquals(VoiceOffer(10002, KTV_BYTES), offered.offer)

            // Defer -> restart -> still deferred and 0 ktv downloads.
            app.defer()
            val afterDeferRestart = client().run(time + 1000, true)
            assertTrue(afterDeferRestart.deferred)
            assertEquals(listOf("index.json"), paths)

            // Broken file fails cleanly without changing voice.
            assertThrows(Exception::class.java) { app.install() }
            assertEquals(BUILTIN, active)
            assertEquals(2, paths.size)

            // Fix file on server -> accept succeeds.
            servedBlobs["$sha2.ktv"] = v2
            val installed2 = app.install()
            assertEquals(10002, active)
            assertEquals(BUILTIN, installed2.previousVersion)

            // Serve v3 -> check offers without downloading -> accept installs v3.
            val v3 = makeVoice(10003)
            val sha3 = sha256(v3)
            servedIndex.set(signEnvelope(2, 10003, sha3))
            servedBlobs["$sha3.ktv"] = v3
            time += 86400000L
            val offered3 = app.run(time, true)
            assertEquals(VoiceOffer(10003, KTV_BYTES), offered3.offer)
            assertFalse(paths.contains("$sha3.ktv"))
            val installed3 = app.install()
            assertEquals(10003, active)
            assertEquals(10002, installed3.previousVersion)

            // Stop HTTP server (no network) -> rollback 10003 -> 10002 works offline!
            server.close()
            loop.join(2000)
            val rolled = app.rollback()
            assertEquals(10002, active)
            assertEquals(10002, rolled.activeVersion)
            assertNull(rolled.previousVersion)
            assertTrue(rolled.deferred)

            // Restart offline keeps 10002 active.
            active = BUILTIN
            val afterOfflineRestart = client().run(time, false)
            assertEquals(10002, active)
            assertEquals(10002, afterOfflineRestart.activeVersion)
        } finally {
            server.close()
        }
    }

    @Test fun voiceLabelAndSizeFormatting() {
        assertEquals("1.0.1", voiceLabel(10001))
        assertEquals("1.0.2", voiceLabel(10002))
        assertEquals("233 KB", voiceSize(KTV_BYTES))
        assertEquals("1.5 MB", voiceSize(1_572_864))
        assertEquals("512 B", voiceSize(512))
    }
}
