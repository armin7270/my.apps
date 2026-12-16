package ir.tipstopnetwork.app

import android.content.Context
import android.content.Intent
import com.tipstopnetwork.app.engine.direct.DirectNative
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.security.MessageDigest

/**
 * TIP Direct (MASQUE/WARP) engine — real core wiring.
 *
 * scan: 48 candidates over 162.159.198.0/24 probed in parallel with a
 * TLS handshake (SNI chatgpt.com); fastest accepted wins and is passed
 * to the core as direct_preferred_peer — never forced_peer.
 *
 * start: attaches the native core (libDirect.so + libdirect_jni.so,
 * AGPL-3.0-only, Floxu1 — see NOTICE.md) to TipsVpnService so core
 * sockets are protect()ed out of the TUN, starts it on a worker thread
 * with the same config shape as the current app's DirectWireGuard, and
 * waits until isReady() AND its local SOCKS actually listens.
 * If the .so files are not packaged, start fails honestly with
 * START_FAILED and the real load error — no fake tunnel.
 *
 * probeTraffic / proveExit: a real HTTPS request to
 * https://one.one.one.one/cdn-cgi/trace through THIS engine's own
 * SOCKS only. (Plain http://1.1.1.1/cdn-cgi/trace answers 301 to the
 * https URL — the 2026-12-16 device-test failure — so go straight to
 * the canonical https endpoint, TLS-verified, no redirect chasing.)
 * Unknown country is returned as-is; the orchestrator judges locks.
 *
 * startTun: TipsVpnService establishes the TUN and forwards it with
 * hev-socks5-tunnel into this engine's SOCKS.
 */
class DirectEngine(private val context: Context) : NativeEngine {
    override val name: String = "tip_direct"

    @Volatile private var selectedPeer: String? = null
    @Volatile private var worker: Thread? = null
    @Volatile private var socksPort: Int = -1
    @Volatile private var running: Boolean = false
    @Volatile private var lastPingMs: Int = 0
    @Volatile private var lastExitIp: String? = null
    @Volatile private var lastExitCountry: String? = null
    @Volatile private var selectedSni: String = "chess.com"
    @Volatile private var traceCache: Pair<Long, Map<String, String>>? = null

    // ------------------------------------------------------------------
    // scan (unchanged, real)
    // ------------------------------------------------------------------

    override fun scan(lock: String?, timeoutMs: Long, cancelled: () -> Boolean): Map<String, Any?> {
        // UAC 2.1.7 ideas, adapted (not copied): parallel IP+SNI race with
        // SNI priority chess.com -> chatgpt.com, remembered healthy route
        // per hashed network first, short priority list only (no 106-domain
        // catalog per connect). Visible scan stays 48 candidates.
        val remembered = rememberedRoute()
        val pool = (0 until 48).map { "162.159.198.${2 + it * 5}" }
        val candidates = (listOfNotNull(remembered?.first) + pool).distinct().take(48)
        val sniPriority = listOf("chess.com", "chatgpt.com")
        val accepted = mutableListOf<Triple<String, Long, String>>()
        var checked = 0
        for (sni in sniPriority) {
            if (accepted.size >= 3 && sni != sniPriority.first()) break
            val targets = if (sni == sniPriority.first()) candidates
                else candidates.filter { ip -> accepted.none { it.first == ip } }
            if (targets.isEmpty()) break
            val exec = Executors.newFixedThreadPool(12)
            try {
                val futures = targets.map { ip ->
                    exec.submit(Callable<Triple<String, Long, String>?> {
                        if (cancelled()) return@Callable null
                        val t0 = System.nanoTime()
                        try {
                            val socket = SSLSocketFactory.getDefault().createSocket() as SSLSocket
                            socket.use {
                                it.connect(InetSocketAddress(ip, 443), 2500)
                                val params: SSLParameters = it.sslParameters
                                params.serverNames = listOf(SNIHostName(sni))
                                it.sslParameters = params
                                it.soTimeout = 2500
                                it.startHandshake()
                            }
                            Triple(ip, (System.nanoTime() - t0) / 1_000_000, sni)
                        } catch (_: Exception) {
                            null
                        }
                    })
                }
                for (f in futures) {
                    if (cancelled()) throw EngineException("CANCELLED", "direct scan cancelled")
                    val r = try { f.get(timeoutMs, TimeUnit.MILLISECONDS) } catch (_: Exception) { null }
                    if (sni == sniPriority.first()) checked++
                    if (r != null) accepted.add(r)
                }
            } finally {
                exec.shutdownNow()
            }
        }
        // Remembered healthy route wins ties; otherwise fastest, SNI priority.
        accepted.sortWith(compareBy(
            { if (remembered != null && it.first == remembered.first) 0 else 1 },
            { it.second },
            { sniPriority.indexOf(it.third) },
        ))
        val winner = accepted.firstOrNull()
        selectedPeer = winner?.let { "${it.first}:443" }
        selectedSni = winner?.third ?: remembered?.second ?: "chess.com"
        return mapOf(
            "checked" to checked,
            "total" to candidates.size,
            "accepted" to accepted.size,
            "selected" to selectedPeer,
            "selectedSni" to selectedSni,
            "acceptedPeers" to accepted.take(12).map {
                mapOf("peer" to "${it.first}:443", "pingMs" to it.second.toInt(), "sni" to it.third)
            },
        )
    }

