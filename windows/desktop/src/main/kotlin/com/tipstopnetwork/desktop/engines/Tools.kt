package com.tipstopnetwork.desktop.engines

import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * Clean-IP scanner — desktop port of the Android scanner (engine/scanner):
 * sample Cloudflare CIDRs, probe TCP 443 → TLS handshake with the target
 * SNI → GET /cdn-cgi/trace, score by success/latency/jitter. The winners
 * feed the Xray edge pool (state.cleanIpPool).
 */
object CleanIpScanner {
    val V4_RANGES = listOf(
        "173.245.48.0/20", "103.21.244.0/22", "103.22.200.0/22", "103.31.4.0/22",
        "141.101.64.0/18", "108.162.192.0/18", "190.93.240.0/20", "188.114.96.0/20",
        "197.234.240.0/22", "198.41.128.0/17", "162.158.0.0/15", "104.16.0.0/13",
        "104.24.0.0/14", "172.64.0.0/13", "131.0.72.0/22",
    )

    data class Result(val ip: String, val score: Double, val medianMs: Double, val colo: String, val successes: Int)

    private fun cidrToLong(cidr: String): Pair<Long, Int> {
        val (ip, prefix) = cidr.split("/")
        val parts = ip.split(".").map { it.toLong() }
        return ((parts[0] shl 24) or (parts[1] shl 16) or (parts[2] shl 8) or parts[3]) to prefix.toInt()
    }

    private fun longToIp(v: Long): String =
        "${(v ushr 24) and 0xFF}.${(v ushr 16) and 0xFF}.${(v ushr 8) and 0xFF}.${v and 0xFF}"

    /** Random candidate IPs, at most one per /24 per range (Android sampling rule). */
    fun sample(count: Int, extraCidrs: List<String> = emptyList()): List<String> {
        val rnd = SecureRandom()
        val ranges = (V4_RANGES + extraCidrs).map { cidrToLong(it) }
        val weights = ranges.map { (_, p) -> 1L shl (32 - p) }
        val total = weights.sum()
        val out = LinkedHashSet<String>()
        var guard = 0
        while (out.size < count && guard++ < count * 40) {
            var pick = (rnd.nextDouble() * total).toLong()
            var idx = 0
            while (pick >= weights[idx]) { pick -= weights[idx]; idx++ }
            val (base, prefix) = ranges[idx]
            val hostBits = 32 - prefix
            val mask = if (hostBits == 32) 0xFFFFFFFFL else ((1L shl hostBits) - 1)
            val ip = (base and mask.inv()) or (pick and mask)
            out += longToIp(ip and 0xFFFFFF00L or (1 + rnd.nextInt(253)).toLong())
        }
        return out.toList()
    }

    private fun probeOnce(ip: String, sni: String): Pair<Long, String>? {
        val started = System.nanoTime()
        return try {
            val raw = Socket()
            raw.connect(InetSocketAddress(ip, 443), 2500)
            raw.soTimeout = 2500
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val tls = factory.createSocket(raw, ip, 443, true) as javax.net.ssl.SSLSocket
            tls.sslParameters = tls.sslParameters.apply { serverNames = listOf(SNIHostName(sni)) }
            tls.startHandshake()
            tls.getOutputStream().write("GET /cdn-cgi/trace HTTP/1.1\r\nHost: $sni\r\nConnection: close\r\n\r\n".toByteArray())
            tls.getOutputStream().flush()
            val buf = ByteArray(2048)
            val n = tls.inputStream.read(buf)
            tls.close()
            if (n <= 0) return null
            val text = String(buf, 0, n, Charsets.UTF_8)
            val ms = (System.nanoTime() - started) / 1_000_000
            val colo = Regex("colo=([A-Z]+)").find(text)?.groupValues?.get(1) ?: ""
            if (text.contains("fl=") || text.startsWith("HTTP/")) ms to colo else null
        } catch (e: Exception) {
            null
        }
    }

    suspend fun scan(ips: List<String>, sni: String = "speed.cloudflare.com", rounds: Int = 3): List<Result> = coroutineScope {
        ips.map { ip ->
            async(Dispatchers.IO) {
                val samples = mutableListOf<Double>()
                var colo = ""
                repeat(rounds) {
                    val r = withContext(Dispatchers.IO) { probeOnce(ip, sni) }
                    if (r != null) { samples += r.first.toDouble(); if (r.second.isNotEmpty()) colo = r.second }
                }
                if (samples.isEmpty()) {
                    Result(ip, 0.0, Double.POSITIVE_INFINITY, "", 0)
                } else {
                    val sorted = samples.sorted()
                    val median = sorted[sorted.size / 2]
                    val jitter = if (sorted.size > 1) sorted.last() - sorted.first() else 0.0
                    val successRate = samples.size.toDouble() / rounds
                    val latencyScore = (1.0 - (median.coerceAtMost(2000.0) / 2000.0)) * 35.0
                    val jitterScore = (1.0 - (jitter.coerceAtMost(500.0) / 500.0)) * 15.0
                    Result(ip, successRate * 50.0 + latencyScore + jitterScore, median, colo, samples.size)
                }
            }
        }.awaitAll().sortedByDescending { it.score }
    }
}

/**
 * GameDNS — desktop port of the Android race (engine/gamedns): hand-built
 * DNS A queries over UDP/53 raced against the resolver list; the winner is
 * applied by pointing the OS DNS at a tiny local forwarder (127.0.0.1:53)
 * that relays to the winning resolver. The forwarder is started/stopped
 * from the GameDNS page; applying the OS DNS change needs an elevated
 * netsh, which the page triggers and reports honestly.
 */
