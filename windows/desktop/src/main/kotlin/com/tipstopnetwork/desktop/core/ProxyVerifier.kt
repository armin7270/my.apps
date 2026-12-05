package com.tipstopnetwork.desktop.core

import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * End-to-end connection verification through a local SOCKS5 port.
 *
 * A core process opening its SOCKS listener proves nothing about the
 * tunnel behind it (Tor accepts SOCKS connections long before bootstrap
 * finishes; Xray/WireGuard/Geph/MASQUE can all listen while their uplink
 * is dead). An engine may only report CONNECTED after a real HTTP(S)
 * request has travelled through the proxy and come back with the expected
 * answer — that is what [awaitVerified] polls for.
 */
object ProxyVerifier {

    /** One check target: HTTP status must be in [expectedCodes]; if
     *  [bodyMustContain] is set, the response body must contain it too. */
    data class Endpoint(
        val url: String,
        val expectedCodes: Set<Int>,
        val bodyMustContain: String? = null,
    )

    /** Neutral reachability endpoints for every engine except Tor. */
    val GENERIC: List<Endpoint> = listOf(
        Endpoint("https://www.gstatic.com/generate_204", setOf(204, 200)),
        Endpoint("https://www.google.com/generate_204", setOf(204, 200)),
        Endpoint("https://cp.cloudflare.com/generate_204", setOf(204, 200)),
    )

    /**
     * Tor endpoints: the generic 204 first; the fallback additionally
     * proves the traffic really exits through Tor (check.torproject.org
     * answers `{"IsTor":true,...}` only for Tor exit traffic).
     */
    val TOR: List<Endpoint> = listOf(
        Endpoint("https://www.gstatic.com/generate_204", setOf(204, 200)),
        Endpoint("https://check.torproject.org/api/ip", setOf(200), bodyMustContain = "\"IsTor\":true"),
    )

    /**
     * A reusable checker bound to one SOCKS port. OkHttp hands the target
     * hostname to the SOCKS proxy unresolved, so DNS also travels through
     * the tunnel — the check is genuinely end-to-end.
     */
    class Checker(port: Int, attemptTimeoutMs: Int) {
        private val client: OkHttpClient = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port)))
            .connectTimeout(attemptTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(attemptTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .writeTimeout(attemptTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .callTimeout(attemptTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()

        /** One attempt against [endpoint]; true only on a full round trip. */
        fun check(endpoint: Endpoint): Boolean = runCatching {
            val req = Request.Builder().url(endpoint.url)
                .header("User-Agent", "TipsTopNetwork-connect-check")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.code !in endpoint.expectedCodes) return@runCatching false
                val needle = endpoint.bodyMustContain ?: return@runCatching true
                val body = resp.body?.string().orEmpty()
                body.contains(needle, ignoreCase = true)
            }
        }.getOrDefault(false)

        /** One round: true if any endpoint answers correctly. */
        fun checkAny(endpoints: List<Endpoint>): Boolean = endpoints.any { check(it) }
    }

    /**
     * Poll the through-proxy check until it succeeds, [timeoutMs] elapses,
     * or [proc] dies. Each attempt is bounded by [attemptTimeoutMs].
     */
    suspend fun awaitVerified(
        port: Int,
        timeoutMs: Long,
        proc: CoreProcess? = null,
        endpoints: List<Endpoint> = GENERIC,
        attemptTimeoutMs: Int = 8_000,
    ): Boolean {
        val checker = Checker(port, attemptTimeoutMs)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (proc != null && !proc.isAlive) return false
            val ok = withContext(Dispatchers.IO) { checker.checkAny(endpoints) }
            if (ok) return true
            delay(700)
        }
        return false
    }
}
