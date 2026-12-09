package com.tipstopnetwork.app.engine.direct

import android.content.Context
import android.net.VpnService
import android.os.SystemClock
import com.tipstopnetwork.app.engine.pow.PowCoreConfig
import com.tipstopnetwork.app.logging.AppLogRepository
import com.tipstopnetwork.app.logging.LogSource
import com.tipstopnetwork.app.vpn.NetworkFingerprint
import com.tipstopnetwork.app.vpn.NetworkFingerprintResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

internal class DirectWireGuard(private val service: VpnService) {
    @Volatile private var worker: Thread? = null
    private val networkResolver by lazy { NetworkFingerprintResolver(service) }
    private val retryPrefs by lazy { service.getSharedPreferences("direct_h2_startup", Context.MODE_PRIVATE) }
    private var retryNetwork: NetworkFingerprint? = null

    suspend fun start(settings: DirectEngineSettings, excludedCarrierIp: String?): Int {
        retryNetwork = null
        val fragment = settings.adaptiveClientHello || settings.fragmentEnabled
        return try {
            startDirectH2WithFallback(
                allowRetry = fragment && excludedCarrierIp == null,
                startPrimary = {
                    if (excludedCarrierIp == null) startCacheFirst(settings)
                    else startProfile(settings, excludedCarrierIp)
                },
                startWithoutFragments = { startCompatibilityProfile(settings) },
            )
        } catch (error: IllegalStateException) {
            // Every MASQUE candidate rejected/timed out. A frequent cause is a
            // stale or half-enrolled shared identity (bad MASQUE certificate):
            // PoW heals this by dropping the identity and re-enrolling, but the
            // Direct path never did, so a broken identity failed forever. Heal
            // the same way — forget the identity once and retry the full start.
            if (error is CancellationException || excludedCarrierIp != null ||
                error.message != "masque: candidate startup timed out"
            ) {
                throw error
            }
            // The poisoned state lives in Direct's OWN identity files: the
            // native core loads carrier.toml (MASQUE account + certificate)
            // as-is when present and never re-checks it on a personal account,
            // so one bad enrollment fails every connect forever. Drop both
            // identity files so the retry re-provisions from scratch.
            val directory = File(service.filesDir, "direct-wireguard")
            val masqueDropped = File(directory, "carrier.toml").let { it.isFile && it.delete() }
            val wgDropped = File(directory, "wireguard.toml").let { it.isFile && it.delete() }
            AppLogRepository.warning(
                LogSource.XRAY,
                "UAC Direct: MASQUE startup failed on all candidates; saved carrier identity dropped=$masqueDropped/$wgDropped, retrying with a fresh enrollment",
            )
            if (!masqueDropped && !wgDropped) throw error
            startDirectH2WithFallback(
                allowRetry = fragment,
                startPrimary = { startCacheFirst(settings) },
                startWithoutFragments = { startCompatibilityProfile(settings) },
            )
        }
    }

