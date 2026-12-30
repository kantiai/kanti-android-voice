package com.kantiai.voice

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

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
    private val logs = mutableListOf<String>()

    private fun serve(issue: Int, number: Int) {
        voice = ByteBuffer.allocate(KTV_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            .put("KTV1".toByteArray()).putShort(1).putShort(1).put("tiny".toByteArray())
            .putInt(40, number).apply { position(44); put("en-US".toByteArray()) }.array()
        val message = """{"issue":$issue,"voices":[{"id":"tiny","version":$number,"lang":"en-US","format":1,"layout":1,"bytes":238424,"sha256":"${sha256(voice)}","pcm":"${"c".repeat(64)}"}]}""".toByteArray()
        fun encode(data: ByteArray) = Base64.getEncoder().encodeToString(data)
        val signature = Signature.getInstance("SHA256withECDSA").run { initSign(key.private); update(message); sign() }
        index = """{"payload":"${encode(message)}","signature":"${encode(signature)}"}""".toByteArray()
        time += 86400000L
    }

    private fun process() = VoiceStore(tmp.root, key.public.encoded, { name, _, file ->
        if (name == "index.json") { requests++; file.writeBytes(index) }
        else { downloads++; file.writeBytes(voice) }
    }, { _, expected ->
        if (expected != null) {
            trials++
            if (crash) throw AssertionError("process stopped")
            check(!wrongAudio)
        }
    }, { version = it }, logs::add)

    @Test fun oncePerDayAndRestart() {
        serve(1, 10002)
        val process = process()
        process.run(time, true)
        process.run(time + 86399999, true)
        version = BUILTIN
        process().run(time, true)
        assertEquals(1, requests)
        assertEquals(1, trials)
        assertEquals(10002, version)
        assertFalse(File(tmp.root, "download.part").exists())
    }

    @Test fun badDownloadStillAdvancesIssue() {
        serve(9, 10002)
        voice[9000]++
        assertThrows(Exception::class.java) { process().run(time, true) }
        serve(8, 10003)
        assertThrows(Exception::class.java) { process().run(time, true) }
        assertEquals(1, downloads)
        assertEquals(0, trials)
        serve(9, 10002)
        process().run(time, true)
        assertEquals(10002, version)
    }

    @Test fun trialErrorPreservesCurrent() {
        serve(1, 10002)
        process().run(time, true)
        serve(2, 10003)
        wrongAudio = true
        assertThrows(Exception::class.java) { process().run(time, true) }
        process().run(time, false)
        assertEquals(10002, version)
    }

    @Test fun crashResetsAndQuarantinesAcrossIssues() {
        serve(1, 10002)
        val app = process()
        app.run(time, true)
        serve(2, 10003)
        crash = true
        assertThrows(AssertionError::class.java) { process().run(time, true) }
        crash = false
        app.run(time, false)
        assertEquals(1, tmp.root.listFiles()!!.count { it.extension == "ktv" })
        assertEquals(BUILTIN, version)
        serve(3, 10003)
        assertThrows(Exception::class.java) { process().run(time, true) }
        assertEquals(2, trials)
        assertEquals(BUILTIN, version)
    }

    @Test fun rollbackUsesPreviousBlob() {
        val app = process()
        for ((i, n) in listOf(10002, 10003, 10004, 10003).withIndex()) {
            serve(i+1, n)
            app.run(time, true)
            assertEquals(n, version)
        }
        assertEquals(3, downloads)
        assertEquals(2, tmp.root.listFiles()!!.count { it.extension == "ktv" })
    }
}
