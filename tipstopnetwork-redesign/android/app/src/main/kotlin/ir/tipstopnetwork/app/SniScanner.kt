package ir.tipstopnetwork.app

import java.net.InetSocketAddress
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * SNI Scanner (restored feature, Armin 2026-12-20): real TLS
 * handshakes with each catalog SNI against a WARP edge address,
 * timed and ranked. The winner can be saved as the PoW/Direct
 * MASQUE SNI. Adapted from the original app's SNI scanner concept
 * (AGPL-3.0, Floxu1 — see NOTICE.md); no result is invented —
 * a domain that does not complete a handshake is reported failed.
 */
object SniScanner {
    val CATALOG = listOf(
        "chatgpt.com", "chess.com", "www.google.com", "www.youtube.com",
        "www.instagram.com", "www.wikipedia.org", "www.cloudflare.com",
        "speed.cloudflare.com", "www.microsoft.com", "www.apple.com",
        "www.amazon.com", "www.netflix.com", "www.spotify.com",
        "www.twitch.tv", "www.reddit.com", "www.github.com",
        "raw.githubusercontent.com", "www.mozilla.org", "www.bing.com",
        "www.yahoo.com", "www.linkedin.com", "www.x.com",
        "www.telegram.org", "web.telegram.org", "www.whatsapp.com",
        "www.discord.com", "www.zoom.us", "www.dropbox.com",
        "www.adobe.com", "www.oracle.com", "www.ibm.com",
        "www.samsung.com", "www.xiaomi.com", "www.huawei.com",
        "www.aparat.com", "www.digikala.com", "www.varzesh3.com",
        "www.snapp.ir", "www.divar.ir", "www.shaparak.ir",
    )

    private val EDGE_POOL = listOf(
        "162.159.198.2", "162.159.195.2", "162.159.193.2",
        "162.159.192.2", "162.159.204.2",
    )

    /** Returns ranked results: [{sni, ok, ms}] fastest first. */
    fun scan(timeoutMs: Long): List<Map<String, Any?>> {
        val deadline = System.currentTimeMillis() + timeoutMs
        val exec = Executors.newFixedThreadPool(12)
        try {
            val futures = CATALOG.map { sni ->
                exec.submit(Callable<Map<String, Any?>> {
                    var best: Long? = null
                    for (edge in EDGE_POOL) {
                        if (System.currentTimeMillis() > deadline) break
                        val ms = probe(edge, sni, 2_000)
                        if (ms != null && (best == null || ms < best)) best = ms
                        if (best != null) break
                    }
                    mapOf<String, Any?>(
                        "sni" to sni,
                        "ok" to (best != null),
                        "ms" to (best?.toInt() ?: -1),
                    )
                })
            }
            val results = futures.map { f ->
                val left = deadline - System.currentTimeMillis()
                try {
                    f.get(maxOf(1_000L, left), TimeUnit.MILLISECONDS)
                } catch (_: Exception) {
                    mapOf<String, Any?>("sni" to "?", "ok" to false, "ms" to -1)
                }
            }.filter { it["sni"] != "?" }
            return results.sortedWith(
                compareBy({ it["ok"] != true }, { (it["ms"] as Int).let { m -> if (m < 0) Int.MAX_VALUE else m } }),
            )
        } finally {
            exec.shutdownNow()
        }
    }

    private fun probe(ip: String, sni: String, budgetMs: Int): Long? {
        val t0 = System.nanoTime()
        return try {
            val socket = SSLSocketFactory.getDefault().createSocket() as SSLSocket
            socket.use {
                it.connect(InetSocketAddress(ip, 443), budgetMs)
                val params: SSLParameters = it.sslParameters
                params.serverNames = listOf(SNIHostName(sni))
                it.sslParameters = params
                it.soTimeout = budgetMs
                it.startHandshake()
            }
            (System.nanoTime() - t0) / 1_000_000
        } catch (_: Exception) {
            null
        }
    }
}
