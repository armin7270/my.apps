package ir.tipstopnetwork.app

import android.content.Context
import android.content.Intent
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Semaphore
import kotlin.random.Random

/**
 * Clean IP (real, 3.0.21): visible clean-IP scan over the Cloudflare
 * WARP peer pool (same real TLS scan as TIP Direct), then the shared
 * Direct/WARP core connects through the selected clean peer. Traffic
 * and exit country are proven through that core's own SOCKS and TUN
 * forwards into it. Exit is network-decided (IR from Iran); a foreign
 * lock is rejected up front by the orchestrator — no fake country.
 * Ownership is separate ("clean_ip") so Auto race losers cannot kill
 * Direct/PoW and vice versa.
 */
class CleanIpEngine(
    private val context: Context,
    private val direct: DirectEngine,
) : NativeEngine {
    override val name: String = "clean_ip"

    override fun scan(lock: String?, timeoutMs: Long, cancelled: () -> Boolean): Map<String, Any?> {
        EngineProgress.emit(name, "clean IP scan: probing WARP peer pool")
        val result = direct.scan(lock, timeoutMs, cancelled)
        EngineProgress.emit(
            name,
            "clean IP scan ${result["checked"]}/${result["total"]} " +
                "accepted=${result["accepted"]} selected=${result["selected"]}",
        )
        return result + mapOf(
            "detail" to "clean-ip selected=${result["selected"]} exit=network-decided",
        )
    }

    override fun start(selected: String?, timeoutMs: Long, cancelled: () -> Boolean) =
        direct.acquire(name, selected, timeoutMs, cancelled)

    override fun probeTraffic(timeoutMs: Long, cancelled: () -> Boolean): Int =
        direct.probeTraffic(timeoutMs, cancelled)

    override fun probeThroughTun(timeoutMs: Long, cancelled: () -> Boolean): Int =
        direct.probeThroughTun(timeoutMs, cancelled)

    override fun proveExit(timeoutMs: Long, cancelled: () -> Boolean): Map<String, Any?> =
        direct.proveExit(timeoutMs, cancelled)

    override fun startTun(mtu: Int, dns: List<String>, timeoutMs: Long, cancelled: () -> Boolean) =
        direct.startTunAs(name, mtu, dns, timeoutMs, cancelled)

    override fun stop() = direct.release(name)
}

/**
 * GameDNS (real, 3.0.21): DNS-level routing only. Scan = real UDP DNS
 * queries to known game/unlock DNS servers, fastest answering wins.
 * Start = local SOCKS5 that resolves domains through the selected DNS
 * server and connects directly; TUN (hev mapdns) forwards into it, so
 * app DNS answers come from the game DNS. Exit IP/country do NOT
 * change (IR stays IR) — proven through its own SOCKS, and any country
 * lock is rejected up front by the orchestrator. No fake country.
 */
class GameDnsEngine(private val context: Context) : NativeEngine {
    override val name: String = "game_dns"

    @Volatile private var selectedDns: String? = null
    @Volatile private var proxy: GameDnsSocksProxy? = null
    @Volatile private var socksPort = -1
    @Volatile private var tunOwner = false
    @Volatile private var lastPingMs = 0
    @Volatile private var traceCache: Map<String, String>? = null

    override fun scan(lock: String?, timeoutMs: Long, cancelled: () -> Boolean): Map<String, Any?> {
        val results = mutableListOf<Pair<String, Long>>()
        for (server in DNS_SERVERS) {
            if (cancelled()) throw EngineException("CANCELLED", "GameDNS scan cancelled")
            val ms = queryDns(server, "one.one.one.one", 2_500)
            EngineProgress.emit(
                name,
                "dns $server ${if (ms == null) "no answer" else "${ms}ms"}",
            )
            if (ms != null) results.add(server to ms)
        }
        results.sortBy { it.second }
        selectedDns = results.firstOrNull()?.first
        return mapOf(
            "checked" to DNS_SERVERS.size,
            "total" to DNS_SERVERS.size,
            "accepted" to results.size,
            "selected" to selectedDns,
            "detail" to if (selectedDns == null) {
                "game-dns no DNS server answered"
            } else {
                "game-dns selected=$selectedDns ping=${results.first().second}ms exit=unchanged"
            },
        )
    }

