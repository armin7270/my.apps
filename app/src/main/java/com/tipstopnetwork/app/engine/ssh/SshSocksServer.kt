package com.tipstopnetwork.app.engine.ssh

import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** One opened SSH direct-tcpip channel as plain streams. */
internal interface SshChannelStreams {
    val input: InputStream
    val output: OutputStream
    fun close()
}

/**
 * Local SOCKS5 server in front of the SSH session: CONNECT only, no auth,
 * loopback only — the Kotlin equivalent of BPB-VPN's core/ssh SOCKS
 * (bia-pain-bache/BPB-VPN, GPL-3.0; behavior only, original code here).
 * SSH carries TCP only, so UDP ASSOCIATE is refused (command not supported)
 * and the TUN relay blocks UDP upstream of us (Tor's pattern); DNS arrives
 * as domain names via the relay's fake-DNS map and is resolved by the SSH
 * server, never by the ISP resolver.
 */
internal class SshSocksServer(
    private val dial: (host: String, port: Int) -> SshChannelStreams?,
) {
    private val running = AtomicBoolean(false)
    private val live = ConcurrentHashMap.newKeySet<Socket>()
    @Volatile private var server: ServerSocket? = null

    fun isRunning(): Boolean = running.get() && server?.isClosed == false

    fun start(port: Int): Boolean {
        stop()
        val socket = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 128)
            }
        } catch (_: Throwable) {
            return false
        }
        server = socket
        running.set(true)
        Thread({
            while (running.get()) {
                val client = try {
                    socket.accept()
                } catch (_: Throwable) {
                    break
                }
                live.add(client)
                Thread({ handle(client) }, "ssh-socks").apply { isDaemon = true; start() }
            }
        }, "ssh-socks-accept").apply { isDaemon = true; start() }
        return true
    }

    fun stop() {
        running.set(false)
        runCatching { server?.close() }
        server = null
        live.forEach { runCatching { it.close() } }
        live.clear()
    }

    private fun handle(client: Socket) {
        var channel: SshChannelStreams? = null
        try {
            client.tcpNoDelay = true
            // Handshake deadline; cleared once the channel is open so a
            // stalled greeting cannot hold a thread forever (BPB: 10 s).
            client.soTimeout = HANDSHAKE_TIMEOUT_MS
            val input = client.getInputStream()
            val output = client.getOutputStream()
            val greet = readExact(input, 2)
            if (greet[0] != SOCKS_VERSION) return
            val nMethods = greet[1].toInt() and 0xff
            if (nMethods > 0) readExact(input, nMethods)
            output.write(byteArrayOf(SOCKS_VERSION, 0x00))
            output.flush()

            val head = readExact(input, 4)
            if (head[0] != SOCKS_VERSION) return
            val (host, port) = readAddress(input, head[3].toInt() and 0xff) ?: return
            if (head[1] != CMD_CONNECT) {
                reply(output, REP_CMD_NOT_SUPPORTED)
                return
            }
            client.soTimeout = 0
            channel = dial(host, port)
            if (channel == null) {
                reply(output, REP_HOST_UNREACHABLE)
                return
            }
            reply(output, REP_SUCCEEDED)
            relay(client, channel)
        } catch (_: Throwable) {
            // Client resets and dead channels are normal; stay quiet.
        } finally {
            channel?.let { runCatching { it.close() } }
            live.remove(client)
            runCatching { client.close() }
        }
    }

    private fun readAddress(input: InputStream, atyp: Int): Pair<String, Int>? {
        val host = when (atyp) {
            ATYP_IPV4 -> InetAddress.getByAddress(readExact(input, 4)).hostAddress ?: return null
            ATYP_IPV6 -> InetAddress.getByAddress(readExact(input, 16)).hostAddress ?: return null
            ATYP_DOMAIN -> {
                val len = readExact(input, 1)[0].toInt() and 0xff
                if (len == 0) return null
                String(readExact(input, len), Charsets.US_ASCII)
            }
            else -> return null
        }
        val portBytes = readExact(input, 2)
        val port = ((portBytes[0].toInt() and 0xff) shl 8) or (portBytes[1].toInt() and 0xff)
        return host to port
    }

    private fun reply(output: OutputStream, rep: Byte) {
        output.write(byteArrayOf(SOCKS_VERSION, rep, 0x00, ATYP_IPV4.toByte(), 0, 0, 0, 0, 0, 0))
        output.flush()
    }

    private fun relay(client: Socket, channel: SshChannelStreams) {
        val up = Thread({
            runCatching { copy(client.getInputStream(), channel.output) }
            runCatching { channel.close() }
        }, "ssh-socks-up").apply { isDaemon = true; start() }
        try {
            runCatching { copy(channel.input, client.getOutputStream()) }
        } finally {
            runCatching { client.shutdownOutput() }
            up.join(500)
        }
    }

    private fun copy(input: InputStream, output: OutputStream) {
        val buf = ByteArray(32 * 1024)
        try {
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                output.write(buf, 0, n)
                output.flush()
            }
        } catch (_: java.io.IOException) {
            // Reset / broken pipe: end this direction quietly.
        }
    }

    private fun readExact(input: InputStream, count: Int): ByteArray {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            if (read <= 0) error("socks eof")
            offset += read
        }
        return buffer
    }

    private companion object {
        const val SOCKS_VERSION: Byte = 0x05
        const val CMD_CONNECT: Byte = 0x01
        const val ATYP_IPV4 = 0x01
        const val ATYP_DOMAIN = 0x03
        const val ATYP_IPV6 = 0x04
        const val REP_SUCCEEDED: Byte = 0x00
        const val REP_HOST_UNREACHABLE: Byte = 0x04
        const val REP_CMD_NOT_SUPPORTED: Byte = 0x07
        const val HANDSHAKE_TIMEOUT_MS = 10_000
    }
}