object GameDns {
    val DEFAULTS: List<Pair<String, String>> = listOf(
        "10.202.10.10" to "Radar Game", "10.202.10.11" to "Radar Game 2",
        "78.157.42.100" to "Electro", "78.157.42.101" to "Electro 2",
        "178.22.122.100" to "Shecan", "185.51.200.2" to "Shecan 2",
        "10.202.10.202" to "403.online", "10.202.10.102" to "403.online 2",
        "185.55.226.26" to "Begzar", "185.55.225.25" to "Begzar 2",
        "1.1.1.1" to "Cloudflare", "8.8.8.8" to "Google", "9.9.9.9" to "Quad9",
    )
    val TEST_DOMAINS = listOf("api.steampowered.com", "epicgames.com", "pubgmobile.com", "callofduty.com", "ea.com")

    data class RaceResult(val server: String, val name: String, val medianMs: Double, val successRate: Double, val cost: Double)

    fun buildQuery(domain: String, id: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write((id ushr 8) and 0xFF); out.write(id and 0xFF)
        out.write(0x01); out.write(0x00) // RD
        out.write(0x00); out.write(0x01) // QDCOUNT
        out.write(0x00); out.write(0x00); out.write(0x00); out.write(0x00); out.write(0x00); out.write(0x00)
        for (label in domain.split('.')) {
            out.write(label.length); out.write(label.toByteArray(Charsets.US_ASCII))
        }
        out.write(0x00)
        out.write(0x00); out.write(0x01) // A
        out.write(0x00); out.write(0x01) // IN
        return out.toByteArray()
    }

    fun isValidAnswer(resp: ByteArray, id: Int): Boolean {
        if (resp.size < 12) return false
        val rid = ((resp[0].toInt() and 0xFF) shl 8) or (resp[1].toInt() and 0xFF)
        if (rid != id) return false
        if (resp[2].toInt() and 0x80 == 0) return false // QR
        if (resp[3].toInt() and 0x0F != 0) return false // RCODE
        val an = ((resp[6].toInt() and 0xFF) shl 8) or (resp[7].toInt() and 0xFF)
        return an > 0
    }

    private fun queryOnce(server: String, domain: String, timeoutMs: Int = 1500): Long? {
        val id = SecureRandom().nextInt(65536)
        val query = buildQuery(domain, id)
        return try {
            DatagramSocket().use { sock ->
                sock.soTimeout = timeoutMs
                val addr = InetAddress.getByName(server)
                sock.send(DatagramPacket(query, query.size, addr, 53))
                val buf = ByteArray(2048)
                val started = System.nanoTime()
                val pkt = DatagramPacket(buf, buf.size)
                sock.receive(pkt)
                val ms = (System.nanoTime() - started) / 1_000_000
                if (isValidAnswer(buf.copyOf(pkt.length), id)) ms else null
            }
        } catch (e: Exception) {
            null
        }
    }

    suspend fun race(servers: List<Pair<String, String>> = DEFAULTS): List<RaceResult> = coroutineScope {
        servers.map { (server, name) ->
            async(Dispatchers.IO) {
                val times = TEST_DOMAINS.mapNotNull { d -> withContext(Dispatchers.IO) { queryOnce(server, d) } }
                val rate = times.size.toDouble() / TEST_DOMAINS.size
                val median = if (times.isEmpty()) Double.POSITIVE_INFINITY else times.sorted()[times.size / 2].toDouble()
                RaceResult(server, name, median, rate, median + (1.0 - rate) * 1000.0)
            }
        }.awaitAll().sortedBy { it.cost }
    }
}

/**
 * Minimal UDP DNS forwarder: listens on 127.0.0.1:53 (falls back to 5353
 * when 53 is taken / not permitted) and relays queries to [upstream],
 * primary-then-secondary like the Android implementation.
 */
class DnsForwarder(private val primary: String, private val secondary: String? = null) {
    @Volatile private var running = false
    private var socket: DatagramSocket? = null
    var boundPort: Int = -1
        private set

    fun start(): Int {
        stop()
        val sock = try { DatagramSocket(53, InetAddress.getByName("127.0.0.1")) }
        catch (e: Exception) { DatagramSocket(5353, InetAddress.getByName("127.0.0.1")) }
        socket = sock
        boundPort = sock.localPort
        running = true
        Thread({
            val buf = ByteArray(4096)
            while (running) {
                try {
                    val pkt = DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    val query = buf.copyOf(pkt.length)
                    val client = pkt.address; val clientPort = pkt.port
                    Thread({
                        val answer = relay(query)
                        if (answer != null && running) {
                            runCatching { sock.send(DatagramPacket(answer, answer.size, client, clientPort)) }
                        }
                    }).apply { isDaemon = true }.start()
                } catch (e: Exception) {
                    if (!running) break
                }
            }
        }, "gamedns-forwarder").apply { isDaemon = true }.start()
        return boundPort
    }

    private fun relay(query: ByteArray): ByteArray? {
        for (server in listOfNotNull(primary, secondary)) {
            try {
                DatagramSocket().use { up ->
                    up.soTimeout = 2000
                    up.send(DatagramPacket(query, query.size, InetAddress.getByName(server), 53))
                    val buf = ByteArray(4096)
                    val pkt = DatagramPacket(buf, buf.size)
                    up.receive(pkt)
                    return buf.copyOf(pkt.length)
                }
            } catch (e: Exception) {
                // try next resolver
            }
        }
        return null
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
        socket = null
    }
}