    override fun start(selected: String?, timeoutMs: Long, cancelled: () -> Boolean) {
        if (cancelled()) throw EngineException("CANCELLED", "GameDNS start cancelled")
        val dns = selected?.takeIf { it.isNotBlank() } ?: selectedDns
            ?: throw EngineException("START_FAILED", "no GameDNS server selected; scan first")
        stopInternal()
        selectedDns = dns
        val p = GameDnsSocksProxy(dns)
        socksPort = p.start()
        proxy = p
        traceCache = null
        EngineProgress.emit(name, "GameDNS SOCKS up dns=$dns port=$socksPort")
    }

    override fun probeTraffic(timeoutMs: Long, cancelled: () -> Boolean): Int {
        val t0 = System.currentTimeMillis()
        // Domain CONNECT so the proxy resolves through the SELECTED
        // game DNS. The old IP-literal probe bypassed it entirely
        // and TLS'd straight into the filtered path, failing with
        // "Unable to parse TLS packet header" on device twice
        // (2026-12-18) no matter which DNS was selected.
        EngineProgress.emit(name, "GameDNS probe: domain CONNECT via dns=$selectedDns")
        val trace = SocksTrace.fetch(
            socksPort, timeoutMs, cancelled, "TRAFFIC_FAILED", "GameDNS",
            domainConnect = true,
        )
        if (trace["ip"].isNullOrBlank()) {
            throw EngineException("TRAFFIC_FAILED", "GameDNS trace carried no ip=")
        }
        traceCache = trace
        lastPingMs = (System.currentTimeMillis() - t0).toInt().coerceAtLeast(1)
        return lastPingMs
    }

    override fun proveExit(timeoutMs: Long, cancelled: () -> Boolean): Map<String, Any?> {
        var trace = traceCache ?: SocksTrace.fetch(
            socksPort, timeoutMs, cancelled, "EXIT_UNVERIFIABLE", "GameDNS",
            domainConnect = true,
        ).also { traceCache = it }
        if (trace["loc"].isNullOrBlank() || trace["loc"] == "T1") {
            runCatching { SocksTrace.fetchIpWho(socksPort, timeoutMs, cancelled) }
                .onSuccess { alt ->
                    if (!alt["loc"].isNullOrBlank() && alt["loc"] != "T1") {
                        trace = alt; traceCache = alt
                    }
                }
        }
        return mapOf("ip" to trace["ip"], "country" to trace["loc"])
    }

    override fun startTun(mtu: Int, dns: List<String>, timeoutMs: Long, cancelled: () -> Boolean) {
        if (socksPort <= 0) {
            throw EngineException("TUN_FAILED", "GameDNS proxy is not running")
        }
        if (cancelled()) throw EngineException("CANCELLED", "GameDNS startTun cancelled")
        val service = ensureVpnService(timeoutMs, cancelled)
        // Own package disallowed: the proxy's direct sockets must bypass
        // the TUN or they would loop back into themselves.
        // udpBlocked: the proxy has no UDP ASSOCIATE; fail UDP fast
        // so apps fall back to TCP instead of stalling 15s in hev.
        service.startTun(mtu, dns, socksPort, disallowOwnPackage = true, udpBlocked = true)
        tunOwner = true
        CrashLog.breadcrumb(context, "game_dns tun up dns=$selectedDns")
        ConnectionState.markConnected(
            context, name, traceCache?.get("ip"), traceCache?.get("loc"), lastPingMs,
        )
    }

    override fun stop() {
        val was = tunOwner
        stopInternal()
        if (was) ConnectionState.markDisconnected(context, name)
    }

    private fun stopInternal() {
        if (tunOwner) {
            tunOwner = false
            TipsVpnService.instance?.let { runCatching { it.stopTun() } }
        }
        proxy?.stop()
        proxy = null
        socksPort = -1
        traceCache = null
    }

