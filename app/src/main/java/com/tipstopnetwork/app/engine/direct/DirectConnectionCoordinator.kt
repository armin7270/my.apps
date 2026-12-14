// UAC Direct Core
// Copyright (c) 2026 Floxu1 (behroozuac) - UAC-authored contributions only.
// SPDX-License-Identifier: AGPL-3.0-only
// Additional terms: core/direct/NOTICE.md (repository root; AGPL-3.0 sections 7(b), 7(c)).
// Third-party rights and attributions are preserved.

package com.tipstopnetwork.app.engine.direct

import android.content.Context
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.tipstopnetwork.app.engine.bpb.BlockLists
import com.tipstopnetwork.app.core.AppFiles
import com.tipstopnetwork.app.engine.pow.PowRegions
import com.tipstopnetwork.app.logging.AppLogRepository
import com.tipstopnetwork.app.logging.LogSource
import com.tipstopnetwork.app.mci.DomesticDirect
import com.tipstopnetwork.app.mci.GeoAssets
import com.tipstopnetwork.app.settings.NetworkGuardStore
import com.tipstopnetwork.app.settings.AdvancedSettingsData
import com.tipstopnetwork.app.engine.auto.AutoProbeOutcome
import com.tipstopnetwork.app.vpn.ExitIpInfoRepository
import com.tipstopnetwork.app.vpn.LivePing
import com.tipstopnetwork.app.vpn.SocksDnsProbe
import com.tipstopnetwork.app.vpn.TunPacketFilter
import com.tipstopnetwork.app.vpn.TunStats
import com.tipstopnetwork.app.vpn.VpnPauseStore
import go.Seq
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray

/**
 * Runs engine 4 on the same bundled Xray core engine 1 uses (libv2ray for the TUN, libxray.so
 * for proxy mode), with a config that has no server at all.
 */
class DirectConnectionCoordinator(private val context: VpnService) {
    private var controller: CoreController? = null
    private var descriptor: ParcelFileDescriptor? = null
    private var process: Process? = null
    private val maskProcesses = mutableListOf<Process>()
    private val dnsProbe = SocksDnsProbe()
    private val dnsSelector = DirectDnsSelector(dnsProbe)
    private var selectedDns: DirectDnsSelection? = null
    private val memory = DirectPathMemory(context)
    private var sessionSettings = DirectEngineSettings.DEFAULT
    private var sessionNetwork: String? = null
    @Volatile private var autoProbeMode = false
    private var nativePort: Int? = null
    private var learnedRoute: String? = null
    private var rememberTraffic = false
    private var savedTag: String? = null
    private var statsReadAt = -1_000L
    private var foreignRx = 0L
    private var foreignTx = 0L
    private val routeBytes = mutableMapOf<String, Long>()
    private val dnsKey get() = "dns/${sessionSettings.wireGuardOverDirect}/${sessionSettings.exitProvider.id}/${sessionSettings.requestedCountry}"
    private var up = 0L
    private var down = 0L
    @Volatile private var port = 0
    private val wireGuard = DirectWireGuard(context)
    private val countryExit = DirectCountryExit(context)
    private var gate: GateExit? = null
    private fun exitRunning() = when (sessionSettings.exitProvider) {
        DirectExitProvider.VPN_GATE, DirectExitProvider.RISEUP -> gate?.isRunning() == true
        DirectExitProvider.PSIPHON -> countryExit.isRunning()
        DirectExitProvider.AUTOMATIC -> true
    }

    private suspend fun startExit(base: Int, port: Int, country: String = sessionSettings.requestedCountry, previous: String? = null): String = when (sessionSettings.exitProvider) {
        DirectExitProvider.VPN_GATE, DirectExitProvider.RISEUP -> GateExit(context, sessionSettings.exitProvider).also { gate = it }
            .let { exit ->
                val key = "relay/${sessionSettings.exitProvider.id}/$country"
                val preferred = if (sessionSettings.learnRoutes) memory.recall(sessionNetwork, key) else null
                val observed = exit.start(base, port, country, sessionSettings.gateCacheHours, previous, preferred)
                if (sessionSettings.learnRoutes && sessionNetwork == memory.network()) {
                    exit.activeRelay?.let { memory.remember(sessionNetwork, key, it) }
                }
                observed
            }
        DirectExitProvider.PSIPHON -> countryExit.start(
            base, sessionSettings.exitCountryCode.uppercase(java.util.Locale.US), port,
            lockBudget = lockStrictCountry.isNotEmpty(),
        )
        DirectExitProvider.AUTOMATIC -> error("Automatic has no secondary exit")
    }

    private suspend fun stopExit() {
        gate?.stop()
        gate = null
        countryExit.stop()
    }
    @Volatile private var lockStrictCountry = ""
    private var exitSocksPort: Int? = null
    private var exitCountryCode = ""

