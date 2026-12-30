package com.kantiai.voice

import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class VoiceIndexTest {
    private val key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val sha = "a".repeat(64)
    private val entry = """{"id":"tiny","version":10002,"lang":"en-US","format":1,"layout":1,"bytes":238424,"sha256":"$sha","pcm":"$sha"}"""
    private fun signed(voices: String = entry, issue: Int = 7): ByteArray {
        val message = """{"issue":$issue,"voices":[$voices]}""".toByteArray()
        val signature = Signature.getInstance("SHA256withECDSA").run { initSign(key.private); update(message); sign() }
        fun encode(data: ByteArray) = Base64.getEncoder().encodeToString(data)
        return """{"payload":"${encode(message)}","signature":"${encode(signature)}"}""".toByteArray()
    }
    private fun parse(data: ByteArray) = VoiceIndex.verify(data, key.public.encoded)

    @Test fun selectsById() {
        val index = parse(signed(entry.replace("tiny", "other") + "," + entry))
        assertEquals(7, index.issue)
        assertEquals(10002, index.tiny!!.version)
        assertNull(parse(signed(entry.replace("tiny", "another"))).tiny)
    }

    @Test fun rejectsUnsignedChanges() {
        val valid = signed()
        assertThrows(Exception::class.java) { VoiceIndex.verify(valid, VoiceIndexTest().key.public.encoded) }
        valid[19] = if (valid[19] == 65.toByte()) 66 else 65
        assertThrows(Exception::class.java) { parse(valid) }
    }

    @Test fun rejectsAmbiguousData() {
        for (bad in listOf("$entry,$entry", entry.replace("tiny", "../x"), entry.replace(sha, "AB"),
            entry.replace("10002", "01"), entry.replace("10002", "2147483648"), "", entry + ",")) {
            assertThrows(Exception::class.java) { parse(signed(bad)) }
        }
    }

    @Test fun retryAndRollback() {
        val current = parse(signed())
        current.checkIssue(7, current.digest)
        assertThrows(Exception::class.java) { current.checkIssue(8, current.digest) }
        assertThrows(Exception::class.java) { current.checkIssue(7, sha) }
        val rollback = parse(signed(entry.replace("10002", "10001"), 8))
        rollback.checkIssue(current.issue, current.digest)
        assertEquals(10001, rollback.tiny!!.version)
    }
}
