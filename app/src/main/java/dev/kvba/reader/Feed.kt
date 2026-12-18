package dev.kvba.reader

import java.io.*
import java.net.URL
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HttpsURLConnection

/** Only the canonical wire format emitted by the desktop publisher is accepted. */
internal class Feed(code: String) {
    companion object {
        const val LIMIT = 512 * 1024
        const val AES = "AES/GCM/NoPadding"
        private val pair = Regex("KVBA1:([a-zA-Z0-9-]{1,39})/([a-zA-Z0-9._-]{1,100}):([0-9a-f]{32}):([A-Za-z0-9_-]{43})")
        private val wire = Regex("""\{"v":1,"seq":([1-9][0-9]{0,18}),"nonce":"([A-Za-z0-9_-]{16})","data":"([A-Za-z0-9_-]{22,}+)"\}""")

        fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        private fun decode(value: String) = Base64.getUrlDecoder().decode(value).also {
            require(encode(it) == value)
        }

        @JvmStatic fun read(stream: InputStream, limit: Int): ByteArray {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) return output.toByteArray()
                if (n > limit - output.size()) throw IOException()
                output.write(buffer, 0, n)
            }
        }
    }
    val repo: String
    val id: String
    @JvmField val address: String
    private val key: SecretKeySpec

    init {
        val (owner, name, channel, secret) = requireNotNull(pair.matchEntire(code)).destructured
        require(!owner.startsWith('-') && !owner.endsWith('-') && "--" !in owner)
        require(!name.startsWith('.') && !name.endsWith('.') && !name.endsWith(".github.io", ignoreCase = true))
        repo = "$owner/$name"
        id = channel
        key = SecretKeySpec(decode(secret), "AES")
        address = "https://" + owner.lowercase() + ".github.io/$name/feeds/$id.json"
    }

    class Snapshot(@JvmField val seq: Long, @JvmField val xml: ByteArray)
    fun open(bytes: ByteArray, previous: Snapshot?): Snapshot {
        require(bytes.size <= LIMIT)
        val (number, nonce, data) = requireNotNull(wire.matchEntire(bytes.decodeToString())).destructured
        val seq = number.toLong()
        val cipher = Cipher.getInstance(AES)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, decode(nonce)))
        cipher.updateAAD("kvba.pages.v1|$repo|$id|$seq".toByteArray())
        val xml = cipher.doFinal(decode(data))
        require(previous == null || seq > previous.seq || seq == previous.seq && xml.contentEquals(previous.xml))
        return Snapshot(seq, xml)
    }

    fun fetch(): ByteArray {
        val url = URL("$address?v=${System.currentTimeMillis() / 300_000}")
        return (url.openConnection() as HttpsURLConnection).run {
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = 12_000
            readTimeout = 15_000
            try {
                if (responseCode != 200 || contentLengthLong > LIMIT) throw IOException()
                inputStream.use { read(it, LIMIT) }
            } finally { disconnect() }
        }
    }
}