    suspend fun connect(
        advanced: AdvancedSettingsData,
        proxyMode: Boolean,
        lockCountry: String = "",
        establishTun: () -> ParcelFileDescriptor?,
        fastAutomatic: Boolean = false,
    ) {
        val lock = lockCountry.trim().uppercase()
        lockStrictCountry = lock
        val storedForLock = DirectEngineStore.get(context).snapshot().validated()
        val gateLike = storedForLock.exitProvider == DirectExitProvider.VPN_GATE ||
            storedForLock.exitProvider == DirectExitProvider.RISEUP
        if (!fastAutomatic && lock.isNotEmpty() && !gateLike &&
            !PowRegions.hasEgress(
                lock,
                com.tipstopnetwork.app.engine.pow.PowEngineStore.get(context)
                    .availableRegions(),
            )
        ) {
            // No guaranteed locked exit: neither a Gate/Riseup relay
            // for that country nor Psiphon egress there (e.g. TR).
            // Fail instantly with the reason instead of starting the
            // carrier and failing after ~30s for a rejected exit.
            throw IllegalStateException(
                "Direct has no guaranteed $lock exit " +
                    "(no Gate/Riseup relay configured, Psiphon has no $lock egress)",
            )
        }
        // BPB blocklist (ours): refresh in background, snapshot is
        // applied to the Xray config in DirectXrayConfig.
        BlockLists.refresh(context)
        val stored = storedForLock
        // Auto country lock (any country): route through a provider
        // that guarantees that exit — the user's configured VPN Gate /
        // Riseup relay for the locked country when present (GateExit
        // verifies the relay country), otherwise the WireGuard+Psiphon
        // chain with the region forced. Stored settings stay untouched.
        val settings = if (fastAutomatic) {
            // Auto fast path (Armin-approved): upstream default exactly —
            // MASQUE+WARP, AUTOMATIC provider, no Psiphon/Gate chain.
            // Session-only; stored provider/country stay untouched.
            stored.copy(
                wireGuardOverDirect = true,
                exitProvider = DirectExitProvider.AUTOMATIC,
                exitCountryCode = "",
            ).validated().also {
                AppLogRepository.info(LogSource.XRAY, "[DIRECT] fast path MASQUE+WARP (AUTOMATIC, no Psiphon)")
            }
        } else if (lockCountry.isBlank()) {
            stored
        } else if (gateLike) {
            stored.copy(
                wireGuardOverDirect = true,
                gateCountry = lock.lowercase(),
                riseupCountry = lock.lowercase(),
            ).validated().also {
                AppLogRepository.info(
                    LogSource.XRAY,
                    "[DIRECT] lock $lock via ${it.exitProvider.id} relay",
                )
            }
        } else {
            stored.copy(
                wireGuardOverDirect = true,
                exitProvider = DirectExitProvider.PSIPHON,
                exitCountryCode = lock.lowercase(),
            ).validated().also {
                AppLogRepository.info(
                    LogSource.XRAY,
                    "[DIRECT] lock $lock via Psiphon chain",
                )
            }
        }
        val s = advanced.validated()
        stop()
        sessionSettings = settings
        AppLogRepository.info(
            LogSource.XRAY,
            "Direct session: scan=${settings.scanMode.id} auto_dns=${settings.autoSelectDns} " +
                "mode=${if (proxyMode) "proxy" else "vpn"} mtu=${s.tunMtu} cloud_transport=${settings.wireGuardOverDirect}",
        )
        probeTimeoutMs = PROBE_TIMEOUT_MS
        sessionNetwork = memory.network()
        learnedRoute = if (!settings.wireGuardOverDirect && settings.learnRoutes)
            memory.recall(sessionNetwork, "route") else null
        // Ordered carrier attempts, each gated on real traffic through the
        // native SOCKS before TUN/Xray declare anything: (1) normal,
        // (2) alternate carrier peer (failed peer excluded), (3) primary
        // identity/profile (manual Direct only; Auto fast path fails fast
        // to its fallback after attempt 2).
        val maxAttempts = if (fastAutomatic || !settings.wireGuardOverDirect) 2 else 3
        var excluded: String? = null
        var lastFailure = ""
        for (attempt in 1..maxAttempts) {
            val forcePrimary = attempt == 3
            AppLogRepository.info(
                LogSource.XRAY,
                "[DIRECT] stage=attempt attempt=$attempt/$maxAttempts excluded=${excluded ?: "none"} force_primary=$forcePrimary",
            )
            val result = runCatching {
                startAndVerify(settings, s, proxyMode, establishTun, excluded, forcePrimary)
            }
            val probe = result.getOrNull()
            if (probe?.ok == true) return
            lastFailure = probe?.detail ?: result.exceptionOrNull()?.message.orEmpty()
            if (result.exceptionOrNull() is kotlinx.coroutines.CancellationException) throw result.exceptionOrNull()!!
            val failedCarrier = if (settings.wireGuardOverDirect) wireGuard.selectedCarrierIp() else null
            AppLogRepository.warning(
                LogSource.XRAY,
                "[DIRECT] stage=attempt_failed attempt=$attempt carrier=${failedCarrier ?: "unknown"} detail=${lastFailure.take(200)}",
            )
            if (attempt == maxAttempts || failedCarrier == null) break
            excluded = failedCarrier
            stopConnection(keepTun = true)
        }
        error("TIP Direct DNS or HTTPS check failed ($lastFailure)")
    }

