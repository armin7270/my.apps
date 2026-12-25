package ir.tipstopnetwork.app

import java.io.InputStream
import java.net.SocketTimeoutException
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
        if (domainConnect) {
            return fetchDomainProof(
                socksPort, timeoutMs, cancelled, notRunningCode, engineLabel,
            )
        }
        return fetchOnce(
            socksPort, timeoutMs, cancelled, notRunningCode, engineLabel,
            domainConnect = false, host = "one.one.one.one",
        )
    }

    /**
     * Post-TUN domain proof with retry across independent hosts.
     * Device 2026-12-20 22:37: PoW manual DE had real traffic
     * ping=621ms and proven DE exit, then the single domain
     * CONNECT to one.one.one.one got SOCKS reply code 1 and the
     * whole healthy connection was rejected. One transient
     * domain-resolution failure at the exit must not kill it:
     * retry the same domain, then a second trace host, inside
     * the same budget. Every attempt is still a real domain
     * CONNECT + verified TLS + trace body; connected is never
     * declared without one succeeding.
     */
    private fun fetchDomainProof(
        socksPort: Int,
        timeoutMs: Long,
        cancelled: () -> Boolean,
        notRunningCode: String,
        engineLabel: String,
    ): Map<String, String> {
        // Two independent hosts are enough; repeating the first
        // host only added a full failed attempt + settle to the
        // post-TUN proof (3.0.38: proofMs=5168, pingMs=954).
        val hosts = listOf("one.one.one.one", "www.cloudflare.com")
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastError: Exception? = null
        for ((index, host) in hosts.withIndex()) {
            if (cancelled()) {
                throw EngineException("CANCELLED", "$engineLabel probe cancelled")
            }
            val left = deadline - System.currentTimeMillis()
            if (left <= 1_000) break
            // Bound the first host so a hung CONNECT cannot eat
            // the whole proof; the fallback host keeps the rest.
            val budget = if (index == 0) minOf(2_500L, left) else left
            try {
                val trace = fetchOnce(
                    socksPort, minOf(budget, left), cancelled,
                    notRunningCode, engineLabel,
                    domainConnect = true, host = host,
                )
                if (!trace["ip"].isNullOrBlank()) {
                    return trace + ("_proofHost" to host) +
                        ("_proofAttempt" to "${index + 1}")
                }
                lastError = EngineException(
                    notRunningCode,
                    "$engineLabel domain proof via $host carried no ip=",
                )
            } catch (e: EngineException) {
                if (e.code == "CANCELLED") throw e
                lastError = e
            } catch (e: Exception) {
                lastError = e
            }
            if (index < hosts.lastIndex) {
                // Brief settle: exit DNS/tunnel state that just
                // refused one CONNECT often answers the next.
                val settleUntil = System.currentTimeMillis() + 150
                while (System.currentTimeMillis() < settleUntil) {
                    if (cancelled()) {
                        throw EngineException(
                            "CANCELLED", "$engineLabel probe cancelled",
                        )
                    }
                    Thread.sleep(100)
                }
            }
        }
        throw EngineException(
            notRunningCode,
            "$engineLabel post-TUN domain proof failed on " +
                "${hosts.size} attempts: ${lastError?.message}",
        )
    }

    private fun fetchOnce(
        socksPort: Int,
        timeoutMs: Long,
        cancelled: () -> Boolean,
        notRunningCode: String,
        engineLabel: String,
        domainConnect: Boolean,
        host: String,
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
                val hostBytes = host.toByteArray(Charsets.US_ASCII)
                out.write(
                    byteArrayOf(5, 1, 0, 3, hostBytes.size.toByte()) + hostBytes +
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
                .createSocket(socket, host, 443, true) as SSLSocket
            ssl.sslParameters = SSLParameters().apply {
                serverNames = listOf(SNIHostName(host))
                endpointIdentificationAlgorithm = "HTTPS"
            }
            ssl.soTimeout = remaining()
            ssl.startHandshake()
            val tlsOut = ssl.outputStream
            tlsOut.write(
                ("GET /cdn-cgi/trace HTTP/1.1\r\n" +
                    "Host: $host\r\n" +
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

    /**
     * Real download speed (Mbps) through the engine's OWN SOCKS:
     * bounded ~2MB from speed.cloudflare.com/__down, hard ~6s cap.
     * 3.0.44: the sample ends earlier (512KB over 2.5s, or
     * 1.5MB) — enough to score/gate a country without holding
     * the connected announcement for ~5s on a slow path.
     * The app bypasses its own TUN, so this SOCKS path is the only
     * honest in-tunnel speed sample (Best-ping country scoring).
     * A slow trickle that hits the deadline still returns its real
     * measured Mbps; only a dead path (no body bytes) throws.
     */
    fun downloadSpeed(
        socksPort: Int,
        timeoutMs: Long,
        cancelled: () -> Boolean,
        notRunningCode: String,
        engineLabel: String,
    ): Double {
        if (socksPort <= 0) {
            throw EngineException(notRunningCode, "$engineLabel core is not running")
        }
        val budgetMs = minOf(timeoutMs, 6_000L)
        val deadline = System.currentTimeMillis() + budgetMs
        fun remaining(): Int {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) throw EngineException("TIMEOUT", "$engineLabel speed probe exceeded ${budgetMs}ms")
            if (cancelled()) throw EngineException("CANCELLED", "$engineLabel speed probe cancelled")
            return left.toInt()
        }
        val host = "speed.cloudflare.com"
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", socksPort), remaining())
            socket.soTimeout = remaining()
            val out = socket.getOutputStream()
            val input = socket.getInputStream()
            out.write(byteArrayOf(5, 1, 0)); out.flush()
            val greeting = readExactly(input, 2)
            check(greeting[0].toInt() == 5 && greeting[1].toInt() == 0) {
                "$engineLabel SOCKS greeting rejected"
            }
            val hostBytes = host.toByteArray(Charsets.US_ASCII)
            out.write(
                byteArrayOf(5, 1, 0, 3, hostBytes.size.toByte()) + hostBytes +
                    byteArrayOf(1, 0xBB.toByte()),
            ); out.flush()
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
            val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(socket, host, 443, true) as SSLSocket
            ssl.sslParameters = SSLParameters().apply {
                serverNames = listOf(SNIHostName(host))
                endpointIdentificationAlgorithm = "HTTPS"
            }
            ssl.soTimeout = remaining()
            ssl.startHandshake()
            val tlsOut = ssl.outputStream
            tlsOut.write(
                ("GET /__down?bytes=2000000 HTTP/1.1\r\n" +
                    "Host: $host\r\n" +
                    "User-Agent: TipsTopNetwork\r\n" +
                    "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII),
            )
            tlsOut.flush()
            val tlsIn = ssl.inputStream
            // Skip response headers; count body bytes only.
            val header = StringBuilder()
            var statusOk = false
            while (!header.endsWith("\r\n\r\n")) {
                ssl.soTimeout = remaining()
                val b = tlsIn.read()
                check(b >= 0) { "$engineLabel speed probe closed in headers" }
                header.append(b.toChar())
                check(header.length <= 16_384) { "$engineLabel speed probe headers too large" }
            }
            statusOk = header.lineSequence().firstOrNull()?.contains(" 200") == true
            check(statusOk) { "$engineLabel speed probe HTTP status: ${header.lineSequence().firstOrNull()}" }
            val buffer = ByteArray(32_768)
            var received = 0L
            var firstByteAt = 0L
            while (received < 2_000_000L) {
                if (cancelled()) {
                    throw EngineException("CANCELLED", "$engineLabel speed probe cancelled")
                }
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) break
                // Enough sample: 1.5MB, or 512KB over 2.5s slow.
                if (received >= 1_500_000L) break
                if (firstByteAt > 0 && received >= 512_000L &&
                    System.currentTimeMillis() - firstByteAt >= 2_500L) break
                ssl.soTimeout = left.toInt().coerceAtLeast(1)
                val read = try {
                    tlsIn.read(buffer)
                } catch (e: SocketTimeoutException) {
                    break
                }
                if (read < 0) break
                if (firstByteAt == 0L) firstByteAt = System.currentTimeMillis()
                received += read
            }
            check(received > 0 && firstByteAt > 0) {
                "$engineLabel speed probe carried no body bytes"
            }
            val elapsedMs = (System.currentTimeMillis() - firstByteAt).coerceAtLeast(1)
            return received * 8.0 / elapsedMs / 1000.0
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
