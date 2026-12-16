package ir.tipstopnetwork.app

import android.content.Context
import java.net.InetSocketAddress
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * TIP Direct vertical slice: REAL visible peer scan, honest core gap.
 *
 * Scan mirrors the Windows 2.8.5 design: 48 candidates spread over
 * 162.159.198.0/24, probed in parallel with a TLS handshake using
 * SNI chatgpt.com; fastest accepted wins; no forced_peer anywhere.
 * Reachability only — the MASQUE/WARP core itself is not linked into
 * the redesign yet, so start/probe/prove/startTun fail honestly with
 * NOT_IMPLEMENTED instead of faking a tunnel. The core plugs in here
 * (AGPLv3 UAC lineage, attribution in NOTICE.md); its sockets must be
 * protect()ed by TipsVpnService so core traffic bypasses the TUN.
 */
class DirectEngine(@Suppress("unused") private val context: Context) : NativeEngine {
    override val name: String = "tip_direct"

    @Volatile private var selectedPeer: String? = null
    @Volatile private var running: Boolean = false

    override fun scan(lock: String?, timeoutMs: Long, cancelled: () -> Boolean): Map<String, Any?> {
        val candidates = (0 until 48).map { "162.159.198.${2 + it * 5}" }
        val pool = Executors.newFixedThreadPool(24)
        try {
            val futures = candidates.map { ip ->
                pool.submit(Callable<Pair<String, Long>?> {
                    if (cancelled()) return@Callable null
                    val t0 = System.nanoTime()
                    try {
                        val socket = SSLSocketFactory.getDefault().createSocket() as SSLSocket
                        socket.use {
                            it.connect(InetSocketAddress(ip, 443), 2500)
                            val params: SSLParameters = it.sslParameters
                            params.serverNames = listOf(SNIHostName("chatgpt.com"))
                            it.sslParameters = params
                            it.soTimeout = 2500
                            it.startHandshake()
                        }
                        ip to (System.nanoTime() - t0) / 1_000_000
                    } catch (_: Exception) {
                        null
                    }
                })
            }
            val accepted = mutableListOf<Pair<String, Long>>()
            var checked = 0
            for (f in futures) {
                if (cancelled()) throw EngineException("CANCELLED", "direct scan cancelled")
                val r = try { f.get(timeoutMs, TimeUnit.MILLISECONDS) } catch (_: Exception) { null }
                checked++
                if (r != null) accepted.add(r)
            }
            accepted.sortBy { it.second }
            selectedPeer = accepted.firstOrNull()?.let { "${it.first}:443" }
            return mapOf(
                "checked" to checked,
                "total" to candidates.size,
                "accepted" to accepted.size,
                "selected" to selectedPeer,
            )
        } finally {
            pool.shutdownNow()
        }
    }

    private fun coreNotLinked(phase: String): Nothing = throw EngineException(
        "NOT_IMPLEMENTED",
        "TIP Direct MASQUE/WARP core is not linked into the redesign yet " +
            "(phase=$phase, selected=${selectedPeer ?: "none"}); scan is real, tunnel is not faked",
    )

    override fun start(selected: String?, timeoutMs: Long, cancelled: () -> Boolean) {
        if (selected != null) selectedPeer = selected
        coreNotLinked("start")
    }

    override fun probeTraffic(timeoutMs: Long, cancelled: () -> Boolean): Int =
        coreNotLinked("probeTraffic")

    override fun proveExit(timeoutMs: Long, cancelled: () -> Boolean): Map<String, Any?> =
        coreNotLinked("proveExit")

    override fun startTun(mtu: Int, dns: List<String>, timeoutMs: Long, cancelled: () -> Boolean) =
        coreNotLinked("startTun")

    override fun stop() {
        running = false
        selectedPeer = null
    }
}