    private fun ensureVpnService(timeoutMs: Long, cancelled: () -> Boolean): TipsVpnService {
        TipsVpnService.instance?.let { return it }
        try {
            context.startService(Intent(context, TipsVpnService::class.java))
        } catch (e: Exception) {
            throw EngineException("TUN_FAILED", "could not start TipsVpnService: ${e.message}")
        }
        val deadline = System.currentTimeMillis() + minOf(timeoutMs, 10_000)
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) throw EngineException("CANCELLED", "GameDNS startTun cancelled")
            TipsVpnService.instance?.let { return it }
            Thread.sleep(50)
        }
        throw EngineException("TUN_FAILED", "TipsVpnService did not come up for GameDNS TUN")
    }

    companion object {
        // Shecan, Radar game DNS, then public fallbacks. Scan decides
        // by real answers only; nothing is claimed before it answers.
        val DNS_SERVERS = listOf(
            "178.22.122.100", "185.51.200.2",
            "10.202.10.10", "10.202.10.11",
            "1.1.1.1", "8.8.8.8",
        )

        /** Real UDP DNS A query; returns latency ms or null. */
        fun queryDns(server: String, host: String, timeoutMs: Int): Long? =
            resolveVia(server, host, timeoutMs)?.second

        /** Resolve [host] A record via [server]; ip to latency, or null. */
        fun resolveVia(server: String, host: String, timeoutMs: Int): Pair<String, Long>? {
            val id = Random.nextInt(0x10000)
            val query = buildQuery(id, host)
            val t0 = System.nanoTime()
            return try {
                DatagramSocket().use { socket ->
                    socket.soTimeout = timeoutMs
                    socket.connect(InetAddress.getByName(server), 53)
                    socket.send(DatagramPacket(query, query.size))
                    val buf = ByteArray(2048)
                    val packet = DatagramPacket(buf, buf.size)
                    socket.receive(packet)
                    val ip = parseFirstA(buf, packet.length, id) ?: return null
                    ip to (System.nanoTime() - t0) / 1_000_000
                }
            } catch (_: Exception) {
                null
            }
        }

        private fun buildQuery(id: Int, host: String): ByteArray {
            val out = mutableListOf<Byte>()
            out.add((id shr 8).toByte()); out.add(id.toByte())
            out.add(0x01); out.add(0x00) // RD
            out.add(0); out.add(1) // QDCOUNT
            out.add(0); out.add(0); out.add(0); out.add(0); out.add(0); out.add(0)
            for (label in host.split('.')) {
                out.add(label.length.toByte())
                label.forEach { out.add(it.code.toByte()) }
            }
            out.add(0)
            out.add(0); out.add(1) // A
            out.add(0); out.add(1) // IN
            return out.toByteArray()
        }

        private fun parseFirstA(buf: ByteArray, length: Int, id: Int): String? {
            if (length < 12) return null
            val rid = ((buf[0].toInt() and 0xFF) shl 8) or (buf[1].toInt() and 0xFF)
            if (rid != id) return null
            if ((buf[3].toInt() and 0x0F) != 0) return null // rcode
            val qd = ((buf[4].toInt() and 0xFF) shl 8) or (buf[5].toInt() and 0xFF)
            val an = ((buf[6].toInt() and 0xFF) shl 8) or (buf[7].toInt() and 0xFF)
            var pos = 12
            fun skipName(p: Int): Int {
                var i = p
                while (i < length) {
                    val len = buf[i].toInt() and 0xFF
                    if (len == 0) return i + 1
                    if (len and 0xC0 == 0xC0) return i + 2
                    i += len + 1
                }
                return length
            }
            repeat(qd) { pos = skipName(pos) + 4 }
            repeat(an) {
                pos = skipName(pos)
                if (pos + 10 > length) return null
                val type = ((buf[pos].toInt() and 0xFF) shl 8) or (buf[pos + 1].toInt() and 0xFF)
                val rdlen = ((buf[pos + 8].toInt() and 0xFF) shl 8) or (buf[pos + 9].toInt() and 0xFF)
                val rdata = pos + 10
                if (type == 1 && rdlen == 4 && rdata + 4 <= length) {
                    return (0..3).joinToString(".") { (buf[rdata + it].toInt() and 0xFF).toString() }
                }
                pos = rdata + rdlen
            }
            return null
        }
    }
}