    /**
     * Auto-race probe: run the normal proxy-mode start (SOCKS only, no TUN —
     * including its own DNS/HTTPS verification), measure one real ping
     * through the SOCKS port, then stop cleanly. Returns ping ms or null.
     */
    suspend fun probe(
        advanced: AdvancedSettingsData,
        lockCountry: String = "",
    ): AutoProbeOutcome? {
        autoProbeMode = true
        return try {
            connect(advanced, proxyMode = true, establishTun = { null }, lockCountry = lockCountry)
            val ping = LivePing.measure(advanced.socksAddress, advanced.socksPort, LivePing.TIMEOUT_MS)
                ?: return null
            val lock = lockCountry.trim().uppercase()
            if (lock.isEmpty()) {
                AutoProbeOutcome(ping)
            } else {
                // Real exit lookup through the probe SOCKS; a mismatch or
                // an unverifiable exit fails the probe under a lock.
                val verified = withContext(Dispatchers.IO) {
                    ExitIpInfoRepository.get(context).lookupCountryFastBlocking(advanced.socksPort, 6_000L)
                }
                val country = verified?.countryCode?.trim()?.uppercase().orEmpty()
                if (country != lock) {
                    AppLogRepository.warning(
                        LogSource.XRAY,
                        "[DIRECT] probe exit country=${country.ifBlank { "unknown" }} " +
                            "does not match lock $lock",
                    )
                    null
                } else {
                    AutoProbeOutcome(ping, country)
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            // Never an unexplained "instant fail" again (US log): the
            // real reason (carrier, Psiphon chain, verify) is logged.
            AppLogRepository.warning(
                LogSource.XRAY,
                "[DIRECT] probe failed lock=${lockCountry.trim().uppercase().ifBlank { "auto" }}: " +
                    (error.message.orEmpty().ifBlank { error.javaClass.simpleName }).take(200),
            )
            null
        } finally {
            autoProbeMode = false
            runCatching { stop() }
            DirectStatusStore.reset()
        }
    }

    private suspend fun startAndVerify(
        settings: DirectEngineSettings,
        s: AdvancedSettingsData,
        proxyMode: Boolean,
        establishTun: () -> ParcelFileDescriptor?,
        excludedCarrierIp: String?,
        forcePrimary: Boolean = false,
    ): ProbeResult = coroutineScope {
        DirectStatusStore.setDnsSelection(null)
        val chainedPort = if (settings.wireGuardOverDirect) {
            val detail = if (excludedCarrierIp == null) "Preparing WireGuard over Direct" else "Trying another route"
            DirectStatusStore.update(DirectPhase.BUILDING, 10, detail)
            wireGuard.start(settings, excludedCarrierIp, forcePrimary)
        } else null
        nativePort = chainedPort
        val extraExit = chainedPort != null && settings.exitProvider != DirectExitProvider.AUTOMATIC
        val selectedExitPort = if (extraExit) countryExit.allocatePort() else chainedPort
        val region = if (extraExit) {
            DirectStatusStore.update(DirectPhase.STARTING, 35, "Connecting " + settings.exitProvider.id)
            startExit(checkNotNull(chainedPort), checkNotNull(selectedExitPort))
        } else null
        // Real-traffic gate on the native carrier SOCKS itself, before DNS
        // selection / TUN / Xray: handshake-ok but data-dead carriers
        // (Armin 2026-12-14: h2=ok wireguard=ok, then every payload timed
        // out) fail here in ~3s so the next carrier/profile is tried
        // instead of burning the whole Auto budget.
        if (chainedPort != null && !extraExit) {
            val nativeProbe = probeLayer("native_socks", chainedPort)
            AppLogRepository.info(
                LogSource.XRAY,
                "[DIRECT] stage=native_socks ok=${nativeProbe.ok} detail=${nativeProbe.detail}",
            )
            check(nativeProbe.ok) {
                "Direct carrier data plane dead (native SOCKS payload failed: ${nativeProbe.detail})"
            }
        }
        val dns = if (settings.autoSelectDns) {
            DirectStatusStore.update(DirectPhase.STARTING, 45, "Testing secure DNS")
            val resolverProxy = selectedExitPort?.let { Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", it)) }
                ?: Proxy.NO_PROXY
            kotlinx.coroutines.withTimeoutOrNull(3_000L) {
                dnsSelector.select(resolverProxy, if (settings.learnRoutes) memory.recall(sessionNetwork, dnsKey) else null)
            }.also {
                DirectStatusStore.setDnsSelection(it)
                AppLogRepository.info(
                    LogSource.XRAY,
                    it?.let { "TIP Direct DNS selected: ${it.resolver.id} ${it.latencyMs}ms" }
                        ?: "TIP Direct DNS selection: no resolver passed, using configured DNS",
                )
            }
        } else null
        synchronized(this@DirectConnectionCoordinator) {
            selectedDns = dns
            exitSocksPort = selectedExitPort
            exitCountryCode = region.orEmpty()
            port = s.socksPort
            if (chainedPort == null) DirectStatusStore.update(DirectPhase.BUILDING, 20, "Building direct TLS routes")
            AppLogRepository.info(
                LogSource.XRAY,
                "TIP Direct: adaptive=${settings.adaptiveClientHello} manual=${settings.fragmentEnabled}",
            )
            val detail = when {
                chainedPort != null -> "WireGuard handshake and data verified via Direct"
                else -> "Starting Xray with direct outbounds"
            }
            DirectStatusStore.update(DirectPhase.STARTING, 50, detail)
            val attempt = runCatching { start(settings, s, proxyMode, noise = true, establishTun) }
            if (attempt.isFailure && settings.udpNoise) {
                AppLogRepository.warning(LogSource.XRAY, "TIP Direct: retrying startup without UDP noise", attempt.exceptionOrNull())
                stopLocked(keepTun = true)
                start(settings, s, proxyMode, noise = false, establishTun)
            } else {
                attempt.getOrThrow()
            }
        }

        DirectStatusStore.update(DirectPhase.CHECKING, 75, "Checking DNS and HTTPS payload")
        val rounds = when {
            autoProbeMode -> 1 // Auto probe: one DNS/HTTPS round, fast-fail bad edge
            region != null -> 4
            else -> 2
        }
        suspend fun verifyRound(round: Int): ProbeResult {
            val started = SystemClock.elapsedRealtime()
            val result = verify(s)
            AppLogRepository.info(
                LogSource.XRAY,
                "[DIRECT] stage=xray_verify round=$round/$rounds ok=${result.ok} detail=${result.detail}",
            )
            if (!result.ok) {
                AppLogRepository.debug(
                    LogSource.XRAY,
                    "Direct DNS/HTTPS startup check $round/$rounds failed after " +
                        "${SystemClock.elapsedRealtime() - started} ms: ${result.detail}",
                )
            }
            return result
        }
        var result = verifyRound(1)
        for (round in 1 until rounds) {
            if (result.ok) break
            delay(if (region != null) 1_000 else 300)
            result = verifyRound(round + 1)
        }
        if (!result.ok) {
            val repaired = try {
                repair(s, proxyMode, result)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogRepository.warning(LogSource.XRAY, "Direct startup layer repair failed", e)
                null
            }
            if (repaired != null) result = repaired
        }
        if (result.ok) {
            if (settings.learnRoutes && sessionNetwork != null && sessionNetwork == memory.network()) {
                selectedDns?.let { memory.remember(sessionNetwork, dnsKey, it.resolver.id) }
            }
            if (chainedPort != null && settings.learnRoutes) wireGuard.rememberVerifiedCompatibilityRoute()
            AppLogRepository.success(LogSource.XRAY, "TIP Direct DNS and HTTPS verified: ${result.detail}")
        }
        result
    }

    data class ProbeResult(val ok: Boolean, val detail: String, val dnsOk: Boolean? = null, val latencyMs: Long? = null)

    private suspend fun probeLayer(label: String, port: Int, host: String = "127.0.0.1"): ProbeResult {
        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress(host, port))
        val quick = probe(PAYLOAD_DIAGNOSTIC_URL, proxy, timeoutMs = DIAGNOSTIC_TIMEOUT_MS)
        val result = if (quick.ok) quick else probe(PROBE_URLS[1], proxy, timeoutMs = 2_500)
        AppLogRepository.debug(LogSource.XRAY, "Direct payload layer=$label ok=${result.ok} ${result.detail}")
        return result
    }

    @Volatile private var probeTimeoutMs = PROBE_TIMEOUT_MS

    private suspend fun diagnosePayloadFailure(
        nativePort: Int,
        exitPort: Int?,
        settings: AdvancedSettingsData,
        dnsOk: Boolean?,
    ) = coroutineScope {
        val native = async(Dispatchers.IO) { probeLayer("native_after_xray", nativePort) }
        val xray = async(Dispatchers.IO) { probeLayer("xray", settings.socksPort, settings.socksAddress) }
        val exit = exitPort?.takeIf { it != nativePort }?.let {
            async(Dispatchers.IO) { probeLayer("country_exit", it) }
        }
        val nativeOk = native.await().ok
        val xrayOk = xray.await().ok
        val exitOk = exit?.await()?.ok
        val stage = failedDirectLayer(nativeOk, exitOk, xrayOk, dnsOk)
        AppLogRepository.warning(LogSource.XRAY, "Direct payload check: layer=$stage native=$nativeOk xray=$xrayOk exit=$exitOk")
        stage
    }

    /** The service serializes runtime repair with pause, recovery and disconnect. */
    suspend fun repair(settings: AdvancedSettingsData, proxyMode: Boolean, failure: ProbeResult): ProbeResult? {
        if (VpnPauseStore.isPaused()) return null
        val native = nativePort
        val exit = exitSocksPort
        val stage = when {
            native != null && !wireGuard.isRunning() -> return null
            native != null && exitCountryCode.isNotEmpty() && !exitRunning() -> FailedLayer.EXIT
            native != null -> diagnosePayloadFailure(native, exit, settings, failure.dnsOk)
            failure.dnsOk == false -> FailedLayer.DNS
            else -> FailedLayer.XRAY
        }
        when (stage) {
            FailedLayer.HEALTHY -> return ProbeResult(true, "Direct HTTPS payload recovered; DNS verified", true)
            FailedLayer.CARRIER -> return null
            FailedLayer.EXIT -> {
                if (native == null || exit == null || exitCountryCode.isEmpty()) return null
                val previous = gate?.activeRelay
                val country = if (gate != null) exitCountryCode else sessionSettings.requestedCountry
                stopExit()
                exitCountryCode = startExit(native, exit, country, previous)
            }
            FailedLayer.DNS, FailedLayer.XRAY -> {
                if (stage == FailedLayer.DNS && sessionSettings.autoSelectDns) {
                    val proxy = exit?.let { Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", it)) }
                        ?: Proxy(Proxy.Type.SOCKS, InetSocketAddress(settings.socksAddress, settings.socksPort))
                    val alternate = dnsSelector.select(proxy, excluded = selectedDns?.resolver?.id)
                    if (alternate == null) return null
                    selectedDns = alternate
                    DirectStatusStore.setDnsSelection(selectedDns)
                }
                if (stage == FailedLayer.XRAY) synchronized(this) {
                    if (learnedRoute != null) {
                        memory.forget(sessionNetwork, "route")
                        learnedRoute = null
                        routeBytes.clear()
                        savedTag = null
                    }
                }
                reloadForPause(settings, proxyMode)
            }
        }
        currentCoroutineContext().ensureActive()
        return verify(settings)
    }

    suspend fun verify(settings: AdvancedSettingsData, tryLightCheck: Boolean = false): ProbeResult = coroutineScope {
        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress(settings.socksAddress, settings.socksPort))
        val targets = PROBE_URLS
        if (tryLightCheck) {
            val light = withContext(Dispatchers.IO) { probe(targets.last(), proxy, timeoutMs = 2_000) }
            if (light.ok) return@coroutineScope light
        }
        val timeout = probeTimeoutMs
        val dns = async {
dnsProbe.verify(settings, socketTimeoutMs = PROBE_TIMEOUT_MS)
        }
        val https = firstVerified(targets, 200, ProbeResult::ok) { url -> probe(url, proxy, timeoutMs = timeout) }
        https.latencyMs?.let { probeTimeoutMs = (it * 3).coerceIn(PROBE_TIMEOUT_MS.toLong(), 12_000L).toInt() }
        val dnsResult = dns.await()
        ProbeResult(
            dnsResult.success && https.ok,
            "DNS=${if (dnsResult.success) "OK" else dnsResult.detail} " +
                "dns_elapsed_ms=${dnsResult.latencyMs ?: "unknown"} dns_rcode=${dnsResult.rcode} " +
                "dns_answers=${dnsResult.answerCount}; ${https.detail}",
            dnsOk = dnsResult.success,
        )
    }

    private suspend fun probe(url: String, proxy: Proxy, timeoutMs: Int = PROBE_TIMEOUT_MS): ProbeResult {
        val target = URL(url)
        val started = android.os.SystemClock.elapsedRealtime()
        var stage = "connect_or_response"
        return runCatching {
            withDirectHttps(target, proxy) { conn ->
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.setRequestProperty("Connection", "close")
                val status = conn.responseCode
                stage = "payload_read"
                val payload = if (status in 200..299) conn.inputStream.use { it.read(ByteArray(256)) } else 0
                val ms = android.os.SystemClock.elapsedRealtime() - started
                ProbeResult(payload > 0, "${target.host}=$status/${payload.coerceAtLeast(0)}B/${ms}ms", latencyMs = ms.takeIf { payload > 0 })
            }
        }.getOrElse {
            if (it is kotlinx.coroutines.CancellationException) throw it
            val failure = it.cause?.message ?: it.message
            val elapsed = SystemClock.elapsedRealtime() - started
            ProbeResult(
                false,
                "${target.host}=${it.javaClass.simpleName} stage=$stage elapsed_ms=$elapsed " +
                    failure.orEmpty().lineSequence().firstOrNull().orEmpty().take(120),
            )
        }
    }

    private fun start(
        settings: DirectEngineSettings,
        s: AdvancedSettingsData,
        proxyMode: Boolean,
        noise: Boolean,
        establishTun: () -> ParcelFileDescriptor?,
    ) {
        val config = writeConfig(settings, s, proxyMode, noise)
        if (proxyMode) {
            startProcess()
            return
        }
        val tun = descriptor ?: checkNotNull(establishTun()) { "VpnService.Builder.establish returned null" }
        descriptor = tun
        startController(config, tun)
        AppLogRepository.info(LogSource.TUN, "TIP Direct TUN started (MTU ${s.tunMtu}, noise=$noise)")
    }

    private fun writeConfig(
        settings: DirectEngineSettings,
        s: AdvancedSettingsData,
        proxyMode: Boolean,
        noise: Boolean,
    ): String {
        DomesticDirect.ensure(context)
        DomesticDirect.applyEnabled(NetworkGuardStore.get(context).snapshot().iranDirect)
        stopMasks()
        val masks = if (exitSocksPort == null && settings.adaptiveClientHello && !VpnPauseStore.isPaused()) {
            startMasks(settings.ipv6)
        } else emptyMap()
        return DirectXrayConfig.build(
            settings, s.socksAddress, s.socksPort, s.tunMtu,
            nativeTun = !proxyMode, noiseAllowed = noise, maskPorts = masks,
            wireGuardSocksPort = exitSocksPort,
            countryExit = exitCountryCode.isNotEmpty(),
            sessionDns = selectedDns?.resolver,
            learnedRoute = learnedRoute,
        ).also { AppFiles.writeText(AppFiles.file(context, "xray-direct.json"), it) }
    }

    private fun startMasks(ipv6: Boolean): Map<String, Int> {
        val binary = File(context.applicationInfo.nativeLibraryDir, "libbyedpi.so")
        if (!binary.isFile) return emptyMap()
        val loopback = InetAddress.getByName("127.0.0.1")
        val ports = mutableMapOf<String, Int>()
        for ((name, options) in DirectXrayConfig.localMasks) {
            runCatching {
                val port = ServerSocket(0, 1, loopback).use { it.localPort }
                val command = listOf(
                    binary.absolutePath, "--ip", loopback.hostAddress, "--port", port.toString(),
                    "--no-udp", "--no-domain",
                ) + (if (ipv6) emptyList() else listOf("--no-ipv6")) + options
                val child = ProcessBuilder(command).redirectErrorStream(true).start()
                Thread {
                    runCatching { child.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { AppLogRepository.debug(LogSource.XRAY, "Direct $name: $it") }
                    } }
                }.apply { isDaemon = true }.start()
                if (awaitMaskReady(child, loopback, port)) {
                    maskProcesses += child
                    ports[name] = port
                } else {
                    stopProcess(child)
                    AppLogRepository.warning(LogSource.XRAY, "Direct $name skipped: helper did not answer SOCKS5")
                }
            }.onFailure { AppLogRepository.warning(LogSource.XRAY, "Direct could not start $name", it) }
        }
        return ports
    }

    private fun awaitMaskReady(child: Process, address: InetAddress, port: Int): Boolean {
        val deadline = SystemClock.elapsedRealtime() + 400L
        while (isAliveCompat(child) && SystemClock.elapsedRealtime() < deadline) {
            val ready = runCatching {
                Socket().use { socket ->
                    socket.soTimeout = 80
                    socket.connect(InetSocketAddress(address, port), 80)
                    socket.getOutputStream().write(byteArrayOf(5, 1, 0))
                    val input = socket.getInputStream()
                    input.read() == 5 && input.read() == 0
                }
            }.getOrDefault(false)
            if (ready) return true
            Thread.sleep(20)
        }
        return false
    }

    private fun stopMasks() {
        for (child in maskProcesses) stopProcess(child)
        maskProcesses.clear()
    }

    private fun startController(config: String, tun: ParcelFileDescriptor) {
        initRuntime(context)
        val core = Libv2ray.newCoreController(object : CoreCallbackHandler {
            override fun startup(): Long = 0L
            override fun shutdown(): Long = 0L
            override fun onEmitStatus(code: Long, message: String?): Long {
                if (!message.isNullOrBlank()) AppLogRepository.debug(LogSource.XRAY, "Direct status=$code: $message")
                return 0L
            }
        })
        controller = core
        core.startLoop(config, tun.fd)
        check(core.isRunning) { "Native Xray core did not enter running state" }
    }

    private fun startProcess(inMemory: String? = null) {
        val binary = File(context.applicationInfo.nativeLibraryDir, "libxray.so")
        check(binary.isFile) { "Xray binary missing" }
        val config = AppFiles.file(context, "xray-direct.json")
        val assetDir = GeoAssets.ensure(context)
        val p = ProcessBuilder(binary.absolutePath, "run", "-config", if (inMemory == null) config.absolutePath else "stdin:")
            .directory(config.parentFile ?: assetDir).redirectErrorStream(true)
            .also { it.environment()["XRAY_LOCATION_ASSET"] = assetDir.absolutePath }
            .start()
        process = p
        if (inMemory != null) p.outputStream.bufferedWriter().use { it.write(inMemory) }
        Thread {
            runCatching { p.inputStream.bufferedReader().useLines { it.forEach { line -> AppLogRepository.info(LogSource.XRAY, line) } } }
        }.apply { isDaemon = true }.start()
        Thread.sleep(350)
        check(isAliveCompat(p)) { "Xray exited during startup" }
    }

    /**
     * Rebuild Direct routing on the existing TUN fd (Pause/Resume). Does not call establishTun.
     */
    @Synchronized
    fun reloadKeepingTun(advanced: AdvancedSettingsData) {
        val tun = checkNotNull(descriptor) { "Direct TUN is not established" }
        val settings = sessionSettings
        val s = advanced.validated()
        val config = writeConfig(settings, s, proxyMode = false, noise = settings.udpNoise)
        val paused = VpnPauseStore.isPaused()
        val pauseOk = !paused || (config.contains("\"network\":\"tcp,udp\"") && config.contains("direct-plain"))
        AppLogRepository.info(
            LogSource.TUN,
            "Direct reloadKeepingTun pause=$paused pauseRulePresent=$pauseOk",
        )
        val old = controller
        controller = null
        runCatching { old?.stopLoop() }
            .onFailure { AppLogRepository.warning(LogSource.XRAY, "Direct stop before reload failed", it) }
        startController(config, tun)
        TunPacketFilter.setEngineQuicRejection(settings.blockQuic && !paused)
    }

    /** Proxy-mode Pause/Resume: rewrite config and restart the libxray process (no TUN). */
    @Synchronized
    fun reloadForPause(advanced: AdvancedSettingsData, proxyMode: Boolean) {
        if (!proxyMode) {
            reloadKeepingTun(advanced)
            return
        }
        val settings = sessionSettings
        val s = advanced.validated()
        val config = writeConfig(settings, s, proxyMode = true, noise = settings.udpNoise)
        stopProcess()
        startProcess()
        AppLogRepository.info(
            LogSource.XRAY,
            "Direct proxy reloaded pause=${VpnPauseStore.isPaused()}",
        )
    }

    @Synchronized
    fun markConnected() {
        // Drain startup diagnostics before using outbound counters for learning.
        tunStats()
        rememberTraffic = true
        DirectStatusStore.update(
            DirectPhase.CONNECTED, 100,
            when {
                exitCountryCode.isNotEmpty() -> "WireGuard over Direct · verified exit $exitCountryCode"
                exitSocksPort != null -> "WireGuard over Direct · data verified"
                else -> "Direct · HTTPS reachability verified"
            },
            usingWireGuard = exitSocksPort != null,
            exitCountryCode = exitCountryCode,
        )
    }

    suspend fun stop() = stopConnection(keepTun = false)

    private suspend fun stopConnection(keepTun: Boolean) {
        synchronized(this) {
            stopLocked(keepTun)
            nativePort = null
            exitSocksPort = null
            exitCountryCode = ""
            selectedDns = null
        }
        try {
            stopExit()
        } finally {
            wireGuard.stop()
        }
    }

    private fun stopLocked(keepTun: Boolean) {
        runCatching { controller?.stopLoop() }
        controller = null
        if (!keepTun) {
            runCatching { descriptor?.close() }
            descriptor = null
        }
        stopProcess()
        stopMasks()
        statsReadAt = -1_000L
        foreignTx = 0L
        foreignRx = 0L
        savedTag = null
        routeBytes.clear()
        rememberTraffic = false
        up = 0L
        down = 0L
    }

    private fun stopProcess() {
        val proc = process ?: return
        process = null
        stopProcess(proc)
    }

    private fun stopProcess(proc: Process) {
        runCatching { proc.destroy() }
        runCatching { waitForProcess(proc, 1_500L) }
        if (isAliveCompat(proc)) {
            if (android.os.Build.VERSION.SDK_INT >= 26) runCatching { proc.destroyForcibly() }
            else runCatching { proc.destroy() }
            runCatching { waitForProcess(proc, 1_000L) }
        }
    }

    @Synchronized
    fun isRunning(): Boolean = (exitSocksPort == null || wireGuard.isRunning()) &&
        (exitCountryCode.isEmpty() || exitRunning()) &&
        (controller?.isRunning == true || process?.let { isAliveCompat(it) } == true)

    fun socksPort(): Int = port

    @Synchronized
    fun tunStats(): TunStats {
        val core = controller ?: return TunStats.ZERO
        for (tag in DirectXrayConfig.trafficTags) {
            val tx = runCatching { core.queryStats(tag, "uplink") }.getOrDefault(0L).coerceAtLeast(0L)
            val rx = runCatching { core.queryStats(tag, "downlink") }.getOrDefault(0L).coerceAtLeast(0L)
            up += tx
            down += rx
            val adaptive = tag == DirectXrayConfig.TAG_WEB_PLAIN || tag.startsWith(DirectXrayConfig.ADAPTIVE_PREFIX)
            if (tag == DirectXrayConfig.TAG_WIREGUARD || adaptive || tag == DirectXrayConfig.TAG_TLS) {
                foreignTx += tx
                foreignRx += rx
            }
            if (rememberTraffic && sessionSettings.learnRoutes && nativePort == null && adaptive && rx > 0 &&
                !VpnPauseStore.isPaused() && savedTag == null) {
                val total = (routeBytes[tag] ?: 0L) + rx
                routeBytes[tag] = total
                if (total >= 256 * 1024 && sessionNetwork != null && sessionNetwork == memory.network()) {
                    memory.remember(sessionNetwork, "route", tag)
                    savedTag = tag
                }
            }
        }
        statsReadAt = SystemClock.elapsedRealtime()
        return TunStats(0L, up, 0L, down)
    }


    @Synchronized
    fun foreignTraffic(afterProbe: Boolean = false): Pair<Long, Long>? {
        if (controller == null) return null
        if (afterProbe || SystemClock.elapsedRealtime() - statsReadAt >= 1_000L) tunStats()
        return foreignTx to foreignRx
    }

    fun setBackgroundIdle(idle: Boolean) {
        if (nativePort != null) DirectNative.setIdle(idle)
    }

    private fun waitForProcess(proc: Process, timeoutMs: Long) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (isAliveCompat(proc) && System.currentTimeMillis() < deadline) {
            Thread.sleep(40)
        }
    }

