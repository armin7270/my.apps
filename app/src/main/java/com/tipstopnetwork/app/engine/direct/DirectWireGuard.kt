// UAC Direct Core
// Copyright (c) 2026 Floxu1 (behroozuac) - UAC-authored contributions only.
// SPDX-License-Identifier: AGPL-3.0-only
// Additional terms: core/direct/NOTICE.md (repository root; AGPL-3.0 sections 7(b), 7(c)).
// Third-party rights and attributions are preserved.

package com.tipstopnetwork.app.engine.direct

import android.net.VpnService
import com.tipstopnetwork.app.engine.pow.OobKeyFetch
import com.tipstopnetwork.app.core.AppFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import android.os.SystemClock
import com.tipstopnetwork.app.logging.AppLogRepository
import com.tipstopnetwork.app.logging.LogSource
import com.tipstopnetwork.app.vpn.NetworkFingerprint
import com.tipstopnetwork.app.vpn.NetworkFingerprintResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

internal class DirectWireGuard(private val service: VpnService) {
    private companion object {
        val nativeWorkerLock = Any()
        var nativeWorker: Thread? = null
    }

    @Volatile private var worker: Thread? = null
    private val networkResolver by lazy { NetworkFingerprintResolver(service) }
    private var pendingVerification: Triple<NetworkFingerprint, String, JSONObject>? = null

    suspend fun start(settings: DirectEngineSettings, excludedCarrierIp: String?, forcePrimary: Boolean = false): Int {
        pendingVerification = null
        val directory = AppFiles.dir(service, "direct-wireguard")
        val androidIdentity = File(directory, "android-carrier.toml")
        val needsEnrollment = !androidIdentity.isFile
        val extra = if (needsEnrollment) 25_000L else 0L
        return withTimeoutOrNull(settings.scanMode.startupTimeoutMs + extra) {
            // fix368: connect-time peer scan for every Direct start, no
            // exempt path. The verified H2 profile (PoW's included) is
            // one candidate among parallel 162.159.198.x peers, never a
            // single forced peer; the fastest reachable peer becomes the
            // native warm candidate and the native scan + real-traffic
            // gate still decide acceptance.
            val network = captureNetwork()
            val remembered = if (!forcePrimary && settings.learnRoutes) {
                DirectH2Profiles.find(service, network, excludedCarrierIp)
            } else {
                null
            }
            if (remembered == null) {
                AppLogRepository.debug(LogSource.XRAY, "Direct scan: no verified H2 profile for this network")
            } else {
                AppLogRepository.info(
                    LogSource.XRAY,
                    "Direct scan: verified ${remembered.source} H2 profile peer=${remembered.peer} " +
                        "sni=${settings.masqueH2Sni} fragmentation=auto",
                )
            }
            DirectStatusStore.update(DirectPhase.SCANNING, 15, "Scanning Direct peers")
            val scan = DirectPeerScan.scan(
                context = service,
                networkKey = network?.exactStorageKey(),
                verifiedPeer = remembered?.peer,
                excludedIp = excludedCarrierIp,
                sni = settings.masqueH2Sni,
                budgetMs = when (settings.scanMode) {
                    DirectScanMode.TURBO -> 3_500L
                    DirectScanMode.BALANCED -> 5_000L
                    DirectScanMode.DEEP -> 7_000L
                },
            )
            val androidFirst = !forcePrimary && (androidIdentity.isFile || !File(directory, "carrier.toml").isFile)
            suspend fun attempt(android: Boolean): Int {
                if (android) prepareAndroidIdentity()
                return startProfile(
                    settings,
                    excludedCarrierIp,
                    remembered = remembered,
                    scannedPeer = scan.selectedPeer,
                    androidBootstrap = android,
                )
            }
            startDirectH2WithFallback(
                allowRetry = true,
                startPrimary = { attempt(androidFirst) },
                startWithoutFragments = { attempt(!androidFirst) },
            )
        } ?: error("Direct carrier startup budget expired")
    }

    private suspend fun prepareAndroidIdentity() {
        val directory = AppFiles.dir(service, "direct-wireguard")
        check(directory.isDirectory && directory.canWrite()) { "Could not create Direct identity directory at ${directory.absolutePath}" }
        val carrier = File(directory, "android-carrier.toml")
        if (carrier.isFile) return
        val temp = File.createTempFile("enroll-", ".tmp", directory)
        try {
            val issued = withTimeoutOrNull(25_000L) {
                runInterruptible(Dispatchers.IO) { OobKeyFetch.tryFetch(temp, service) }
            } == true
            if (issued) {
                check(temp.renameTo(carrier)) { "Could not save Direct identity" }
                AppLogRepository.info(LogSource.XRAY, "Direct Android carrier identity enrolled")
            } else AppLogRepository.info(LogSource.XRAY, "Direct Android enrollment unavailable; trying native enrollment")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogRepository.warning(LogSource.XRAY, "Direct Android enrollment unavailable: " + e.javaClass.simpleName)
        } finally {
            temp.delete()
        }
    }

