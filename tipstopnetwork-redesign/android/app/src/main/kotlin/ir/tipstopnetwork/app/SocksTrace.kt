package ir.tipstopnetwork.app

import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Real-traffic + exit proof shared by every SOCKS-based engine.
 *
 * SOCKS5 CONNECT to 1.1.1.1:443 via the engine's OWN local SOCKS, then
 * TLS (SNI + hostname verification for one.one.one.one) and
 * GET /cdn-cgi/trace. Raw socket on purpose: no DNS, no other engine's
 * proxy, no HttpURLConnection proxy quirks. (Plain
 * http://1.1.1.1/cdn-cgi/trace answers 301 to the https URL — the
 * 2026-12-16 device-test failure — so go straight to the canonical
 * https endpoint, TLS-verified, no redirect chasing.)
 */
object SocksTrace {

    fun fetch(
        socksPort: Int,
        timeoutMs: Long,
        cancelled: () -> Boolean,
        notRunningCode: String,
        engineLabel: String,
        domainConnect: Boolean = false,
    ): Map<String, String> {
        if (socksPort <= 0) {
            throw EngineException(notRunningCode, "$engineLabel core is not running")
        }
        if (cancelled()) throw EngineException("CANCELLED", "$engineLabel probe cancelled")
        val deadline = System.currentTimeMillis() + timeoutMs
        fun remaining(): Int {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) throw EngineException("TIMEOUT", "$engineLabel trace exceeded ${timeoutMs}ms")
            if (cancelled()) throw EngineException("CANCELLED", "$engineLabel probe cancelled")
            return left.toInt()
        }
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", socksPort), remaining())
            socket.soTimeout = remaining()
            val out = socket.getOutputStream()
            val input = socket.getInputStream()
            // SOCKS5 greeting: version, 1 method, no-auth.
            out.write(byteArrayOf(5, 1, 0)); out.flush()
            val greeting = readExactly(input, 2)
            check(greeting[0].toInt() == 5 && greeting[1].toInt() == 0) {
                "$engineLabel SOCKS greeting rejected: ${greeting.joinToString()}"
            }
            if (domainConnect) {
                // CONNECT one.one.one.one:443 by DOMAIN (atyp=3): the
                // exact path apps take through hev mapdns, and the
                // only path that exercises the engine's own DNS
                // resolution (GameDNS selected DNS; Psiphon domain
                // CONNECT). The IP-literal probe below bypasses DNS
                // entirely — that gap let Auto declare a winner whose
                // apps never opened (2026-12-18) and made GameDNS
                // probe the filtered direct path (TLS parse error).
                val host = "one.one.one.one".toByteArray(Charsets.US_ASCII)
                out.write(
                    byteArrayOf(5, 1, 0, 3, host.size.toByte()) + host +
                        byteArrayOf(1, 0xBB.toByte()),
                ); out.flush()
            } else {
                // CONNECT 1.1.1.1:443 (IPv4).
                out.write(byteArrayOf(5, 1, 0, 1, 1, 1, 1, 1, 1, 0xBB.toByte())); out.flush()
            }
            val head = readExactly(input, 4)
            check(head[0].toInt() == 5 && head[1].toInt() == 0) {
                "$engineLabel SOCKS CONNECT failed, reply code ${head[1].toInt()}"
            }
            val boundLength = when (head[3].toInt()) {
                1 -> 4 + 2
                3 -> readExactly(input, 1)[0].toInt() + 2
                4 -> 16 + 2
                else -> error("$engineLabel SOCKS CONNECT: unknown address type ${head[3].toInt()}")
            }
            readExactly(input, boundLength)

            // TLS over the SOCKS tunnel, verified for one.one.one.one.
            val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(socket, "one.one.one.one", 443, true) as SSLSocket
            ssl.sslParameters = SSLParameters().apply {
                serverNames = listOf(SNIHostName("one.one.one.one"))
                endpointIdentificationAlgorithm = "HTTPS"
            }
            ssl.soTimeout = remaining()
            ssl.startHandshake()
            val tlsOut = ssl.outputStream
            tlsOut.write(
                ("GET /cdn-cgi/trace HTTP/1.1\r\n" +
                    "Host: one.one.one.one\r\n" +
                    "User-Agent: TipsTopNetwork\r\n" +
                    "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII),
            )
            tlsOut.flush()
            ssl.soTimeout = remaining()
            val response = ssl.inputStream.readBytes().toString(Charsets.UTF_8)
            val statusLine = response.lineSequence().firstOrNull().orEmpty()
            check(statusLine.contains(" 200")) { "trace HTTP status: $statusLine" }
            val body = response.substringAfter("\r\n\r\n", "")
            return body.lineSequence()
                .mapNotNull { line ->
                    val eq = line.indexOf('=')
                    if (eq <= 0) null else line.substring(0, eq).trim() to line.substring(eq + 1).trim()
                }
                .toMap()
        }
    }

    /** Independent second source via the same engine SOCKS (ipwho.is). */
    fun fetchIpWho(socksPort: Int, timeoutMs: Long, cancelled: () -> Boolean): Map<String, String> {
        val deadline = System.currentTimeMillis() + timeoutMs
        fun remaining(): Int {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) throw EngineException("TIMEOUT", "ipwho trace exceeded ${timeoutMs}ms")
            if (cancelled()) throw EngineException("CANCELLED", "ipwho probe cancelled")
            return left.toInt()
        }
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", socksPort), remaining())
            socket.soTimeout = remaining()
            val out = socket.getOutputStream(); val input = socket.getInputStream()
            out.write(byteArrayOf(5, 1, 0)); out.flush()
            val greeting = readExactly(input, 2)
            check(greeting[0].toInt() == 5 && greeting[1].toInt() == 0) { "SOCKS greeting rejected" }
            val host = "ipwho.is".toByteArray(Charsets.US_ASCII)
            out.write(byteArrayOf(5, 1, 0, 3, host.size.toByte()) + host + byteArrayOf(1, 0xBB.toByte())); out.flush()
            val head = readExactly(input, 4)
            check(head[0].toInt() == 5 && head[1].toInt() == 0) { "SOCKS CONNECT failed, reply code ${head[1].toInt()}" }
            val boundLength = when (head[3].toInt()) { 1 -> 6; 3 -> readExactly(input, 1)[0].toInt() + 2; 4 -> 18; else -> error("unknown address type") }
            readExactly(input, boundLength)
            val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(socket, "ipwho.is", 443, true) as SSLSocket
            ssl.sslParameters = SSLParameters().apply {
                serverNames = listOf(SNIHostName("ipwho.is"))
                endpointIdentificationAlgorithm = "HTTPS"
            }
            ssl.soTimeout = remaining(); ssl.startHandshake()
            ssl.outputStream.write(("GET / HTTP/1.1\r\nHost: ipwho.is\r\nUser-Agent: TipsTopNetwork\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
            ssl.outputStream.flush(); ssl.soTimeout = remaining()
            val response = ssl.inputStream.readBytes().toString(Charsets.UTF_8)
            check(response.lineSequence().firstOrNull().orEmpty().contains(" 200")) { "ipwho HTTP status" }
            val body = response.substringAfter("\r\n\r\n", "")
            val ip = Regex("\"ip\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1)
            val cc = Regex("\"country_code\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1)
            return mapOf("ip" to (ip ?: ""), "loc" to (cc ?: ""))
        }
    }

    private fun readExactly(input: InputStream, count: Int): ByteArray {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            check(read > 0) { "SOCKS closed the connection early" }
            offset += read
        }
        return buffer
    }
}