    private fun isAliveCompat(proc: Process): Boolean = try {
        proc.exitValue()
        false
    } catch (_: IllegalThreadStateException) {
        true
    }

    companion object {
        private const val PROBE_TIMEOUT_MS = 4_000
        // IP literals avoid a system DNS lookup during startup. The second origin is only
        // contacted when the first has not yet supplied a verified HTTPS payload.
        private const val DIAGNOSTIC_TIMEOUT_MS = 1_500
        private const val PAYLOAD_DIAGNOSTIC_URL = "https://1.1.1.1/cdn-cgi/trace"
        private val PROBE_URLS = listOf(
            "https://1.1.1.1/cdn-cgi/trace",
            "https://m.youtube.com/robots.txt",
            "https://x.com/robots.txt",
            "https://www.google.com/robots.txt",
            "https://www.cloudflare.com/cdn-cgi/trace",
        )
        @Volatile private var runtimeReady = false
        private fun initRuntime(context: Context) {
            if (runtimeReady) return
            synchronized(this) {
                if (runtimeReady) return
                Seq.setContext(context.applicationContext)
                Libv2ray.initCoreEnv(GeoAssets.ensure(context).absolutePath, "dWFjLXNuaS1zcG9vZmVyLW5hdGl2ZS10dW4ta2V5ISE")
                runtimeReady = true
            }
        }
    }
}