    fun rememberVerifiedCompatibilityRoute() {
        val verified = pendingVerification
        pendingVerification = null
        if (verified != null) {
            val (original, peer, options) = verified
            val current = captureNetwork()
            if (current != null && original.isSameUnderlyingNetwork(current) && original.key == current.key) {
                // Real-traffic-verified peer heads the per-network scan cache.
                runCatching {
                    DirectPeerScan.rememberRanked(
                        service,
                        current.exactStorageKey(),
                        listOf(peer) + DirectPeerScan.cachedPeers(service, current.exactStorageKey()),
                    )
                }
                runCatching { DirectH2Profiles.save(service, current, "direct", peer, options) }
                    .onSuccess {
                        AppLogRepository.debug(LogSource.XRAY, "Direct learned H2 route: peer=$peer payload_verified=true")
                    }
                    .onFailure {
                        AppLogRepository.debug(LogSource.XRAY, "Direct verified H2 route could not be recorded")
                    }
            }
        }

    }

    private fun captureNetwork(): NetworkFingerprint? =
        runCatching { networkResolver.capture() }.getOrNull()?.takeIf { it.networkHandle >= 0L }

    private suspend fun startProfile(
        settings: DirectEngineSettings,
        excludedCarrierIp: String?,
        remembered: DirectH2Profiles.Profile? = null,
        scannedPeer: String? = null,
        androidBootstrap: Boolean = false,
    ): Int {
        val profile = when {
            remembered != null -> "verified_${remembered.source}_h2"
            androidBootstrap -> "android_direct_h2"
            excludedCarrierIp != null -> "alternate_carrier"
            else -> "primary"
        }
        val scanMode = if (androidBootstrap) DirectScanMode.TURBO else settings.scanMode
        // Fragmentation auto: the verified profile's setting when it
        // recorded one (optBoolean alone would read "absent" as false),
        // otherwise the user's adaptive/fragment switches, and on for a
        // PoW-verified route (the shape that carried in PoW's scan).
        val fragmentation = remembered?.settings?.takeIf { it.has("h2_fragmentation") }
            ?.optBoolean("h2_fragmentation")
            ?: (!androidBootstrap &&
                (settings.adaptiveClientHello || settings.fragmentEnabled || remembered?.source == "pow"))
        val startupBudgetMs = scanMode.startupTimeoutMs / 2
        val startedAt = SystemClock.elapsedRealtime()
        val network = captureNetwork()
        if (remembered != null) {
            check(remembered.networkKey == network?.exactStorageKey()) { "Network changed before trying verified H2 route" }
        }
        val preferredPeer = if (settings.learnRoutes && remembered == null && scanMode != DirectScanMode.DEEP)
            DirectH2Profiles.find(service, network, excludedCarrierIp)?.peer else null
        // Public H2 seed already shipped in Aether's MASQUE_SEEDS. Full discovery runs alongside it.
        val warmPeer = scannedPeer ?: remembered?.peer ?: preferredPeer
            ?: if (androidBootstrap) "162.159.199.2:443" else null
        AppLogRepository.info(
            LogSource.XRAY,
            "Direct native startup: profile=$profile scan=${scanMode.id} h2_fragmentation=$fragmentation " +
                "budget_ms=$startupBudgetMs excluded_ip=${excludedCarrierIp ?: "none"} " +
                "transport=${network?.transport ?: "unknown"} carrier=${network?.carrierClass ?: "unknown"} " +
                "peer=${warmPeer ?: "auto"} verified_peer=${remembered?.peer ?: "none"} h2_fingerprint=${remembered?.settings?.optString("h2_fingerprint")?.ifBlank { "default" } ?: "default"} " +
                "h2_identity=direct",
        )
        if (network != null) {
            AppLogRepository.debug(
                LogSource.XRAY,
                "Direct network: mtu=${network.mtu} ipv4=${network.hasIpv4} ipv6=${network.hasIpv6} " +
                    "validated=${network.validated} captive_portal=${network.captivePortal} dns_count=${network.dnsCount}",
            )
        }
        val loopback = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        val directory = AppFiles.dir(service, "direct-wireguard")
        check(directory.isDirectory && directory.canWrite()) { "Could not create the WireGuard identity directory at ${directory.absolutePath}" }
        val carrier = File(directory, "android-carrier.toml").takeIf {
            (androidBootstrap || remembered?.settings?.optBoolean("direct_android_identity") == true) && it.isFile
        } ?: File(directory, "carrier.toml")
        val config = JSONObject()
            .put("config_path", carrier.absolutePath)
            .put("wireguard_config_path", File(directory, "wireguard.toml").absolutePath)
            .put("protocol", "masque")
            .put("masque_transport", "h2")
            .put("direct_h2_sni", settings.masqueH2Sni)
            .put("scan_mode", scanMode.id)
            .put("direct_retry_skip_ip", excludedCarrierIp)
            .put("direct_preferred_peer", warmPeer)
            .apply {
                if (androidBootstrap) {
                    put("tls_curve_preset", "chrome")
                    put("perf_profile", "high")
                    put("h2_large_windows", true)
                    put("h2_socket_tuning", true)
                }
            }
            .put("listen", "127.0.0.1:$port")
            .put("h2_fragmentation", fragmentation)
            .put("api_camo", "auto")
            .put("log_level", "info")
            .apply {
                remembered?.applyTo(this)
                // Scanned fastest peer wins over the profile peer.
                warmPeer?.let { put("direct_preferred_peer", it) }
                remove("forced_peer")
            }
        val (task, previousLog) = synchronized(nativeWorkerLock) {
            check(nativeWorker?.isAlive != true) { "Previous Direct WireGuard session is still stopping" }
            DirectNative.attach(service)
            val baseline = DirectNative.lastLog()
            DirectStatusStore.beginIpScan()
            val newWorker = Thread({ DirectNative.startProxy(config.toString()) }, "direct-wireguard")
            worker = newWorker
            nativeWorker = newWorker
            try {
                newWorker.start()
            } catch (error: Throwable) {
                worker = null
                nativeWorker = null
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
                if (budgetExpired) "Direct carrier startup budget expired"
                else DirectNative.lastError().ifBlank { "WireGuard over Direct did not become ready" }
            }
            val peer = DirectIpScan.selectedCarrierIp(lastLog)
            if (peer != null && network != null) {
                pendingVerification = Triple(network, peer, JSONObject(config.toString()).put("direct_android_identity", carrier.name == "android-carrier.toml"))
            }
            AppLogRepository.success(
                LogSource.XRAY,
                "Direct native ready: profile=$profile peer=${peer ?: "unknown"} h2=ok wireguard=ok socks=ready " +
                    "elapsed_ms=${SystemClock.elapsedRealtime() - startedAt}",
            )
            lastLog.lineSequence().lastOrNull { it.startsWith("Direct range summary:") }?.let {
                AppLogRepository.debug(LogSource.XRAY, it)
            }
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

    private fun stopWorker(task: Thread) {
        synchronized(nativeWorkerLock) {
            if (worker !== task || nativeWorker !== task) return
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
                nativeWorker = null
            } else {
                AppLogRepository.warning(LogSource.XRAY, "Direct native worker still stopping")
            }
        }
    }
}

internal fun directStartupReport(snapshot: String): List<String> {
    val stage = snapshot.lineSequence().lastOrNull { it.startsWith("Direct startup stage=") }
    val rangeSummary = snapshot.lineSequence().lastOrNull { it.startsWith("Direct range summary:") }
    val identity = snapshot.lineSequence().lastOrNull { it.startsWith("Direct H2 identity source=") }
    val byAddress = snapshot.lineSequence()
        .filter { it.startsWith("Direct candidate ") }
        .toList().asReversed()
        .distinctBy { it.removePrefix("Direct candidate ").substringBefore(' ') }
        .asReversed()
    val known = byAddress.filter { it.removePrefix("Direct candidate ").substringAfter(' ').startsWith("known ") }
    // Include the first cached candidates even if later ranked attempts fill the remaining log.
    val priority = (known.take(4) + known.takeLast(4)).distinct()
    val recent = byAddress.asReversed().filterNot { it in priority }.take(12 - priority.size).asReversed()
    return listOfNotNull(identity, stage, rangeSummary) + priority + recent
}

internal suspend fun startDirectH2WithFallback(
    allowRetry: Boolean,
    startPrimary: suspend () -> Int,
    startWithoutFragments: suspend () -> Int,
    startRemembered: suspend () -> Int? = { null },
): Int = try {
    startPrimary()
} catch (error: IllegalStateException) {
    val reason = error.message.orEmpty()
    val routeCode = reason.substringBefore(':').removePrefix("direct_route/")
    val retryableRoute = reason.startsWith("direct_route/") &&
        routeCode !in setOf("cancelled", "permission_denied", "native_error")
    val carrierFailed = retryableRoute || reason.startsWith("api:") || reason.startsWith("masque:") || reason.startsWith("tls:") ||
        reason == "other: No usable Direct WireGuard path" || reason == "Direct carrier startup budget expired" ||
        reason.startsWith("other: WireGuard dataplane verify timed out", ignoreCase = true)
    if (error is CancellationException || !carrierFailed) throw error
    currentCoroutineContext().ensureActive()
    startRemembered() ?: if (allowRetry) startWithoutFragments() else throw error
}
