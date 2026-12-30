package com.kantiai.voice

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import kotlin.io.encoding.Base64

internal const val BUILTIN = 10001
internal const val BUILTIN_SHA = "7b855dbedf130f40f896cea62fe1ca55df1ffcea4bdcaf53cf60ffd178ef273e"
internal const val KTV_BYTES = 238424
internal const val INDEX_LIMIT = 65536

internal fun voiceLabel(version: Int) = "${version / 10000}.${version / 100 % 100}.${version % 100}"

internal fun voiceSize(bytes: Int): String = when {
    bytes >= 1_048_576 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1_048_576.0)
    bytes >= 1024 -> "${(bytes + 512) / 1024} KB"
    else -> "$bytes B"
}

internal data class VoiceOffer(val version: Int, val bytes: Int)

internal data class VoiceStatus(
    val activeVersion: Int = BUILTIN,
    val offer: VoiceOffer? = null,
    val deferred: Boolean = false,
    val previousVersion: Int? = null,
    val busy: Boolean = false,
    val error: Boolean = false,
    val rollbackError: Boolean = false
)

internal fun sha256(bytes: ByteArray): String {
    val alphabet = "0123456789abcdef"
    return buildString {
        for (b in MessageDigest.getInstance("SHA-256").digest(bytes)) {
            append(alphabet[(b.toInt() ushr 4) and 15])
            append(alphabet[b.toInt() and 15])
        }
    }
}

internal data class VoiceFile(val version: Int, val lang: String, val format: Int, val layout: Int,
                              val bytes: Int, val sha: String, val pcm: String) {
    fun compatible() {
        require(lang == "en-US" && format == 1 && layout == 1 && bytes == KTV_BYTES) { "unsupported voice layout" }
    }

    // The C loader also checks string padding, sizes, CRC and every parameter.
    fun checkFile(data: ByteArray) {
        compatible()
        require(data.size == bytes && sha256(data) == sha) { "file length or hash mismatch" }
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        require(b.getShort(4).toInt() == format && b.getShort(6).toInt() == layout &&
            b.getInt(40) == version && String(data, 8, 5, Charsets.US_ASCII) == "tiny\u0000" &&
            String(data, 44, 6, Charsets.US_ASCII) == "en-US\u0000") { "file metadata mismatch" }
    }
}

@OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
internal data class VoiceIndex(val issue: Int, val digest: String, val tiny: VoiceFile?) {
    fun checkIssue(highest: Int, savedDigest: String) {
        require(issue > highest || issue == highest && digest == savedDigest) { "replayed or conflicting index" }
    }

    companion object {
        // The publisher emits a small fixed grammar. Reject duplicate keys, ambiguous
        // numbers and escaped paths. Never use an id from the network as a filename.
        private val outer = Regex("""\{"payload":"([A-Za-z0-9+/=]+)","signature":"([A-Za-z0-9+/=]+)"\}""")
        private const val NUMBER = "([1-9][0-9]{0,9})"
        private const val HASH = "([a-f0-9]{64})"
        private val start = Regex("""\{"issue":$NUMBER,"voices":\[""")
        private val entry = Regex("""\{"id":"([a-z][a-z0-9-]{0,30})","version":$NUMBER,"lang":"([a-z]{2}(?:-[A-Z]{2})?)","format":$NUMBER,"layout":$NUMBER,"bytes":$NUMBER,"sha256":"$HASH","pcm":"$HASH"\}""")

        fun verify(data: ByteArray, publicKey: ByteArray): VoiceIndex {
            require(data.size <= INDEX_LIMIT) { "oversize index" }
            val parts = outer.matchEntire(String(data, Charsets.US_ASCII))?.groupValues ?: error("invalid envelope")
            val payload = Base64.Default.decode(parts[1])
            val signature = Base64.Default.decode(parts[2])
            val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(publicKey))
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(key)
            verifier.update(payload)
            require(verifier.verify(signature)) { "bad signature" }

            val text = String(payload, Charsets.US_ASCII)
            val header = start.matchAt(text, 0) ?: error("invalid issue")
            val issue = header.groupValues[1].toInt()
            var pos = header.value.length
            var last = ""
            var tiny: VoiceFile? = null
            while (true) {
                val m = entry.matchAt(text, pos) ?: error("invalid voice entry")
                val v = m.groupValues
                require(v[1] > last) { "unordered or duplicate voice" }
                last = v[1]
                val file = VoiceFile(v[2].toInt(), v[3], v[4].toInt(), v[5].toInt(), v[6].toInt(), v[7], v[8])
                if (last == "tiny") tiny = file
                pos = m.range.last + 1
                if (text.getOrNull(pos) != ',') break
                pos++
            }
            require(text.substring(pos) == "]}") { "invalid index end" }
            return VoiceIndex(issue, sha256(payload), tiny)
        }
    }
}
