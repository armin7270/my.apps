package ir.tipstopnetwork.app

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * LAN sharing (اشتراک LAN): other devices on the same Wi-Fi use this
 * phone's VPN through a proxy listening on the LAN address. One port
 * speaks both SOCKS5 and HTTP proxy (first byte 0x05 = SOCKS5,
 * anything else = HTTP CONNECT / absolute-form). Every accepted
 * flow is dialled through the connected engine's local SOCKS5 —
 * never direct — so shared traffic really exits via the VPN. When
 * no engine is connected the proxy refuses with an honest error
 * instead of silently leaking LAN traffic direct.
 *
 * Security: LAN-only by design and off by default; anyone on the
 * same network who knows the address can use it while enabled, so
 * the UI says exactly that.
 */
object LanShare {
    const val PORT = 18080

    private val running = AtomicBoolean(false)
    private var server: ServerSocket? = null
    private val clients = AtomicInteger(0)
    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "tipfree-lan-share").apply { isDaemon = true }
    }

    val isRunning: Boolean get() = running.get()
    val clientCount: Int get() = clients.get()

    /** First non-loopback IPv4 of an up interface (Wi-Fi/hotspot). */
    fun lanAddress(): String? {
        val interfaces = runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        }.getOrDefault(emptyList())
        for (iface in interfaces) {
            if (!iface.isUp || iface.isLoopback) continue
            for (addr in iface.inetAddresses) {
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    return addr.hostAddress
                }
            }
        }
        return null
    }

    @Synchronized
    fun start(): Boolean {
        if (running.get()) return true
        val socket = try {
            ServerSocket(PORT).apply { reuseAddress = true }
        } catch (_: Exception) {
            return false
        }
        server = socket
        running.set(true)
        pool.execute {
            while (running.get()) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                clients.incrementAndGet()
                pool.execute {
                    try {
                        handle(client)
                    } catch (_: Exception) {
                        // One bad LAN client never kills the server.
                    } finally {
                        clients.decrementAndGet()
                        runCatching { client.close() }
                    }
                }
            }
        }
        return true
    }

    @Synchronized
    fun stop() {
        running.set(false)
        runCatching { server?.close() }
        server = null
    }

    fun status(): Map<String, Any?> = mapOf(
        "running" to isRunning,
        "address" to lanAddress(),
        "port" to PORT,
        "clients" to clientCount,
        "vpnSocksPort" to (TipsVpnService.instance?.tunSocksPort ?: -1),
    )

    // ------------------------------------------------------------------

    private fun handle(client: Socket) {
        client.soTimeout = 30_000
        val input = BufferedInputStream(client.getInputStream())
        input.mark(1)
        val first = input.read()
        if (first < 0) return
        input.reset()
        if (first == 0x05) handleSocks(client, input)
        else handleHttp(client, input)
    }

    /** SOCKS5 server side (no-auth, CONNECT only, IPv4/domain/IPv6). */
    private fun handleSocks(client: Socket, input: InputStream) {
        val out = client.getOutputStream()
        val header = readFully(input, 2) ?: return
        if (header[0] != 0x05.toByte()) return
        val methods = readFully(input, header[1].toInt() and 0xFF) ?: return
        if (methods.none { it == 0x00.toByte() }) {
            out.write(byteArrayOf(0x05, 0xFF.toByte())); out.flush(); return
        }
        out.write(byteArrayOf(0x05, 0x00)); out.flush()
        val request = readFully(input, 4) ?: return
        if (request[1] != 0x01.toByte()) { // CONNECT only
            socksReply(out, 0x07); return
        }
        val host: String = when (request[3].toInt() and 0xFF) {
            0x01 -> readFully(input, 4)?.joinToString(".") { (it.toInt() and 0xFF).toString() }
                ?: return
            0x03 -> {
                val len = input.read(); if (len < 0) return
                readFully(input, len)?.toString(Charsets.UTF_8) ?: return
            }
            0x04 -> readFully(input, 16)?.let {
                InetAddress.getByAddress(it).hostAddress
            } ?: return
            else -> { socksReply(out, 0x08); return }
        }
        val portBytes = readFully(input, 2) ?: return
        val port = ((portBytes[0].toInt() and 0xFF) shl 8) or
            (portBytes[1].toInt() and 0xFF)
        val upstream = dialViaVpn(host, port)
        if (upstream == null) {
            socksReply(out, 0x05); return
        }
        socksReply(out, 0x00)
        relay(client, input, upstream)
    }

    private fun socksReply(out: OutputStream, code: Int) {
        out.write(
            byteArrayOf(
                0x05, code.toByte(), 0x00, 0x01, 0, 0, 0, 0, 0, 0,
            ),
        )
        out.flush()
    }

    /** HTTP proxy: CONNECT tunnel + absolute-form plain HTTP. */
    private fun handleHttp(client: Socket, input: InputStream) {
        val out = client.getOutputStream()
        val head = readHttpHead(input) ?: return
        val lines = head.split("\r\n")
        val requestLine = lines.firstOrNull() ?: return
        val parts = requestLine.split(" ")
        if (parts.size < 2) return
        val method = parts[0].uppercase()
        val target = parts[1]
        if (method == "CONNECT") {
            val (host, port) = splitHostPort(target, 443) ?: run {
                httpError(out, 400, "Bad CONNECT target"); return
            }
            val upstream = dialViaVpn(host, port) ?: run {
                httpError(out, 502, "VPN not connected"); return
            }
            out.write(
                "HTTP/1.1 200 Connection Established\r\n\r\n"
                    .toByteArray(Charsets.US_ASCII),
            )
            out.flush()
            relay(client, input, upstream)
            return
        }
        // Absolute-form: GET http://host/path HTTP/1.1
        val uri = runCatching { java.net.URI(target) }.getOrNull()
        val host = uri?.host ?: run {
            httpError(out, 400, "Absolute URI required"); return
        }
        val port = if (uri.port > 0) uri.port else 80
        val upstream = dialViaVpn(host, port) ?: run {
            httpError(out, 502, "VPN not connected"); return
        }
        val path = (uri.rawPath?.ifEmpty { "/" } ?: "/") +
            (uri.rawQuery?.let { "?$it" } ?: "")
        val rewritten = buildString {
            append("$method $path HTTP/1.1\r\n")
            for (line in lines.drop(1)) {
                if (line.isBlank()) continue
                val lower = line.lowercase()
                if (lower.startsWith("proxy-connection:") ||
                    lower.startsWith("proxy-authorization:")
                ) continue
                append(line).append("\r\n")
            }
            append("Connection: close\r\n\r\n")
        }
        upstream.getOutputStream().write(rewritten.toByteArray(Charsets.US_ASCII))
        upstream.getOutputStream().flush()
        relay(client, input, upstream)
    }

    private fun httpError(out: OutputStream, code: Int, message: String) {
        val body = "TipFree LAN share: $message"
        out.write(
            ("HTTP/1.1 $code $message\r\nContent-Type: text/plain\r\n" +
                "Content-Length: ${body.length}\r\nConnection: close\r\n\r\n$body")
                .toByteArray(Charsets.US_ASCII),
        )
        out.flush()
    }

    private fun splitHostPort(target: String, defaultPort: Int): Pair<String, Int>? {
        val trimmed = target.trim()
        if (trimmed.startsWith("[")) { // [ipv6]:port
            val end = trimmed.indexOf(']')
            if (end < 0) return null
            val host = trimmed.substring(1, end)
            val port = trimmed.substring(end + 1).removePrefix(":")
                .toIntOrNull() ?: defaultPort
            return host to port
        }
        val idx = trimmed.lastIndexOf(':')
        if (idx <= 0) return trimmed to defaultPort
        val port = trimmed.substring(idx + 1).toIntOrNull() ?: return null
        return trimmed.substring(0, idx) to port
    }

    /**
     * Dial [host]:[port] through the connected engine's local
     * SOCKS5. Null when no VPN tunnel is up — LAN traffic must
     * never fall back to a direct dial.
     */
    private fun dialViaVpn(host: String, port: Int): Socket? {
        val socksPort = TipsVpnService.instance?.tunSocksPort ?: -1
        if (socksPort <= 0) return null
        return try {
            val socket = Socket()
            socket.connect(java.net.InetSocketAddress("127.0.0.1", socksPort), 10_000)
            socket.soTimeout = 30_000
            val out = socket.getOutputStream()
            val input = socket.getInputStream()
            out.write(byteArrayOf(0x05, 0x01, 0x00)); out.flush()
            val greeting = readFully(input, 2) ?: run { socket.close(); return null }
            if (greeting[0] != 0x05.toByte() || greeting[1] != 0x00.toByte()) {
                socket.close(); return null
            }
            val hostBytes = host.toByteArray(Charsets.UTF_8)
            val request = ByteArrayOutputStream()
            request.write(byteArrayOf(0x05, 0x01, 0x00, 0x03, hostBytes.size.toByte()))
            request.write(hostBytes)
            request.write((port shr 8) and 0xFF)
            request.write(port and 0xFF)
            out.write(request.toByteArray()); out.flush()
            val reply = readFully(input, 4) ?: run { socket.close(); return null }
            if (reply[1] != 0x00.toByte()) { socket.close(); return null }
            // Consume the bound address.
            when (reply[3].toInt() and 0xFF) {
                0x01 -> readFully(input, 4 + 2)
                0x03 -> {
                    val len = input.read()
                    if (len >= 0) readFully(input, len + 2)
                }
                0x04 -> readFully(input, 16 + 2)
            }
            socket.soTimeout = 0
            socket
        } catch (_: Exception) {
            null
        }
    }

    private fun relay(client: Socket, clientIn: InputStream, upstream: Socket) {
        client.soTimeout = 0
        val up = pool.submit {
            runCatching {
                val out = upstream.getOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val n = clientIn.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n); out.flush()
                }
            }
            runCatching { upstream.shutdownOutput() }
        }
        runCatching {
            val input = upstream.getInputStream()
            val out = client.getOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n); out.flush()
            }
        }
        runCatching { client.shutdownOutput() }
        runCatching { up.get() }
        runCatching { upstream.close() }
    }

    private fun readFully(input: InputStream, count: Int): ByteArray? {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val n = input.read(buffer, offset, count - offset)
            if (n < 0) return null
            offset += n
        }
        return buffer
    }

    private fun readHttpHead(input: InputStream): String? {
        val bytes = ByteArrayOutputStream()
        var matched = 0
        val terminator = "\r\n\r\n".toByteArray(Charsets.US_ASCII)
        while (bytes.size() < 64 * 1024) {
            val b = input.read()
            if (b < 0) return null
            bytes.write(b)
            matched = if (b.toByte() == terminator[matched]) matched + 1
            else if (b.toByte() == terminator[0]) 1 else 0
            if (matched == terminator.size) {
                return bytes.toString(Charsets.US_ASCII.name())
            }
        }
        return null
    }
}