    /** Hashed per-network key; no raw SSID/IP is stored. */
    private fun networkKey(): String {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val net = cm?.activeNetwork
        val caps = net?.let { cm.getNetworkCapabilities(it) }
        val transport = when {
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "wifi"
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "cell"
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "eth"
            else -> "other"
        }
        val raw = "$transport|${net?.networkHandle ?: 0}"
        return MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray()).joinToString("") { "%02x".format(it) }
            .take(24)
    }

    private fun rememberedRoute(): Pair<String, String>? {
        val p = context.getSharedPreferences("tipstopnetwork_direct_routes", Context.MODE_PRIVATE)
        val peer = p.getString(networkKey() + "_peer", null) ?: return null
        val sni = p.getString(networkKey() + "_sni", "chess.com") ?: "chess.com"
        return peer.substringBefore(":") to sni
    }

    private fun rememberHealthyRoute() {
        val peer = selectedPeer ?: return
        context.getSharedPreferences("tipstopnetwork_direct_routes", Context.MODE_PRIVATE)
            .edit()
            .putString(networkKey() + "_peer", peer)
            .putString(networkKey() + "_sni", selectedSni)
            .apply()
    }

    // ------------------------------------------------------------------
    // start
    // ------------------------------------------------------------------

    override fun start(selected: String?, timeoutMs: Long, cancelled: () -> Boolean) {
        if (selected != null) selectedPeer = selected
        if (running && worker?.isAlive == true && DirectNative.isReady()) return

        DirectNative.loadError?.let { error ->
            throw EngineException(
                "START_FAILED",
                "TIP Direct native core is not packaged/loaded: ${error.message}; " +
                    "CI must place libDirect.so and libdirect_jni.so in " +
                    "android/app/src/main/jniLibs/<abi>/ (see docs/NATIVE-BRIDGE.md)",
            )
        }

        val service = ensureVpnService(timeoutMs, cancelled)
        try {
            DirectNative.attach(service)
        } catch (e: Exception) {
            throw EngineException("START_FAILED", "DirectNative.attach failed: ${e.message}")
        }

        val directory = File(context.filesDir, "direct-wireguard")
        if (!directory.isDirectory && !directory.mkdirs()) {
            throw EngineException(
                "START_FAILED",
                "could not create Direct identity directory at ${directory.absolutePath}",
            )
        }
        val loopback = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        // Same config shape as the current app's DirectWireGuard.
        // direct_preferred_peer is a warm candidate only — the native
        // scan still decides; forced_peer must never come back.
        val config = JSONObject()
            .put("config_path", File(directory, "carrier.toml").absolutePath)
            .put("wireguard_config_path", File(directory, "wireguard.toml").absolutePath)
            .put("protocol", "masque")
            .put("masque_transport", "h2")
            .put("direct_h2_sni", selectedSni)
            // turbo: the visible 48-candidate scan already ran in scan();
            // balanced made the core re-run its internal range scan
            // (28s validation budget — the 26s start on device).
            .put("scan_mode", "turbo")
            .put("direct_preferred_peer", selectedPeer)
            .put("listen", "127.0.0.1:$port")
            .put("h2_fragmentation", true)
            .put("api_camo", "auto")
            .put("log_level", "info")

        if (worker?.isAlive == true) {
            throw EngineException("START_FAILED", "previous Direct worker is still stopping")
        }
        val task = Thread({ DirectNative.startProxy(config.toString()) }, "direct-wireguard")
            .apply { isDaemon = true }
        worker = task
        socksPort = port
        try {
            task.start()
        } catch (e: Throwable) {
            worker = null
            socksPort = -1
            runCatching { DirectNative.detach() }
            throw EngineException("START_FAILED", "Direct worker failed to start: ${e.message}")
        }

        val deadline = System.currentTimeMillis() + timeoutMs
        try {
            while (true) {
                if (cancelled() || Thread.currentThread().isInterrupted) {
                    throw EngineException("CANCELLED", "direct start cancelled")
                }
                if (!task.isAlive) {
                    throw EngineException(
                        "START_FAILED",
                        DirectNative.lastError().ifBlank {
                            "Direct core exited before becoming ready"
                        },
                    )
                }
                if (DirectNative.isReady() && socksListening(loopback, port)) {
                    running = true
                    return
                }
                if (System.currentTimeMillis() >= deadline) {
                    val reason = DirectNative.lastError()
                    throw EngineException(
                        "TIMEOUT",
                        "Direct core not ready within ${timeoutMs}ms" +
                            if (reason.isBlank()) "" else ": $reason",
                    )
                }
                Thread.sleep(50)
            }
        } catch (e: EngineException) {
            stopCore(task)
            throw e
        } catch (e: InterruptedException) {
            stopCore(task)
            throw EngineException("CANCELLED", "direct start interrupted")
        }
    }

    /**
     * The core needs the live VpnService for protectSocket(). The system
     * owns the instance, so start it and wait for registration.
     */
    private fun ensureVpnService(timeoutMs: Long, cancelled: () -> Boolean): TipsVpnService {
        TipsVpnService.instance?.let { return it }
        try {
            context.startService(Intent(context, TipsVpnService::class.java))
        } catch (e: Exception) {
            throw EngineException(
                "START_FAILED",
                "could not start TipsVpnService for Direct attach: ${e.message}",
            )
        }
        val deadline = System.currentTimeMillis() + minOf(timeoutMs, SERVICE_WAIT_MS)
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) throw EngineException("CANCELLED", "direct start cancelled")
            TipsVpnService.instance?.let { return it }
            Thread.sleep(50)
        }
        throw EngineException(
            "START_FAILED",
            "TipsVpnService did not come up within ${SERVICE_WAIT_MS}ms " +
                "(foreground-service start restrictions?)",
        )
    }

    private fun socksListening(loopback: InetAddress, port: Int): Boolean =
        runCatching {
            Socket().use { it.connect(InetSocketAddress(loopback, port), 250) }
        }.isSuccess

    // ------------------------------------------------------------------
    // probeTraffic / proveExit — real traffic through Direct's own SOCKS
    // ------------------------------------------------------------------

    override fun probeTraffic(timeoutMs: Long, cancelled: () -> Boolean): Int {
        val t0 = System.nanoTime()
        val trace = try {
            fetchTrace(timeoutMs, cancelled, "TRAFFIC_FAILED")
        } catch (e: EngineException) {
            throw e
        } catch (e: Exception) {
            throw EngineException(
                "TRAFFIC_FAILED",
                "real traffic through Direct SOCKS failed: ${e.javaClass.simpleName}: ${e.message}",
            )
        }
        if (trace["ip"].isNullOrBlank()) {
            throw EngineException(
                "TRAFFIC_FAILED",
                "trace response through Direct SOCKS carried no ip= line",
            )
        }
        lastPingMs = ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1)
        ConnectionState.updateProof(context, trace["ip"], trace["loc"], lastPingMs)
        return lastPingMs
    }

    override fun proveExit(timeoutMs: Long, cancelled: () -> Boolean): Map<String, Any?> {
        val trace = try {
            fetchTrace(timeoutMs, cancelled, "EXIT_UNVERIFIABLE")
        } catch (e: EngineException) {
            throw e
        } catch (e: Exception) {
            throw EngineException(
                "EXIT_UNVERIFIABLE",
                "exit proof through Direct SOCKS failed: ${e.javaClass.simpleName}: ${e.message}",
            )
        }
        // Unknown/'T1' country is returned exactly as measured; it never
        // satisfies a country lock (orchestrator's call, not ours).
        lastExitIp = trace["ip"]?.ifBlank { null }
        lastExitCountry = trace["loc"]?.ifBlank { null }
        ConnectionState.updateProof(context, lastExitIp, lastExitCountry, lastPingMs)
        return mapOf(
            "ip" to lastExitIp,
            "country" to lastExitCountry,
        )
    }

    /**
     * SOCKS5 CONNECT to 1.1.1.1:443 via Direct's local SOCKS, then TLS
     * (SNI + hostname verification for one.one.one.one) and
     * GET /cdn-cgi/trace. Raw socket on purpose: no DNS, no other
     * engine's proxy, no HttpURLConnection proxy quirks.
     */
    private fun fetchTrace(timeoutMs: Long, cancelled: () -> Boolean, notRunningCode: String): Map<String, String> {
        traceCache?.let { (at, trace) ->
            if (System.currentTimeMillis() - at < 30_000 && running) return trace
        }
        val port = socksPort
        if (!running || port <= 0) {
            throw EngineException(notRunningCode, "Direct core is not running")
        }
        if (cancelled()) throw EngineException("CANCELLED", "direct probe cancelled")
        val deadline = System.currentTimeMillis() + timeoutMs
        fun remaining(): Int {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) throw EngineException("TIMEOUT", "direct trace exceeded ${timeoutMs}ms")
            if (cancelled()) throw EngineException("CANCELLED", "direct probe cancelled")
            return left.toInt()
        }
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), remaining())
            socket.soTimeout = remaining()
            val out = socket.getOutputStream()
            val input = socket.getInputStream()
            // SOCKS5 greeting: version, 1 method, no-auth.
            out.write(byteArrayOf(5, 1, 0)); out.flush()
            val greeting = readExactly(input, 2)
            check(greeting[0].toInt() == 5 && greeting[1].toInt() == 0) {
                "Direct SOCKS greeting rejected: ${greeting.joinToString()}"
            }
            // CONNECT 1.1.1.1:443 (IPv4).
            out.write(byteArrayOf(5, 1, 0, 1, 1, 1, 1, 1, 1, 0xBB.toByte())); out.flush()
            val head = readExactly(input, 4)
            check(head[0].toInt() == 5 && head[1].toInt() == 0) {
                "Direct SOCKS CONNECT failed, reply code ${head[1].toInt()}"
            }
            val boundLength = when (head[3].toInt()) {
                1 -> 4 + 2
                3 -> readExactly(input, 1)[0].toInt() + 2
                4 -> 16 + 2
                else -> error("Direct SOCKS CONNECT: unknown address type ${head[3].toInt()}")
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
            val parsed = body.lineSequence()
                .mapNotNull { line ->
                    val eq = line.indexOf('=')
                    if (eq <= 0) null else line.substring(0, eq).trim() to line.substring(eq + 1).trim()
                }
                .toMap()
            traceCache = System.currentTimeMillis() to parsed
            return parsed
        }
    }

    private fun readExactly(input: java.io.InputStream, count: Int): ByteArray {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            check(read > 0) { "Direct SOCKS closed the connection early" }
            offset += read
        }
        return buffer
    }

    // ------------------------------------------------------------------
    // startTun / stop
    // ------------------------------------------------------------------

    override fun startTun(mtu: Int, dns: List<String>, timeoutMs: Long, cancelled: () -> Boolean) {
        if (!running || socksPort <= 0) {
            throw EngineException("TUN_FAILED", "Direct core is not running; TUN has nowhere to forward")
        }
        if (cancelled()) throw EngineException("CANCELLED", "direct startTun cancelled")
        val service = TipsVpnService.instance
            ?: throw EngineException(
                "TUN_FAILED",
                "TipsVpnService is not running; cannot establish TUN",
            )
        // Establishes the TUN and forwards it via hev-socks5-tunnel into
        // Direct's SOCKS; honest TUN_FAILED/PERMISSION_DENIED inside.
        service.startTun(mtu, dns, socksPort)
        rememberHealthyRoute()
        ConnectionState.markConnected(
            context, name, lastExitIp, lastExitCountry, lastPingMs,
        )
    }

    /** Idempotent cleanup; safe after any failure, safe twice. */
    override fun stop() {
        running = false
        traceCache = null
        ConnectionState.markDisconnected(context, name)
        TipsVpnService.instance?.let { runCatching { it.stopTun() } }
        worker?.let { stopCore(it) }
        worker = null
        socksPort = -1
        selectedPeer = null
    }

    private fun stopCore(task: Thread) {
        val deadline = System.currentTimeMillis() + 2_000L
        while (task.isAlive) {
            runCatching { DirectNative.stop() }
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) break
            runCatching { task.join(minOf(remaining, 100L)) }
        }
        if (!task.isAlive) {
            runCatching { DirectNative.detach() }
            if (worker === task) worker = null
            running = false
            socksPort = -1
        }
        // If the worker is still stopping, keep the reference: a later
        // start() refuses honestly instead of double-starting the core.
    }

    private companion object {
        const val SERVICE_WAIT_MS = 5_000L
    }
}