    /**
     * Cache-first connect (Task 5): when this network already has a
     * verified working peer, skip the connect-time range scan entirely —
     * TURBO mode makes the core probe only its known/hint carriers, with
     * the cached peer seeded first in the profile hint file. Any failure
     * falls back to the normal full-scan start, so a stale cached peer
     * can never make the app unable to connect.
     */
    private suspend fun startCacheFirst(settings: DirectEngineSettings): Int {
        val network = captureNetwork()
        val cached = network?.let { cachedPeerFor(it) }
        if (cached == null) return startProfile(settings, null)
        seedProfileHints(cached)
        AppLogRepository.info(
            LogSource.XRAY,
            "UAC Direct cache-first: verified peer $cached for this network; range scan skipped",
        )
        return try {
            startProfile(settings, null, forceTurbo = true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            AppLogRepository.warning(
                LogSource.XRAY,
                "UAC Direct cache-first attempt failed (${error.message}); falling back to a full scan",
            )
            startProfile(settings, null)
        }
    }

    private fun cachedPeerFor(network: NetworkFingerprint): String? =
        if (retryPrefs.getString("primaryNetwork", null) == network.exactStorageKey()) {
            retryPrefs.getString("primaryPeer", null)
        } else {
            null
        }

    /** Remembers the peer that just passed real-traffic verification, scoped to this network. */
    fun rememberVerifiedPeer() {
        val network = captureNetwork() ?: return
        val peer = selectedCarrierIp()
            ?: DirectStatusStore.status.value.ipScan?.checks
                ?.firstOrNull { it.stage == DirectIpStage.SELECTED }?.address
            ?: return
        retryPrefs.edit()
            .putString("primaryNetwork", network.exactStorageKey())
            .putString("primaryPeer", peer)
            .apply()
    }

    private fun seedProfileHints(cachedPeer: String) {
        runCatching {
            val directory = File(service.filesDir, "direct-wireguard")
            check(directory.isDirectory || directory.mkdirs()) { "Could not create the WireGuard identity directory" }
            val file = File(directory, PowCoreConfig.cleanH2File(service).name)
            val existing = if (file.isFile) {
                Regex("\"([0-9a-fA-F.:]+)\"").findAll(file.readText()).map { it.groupValues[1] }.toList()
            } else {
                emptyList()
            }
            val peers = (listOf(cachedPeer) + existing).distinct().take(8)
            file.writeText(JSONObject().put("peers", JSONArray(peers)).toString())
        }
    }

    private suspend fun startCompatibilityProfile(settings: DirectEngineSettings): Int {
        val network = captureNetwork()
        val hint = if (network != null && retryPrefs.getString("network", null) == network.exactStorageKey()) {
            retryPrefs.getString("peer", null)
        } else {
            null
        }
        val profile = File(service.filesDir, "direct-wireguard/h2-startup-fallback")
        check(profile.isDirectory || profile.mkdirs()) { "Could not create Direct fallback directory" }
        // The native core reads this list before the shared PoW hints. Identities stay in the main directory.
        File(profile, PowCoreConfig.cleanH2File(service).name).writeText(
            JSONObject().put("peers", JSONArray(listOfNotNull(hint))).toString(),
        )
        AppLogRepository.warning(
            LogSource.XRAY,
            "UAC Direct MASQUE startup timed out; retrying with H2 fragmentation off (network hint=${hint != null})",
        )
        DirectStatusStore.update(DirectPhase.BUILDING, 10, "Trying another route")
        val port = startProfile(settings, excludedCarrierIp = null, compatibilityProfile = profile)
        retryNetwork = network
        return port
    }

    fun rememberVerifiedCompatibilityRoute() {
        val original = retryNetwork ?: return
        retryNetwork = null
        val current = captureNetwork() ?: return
        if (!original.isSameUnderlyingNetwork(current) || original.key != current.key) return
        val peer = DirectStatusStore.status.value.ipScan?.checks
            ?.firstOrNull { it.stage == DirectIpStage.SELECTED }?.address ?: return
        retryPrefs.edit().putString("network", current.exactStorageKey()).putString("peer", peer).apply()
    }

    private fun captureNetwork(): NetworkFingerprint? =
        runCatching { networkResolver.capture() }.getOrNull()?.takeIf { it.networkHandle >= 0L }

    private suspend fun startProfile(
        settings: DirectEngineSettings,
        excludedCarrierIp: String?,
        compatibilityProfile: File? = null,
        forceTurbo: Boolean = false,
    ): Int {
        val compatibility = compatibilityProfile != null
        val profile = when {
            compatibility -> "compatibility"
            excludedCarrierIp != null -> "alternate_carrier"
            else -> "primary"
        }
        val scanMode = if (compatibility || forceTurbo) DirectScanMode.TURBO else settings.scanMode
        val fragmentation = !compatibility && (settings.adaptiveClientHello || settings.fragmentEnabled)
        val startupBudgetMs = when {
            compatibility -> 25_000L
            forceTurbo -> 30_000L
            else -> scanMode.startupTimeoutMs
        }
        val startedAt = SystemClock.elapsedRealtime()
        val network = captureNetwork()
        AppLogRepository.info(
            LogSource.XRAY,
            "Direct native startup: profile=$profile scan=${scanMode.id} h2_fragmentation=$fragmentation " +
                "budget_ms=$startupBudgetMs excluded_ip=${excludedCarrierIp ?: "none"} " +
                "transport=${network?.transport ?: "unknown"} carrier=${network?.carrierClass ?: "unknown"}",
        )
        val loopback = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        val directory = File(service.filesDir, "direct-wireguard")
        check(directory.isDirectory || directory.mkdirs()) { "Could not create the WireGuard identity directory" }
        val carrier = File(directory, "carrier.toml")
        val config = JSONObject()
            .put("config_path", File(compatibilityProfile ?: directory, "carrier.toml").absolutePath)
            .put("masque_config_path", if (compatibility) carrier.absolutePath else null)
            .put("wireguard_config_path", File(directory, "wireguard.toml").absolutePath)
            .put("protocol", "masque")
            .put("masque_transport", "h2")
            .put("scan_mode", scanMode.id)
            .put("direct_retry_skip_ip", excludedCarrierIp)
            .put("listen", "127.0.0.1:$port")
            .put("endpoint_cache_path", PowCoreConfig.identityPath(service).absolutePath)
            .put("h2_fragmentation", fragmentation)
            .put("api_camo", "auto")
            .put("log_level", "info")
            .toString()
        val (task, previousLog) = synchronized(this) {
            check(worker?.isAlive != true) { "Previous Direct WireGuard session is still stopping" }
            DirectNative.attach(service)
            val baseline = DirectNative.lastLog()
            DirectStatusStore.beginIpScan()
            val newWorker = Thread({ DirectNative.startProxy(config) }, "direct-wireguard")
            worker = newWorker
            try {
                newWorker.start()
            } catch (error: Throwable) {
                worker = null
                DirectNative.detach()
                throw error
            }
            newWorker to baseline
        }
        var lastLog = previousLog
        fun collectProgress() {
            val log = DirectNative.lastLog()
            if (log == lastLog) return
            lastLog = log
            DirectIpScan.fromNativeLog(log)?.let(DirectStatusStore::updateIpScan)
        }
        var budgetExpired = false
        try {
            val ready = withTimeoutOrNull(startupBudgetMs) {
                while (task.isAlive) {
                    collectProgress()
                    if (DirectNative.isReady() && runCatching {
                            Socket().use { it.connect(InetSocketAddress(loopback, port), 250) }
                        }.isSuccess
                    ) return@withTimeoutOrNull true
                    delay(200)
                }
                false
            }
            budgetExpired = ready == null
            collectProgress()
            check(ready == true) {
                DirectNative.lastError().ifBlank { "WireGuard over Direct did not become ready" }
            }
            val peer = DirectIpScan.selectedCarrierIp(lastLog) ?: "unknown"
            AppLogRepository.success(
                LogSource.XRAY,
                "Direct native ready: profile=$profile peer=$peer elapsed_ms=${SystemClock.elapsedRealtime() - startedAt}",
            )
            return port
        } catch (error: Throwable) {
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            stopWorker(task)
            if (error !is CancellationException) {
                AppLogRepository.warning(
                    LogSource.XRAY,
                    "Direct native startup failed: profile=$profile elapsed_ms=$elapsed budget_expired=$budgetExpired",
                )
                val snapshot = runCatching { DirectNative.lastLog() }.getOrDefault("")
                    .takeUnless { it == previousLog }.orEmpty()
                directStartupReport(snapshot).forEach { AppLogRepository.debug(LogSource.XRAY, it) }
            }
            throw error
        }
    }

    fun isRunning() = worker?.isAlive == true && DirectNative.isRunning()

    fun selectedCarrierIp(): String? = DirectIpScan.selectedCarrierIp(DirectNative.lastLog())

    fun stop() {
        worker?.let(::stopWorker)
    }

    @Synchronized
    private fun stopWorker(task: Thread) {
        if (worker !== task) return
        val deadline = SystemClock.elapsedRealtime() + 2_000L
        while (task.isAlive) {
            DirectNative.stop()
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0) break
            task.join(minOf(remaining, 100L))
        }
        if (!task.isAlive) {
            DirectNative.detach()
            worker = null
        }
    }
}

internal fun directStartupReport(snapshot: String): List<String> {
    val stage = snapshot.lineSequence().lastOrNull { it.startsWith("Direct startup stage=") }
    val byAddress = snapshot.lineSequence()
        .filter { it.startsWith("Direct candidate ") }
        .toList().asReversed()
        .distinctBy { it.removePrefix("Direct candidate ").substringBefore(' ') }
        .asReversed()
    val known = byAddress.filter { it.removePrefix("Direct candidate ").substringAfter(' ').startsWith("known ") }
    // Include the first cached candidates even if later ranked attempts fill the remaining log.
    val priority = (known.take(4) + known.takeLast(4)).distinct()
    val recent = byAddress.asReversed().filterNot { it in priority }.take(12 - priority.size).asReversed()
    return listOfNotNull(stage) + priority + recent
}

internal suspend fun startDirectH2WithFallback(
    allowRetry: Boolean,
    startPrimary: suspend () -> Int,
    startWithoutFragments: suspend () -> Int,
): Int = try {
    startPrimary()
} catch (error: IllegalStateException) {
    if (error is CancellationException || !allowRetry || error.message != "masque: candidate startup timed out") throw error
    currentCoroutineContext().ensureActive()
    startWithoutFragments()
}