internal enum class FailedLayer { CARRIER, EXIT, DNS, XRAY, HEALTHY }

internal fun failedDirectLayer(nativeOk: Boolean, exitOk: Boolean?, xrayOk: Boolean, dnsOk: Boolean?): FailedLayer =
    when {
        xrayOk && dnsOk == true -> FailedLayer.HEALTHY
        xrayOk && dnsOk == false -> FailedLayer.DNS
        !nativeOk && exitOk != true -> FailedLayer.CARRIER
        exitOk == false -> FailedLayer.EXIT
        else -> FailedLayer.XRAY
    }

internal suspend fun verifyDirectStartup(
    start: suspend (excludedCarrierIp: String?) -> DirectConnectionCoordinator.ProbeResult,
    selectedCarrier: () -> String?,
    prepareRetry: suspend (failedCarrierIp: String, failureDetail: String) -> Unit,
) {
    val first = start(null)
    if (first.ok) return

    val failedCarrier = selectedCarrier()
        ?: error("TIP Direct DNS or HTTPS check failed (${first.detail})")
    prepareRetry(failedCarrier, first.detail)
    currentCoroutineContext().ensureActive()
    val alternate = start(failedCarrier)
    check(alternate.ok) { "TIP Direct DNS or HTTPS check failed on the alternate route (${alternate.detail})" }
}