/** Local SOCKS5: domains resolved via the game DNS, then direct. */
internal class GameDnsSocksProxy(private val dnsServer: String) {
    @Volatile private var server: ServerSocket? = null
    @Volatile private var running = false
    private val slots = Semaphore(256)

    fun start(): Int {
        val socket = ServerSocket(0, 128, InetAddress.getByName("127.0.0.1"))
        server = socket
        running = true
        Thread {
            while (running) {
                val client = try { socket.accept() } catch (_: Exception) { break }
                if (!slots.tryAcquire()) {
                    runCatching { client.close() }
                    continue
                }
                Thread {
                    try { handle(client) } finally { slots.release() }
                }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; start() }
        return socket.localPort
    }

    fun stop() {
        running = false
        runCatching { server?.close() }
        server = null
    }

    private fun handle(client: Socket) {
        try {
            client.soTimeout = 60_000
            val input = client.getInputStream()
            val out = client.getOutputStream()
            val greeting = readExactly(input, 2)
            if (greeting[0].toInt() != 5) return
            readExactly(input, greeting[1].toInt() and 0xFF)
            out.write(byteArrayOf(5, 0)); out.flush()
            val head = readExactly(input, 4)
            if (head[1].toInt() != 1) {
                out.write(byteArrayOf(5, 7, 0, 1, 0, 0, 0, 0, 0, 0)); out.flush()
                return
            }
            val host: String = when (head[3].toInt()) {
                1 -> readExactly(input, 4).joinToString(".") { (it.toInt() and 0xFF).toString() }
                3 -> String(
                    readExactly(input, readExactly(input, 1)[0].toInt() and 0xFF),
                    Charsets.UTF_8,
                )
                4 -> InetAddress.getByAddress(readExactly(input, 16)).hostAddress
                else -> return
            }
            val portBytes = readExactly(input, 2)
            val port = ((portBytes[0].toInt() and 0xFF) shl 8) or (portBytes[1].toInt() and 0xFF)
            // Domain CONNECTs (hev mapdns fake-IPs resolve back to names)
            // are resolved through the selected game DNS server.
            val targetIp = if (host.all { it.isDigit() || it == '.' } || ':' in host) {
                host
            } else {
                // Selected game DNS only — NO silent system-DNS
                // fallback (that quietly defeated GameDNS). Fail
                // honestly with a SOCKS error reply instead.
                val resolved = GameDnsEngine.resolveVia(dnsServer, host, 3_000)
                EngineProgress.emit(
                    "game_dns",
                    "resolve $host via $dnsServer -> " +
                        (resolved?.let { "${it.first} (${it.second}ms)" } ?: "FAILED"),
                )
                resolved?.first ?: run {
                    out.write(byteArrayOf(5, 4, 0, 1, 0, 0, 0, 0, 0, 0)); out.flush()
                    return
                }
            }
            val upstream = Socket()
            upstream.connect(InetSocketAddress(targetIp, port), 15_000)
            out.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 0)); out.flush()
            // Streams obtained inside handle()'s try — never inside the
            // relay thread lambda (Tor SocketException crash, 3.0.20).
            val upstreamIn = upstream.getInputStream()
            val upstreamOut = upstream.getOutputStream()
            val down = Thread {
                runCatching { relay(upstreamIn, out) }
                runCatching { client.close() }
            }.apply { isDaemon = true; start() }
            relay(input, upstreamOut)
            runCatching { upstream.close() }
            down.join(2_000)
        } catch (_: Exception) {
            runCatching {
                client.getOutputStream().apply {
                    write(byteArrayOf(5, 5, 0, 1, 0, 0, 0, 0, 0, 0)); flush()
                }
            }
        } finally {
            runCatching { client.close() }
        }
    }

    private fun relay(input: InputStream, out: OutputStream) {
        try {
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                out.flush()
            }
        } catch (_: Exception) {
        }
    }

    private fun readExactly(input: InputStream, count: Int): ByteArray {
        val bytes = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = input.read(bytes, read, count - read)
            if (n < 0) throw java.io.EOFException("short SOCKS read")
            read += n
        }
        return bytes
    }
}
