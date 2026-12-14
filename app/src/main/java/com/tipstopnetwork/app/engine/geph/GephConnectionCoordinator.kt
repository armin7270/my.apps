package com.tipstopnetwork.app.engine.geph

import android.net.VpnService
import com.tipstopnetwork.app.core.AppFiles
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.tipstopnetwork.app.engine.auto.AutoProbeOutcome
import com.tipstopnetwork.app.engine.scanner.EngineScanReport
import com.tipstopnetwork.app.engine.scanner.EngineScanStore
import com.tipstopnetwork.app.engine.tor.TorTunRelayConfig
import com.tipstopnetwork.app.engine.wireguard.WgProbe
import com.tipstopnetwork.app.logging.AppLogRepository
import com.tipstopnetwork.app.logging.LogSource
import com.tipstopnetwork.app.mci.DomesticDirect
import com.tipstopnetwork.app.mci.DomesticSocksSplit
import com.tipstopnetwork.app.settings.AdvancedSettingsData
import com.tipstopnetwork.app.settings.CONNECTION_MODE_PROXY
import com.tipstopnetwork.app.settings.NetworkGuardStore
import com.tipstopnetwork.app.settings.TunBackend
import com.tipstopnetwork.app.vpn.ExitIpInfoRepository
import com.tipstopnetwork.app.vpn.LivePing
import com.tipstopnetwork.app.vpn.SocksTunRelay
import com.tipstopnetwork.app.vpn.TunStats
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Geph engine: geph5-client as a loopback SOCKS5, TUN -> hev/zeptun -> SOCKS (the relay Firefox
 * VPN and Windscribe use). One tunnel only: Geph is never chained behind WARP or another engine.
 *
 * Speed:
 *  - «automatic» asks for the country with the lowest MEASURED latency for this account (every
 *    connect and the «measure» button record it), falling back to Geph's own `auto`;
 *  - `allow_direct`: a direct connection to the exit races the bridges (Geph keeps several
 *    sessions and bridges in parallel itself);
 *  - relay MTU 1500, big TCP buffers;
 *  - Iranian sites (.ir and the app's Iran list) leave directly through the app's Iran split when
 *    «Iranian sites direct» is on, so they never cross the tunnel.
 */
internal class GephConnectionCoordinator(private val service: VpnService) {
    private val app = service.applicationContext
    private val tunRelay = SocksTunRelay()
    private val opMutex = Mutex()
    @Volatile private var tun: ParcelFileDescriptor? = null
    @Volatile private var process: GephProcess? = null
    @Volatile private var control: GephControl? = null
    @Volatile private var session: Session? = null

    private data class Session(val enginePort: Int, val frontPort: Int, val proxyMode: Boolean, val split: Boolean, val country: String)

    /** The port the device traffic enters (the Iran split in front of Geph, or Geph itself). */
    fun socksPort(): Int = session?.frontPort ?: 0

    fun isRunning(): Boolean {
        val s = session ?: return false
        return process?.isAlive == true && (s.proxyMode || tunRelay.isRunning())
    }

    /** Pause rides the Iran split's direct-only mode, so it needs the split in front. */
    fun supportsPause(): Boolean = session?.split == true

    fun tunStats(): TunStats = runCatching { tunRelay.stats() }.getOrDefault(TunStats.ZERO)

    fun activeLabel(): String = session?.country?.ifBlank { "auto" }.orEmpty()

    suspend fun connect(
        settings: AdvancedSettingsData,
        backend: TunBackend,
        establishTun: (AdvancedSettingsData) -> ParcelFileDescriptor?,
        lockCountry: String = "",
    ) = withContext(Dispatchers.IO) {
        opMutex.withLock {
            stopLocked()
            if (!GephEngine.available(app)) throw GephMissingException()
            val cred = GephAccount.credential(app) ?: run {
                publish(GephPhase.ACCOUNT, "ساخت حساب رایگان Geph (فقط بار اول، حدود یک دقیقه)")
                GephAccount.registerFree(app, { p ->
                    GephStatusStore.update { it.copy(phase = GephPhase.ACCOUNT, progress = (p * 100).toInt()) }
                }, { false }).getOrThrow()
            }
            val store = GephStore.get(app)
            val prefs = store.snapshot()
            val proxyMode = settings.connectionMode == CONNECTION_MODE_PROXY
            val attempts = plan(prefs, store, lockCountry)
            if (attempts.isEmpty()) {
                publish(GephPhase.FAILED, "Geph برای کشور قفل‌شده خروجی نداره")
                throw IllegalStateException(
                    "Geph has no usable exit in locked country ${lockCountry.uppercase()}",
                )
            }
            // fix368: visible exit scan, honest counts per attempt.
            EngineScanStore.begin("geph", attempts.size, "geph-exits")
            var scanChecked = 0
            var lastError: Throwable? = null
            for (exit in attempts) {
                scanChecked += 1
                coroutineContext.ensureActive()
                val label = exit.country ?: "auto"
                publish(GephPhase.CONNECTING, "اتصال به Geph · ${if (exit.isAuto) "خودکار" else label}")
                val enginePort = WgProbe.freePort()
                val started = SystemClock.elapsedRealtime()
                val result = runCatching {
                    startEngine(cred, exit, enginePort, prefs.allowDirect)
                    val info = awaitSession(CONNECT_BUDGET_MS) ?: throw IllegalStateException(
                        if (process?.isAlive == true) "Geph did not open a session in time" else "Geph exited",
                    )
                    val latency = LivePing.measure("127.0.0.1", enginePort, PROBE_MS)
                        ?: LivePing.measure("127.0.0.1", enginePort, PROBE_MS)
                        ?: throw IllegalStateException("no answer through Geph")
                    info to latency
                }
                val ok = result.getOrNull()
                if (ok != null) {
                    val (info, latency) = ok
                    val country = info.sessions.firstOrNull()?.country.orEmpty()
                    if (country.isNotEmpty()) store.recordPing(country, true, latency)
                    val split = runCatching { NetworkGuardStore.get(app).snapshot().iranDirect }.getOrDefault(false)
                    val front = when {
                        proxyMode -> settings.socksPort
                        split -> WgProbe.freePort()
                        else -> enginePort
                    }
                    if (split || proxyMode) {
                        DomesticDirect.ensure(app)
                        DomesticDirect.applyEnabled(split)
                        check(DomesticSocksSplit.start(front, enginePort)) { "Iran split failed on $front -> $enginePort" }
                    }
                    val s = Session(enginePort, front, proxyMode, split || proxyMode, country)
                    if (!proxyMode) startTun(settings, backend, s, establishTun)
                    session = s
                    GephStatusStore.socksPort = front
                    GephEngine.liveControl = control
                    EngineScanStore.report(
                        EngineScanReport(
                            "geph", attempts.size, scanChecked, 1,
                            selected = country.ifBlank { label }, source = "geph-exits",
                            detail = "${latency}ms real-traffic verified",
                        ),
                    )
                    publish(GephPhase.CONNECTED, "وصل شد · Geph · ${country.ifBlank { "auto" }}", country, latency)
                    AppLogRepository.success(
                        LogSource.SERVICE,
                        "[GEPH] connected exit=$country ${latency}ms in ${SystemClock.elapsedRealtime() - started}ms split=${s.split}",
                    )
                    // Ground-truth check: look up the real exit IP through the tunnel and compare
                    // it with the country the user picked. Third-party IP sites have mis-geolocated
                    // Geph's Google-hosted exits before (an NL exit shown as "Iran"), so the app
                    // verifies for itself and shows the verified country if they disagree.
                    val selectedCountry = exit.country?.uppercase()
                    kotlin.concurrent.thread(isDaemon = true, name = "geph-exit-verify") {
                        val verified = ExitIpInfoRepository.get(app).lookupViaBlocking(front) ?: return@thread
                        val vc = verified.countryCode.trim().uppercase()
                        AppLogRepository.info(
                            LogSource.SERVICE,
                            "[GEPH] verified exit ip=${verified.ipAddress} country=$vc provider=${verified.provider} selected=${selectedCountry ?: "auto"}",
                        )
                        if (vc.isNotEmpty() && session === s) {
                            if (selectedCountry != null && vc != selectedCountry) {
                                GephStatusStore.update {
                                    it.copy(
                                        countryCode = vc,
                                        detail = "وصل شد · Geph · خروجی واقعی: $vc (انتخاب شما: $selectedCountry)",
                                    )
                                }
                            } else {
                                GephStatusStore.update { it.copy(countryCode = vc) }
                            }
                        }
                    }
                    return@withLock
                }
                EngineScanStore.report(
                    EngineScanReport(
                        "geph", attempts.size, scanChecked, 0,
                        source = "geph-exits", detail = "rejected $label",
                        running = scanChecked < attempts.size,
                    ),
                )
                lastError = result.exceptionOrNull()
                AppLogRepository.warning(LogSource.SERVICE, "[GEPH] $label failed: ${lastError?.message.orEmpty().take(160)}")
                exit.country?.let { store.recordPing(it, false, null) }
                stopEngine()
            }
            publish(GephPhase.FAILED, "Geph وصل نشد")
            throw lastError ?: IllegalStateException("Geph did not connect")
        }
    }

    /**
     * The exits to try, in order. A country the user picked is tried alone.
     * An Auto country lock overrides the picker: only that country is
     * tried, and when the known exit list says this account cannot use it
     * (Plus-only or absent) the plan is empty so the caller fails/skips
     * honestly instead of connecting somewhere else.
     */
    private fun plan(
        prefs: GephSettings,
        store: GephStore,
        lockCountry: String = "",
    ): List<GephExitChoice> {
        val lock = lockCountry.trim().uppercase()
        if (lock.isNotEmpty()) {
            val exits = store.exits.value
            if (exits.isNotEmpty()) {
                val level = GephAccount.level(app)
                val country = GephExits.countries(exits, null).firstOrNull { it.code == lock }
                if (country == null || !country.usable(level)) {
                    AppLogRepository.warning(
                        LogSource.SERVICE,
                        "[GEPH] country lock $lock unavailable for this account " +
                            if (country == null) "(no exit listed)" else "(Plus-only)",
                    )
                    return emptyList()
                }
            }
            return listOf(GephExitChoice(lock))
        }
        if (prefs.countryCode.isNotEmpty()) return listOf(GephExitChoice(prefs.countryCode, prefs.city.ifBlank { null }))
        val level = GephAccount.level(app)
        val exits = store.exits.value
        val allowed = if (exits.isEmpty()) null else GephExits.countries(exits, level).map { it.code }.toSet()
        val fastest = GephExits.fastestMeasured(store.pings.value, allowed)
        return listOfNotNull(fastest?.let { GephExitChoice(it) }, GephExitChoice.AUTO)
    }

    private fun startEngine(cred: GephCredential, exit: GephExitChoice, port: Int, allowDirect: Boolean) {
        val socket = GephEngine.socketPath(app, "ctl")
        File(socket).delete()
        val run = GephRun(
            credential = cred,
            exit = exit,
            dryRun = false,
            controlSocket = socket,
            cacheFile = GephEngine.cacheFile(app, cred).absolutePath,
            socks5 = "127.0.0.1:$port",
            allowDirect = allowDirect,
        )
        val cfg = File(GephEngine.dir(app), "config.json")
        AppFiles.writeText(cfg, GephConfig.build(run).toString())
        process = GephProcess.start(app, "main", cfg, GephEngine.dir(app), onLine = { GephEngine.log(it) }, onExit = { code ->
            if (session != null) AppLogRepository.warning(LogSource.SERVICE, "[GEPH] engine exited ($code)")
        })
        control = GephControl(socket)
    }

    /** Waits until the engine has a session to its exit; null on timeout or exit. */
    private suspend fun awaitSession(budgetMs: Long): GephConnInfo? {
        val c = control ?: return null
        val deadline = SystemClock.elapsedRealtime() + budgetMs
        while (SystemClock.elapsedRealtime() < deadline) {
            coroutineContext.ensureActive()
            if (process?.isAlive != true) return null
            val info = runCatching { c.connInfo(3_000) }.getOrNull()
            if (info?.connected == true) return info
            kotlinx.coroutines.delay(400)
        }
        return null
    }

    private fun startTun(
        settings: AdvancedSettingsData,
        backend: TunBackend,
        s: Session,
        establishTun: (AdvancedSettingsData) -> ParcelFileDescriptor?,
    ) {
        val mtu = RELAY_MTU
        val descriptor = checkNotNull(establishTun(settings.copy(tunMtu = mtu))) { "Android could not establish the VPN interface" }
        tun = descriptor
        try {
            // The Iran split is CONNECT-only, so with it UDP is refused at once and QUIC apps
            // fall back to TCP; without it Geph's SOCKS carries UDP itself.
            val udp = !s.split
            tunRelay.start(
                service, backend, descriptor,
                SocksTunRelay.Config(s.frontPort, mtu, udp = udp, fakeDns = TorTunRelayConfig.MAP_DNS),
            ) {
                "geph/hev.yml" to TorTunRelayConfig.yaml(
                    mtu = mtu,
                    socksPort = s.frontPort,
                    tunIpv4 = settings.tunAddress,
                    blockUdp = !udp,
                    bigBuffers = true,
                )
            }
        } catch (error: Throwable) {
            tun = null
            runCatching { descriptor.close() }
            throw error
        }
    }

    /**
     * Auto-race probe: start the engine SOCKS-only (no TUN, no Iran split),
     * measure one real ping through it, then stop it cleanly. Returns the
     * ping in ms, or null when Geph could not come up within [timeoutMs].
     * Never registers an account (that takes a minute) and never touches a
     * live session — the race only runs before any connect.
     */
    suspend fun probe(timeoutMs: Long, lockCountry: String = ""): AutoProbeOutcome? =
        withContext(Dispatchers.IO) {
            if (session != null) {
                AppLogRepository.info(LogSource.SERVICE, "[GEPH] probe skipped: session already active")
                return@withContext null
            }
            if (!GephEngine.available(app)) {
                AppLogRepository.warning(LogSource.SERVICE, "[GEPH] probe failed: engine binary unavailable")
                return@withContext null
            }
            val cred = GephAccount.credential(app) ?: run {
                AppLogRepository.warning(LogSource.SERVICE, "[GEPH] probe failed: no account credential yet")
                return@withContext null
            }
            opMutex.withLock {
                if (session != null) return@withLock null
                val prefs = GephStore.get(app).snapshot()
                val lock = lockCountry.trim().uppercase()
                // With a lock, an empty plan means unavailable/Plus-only:
                // skip the probe instead of measuring a wrong country.
                val exit = if (lock.isNotEmpty()) {
                    plan(prefs, GephStore.get(app), lock).firstOrNull() ?: run {
                        AppLogRepository.warning(
                            LogSource.SERVICE,
                            "[GEPH] probe failed: no free exit plan for lock $lock (unavailable or Plus-only)",
                        )
                        return@withLock null
                    }
                } else {
                    plan(prefs, GephStore.get(app)).firstOrNull() ?: GephExitChoice.AUTO
                }
                val enginePort = WgProbe.freePort()
                try {
                    startEngine(cred, exit, enginePort, prefs.allowDirect)
                    val info = awaitSession(timeoutMs) ?: run {
                        AppLogRepository.warning(LogSource.SERVICE, "[GEPH] probe failed: session not up in ${timeoutMs}ms")
                        return@withLock null
                    }
                    val ping = LivePing.measure("127.0.0.1", enginePort, PROBE_MS) ?: run {
                        AppLogRepository.warning(LogSource.SERVICE, "[GEPH] probe failed: no real traffic through SOCKS")
                        return@withLock null
                    }
                    // The broker-reported session country is the ground
                    // truth for Geph (IP sites mis-geolocate its exits);
                    // a lock mismatch fails the probe.
                    val country = info.sessions.firstOrNull()?.country
                        ?.trim()?.uppercase().orEmpty()
                    if (lock.isNotEmpty() && country != lock) {
                        AppLogRepository.warning(
                            LogSource.SERVICE,
                            "[GEPH] probe exit country=$country does not match lock $lock",
                        )
                        return@withLock null
                    }
                    AutoProbeOutcome(ping, country.ifEmpty { null })
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    AppLogRepository.warning(
                        LogSource.SERVICE,
                        "[GEPH] probe failed: ${error::class.java.simpleName} ${error.message.orEmpty().take(160)}",
                    )
                    null
                } finally {
                    stopEngine()
                }
            }
        }

    /** One real request through the tunnel's entry port. */
    suspend fun healthy(): Boolean = withContext(Dispatchers.IO) {
        val port = socksPort().takeIf { it > 0 } ?: return@withContext false
        process?.isAlive == true && LivePing.measure("127.0.0.1", port, 8_000) != null
    }

    fun stop() {
        session?.let { if (it.split) runCatching { DomesticSocksSplit.stop() } }
        session = null
        GephStatusStore.socksPort = 0
        stopLocked()
    }

    private fun stopLocked() {
        runCatching { tunRelay.stop() }
        tun?.let { runCatching { it.close() } }
        tun = null
        stopEngine()
    }

    private fun stopEngine() {
        if (GephEngine.liveControl === control) GephEngine.liveControl = null
        val p = process
        process = null
        val c = control
        control = null
        p?.stop(c)
    }

    private fun publish(phase: GephPhase, detail: String, country: String? = null, latency: Long? = null) {
        GephStatusStore.update {
            it.copy(phase = phase, detail = detail, countryCode = country ?: it.countryCode, latencyMs = latency ?: it.latencyMs)
        }
    }

    companion object {
        /** A cold start (route, auth, token) on a filtered line can take a minute. */
        const val CONNECT_BUDGET_MS = 75_000L
        private const val PROBE_MS = 10_000
        const val RELAY_MTU = 1500
    }
}
