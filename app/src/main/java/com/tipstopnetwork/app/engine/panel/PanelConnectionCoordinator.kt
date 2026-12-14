package com.tipstopnetwork.app.engine.panel

import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.tipstopnetwork.app.engine.auto.AutoProbeOutcome
import com.tipstopnetwork.app.core.AppFiles
import com.tipstopnetwork.app.engine.scanner.EngineScanReport
import com.tipstopnetwork.app.engine.scanner.EngineScanStore
import com.tipstopnetwork.app.engine.bpb.BlockLists
import com.tipstopnetwork.app.engine.bpb.ChainProxy
import com.tipstopnetwork.app.engine.bpb.BpbSettingsStore
import com.tipstopnetwork.app.engine.bpb.UdpNoiseMaker
import com.tipstopnetwork.app.engine.tor.TorTunRelayConfig
import com.tipstopnetwork.app.logging.AppLogRepository
import com.tipstopnetwork.app.logging.LogSource
import com.tipstopnetwork.app.mci.DomesticDirect
import com.tipstopnetwork.app.mci.GeoAssets
import com.tipstopnetwork.app.settings.AdvancedSettingsData
import com.tipstopnetwork.app.settings.CONNECTION_MODE_PROXY
import com.tipstopnetwork.app.settings.NetworkGuardStore
import com.tipstopnetwork.app.profiles.CountryMetadata
import com.tipstopnetwork.app.settings.TunBackend
import com.tipstopnetwork.app.vpn.ExitIpInfoRepository
import com.tipstopnetwork.app.vpn.LivePing
import com.tipstopnetwork.app.vpn.SocksTunRelay
import com.tipstopnetwork.app.vpn.TunStats
import com.tipstopnetwork.app.vpn.VpnPauseStore
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * TIP Panel coordinator: the bundled Xray core as a loopback SOCKS5 with the
 * selected panel config (VLESS/Trojan/VMess/SS/WireGuard-WARP) as outbound,
 * TUN -> relay -> SOCKS like Geph. Configs come from a BPB-style
 * panel subscription (see [PanelSubscriptionParser]); inspired by BPB-VPN
 * (bia-pain-bache/BPB-VPN, GPL-3.0; original Kotlin here).
 *
 * Connected is published only after a real request passes through the SOCKS
 * path (and, in TUN mode, after the relay is up) — the app's real-traffic
 * rule — and the verified exit IP/country is logged like Geph's.
 *
 * Pause/whitelist reload the Xray config and restart the process on the same
 * SOCKS port while the TUN relay stays up (Direct's reload pattern).
 */
internal class PanelConnectionCoordinator(private val service: VpnService) {
    private val app = service.applicationContext
    private val tunRelay = SocksTunRelay()
    private val opMutex = Mutex()
    @Volatile private var tun: ParcelFileDescriptor? = null
    @Volatile private var process: Process? = null
    @Volatile private var session: Session? = null
    @Volatile private var lastConfig: String = ""
    private val recentLog = ArrayDeque<String>()


    private data class Session(val socksPort: Int, val proxyMode: Boolean, val config: PanelConfig)

    fun socksPort(): Int = session?.socksPort ?: 0

    fun isRunning(): Boolean {
        val s = session ?: return false
        return process?.let { isAlive(it) } == true && (s.proxyMode || tunRelay.isRunning())
    }

    fun tunStats(): TunStats = runCatching { tunRelay.stats() }.getOrDefault(TunStats.ZERO)

    fun activeLabel(): String = session?.let { "${it.config.protocol.badge} · ${it.config.name}" } ?: "panel"

    suspend fun connect(
        settings: AdvancedSettingsData,
        backend: TunBackend,
        lockCountry: String = "",
        establishTun: (AdvancedSettingsData) -> ParcelFileDescriptor?,
    ) = withContext(Dispatchers.IO) {
        opMutex.withLock {
            stopLocked()
            val s = settings.validated()
            val proxyMode = s.connectionMode == CONNECTION_MODE_PROXY
            val started = SystemClock.elapsedRealtime()
            val lock = lockCountry.trim().uppercase()
            val candidates = try {
                candidateConfigs(lock)
            } catch (error: Throwable) {
                publish(
                    PanelPhase.FAILED,
                    error.message.orEmpty().take(160),
                    startedAt = started,
                )
                throw error
            }
            var config = candidates.first()
            // fix368: visible config scan at connect, honest counts.
            EngineScanStore.begin("panel", candidates.size, "panel-configs")
            publish(PanelPhase.STARTING, "در حال راه‌اندازی پنل…", startedAt = started, config = config)
            try {
                coroutineContext.ensureActive()
                // Under a country lock, configs whose name hints the locked
                // country go first and the real exit is verified through
                // the SOCKS port; a wrong-country config is torn down and
                // the next candidate tried (bounded), never kept.
                var latency: Long? = null
                var lastFailure: Throwable? = null
                var scanChecked = 0
                for (candidate in candidates) {
                    config = candidate
                    scanChecked += 1
                    try {
                        val ping = startCoreAndVerify(
                            s,
                            candidate,
                            nativeNoiseBurst = true,
                            publishStatus = true,
                        )
                        if (lock.isNotEmpty()) {
                            val country = verifiedExitCountry(s.socksPort)
                            if (country != lock) {
                                AppLogRepository.warning(
                                    LogSource.SERVICE,
                                    "[PANEL] config \"${candidate.name}\" exit " +
                                        "country=${country.ifBlank { "unknown" }} " +
                                        "does not match lock $lock",
                                )
                                stopProcess()
                                continue
                            }
                        }
                        latency = ping
                        EngineScanStore.report(
                            EngineScanReport(
                                "panel", candidates.size, scanChecked, 1,
                                selected = candidate.name, source = "panel-configs",
                                detail = "${ping}ms real-traffic verified",
                            ),
                        )
                        break
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        lastFailure = error
                        stopProcess()
                        EngineScanStore.report(
                            EngineScanReport(
                                "panel", candidates.size, scanChecked, 0,
                                source = "panel-configs",
                                detail = "rejected ${candidate.name}",
                                running = scanChecked < candidates.size,
                            ),
                        )
                        // fix368: no-lock used to throw on the first config;
                        // scan the bounded candidate list like the lock path.
                        if (scanChecked >= candidates.size) throw error
                    }
                }
                val verifiedLatency = latency ?: throw (lastFailure
                    ?: IllegalStateException(
                        "No panel config exits in locked country $lock",
                    ))
                coroutineContext.ensureActive()
                val live = Session(s.socksPort, proxyMode, config)
                if (!proxyMode) startTun(s, backend, live, establishTun)
                session = live
                PanelStatusStore.socksPort = live.socksPort
                publish(
                    PanelPhase.CONNECTED,
                    "وصل شد · پنل · ${config.name}",
                    latencyMs = verifiedLatency,
                    startedAt = started,
                    config = config,
                )
                AppLogRepository.success(
                    LogSource.SERVICE,
                    "[PANEL] connected ${config.protocol.wireName} \"${config.name}\" ${verifiedLatency}ms in " +
                        "${SystemClock.elapsedRealtime() - started}ms proxy=$proxyMode",
                )
                verifyExitAsync(live)
            } catch (cancelled: CancellationException) {
                stopLocked()
                PanelStatusStore.reset()
                throw cancelled
            } catch (error: Throwable) {
                stopLocked()
                publish(
                    PanelPhase.FAILED,
                    error.message.orEmpty().ifBlank { "TIP Panel connect failed" }.take(160),
                    startedAt = started,
                )
                throw error
            }
        }
    }

    /**
     * Auto-race probe: SOCKS-only start (no TUN, no native noise burst — the
     * finalmask UDP noise is still in the config), one real ping, clean stop.
     * Never touches a live session.
     */
    suspend fun probe(
        settings: AdvancedSettingsData,
        timeoutMs: Long,
        lockCountry: String = "",
    ): AutoProbeOutcome? = withContext(Dispatchers.IO) {
        if (session != null) return@withContext null
        opMutex.withLock {
            if (session != null) return@withLock null
            try {
                val s = settings.validated()
                val lock = lockCountry.trim().uppercase()
                val candidates = runCatching { candidateConfigs(lock) }
                    .getOrNull() ?: return@withLock null
                var outcome: AutoProbeOutcome? = null
                for (candidate in candidates) {
                    try {
                        val latency = startCoreAndVerify(
                            s,
                            candidate,
                            nativeNoiseBurst = false,
                            publishStatus = false,
                        )
                        if (latency !in 1..timeoutMs) {
                            stopProcess()
                            continue
                        }
                        if (lock.isEmpty()) {
                            outcome = AutoProbeOutcome(latency)
                            break
                        }
                        val country = verifiedExitCountry(s.socksPort)
                        if (country == lock) {
                            outcome = AutoProbeOutcome(latency, country)
                            break
                        }
                        AppLogRepository.warning(
                            LogSource.SERVICE,
                            "[PANEL] probe config \"${candidate.name}\" exit " +
                                "country=${country.ifBlank { "unknown" }} " +
                                "does not match lock $lock",
                        )
                        stopProcess()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        // Scan the bounded candidate list in the probe too.
                        stopProcess()
                    }
                }
                outcome
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null
            } finally {
                stopLocked()
                PanelStatusStore.reset()
            }
        }
    }

    /** One real request through the session SOCKS port. */
    suspend fun healthy(): Boolean = withContext(Dispatchers.IO) {
        val port = socksPort().takeIf { it > 0 } ?: return@withContext false
        process?.let { isAlive(it) } == true &&
            LivePing.measure("127.0.0.1", port, 8_000) != null
    }

    /**
     * Pause/resume and whitelist changes: rewrite the config (the builder reads
     * the current pause flag + whitelist) and restart Xray on the same port.
     * The TUN relay is untouched. On failure the previous config is restored.
     */
    suspend fun reload(settings: AdvancedSettingsData) = withContext(Dispatchers.IO) {
        opMutex.withLock {
            val live = session ?: return@withLock
            val previous = lastConfig
            try {
                writeConfig(settings.validated(), live.config)
                stopProcess()
                startProcess()
                awaitSocks(live.socksPort)
                AppLogRepository.info(
                    LogSource.SERVICE,
                    "[PANEL] config reloaded pause=${VpnPauseStore.isPaused()}",
                )
            } catch (error: Throwable) {
                AppLogRepository.warning(
                    LogSource.SERVICE,
                    "[PANEL] reload failed; restoring previous config",
                    error,
                )
                runCatching {
                    AppFiles.writeText(AppFiles.file(app, CONFIG_FILE), previous)
                    lastConfig = previous
                    stopProcess()
                    startProcess()
                    awaitSocks(live.socksPort)
                }
                throw error
            }
        }
    }

    fun stop() {
        session = null
        PanelStatusStore.socksPort = 0
        stopLocked()
    }

    // ── internals ────────────────────────────────────────────────────────────

    /** Starts Xray SOCKS-only and proves real traffic; returns the ping in ms. */
    private suspend fun startCoreAndVerify(
        s: AdvancedSettingsData,
        config: PanelConfig,
        nativeNoiseBurst: Boolean,
        publishStatus: Boolean,
    ): Long {
        GeoAssets.ensure(app)
        val iranDirect = NetworkGuardStore.get(app).snapshot().iranDirect
        DomesticDirect.ensure(app)
        DomesticDirect.applyEnabled(iranDirect)
        val bpb = BpbSettingsStore.get(app).snapshot()
        if (nativeNoiseBurst && bpb.udpNoiseEnabled &&
            config.protocol == PanelProtocol.WIREGUARD && IPV4.matches(config.serverHost)
        ) {
            // Native UDP noise burst toward the WARP endpoint before the
            // handshake (the per-flow noise is the finalmask in the config).
            // Bounded + failure-swallowing by design.
            UdpNoiseMaker.sendBurst(bpb, config.serverHost, config.serverPort) { socket ->
                service.protect(socket)
            }
        }
        writeConfig(s, config)
        startProcess()
        awaitSocks(s.socksPort)
        coroutineContext.ensureActive()
        if (publishStatus) publish(PanelPhase.VERIFYING, "در حال بررسی ترافیک واقعی…")
        return LivePing.measure(s.socksAddress, s.socksPort, PROBE_MS)
            ?: LivePing.measure(s.socksAddress, s.socksPort, PROBE_MS)
            ?: throw IllegalStateException("no answer through panel config \"${config.name}\"")
    }

    private fun selectedConfig(): PanelConfig =
        PanelStore.get(app).snapshot().selectedConfig
            ?: throw IllegalStateException(
                "No panel config yet — add your panel subscription in TIP Panel settings",
            )

    /**
     * Configs to try, in order. Without a lock: selected first, then
     * the rest (bounded scan). With a lock: configs whose name hints the
     * locked country (flag, ISO code or country name) first, then the
     * selected config, then the rest — bounded so a big subscription
     * cannot stall the race; the verified exit decides, not the name.
     */
    private fun candidateConfigs(lock: String): List<PanelConfig> {
        val state = PanelStore.get(app).snapshot()
        val selected = state.selectedConfig
            ?: throw IllegalStateException(
                "No panel config yet — add your panel subscription in TIP Panel settings",
            )
        // Selected first, then the rest (bounded): a dead selected
        // config no longer fails the whole connect unscanned.
        if (lock.isEmpty()) return (listOf(selected) + state.configs)
            .distinctBy { it.id }
            .take(MAX_LOCK_CANDIDATES)
        val hinted = state.configs.filter { nameHintsCountry(it.name, lock) }
        return (hinted + listOf(selected) + state.configs)
            .distinctBy { it.id }
            .take(MAX_LOCK_CANDIDATES)
    }

    private fun nameHintsCountry(name: String, lock: String): Boolean {
        val meta = CountryMetadata.resolve(lock, null)
        val flag = meta.flagEmoji
        if (flag != null && name.contains(flag)) return true
        val upper = name.uppercase()
        if (upper.contains(lock)) return true
        val countryName = meta.countryName
        return countryName.isNotBlank() &&
            upper.contains(countryName.uppercase())
    }

    /** Real exit country through [socksPort]; "" when unverifiable. */
    private fun verifiedExitCountry(socksPort: Int): String =
        ExitIpInfoRepository.get(app).lookupViaBlocking(socksPort)
            ?.countryCode?.trim()?.uppercase().orEmpty()

    private fun writeConfig(s: AdvancedSettingsData, panelConfig: PanelConfig) {
        BlockLists.refresh(app)
        ChainProxy.refresh(app)
        val iranDirect = NetworkGuardStore.get(app).snapshot().iranDirect
        val config = PanelXrayConfig.build(
            config = panelConfig,
            advanced = s,
            iranDirect = iranDirect,
            paused = VpnPauseStore.isPaused(),
            bpbSettings = BpbSettingsStore.get(app).snapshot(),
        )
        AppFiles.writeText(AppFiles.file(app, CONFIG_FILE), config)
        lastConfig = config
    }

    private fun startTun(
        s: AdvancedSettingsData,
        backend: TunBackend,
        live: Session,
        establishTun: (AdvancedSettingsData) -> ParcelFileDescriptor?,
    ) {
        val mtu = TorTunRelayConfig.relayMtu(appMtu = s.tunMtu)
        val descriptor = checkNotNull(establishTun(s.copy(tunMtu = mtu))) {
            "Android could not establish the VPN interface"
        }
        tun = descriptor
        try {
            tunRelay.start(
                service, backend, descriptor,
                SocksTunRelay.Config(live.socksPort, mtu, udp = true, fakeDns = TorTunRelayConfig.MAP_DNS),
            ) {
                "panel/hev.yml" to TorTunRelayConfig.yaml(
                    mtu = mtu,
                    socksPort = live.socksPort,
                    tunIpv4 = s.tunAddress,
                    blockUdp = false,
                    bigBuffers = s.bigBuffers,
                )
            }
        } catch (error: Throwable) {
            tun = null
            runCatching { descriptor.close() }
            throw error
        }
    }

    /** Ground-truth exit check through the SOCKS path (Geph's pattern). */
    private fun verifyExitAsync(live: Session) {
        kotlin.concurrent.thread(isDaemon = true, name = "panel-exit-verify") {
            val verified = ExitIpInfoRepository.get(app).lookupViaBlocking(live.socksPort)
                ?: return@thread
            AppLogRepository.info(
                LogSource.SERVICE,
                "[PANEL] verified exit ip=${verified.ipAddress} " +
                    "country=${verified.countryCode} provider=${verified.provider} config=\"${live.config.name}\"",
            )
            if (session === live) {
                PanelStatusStore.update {
                    it.copy(
                        exitIp = verified.ipAddress,
                        countryCode = verified.countryCode.trim().uppercase(),
                    )
                }
            }
        }
    }

    private fun startProcess() {
        val binary = File(app.applicationInfo.nativeLibraryDir, "libxray.so")
        check(binary.isFile) { "Xray binary missing" }
        val config = AppFiles.file(app, CONFIG_FILE)
        val assetDir = GeoAssets.ensure(app)
        val p = ProcessBuilder(binary.absolutePath, "run", "-config", config.absolutePath)
            .directory(config.parentFile ?: assetDir)
            .redirectErrorStream(true)
            .also { pb ->
                // geosite:/geoip: rules resolve against XRAY_LOCATION_ASSET;
                // GeoAssets.ensure() extracted the dat files into filesDir.
                // Without this the core looks next to libxray.so and dies.
                pb.environment()["XRAY_LOCATION_ASSET"] = assetDir.absolutePath
            }
            .start()
        process = p
        Thread {
            runCatching {
                p.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        synchronized(recentLog) {
                            recentLog.addLast(line)
                            while (recentLog.size > 20) recentLog.removeFirst()
                        }
                        AppLogRepository.debug(LogSource.XRAY, "[PANEL] $line")
                    }
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun awaitSocks(port: Int) {
        val deadline = SystemClock.elapsedRealtime() + SOCKS_WAIT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            val p = process ?: throw IllegalStateException("Panel core not started")
            if (!isAlive(p)) {
                val tail = synchronized(recentLog) { recentLog.lastOrNull().orEmpty() }
                throw IllegalStateException(
                    "Xray exited during Panel startup" +
                        if (tail.isNotBlank()) ": ${tail.take(160)}" else "",
                )
            }
            val ready = runCatching {
                Socket().use { socket ->
                    socket.soTimeout = 500
                    socket.connect(InetSocketAddress("127.0.0.1", port), 500)
                    socket.getOutputStream().write(byteArrayOf(5, 1, 0))
                    socket.getOutputStream().flush()
                    val input = socket.getInputStream()
                    input.read() == 5 && input.read() == 0
                }
            }.getOrDefault(false)
            if (ready) return
            Thread.sleep(100)
        }
        throw IllegalStateException("Panel SOCKS did not come up on $port")
    }

    private fun stopLocked() {
        runCatching { tunRelay.stop() }
        tun?.let { runCatching { it.close() } }
        tun = null
        stopProcess()
    }

    private fun stopProcess() {
        val p = process ?: return
        process = null
        runCatching { p.destroy() }
        waitFor(p, 1_500L)
        if (isAlive(p)) {
            if (android.os.Build.VERSION.SDK_INT >= 26) runCatching { p.destroyForcibly() }
            else runCatching { p.destroy() }
            waitFor(p, 1_000L)
        }
    }

    private fun waitFor(p: Process, timeoutMs: Long) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (isAlive(p) && System.currentTimeMillis() < deadline) {
            runCatching { Thread.sleep(25) }
        }
    }

    private fun isAlive(p: Process): Boolean = try {
        p.exitValue()
        false
    } catch (_: IllegalThreadStateException) {
        true
    }

    private fun publish(
        phase: PanelPhase,
        detail: String,
        latencyMs: Long? = null,
        startedAt: Long? = null,
        config: PanelConfig? = null,
    ) {
        PanelStatusStore.update {
            it.copy(
                phase = phase,
                detail = detail,
                latencyMs = latencyMs ?: it.latencyMs,
                startedAt = startedAt ?: it.startedAt,
                configName = config?.name ?: it.configName,
                protocolBadge = config?.protocol?.badge ?: it.protocolBadge,
            )
        }
    }

    companion object {
        private const val CONFIG_FILE = "xray-panel.json"
        /** Bounded config tries under a country lock. */
        private const val MAX_LOCK_CANDIDATES = 4
        private const val PROBE_MS = 10_000
        private const val SOCKS_WAIT_MS = 5_000L
        private val IPV4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")
    }
}
