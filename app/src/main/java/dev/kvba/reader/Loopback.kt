package dev.kvba.reader

import java.io.*
import java.net.*
import java.security.MessageDigest
import kotlin.text.Charsets.US_ASCII

/** Local reads only. One bounded request per connection with no redirects, cookies or access logs. */
internal class Loopback(private val app: Library) {
    companion object {
        const val PORT = 17865
        const val HOST = "127.0.0.1:$PORT"
        val path = Regex("/feeds/[a-zA-Z0-9_-]{43}")
        private val header = Regex("([A-Za-z0-9_-]+):([ -~]*)")
        @JvmStatic fun matches(expected: String, actual: String) =
            MessageDigest.isEqual(expected.toByteArray(US_ASCII), actual.toByteArray(US_ASCII))

        @JvmStatic fun parse(input: InputStream): Array<String>? {
            val start = System.nanoTime()
            val bytes = ByteArray(8192)
            for (i in bytes.indices) {
                val b = input.read()
                if (b !in 32..126 && b != 10 && b != 13 || System.nanoTime() - start > 2_000_000_000L) return null
                bytes[i] = b.toByte()
                if (i < 3 || b != 10 || bytes[i-1].toInt() != 13 || bytes[i-2].toInt() != 10 || bytes[i-3].toInt() != 13) continue
                val lines = String(bytes, 0, i - 3, US_ASCII).split("\r\n")
                val request = lines.first().split(" ")
                if (request.size != 3 || request[0] !in listOf("GET","HEAD") ||
                    !path.matches(request[1]) || request[2] != "HTTP/1.1") return null
                val hosts = lines.drop(1).mapNotNull {
                    val (key, value) = header.matchEntire(it)?.destructured ?: return null
                    value.trim().takeIf { key.equals("Host", true) }
                }
                return request.takeIf { hosts.singleOrNull() == HOST }?.toTypedArray()
            }
            return null
        }
    }

    private val server = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress("127.0.0.1", PORT), 8)
    }

    fun close() { runCatching { server.close() } }
    fun serve() {
        while (!server.isClosed) try {
            server.accept().use { client ->
                client.soTimeout = 1800
                val request = parse(client.getInputStream().buffered())
                val entry = request?.let { app.entries.find { e -> matches(e.path, it[1]) } }
                val data = entry?.edition?.snapshot
                val status = if (data == null) "404 Not Found" else "200 OK"
                val out = client.getOutputStream()
                val headers = "HTTP/1.1 $status\r\nContent-Type: application/rss+xml; charset=utf-8\r\n" +
                    "Cache-Control: private, no-store\r\nX-Content-Type-Options: nosniff\r\n" +
                    "Connection: close\r\nContent-Length: " + (data?.xml?.size ?: 0) + "\r\n\r\n"
                out.write(headers.toByteArray(US_ASCII))
                if (data != null && request?.first() == "GET") {
                    out.write(data.xml)
                    out.flush()
                    entry.delivered(data.seq)
                }
            }
        } catch (_: IOException) { /* A timeout or disconnect only affects this request. */ }
    }
}
