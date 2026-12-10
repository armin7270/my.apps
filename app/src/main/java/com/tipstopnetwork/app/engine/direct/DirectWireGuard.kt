package com.tipstopnetwork.app.engine.direct

import android.net.VpnService
import android.os.SystemClock
import com.tipstopnetwork.app.engine.pow.AetherNative
import com.tipstopnetwork.app.engine.pow.PowCoreConfig
import com.tipstopnetwork.app.engine.pow.PowEngineSettings
import com.tipstopnetwork.app.engine.pow.PowEngineStore
import com.tipstopnetwork.app.logging.AppLogRepository
import com.tipstopnetwork.app.logging.LogSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket

/**
 * The carrier under engine 4.
 *
 * Historically this was a WireGuard tunnel over a MASQUE/HTTP2 carrier from
 * the native libDirect core. That core is H2-only, and on networks where the
 * plain (and even the negotiated extended) H2 connect-ip shape is rejected
 * or reset it can never come up, while the Aether session — engine 3's core —
 * still connects because it leads with MASQUE over HTTP/3. Direct therefore
 * rides the Aether session itself now: the same transport as TIP PoW, minus
 * the Psiphon layer. The session's local SOCKS is the hop the Direct Xray
 * config routes through (the slot the old WireGuard proxy used to fill).
 */
internal class DirectWireGuard(private val service: VpnService) {
    @Volatile private var worker: Thread? = null

    suspend fun start(settings: DirectEngineSettings, excludedCarrierIp: String?): Int {
        stop()
        val base = PowEngineStore.get(service).snapshot()
        // Direct always negotiates its transport with the auto recipe/ladder.
        // A PoW recipe pinned to MASQUE/H2 would reintroduce the dead H2 path.
        val powSettings = base.copy(
            outerTransport = PowCoreConfig.OUTER_AUTO,
            linkRecipe = PowCoreConfig.RECIPE_AUTO,
        )
        val mci = PowCoreConfig.usesMciFirewall(service, powSettings)
        // Cold start: try a fast MASQUE turbo scan first so the usual case
        // connects quickly, then fall back to the thorough MASQUE scan, and
        // only then walk the remaining candidate transports (turbo each).
        val attempts = mutableListOf(
            Triple("masque", PowCoreConfig.SCAN_TURBO, 30_000L),
            Triple("masque", PowCoreConfig.SCAN_THOROUGH, 90_000L),
        )
        PowCoreConfig.candidates(powSettings, mci)
            .filter { candidate -> candidate != "masque" }
            .distinct()
            .forEach { protocol ->
                val budgetMs = when (protocol) {
                    "gool" -> 40_000L
                    else -> 30_000L
                }
                attempts += Triple(protocol, PowCoreConfig.SCAN_TURBO, budgetMs)
            }
        var lastError: Throwable? = null
        for ((protocol, scanMode, budgetMs) in attempts) {
            currentCoroutineContext().ensureActive()
            try {
                return startSession(protocol, scanMode, budgetMs, powSettings, mci)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                lastError = error
                AppLogRepository.warning(
                    LogSource.XRAY,
                    "UAC Direct: ${PowCoreConfig.outerLabel(protocol)} carrier did not come up " +
                        "(${error.message}); trying the next transport",
                )
                stop()
            }
        }
        throw lastError ?: IllegalStateException("UAC Direct: no WARP transport could start")
    }

    private suspend fun startSession(
        protocol: String,
        scanMode: String,
        budgetMs: Long,
        powSettings: PowEngineSettings,
        mci: Boolean,
    ): Int {
        val label = PowCoreConfig.outerLabel(protocol)
        val config = JSONObject(
            PowCoreConfig.chainOuterJson(
                service, protocol, powSettings, scanMode = scanMode, mci = mci,
            ),
        ).put("listen", "127.0.0.1:$DIRECT_AETHER_PORT").toString()
        val startedAt = SystemClock.elapsedRealtime()
        AppLogRepository.info(
            LogSource.XRAY,
            "Direct Aether startup: transport=$label scan=$scanMode budget_ms=$budgetMs",
        )
        DirectStatusStore.update(DirectPhase.BUILDING, 15, "Connecting $label carrier")
        AetherNative.attach(service)
        AetherNative.prepareCancellable(config)
        val task = synchronized(this) {
            check(worker?.isAlive != true) { "Previous Direct session is still stopping" }
            val thread = Thread({
                try {
                    val result = AetherNative.startProxy(config)
                    if (result != 0) {
                        AppLogRepository.warning(
                            LogSource.XRAY,
                            "Direct Aether session ended: " +
                                AetherNative.lastError().ifBlank { "exit $result" },
                        )
                    }
                } catch (error: Throwable) {
                    AppLogRepository.warning(LogSource.XRAY, "Direct Aether session threw: ${error.message}")
                }
            }, "direct-aether-$protocol")
            thread.isDaemon = true
            worker = thread
            thread.start()
            thread
        }
        val ready = withTimeoutOrNull(budgetMs) {
            while (task.isAlive) {
                if (AetherNative.isReady() && proxyAccepts()) return@withTimeoutOrNull true
                delay(300)
            }
            false
        }
        if (ready != true) {
            stop()
            error(
                AetherNative.lastError().ifBlank {
                    "$label carrier did not become ready within ${budgetMs / 1000}s"
                },
            )
        }
        AppLogRepository.success(
            LogSource.XRAY,
            "Direct Aether ready: transport=$label elapsed_ms=${SystemClock.elapsedRealtime() - startedAt}",
        )
        return DIRECT_AETHER_PORT
    }

    private fun proxyAccepts(): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", DIRECT_AETHER_PORT), 1_000) }
    }.isSuccess

    fun isRunning(): Boolean = worker?.isAlive == true && AetherNative.isRunning()

    /** The Aether session does not expose a single carrier IP; nothing to exclude on retry. */
    fun selectedCarrierIp(): String? = null

    /** Kept for the coordinator's post-verify bookkeeping; the session keeps its own path memory. */
    fun rememberVerifiedPeer() = Unit

    fun rememberVerifiedCompatibilityRoute() = Unit

    fun stop() {
        val task = synchronized(this) { worker } ?: run {
            runCatching { AetherNative.abortPrepare() }
            runCatching { AetherNative.stop() }
            return
        }
        val deadline = SystemClock.elapsedRealtime() + 3_000L
        while (task.isAlive && SystemClock.elapsedRealtime() < deadline) {
            runCatching { AetherNative.abortPrepare() }
            runCatching { AetherNative.stop() }
            runCatching { task.join(150) }
        }
        synchronized(this) {
            if (worker === task && !task.isAlive) {
                runCatching { AetherNative.detach() }
                worker = null
            }
        }
    }

    private companion object {
        /** 1818-1823 belong to the PoW session/chain/sidecar ports. */
        const val DIRECT_AETHER_PORT = 1826
    }
}
