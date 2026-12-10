package com.tipstopnetwork.app.engine.serverless

import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.os.SystemClock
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
 * TIP Serverless coordinator: the bundled Xray core as a loopback SOCKS5 with
 * a freedom/direct outbound (TLS fragment + UDP noise), TUN -> relay -> SOCKS
 * like Geph/Tor. Equivalent of BPB-VPN's Serverless Packet mode
 * (bia-pain-bache/BPB-VPN, GPL-3.0; original Kotlin here).
 *
 * Honest semantics: there is no server, so the exit IP is the user's own IP.
 * This bypasses DPI/SNI filtering only; IP-blocked services stay blocked.
 * Connected is published only after a real request passes through the SOCKS
 * path (and, in TUN mode, after the relay is up) — the app's real-traffic rule.
 *
 * Pause/whitelist reload the Xray config and restart the process on the same
 * SOCKS port while the TUN relay stays up (Direct's reload pattern), so UDP
 * keeps flowing through Xray instead of a CONNECT-only split.
 */
internal class ServerlessConnectionCoordinator(private val service: VpnService) {
    private val app = service.applicationContext
    private val tunRelay = SocksTunRelay()
    private val opMutex = Mutex()
    @Volatile private var tun: ParcelFileDescriptor? = null
    @Volatile private var process: Process? = null
    @Volatile private var session: Session? = null
    @Volatile private var lastConfig: String = ""
    private val recentLog = ArrayDeque<String>()

    private data class Session(val socksPort: Int, val proxyMode: Boolean)

    fun socksPort(): Int = session?.socksPort ?: 0

    fun isRunning(): Boolean {
        val s = session ?: return false
        return process?.let { isAlive(it) } == true && (s.proxyMode || tunRelay.isRunning())
    }

    fun tunStats(): TunStats = runCatching { tunRelay.stats() }.getOrDefault(TunStats.ZERO)

    fun activeLabel(): String =
        if (ServerlessSettingsStore.get(app).snapshot().mode == ServerlessMode.DNS) {
            "dns · own IP"
        } else {
            "direct · own IP"
        }

    suspend fun connect(
        settings: AdvancedSettingsData,
        backend: TunBackend,
        establishTun: (AdvancedSettingsData) -> ParcelFileDescriptor?,
    ) = withContext(Dispatchers.IO) {
        opMutex.withLock {
            stopLocked()
            val s = settings.validated()
            val proxyMode = s.connectionMode == CONNECTION_MODE_PROXY
            val started = SystemClock.elapsedRealtime()
            publish(ServerlessPhase.STARTING, "در حال راه‌اندازی سرورلس…", startedAt = started)
            try {
                coroutineContext.ensureActive()
                val latency = startCoreAndVerify(s, nativeNoiseBurst = true, publishStatus = true)
                coroutineContext.ensureActive()
                val live = Session(s.socksPort, proxyMode)
                if (!proxyMode) startTun(s, backend, live, establishTun)
                session = live
                ServerlessStatusStore.socksPort = live.socksPort
                publish(
                    ServerlessPhase.CONNECTED,
                    "وصل شد · سرورلس · بدون سرور، با IP خودتان",
                    latencyMs = latency,
                    startedAt = started,
                )
                AppLogRepository.success(
                    LogSource.SERVICE,
                    "[SERVERLESS] connected direct/own-IP ${latency}ms in " +
                        "${SystemClock.elapsedRealtime() - started}ms proxy=$proxyMode",
                )
                verifyExitAsync(live)
            } catch (cancelled: CancellationException) {
                stopLocked()
                ServerlessStatusStore.reset()
                throw cancelled
            } catch (error: Throwable) {
                stopLocked()
                // signalStop() during disconnect unblocks the verify ping as
                // a plain failure; don't flash FAILED over a user disconnect.
                coroutineContext.ensureActive()
                publish(
                    ServerlessPhase.FAILED,
                    error.message.orEmpty().ifBlank { "Serverless connect failed" }.take(160),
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
    suspend fun probe(settings: AdvancedSettingsData, timeoutMs: Long): Long? =
        withContext(Dispatchers.IO) {
            if (session != null) return@withContext null
            opMutex.withLock {
                if (session != null) return@withLock null
                try {
                    val latency = startCoreAndVerify(settings.validated(), nativeNoiseBurst = false, publishStatus = false)
                    latency.takeIf { it in 1..timeoutMs }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    null
                } finally {
                    stopLocked()
                    ServerlessStatusStore.reset()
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
                writeConfig(settings.validated())
                stopProcess()
                startProcess()
                awaitSocks(live.socksPort)
                AppLogRepository.info(
                    LogSource.SERVICE,
                    "[SERVERLESS] config reloaded pause=${VpnPauseStore.isPaused()}",
                )
            } catch (error: Throwable) {
                AppLogRepository.warning(
                    LogSource.SERVICE,
                    "[SERVERLESS] reload failed; restoring previous config",
                    error,
                )
                runCatching {
                    File(app.filesDir, CONFIG_FILE).writeText(previous)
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
        ServerlessStatusStore.socksPort = 0
        stopLocked()
    }

    /**
     * Non-blocking stop signal for the service disconnect path (PoW's
     * signalStop pattern): kill the Xray process right away so a connect
     * worker blocked in LivePing's socket reads (up to 2×4 targets × 10s,
     * not cancellable) unblocks with EOF/refused instead of holding the
     * disconnect join past its 5s hard timeout. Full teardown still runs
     * through [stop]/stopLocked on the worker.
     */
    fun signalStop() {
        val p = process ?: return
        process = null
        runCatching { p.destroy() }
        Thread {
            waitFor(p, 1_500L)
            if (isAlive(p)) {
                if (android.os.Build.VERSION.SDK_INT >= 26) runCatching { p.destroyForcibly() }
                else runCatching { p.destroy() }
            }
        }.apply { isDaemon = true }.start()
    }

    // ── internals ────────────────────────────────────────────────────────────

    /** Starts Xray SOCKS-only and proves real traffic; returns the ping in ms. */
    private suspend fun startCoreAndVerify(
        s: AdvancedSettingsData,
        nativeNoiseBurst: Boolean,
        publishStatus: Boolean,
    ): Long {
        GeoAssets.ensure(app)
        val iranDirect = NetworkGuardStore.get(app).snapshot().iranDirect
        DomesticDirect.ensure(app)
        DomesticDirect.applyEnabled(iranDirect)
        val serverless = ServerlessSettingsStore.get(app).snapshot()
        if (nativeNoiseBurst && serverless.mode == ServerlessMode.PACKET &&
            serverless.udpNoiseEnabled
        ) {
            // No server endpoint exists to noise toward; the burst goes to the
            // configured native DNS address on the QUIC port as line noise
            // before the first real flow. The per-flow UDP noise is the
            // finalmask in the config. Bounded + failure-swallowing by design.
            val target = s.nativeDns.trim().takeIf { IPV4.matches(it) } ?: "1.1.1.1"
            UdpNoiseMaker.sendBurst(serverless.toBpbSettings(), target, 443) { socket ->
                service.protect(socket)
            }
        }
        writeConfig(s)
        startProcess()
        awaitSocks(s.socksPort)
        coroutineContext.ensureActive()
        if (publishStatus) publish(ServerlessPhase.VERIFYING, "در حال بررسی ترافیک واقعی…")
        return LivePing.measure(s.socksAddress, s.socksPort, PROBE_MS)
            ?: LivePing.measure(s.socksAddress, s.socksPort, PROBE_MS)
            ?: throw IllegalStateException("no answer through Serverless")
    }

    private fun writeConfig(s: AdvancedSettingsData) {
        BlockLists.refresh(app)
        ChainProxy.refresh(app)
        val serverless = ServerlessSettingsStore.get(app).snapshot()
        // Both modes resolve via the encrypted-DNS plan; Packet previously
        // dialed plain DoH through the fragment outbound and DPI killed it.
        // Host-only label for custom DoH; never the full URL.
        AppLogRepository.info(
            LogSource.SERVICE,
            "[SERVERLESS] mode=${serverless.mode.stored} " +
                "dns=${if (serverless.dnsFakeSni) "fake-sni" else "plain-doh"} " +
                "resolver=${ServerlessDns.plan(serverless, s.ipv4Only).resolverLabel}",
        )
        val iranDirect = NetworkGuardStore.get(app).snapshot().iranDirect
        val config = ServerlessXrayConfig.build(
            serverless = ServerlessSettingsStore.get(app).snapshot(),
            advanced = s,
            iranDirect = iranDirect,
            paused = VpnPauseStore.isPaused(),
            sanctionSettings = BpbSettingsStore.get(app).snapshot(),
        )
        File(app.filesDir, CONFIG_FILE).writeText(config)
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
                "serverless/hev.yml" to TorTunRelayConfig.yaml(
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
        kotlin.concurrent.thread(isDaemon = true, name = "serverless-exit-verify") {
            val verified = ExitIpInfoRepository.get(app).lookupViaBlocking(live.socksPort)
                ?: return@thread
            AppLogRepository.info(
                LogSource.SERVICE,
                "[SERVERLESS] verified exit ip=${verified.ipAddress} " +
                    "country=${verified.countryCode} provider=${verified.provider} (own IP expected)",
            )
            if (session === live) {
                ServerlessStatusStore.update {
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
        val config = File(app.filesDir, CONFIG_FILE)
        val p = ProcessBuilder(binary.absolutePath, "run", "-config", config.absolutePath)
            .directory(app.filesDir)
            .redirectErrorStream(true)
            .also { pb ->
                // geosite:/geoip: rules resolve against XRAY_LOCATION_ASSET;
                // GeoAssets.ensure() extracted the dat files into filesDir.
                // Without this the core looks next to libxray.so and dies.
                pb.environment()["XRAY_LOCATION_ASSET"] = app.filesDir.absolutePath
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
                        AppLogRepository.debug(LogSource.XRAY, "[SERVERLESS] $line")
                    }
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun awaitSocks(port: Int) {
        val deadline = SystemClock.elapsedRealtime() + SOCKS_WAIT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            val p = process ?: throw IllegalStateException("Serverless core not started")
            if (!isAlive(p)) {
                val tail = synchronized(recentLog) { recentLog.lastOrNull().orEmpty() }
                throw IllegalStateException(
                    "Xray exited during Serverless startup" +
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
        throw IllegalStateException("Serverless SOCKS did not come up on $port")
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
        phase: ServerlessPhase,
        detail: String,
        latencyMs: Long? = null,
        startedAt: Long? = null,
    ) {
        ServerlessStatusStore.update {
            it.copy(
                phase = phase,
                detail = detail,
                latencyMs = latencyMs ?: it.latencyMs,
                startedAt = startedAt ?: it.startedAt,
            )
        }
    }

    companion object {
        private const val CONFIG_FILE = "xray-serverless.json"
        private const val PROBE_MS = 10_000
        private const val SOCKS_WAIT_MS = 5_000L
        private val IPV4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")
    }
}
