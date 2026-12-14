package com.tipstopnetwork.app.vpn

import android.app.Notification
import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.net.VpnService
import android.os.SystemClock
import android.system.OsConstants
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.tipstopnetwork.app.R
import com.tipstopnetwork.app.ui.CountryFlagResources
import com.tipstopnetwork.app.core.ConnectionState
import com.tipstopnetwork.app.core.ConnectionStateStore
import com.tipstopnetwork.app.core.AppFiles
import com.tipstopnetwork.app.engine.EngineMode
import com.tipstopnetwork.app.engine.EngineModeStore
import com.tipstopnetwork.app.engine.auto.AutoCountryLockException
import com.tipstopnetwork.app.engine.auto.AutoLockCountries
import com.tipstopnetwork.app.engine.pow.PowRegions
import com.tipstopnetwork.app.engine.scanner.EngineScanReport
import com.tipstopnetwork.app.engine.scanner.EngineScanStore
import com.tipstopnetwork.app.engine.auto.AutoLastConnection
import com.tipstopnetwork.app.engine.auto.AutoModeStore
import com.tipstopnetwork.app.engine.auto.AutoProbeOutcome
import com.tipstopnetwork.app.engine.auto.AutoRaceStore
import com.tipstopnetwork.app.engine.bpb.BpbSettingsStore
import com.tipstopnetwork.app.engine.bpb.UdpNoiseMaker
import com.tipstopnetwork.app.engine.direct.DirectConnectionCoordinator
import com.tipstopnetwork.app.engine.geph.GephConnectionCoordinator
import com.tipstopnetwork.app.engine.geph.GephMissingException
import com.tipstopnetwork.app.engine.geph.GephPhase
import com.tipstopnetwork.app.engine.geph.GephStatusStore
import com.tipstopnetwork.app.engine.geph.GephStore
import com.tipstopnetwork.app.engine.panel.PanelConnectionCoordinator
import com.tipstopnetwork.app.engine.panel.PanelPhase
import com.tipstopnetwork.app.engine.panel.PanelStatusStore
import com.tipstopnetwork.app.engine.panel.PanelStore
import com.tipstopnetwork.app.engine.ssh.SshConnectionCoordinator
import com.tipstopnetwork.app.engine.ssh.SshPhase
import com.tipstopnetwork.app.engine.ssh.SshSettingsStore
import com.tipstopnetwork.app.engine.ssh.SshStatusStore
import com.tipstopnetwork.app.engine.direct.DirectEngineStore
import com.tipstopnetwork.app.engine.direct.DirectPhase
import com.tipstopnetwork.app.engine.direct.DirectStatusStore
import com.tipstopnetwork.app.engine.tor.TorConnectionCoordinator
import com.tipstopnetwork.app.engine.tor.TorDaemon
import com.tipstopnetwork.app.engine.tor.TorEngineStore
import com.tipstopnetwork.app.engine.tor.TorPhase
import com.tipstopnetwork.app.engine.tor.TorTunRelayConfig
import com.tipstopnetwork.app.engine.tor.TorStatusStore
import com.tipstopnetwork.app.engine.pow.PowConnectionCoordinator
import com.tipstopnetwork.app.engine.pow.PowLiveExit
import com.tipstopnetwork.app.engine.pow.PowSocksConnectOnly
import com.tipstopnetwork.app.engine.pow.PowEngineStore
import com.tipstopnetwork.app.engine.pow.PowPhase
import com.tipstopnetwork.app.engine.pow.PowStatusStore
import com.tipstopnetwork.app.engine.pow.PowCoreConfig
import com.tipstopnetwork.app.engine.pow.PowTun2Socks
import com.tipstopnetwork.app.engine.pow.PowTunRelayConfig
import com.tipstopnetwork.app.location.GpsSpoofRuntime
import com.tipstopnetwork.app.location.GpsSpoofTarget
import com.tipstopnetwork.app.logging.AppLogRepository
import com.tipstopnetwork.app.logging.LogSource
import com.tipstopnetwork.app.mci.MciConfig
import com.tipstopnetwork.app.mci.DomesticSocksSplit
import com.tipstopnetwork.app.mci.MciEdge
import com.tipstopnetwork.app.mci.MciXrayCore
import com.tipstopnetwork.app.auto.AutoBootstrapStore
import com.tipstopnetwork.app.auto.AutoConfigBootstrapper
import com.tipstopnetwork.app.auto.AutoRankedEntry
import com.tipstopnetwork.app.auto.AutoStage
import com.tipstopnetwork.app.auto.AutoStageState
import com.tipstopnetwork.app.profiles.CountryMetadata
import com.tipstopnetwork.app.profiles.DirectCompatProfileParser
import com.tipstopnetwork.app.profiles.ProfileCountryRepository
import com.tipstopnetwork.app.profiles.ProfileEndpoint
import com.tipstopnetwork.app.profiles.ProfileStore
import com.tipstopnetwork.app.profiles.ProfileUriParser
import com.tipstopnetwork.app.profiles.ProxyProfile
import com.tipstopnetwork.app.profiles.RouteTransferMeasurementMode
import com.tipstopnetwork.app.profiles.RouteTransferProbe
import com.tipstopnetwork.app.settings.AdvancedSettingsData
import com.tipstopnetwork.app.settings.AdvancedSettingsStore
import com.tipstopnetwork.app.settings.BatterySettingsStore
import com.tipstopnetwork.app.settings.TunBackend
import com.tipstopnetwork.app.settings.TunBackendStore
import com.tipstopnetwork.app.settings.NetworkGuardStore
import com.tipstopnetwork.app.settings.CONNECTION_MODE_PROXY
import com.tipstopnetwork.app.settings.CONNECTION_MODE_TUNNEL
import com.tipstopnetwork.app.ui.MainActivity
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

class UacVpnService : VpnService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleMutex = Mutex()
    private val generation = AtomicLong(0L)
    private val runtimeHealthSuccesses = AtomicLong(0L)
    private val batterySettings by lazy { BatterySettingsStore.get(this) }
    private val autoBootstrapper by lazy { AutoConfigBootstrapper(applicationContext) }
    /** The Patterniha link Auto is connected with, so a health failure can be charged to it. */
    @Volatile private var activeAutoUri: String? = null
    @Volatile private var connectJob: Job? = null
    @Volatile private var healthJob: Job? = null
    @Volatile private var statsJob: Job? = null
    /** Live traffic line of the ongoing notification; see [startNotificationTraffic]. */
    @Volatile private var lastNotifiedCountry: String? = null
    @Volatile private var notificationTrafficJob: Job? = null
    @Volatile private var notificationTrafficToken = -1L
    @Volatile private var notificationTrafficLive = false
    private val notificationTrafficLock = Any()
    private val notificationTrafficMeter = NotificationTrafficMeter()
    @Volatile private var latencyJob: Job? = null
    @Volatile private var adaptiveLearningJob: Job? = null
    @Volatile private var networkWatchJob: Job? = null
    @Volatile private var routeProbeJob: Job? = null
    @Volatile private var activeRouteProbeId: String? = null
    @Volatile private var activeRouteProbeStartId: Int? = null
    @Volatile private var resourcesActive = false
    @Volatile private var activeEdge: MciEdge? = null
    @Volatile private var activeCandidate: AdaptiveCandidate? = null
    @Volatile private var activeFingerprint: NetworkFingerprint? = null
    @Volatile private var activeSignature: String? = null
    @Volatile private var activeConnectionMode = CONNECTION_MODE_TUNNEL
    @Volatile private var sessionTunBackend = TunBackend.HEV
    @Volatile private var activeEngine = EngineMode.XRAY_CF
    @Volatile private var aiRoutePlan: com.tipstopnetwork.app.ai.AiRoutePlan? = null
    @Volatile private var aiRouteJob: Job? = null
    @Volatile private var killSwitchFd: ParcelFileDescriptor? = null
    @Volatile private var autoReconnectAttempts = 0
    @Volatile private var autoReconnectJob: Job? = null
    @Volatile private var disconnectJob: Job? = null
    @Volatile private var disconnectInFlight = false
    @Volatile private var reconnectAfterDisconnect = false
    @Volatile private var closeTasksAfterDisconnect = false
    private val finishedStopToken = AtomicLong(-1L)
    private val aiRouteController by lazy { com.tipstopnetwork.app.ai.AiRouteController(this) }

    private lateinit var nativeTunEngine: XrayNativeTunEngine
    private lateinit var proxyCore: MciXrayCore
    private lateinit var connectivityProbe: VpnConnectivityProbe
    private lateinit var tunConnectivityProbe: VpnConnectivityProbe
    private lateinit var dnsProbe: SocksDnsProbe
    private lateinit var adaptiveProbe: AdaptiveConnectionProbe
    private lateinit var adaptiveProfileStore: AdaptiveProfileStore
    private lateinit var connectEdgePoolStore: ConnectEdgePoolStore
    private lateinit var adaptivePlanner: AdaptiveCandidatePlanner
    private lateinit var fingerprintResolver: NetworkFingerprintResolver
    private lateinit var advancedSettingsStore: AdvancedSettingsStore
    private lateinit var profileStore: ProfileStore
    private lateinit var latencyTester: com.tipstopnetwork.app.profiles.ProfileLatencyTester
    private lateinit var engineModeStore: EngineModeStore
    private lateinit var torEngineStore: TorEngineStore
    private lateinit var torCoordinator: TorConnectionCoordinator
    private lateinit var powEngineStore: PowEngineStore
    private lateinit var powCoordinator: PowConnectionCoordinator
    private lateinit var directCoordinator: DirectConnectionCoordinator
    private lateinit var gephCoordinator: GephConnectionCoordinator
    private lateinit var panelCoordinator: PanelConnectionCoordinator
    @Volatile private var panelHealthFailures = 0
    private lateinit var sshCoordinator: SshConnectionCoordinator
    @Volatile private var sshHealthFailures = 0
    @Volatile private var gephHealthFailures = 0
    private lateinit var networkGuardStore: NetworkGuardStore

    override fun onCreate() {
        super.onCreate()
        AppFiles.selfHeal(this)
        AppLogRepository.info(LogSource.SERVICE, "Connection service created")
        GpsSpoofRuntime.attach(this)
        createNotificationChannel()
        nativeTunEngine = XrayNativeTunEngine(this)
        proxyCore = MciXrayCore(this)
        connectivityProbe = VpnConnectivityProbe(::activeProbeStats)
        tunConnectivityProbe = VpnConnectivityProbe(::activeStats)
        dnsProbe = SocksDnsProbe()
        adaptiveProbe = AdaptiveConnectionProbe(connectivityProbe, tunConnectivityProbe, dnsProbe)
        adaptiveProfileStore = AdaptiveProfileStore(this)
        connectEdgePoolStore = ConnectEdgePoolStore(this)
        adaptivePlanner = AdaptiveCandidatePlanner(adaptiveProfileStore, connectEdgePoolStore)
        fingerprintResolver = NetworkFingerprintResolver(this)
        advancedSettingsStore = AdvancedSettingsStore(this)
        profileStore = ProfileStore(this)
        latencyTester = com.tipstopnetwork.app.profiles.ProfileLatencyTester(this)
        engineModeStore = EngineModeStore.get(this)
        torEngineStore = TorEngineStore.get(this)
        torCoordinator = TorConnectionCoordinator(
            service = this,
            daemon = TorDaemon(this),
            engineStore = torEngineStore,
            fingerprintResolver = fingerprintResolver,
        )
        powEngineStore = PowEngineStore.get(this)
        powCoordinator = PowConnectionCoordinator(this)
        powCoordinator.notificationSink = { connected ->
            runCatching { updateNotification(connected) }
        }
        directCoordinator = DirectConnectionCoordinator(this)
        gephCoordinator = GephConnectionCoordinator(this)
        panelCoordinator = PanelConnectionCoordinator(this)
        sshCoordinator = SshConnectionCoordinator(this)
        networkGuardStore = NetworkGuardStore.get(this)
        androidx.core.content.ContextCompat.registerReceiver(
            this,
            screenOnReceiver,
            android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_ON),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        TunPacketFilter.applyFlags(networkGuardStore.snapshot())
        serviceScope.launch {
            networkGuardStore.settings.collect { flags ->
                TunPacketFilter.applyFlags(flags)
            }
        }
        MonthlyTrafficStore.get(this)
        AutoConnectCoordinator.ensureWatching(this)
        serviceScope.launch {
            combine(
                ExitIpInfoRepository.get(this@UacVpnService).state,
                PowStatusStore.status,
                ConnectionStateStore.state,
            ) { _, _, connection ->
                if (connection == ConnectionState.CONNECTED) connectedCountry()?.countryCode else null
            }
                .distinctUntilChanged()
                .collect { code ->
                    if (ConnectionStateStore.state.value != ConnectionState.CONNECTED) {
                        lastNotifiedCountry = null
                        return@collect
                    }
                    if (code == lastNotifiedCountry) return@collect
                    lastNotifiedCountry = code
                    updateNotification(true)
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        AppFiles.selfHeal(this)
        when (intent?.action) {
            ACTION_PAUSE_TOGGLE -> requestPauseToggle()
            ACTION_DISCONNECT -> requestDisconnect()
            ACTION_CLOSE -> requestDisconnect(closeAppTasks = true)
            ACTION_SWITCH_PROFILE -> requestSwitchProfile()
            ACTION_APPLY_TOR_EXIT -> requestApplyTorExit()
            ACTION_APPLY_POW_EXIT -> requestApplyPowExit()
            ACTION_APPLY_DIRECT_EXIT -> requestApplyDirectExit()
            ACTION_REFRESH_LATENCY -> requestLatencyRefresh()
            ACTION_ROUTE_MTU_PROBE -> requestRouteMtuProbe(intent.getStringExtra(EXTRA_ROUTE_PROBE_ID), startId)
            ACTION_CANCEL_ROUTE_MTU_PROBE -> cancelRouteMtuProbe(intent.getStringExtra(EXTRA_ROUTE_PROBE_ID), startId)
            ACTION_APPLY_NETWORK_GUARD -> applyNetworkGuard()
            ACTION_APPLY_DIRECT_WHITELIST -> requestApplyDirectWhitelist()
            ACTION_CONNECT, null -> requestConnect()
        }
        val guard = networkGuardStore.snapshot()
        return if (
            NetworkGuardPolicy.stayAliveOnSwipe(ConnectionStateStore.state.value) ||
            guard.killSwitch ||
            guard.autoConnect
        ) {
            Service.START_STICKY
        } else {
            Service.START_NOT_STICKY
        }
    }
    
    override fun onBind(intent: Intent?): IBinder? = super.onBind(intent)

    override fun onRevoke() {
        requestDisconnect()
        super.onRevoke()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (NetworkGuardPolicy.stayAliveOnSwipe(ConnectionStateStore.state.value)) {
            AppLogRepository.info(LogSource.SERVICE, "App task removed; keeping the connection")
            super.onTaskRemoved(rootIntent)
            return
        }
        AppLogRepository.info(LogSource.SERVICE, "App task removed; closing because the connection is idle")
        requestDisconnect()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        AppLogRepository.info(LogSource.SERVICE, "Connection service stopping")
        ConnectRescueStore.hide()
        generation.incrementAndGet()
        connectJob?.cancel()
        healthJob?.cancel()
        statsJob?.cancel()
        latencyJob?.cancel()
        adaptiveLearningJob?.cancel()
        networkWatchJob?.cancel()
        autoReconnectJob?.cancel()
        val interruptedRouteProbeId = activeRouteProbeId
        routeProbeJob?.cancel()
        runCatching { unregisterReceiver(screenOnReceiver) }
        stopNotificationTraffic(resetCounters = true)
        serviceScope.cancel()
        if (ConnectionStateStore.state.value != ConnectionState.ERROR) {
            ConnectionStateStore.markDisconnected()
        }
        Thread({
            runBlocking {
                runCatching { cleanupRoute() }
            }
        }, "uac-vpn-teardown").start()
        interruptedRouteProbeId?.let {
            RouteMtuProbeCoordinator.unregisterCancellation(it)
            RouteMtuProbeCoordinator.fail(it, CancellationException("VPN service stopped"))
        }
        activeRouteProbeId = null
        activeRouteProbeStartId = null
        routeProbeJob = null
        super.onDestroy()
    }

    private fun requestRouteMtuProbe(requestId: String?, startId: Int) {
        val id = requestId?.takeIf(String::isNotBlank)
        val request = id?.let(RouteMtuProbeCoordinator::request)
        if (id == null || request == null) {
            if (routeProbeJob?.isActive == true) {
                activeRouteProbeStartId = startId
            } else if (!resourcesActive && connectJob?.isActive != true) {
                finishIdleForegroundStart(startId)
            }
            return
        }
        if (resourcesActive || connectJob?.isActive == true) {
            RouteMtuProbeCoordinator.fail(id, RouteProbeBusyException("VPN service is already busy"))
            return
        }
        if (routeProbeJob?.isActive == true) {
            activeRouteProbeStartId = startId
            RouteMtuProbeCoordinator.fail(id, RouteProbeBusyException("VPN service is already busy"))
            return
        }
        if (ConnectionStateStore.state.value !in setOf(ConnectionState.DISCONNECTED, ConnectionState.ERROR)) {
            finishIdleForegroundStart(startId)
            RouteMtuProbeCoordinator.fail(id, RouteProbeBusyException("Disconnect before native MTU validation"))
            return
        }
        activeConnectionMode = CONNECTION_MODE_TUNNEL
        try {
            startForegroundNotification(connected = false)
        } catch (error: Throwable) {
            RouteMtuProbeCoordinator.fail(id, error)
            stopSelfResult(startId)
            return
        }
        activeRouteProbeId = id
        activeRouteProbeStartId = startId
        val job = serviceScope.launch(start = CoroutineStart.LAZY) {
            var completedResult: RouteNativeMtuProbeResult? = null
            var completionError: Throwable? = null
            try {
                completedResult = lifecycleMutex.withLock { performRouteMtuProbe(request) }
            } catch (cancelled: CancellationException) {
                completionError = cancelled
            } catch (error: Throwable) {
                AppLogRepository.warning(LogSource.TUN, "Native Route Speed MTU probe failed", error)
                completionError = error
            } finally {
                val runningJob = coroutineContext[Job]
                withContext(NonCancellable) {
                    lifecycleMutex.withLock {
                        if (activeRouteProbeId == id) runCatching { nativeTunEngine.stop() }
                    }
                    val stopStartId = activeRouteProbeStartId ?: startId
                    if (activeRouteProbeId == id) {
                        activeRouteProbeId = null
                        activeRouteProbeStartId = null
                    }
                    if (routeProbeJob === runningJob) routeProbeJob = null
                    RouteMtuProbeCoordinator.unregisterCancellation(id)
                    val stopped = stopSelfResult(stopStartId)
                    if (stopped && connectJob?.isActive != true && !resourcesActive) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                    }
                    when (val error = completionError) {
                        is CancellationException -> RouteMtuProbeCoordinator.cancel(id)
                        null -> RouteMtuProbeCoordinator.complete(id, checkNotNull(completedResult))
                        else -> RouteMtuProbeCoordinator.fail(id, error)
                    }
                }
            }
        }
        routeProbeJob = job
        RouteMtuProbeCoordinator.registerCancellation(id) { job.cancel() }
        job.start()
    }

    private suspend fun performRouteMtuProbe(
        request: RouteNativeMtuProbeRequest,
    ): RouteNativeMtuProbeResult {
        val underlyingNetwork = checkNotNull(request.underlyingNetwork) {
            "Native MTU validation has no underlying network"
        }
        val currentNetwork = fingerprintResolver.captureAdaptiveContext()
        check(
            currentNetwork.fingerprint.exactStorageKey() == request.expectedNetworkKey &&
                currentNetwork.network?.networkHandle == underlyingNetwork.networkHandle,
        ) {
            "Network changed before native MTU validation"
        }
        val connectivityManager = getSystemService(ConnectivityManager::class.java)
        check(connectivityManager.getNetworkCapabilities(underlyingNetwork) != null) {
            "Underlying network disappeared before native MTU validation"
        }
        val existingVpnNetworks = vpnNetworks(connectivityManager).toSet()
        val candidate = request.candidate
        val settings = candidate.settings.copy(connectionMode = CONNECTION_MODE_TUNNEL).validated()
        nativeTunEngine.start(
            edge = candidate.edge,
            settings = settings,
            profile = request.profile,
            runtimeOptions = candidate.runtimeOptions.copy(quietLogging = true),
            backend = TunBackendStore(this).selected(),
        ) { establishRouteProbeTun(settings, underlyingNetwork) }
        val vpnNetwork = awaitRouteProbeNetwork(connectivityManager, existingVpnNetworks)
        delay(ROUTE_MTU_PROBE_WARMUP_MS)
        val before = nativeTunEngine.stats()
        val dns = dnsProbe.verifyOnNetwork(settings, vpnNetwork)
        val http = tunConnectivityProbe.verifyTunCandidate(vpnNetwork)
        val transfer = RouteTransferProbe().measure(
            measurementMode = RouteTransferMeasurementMode.NATIVE_TUN,
            network = vpnNetwork,
            config = request.transferConfig,
        )
        var after = nativeTunEngine.stats()
        repeat(2) {
            if (after.txBytes <= before.txBytes || after.rxBytes <= before.rxBytes) {
                delay(ROUTE_STATS_SETTLE_MS)
                after = nativeTunEngine.stats()
            }
        }
        val txDelta = (after.txBytes - before.txBytes).coerceAtLeast(0L)
        val rxDelta = (after.rxBytes - before.rxBytes).coerceAtLeast(0L)
        val transferAccepted = transfer.success
        val networkAfterProbe = fingerprintResolver.captureAdaptiveContext()
        val networkStable = networkAfterProbe.fingerprint.exactStorageKey() == request.expectedNetworkKey &&
            networkAfterProbe.network?.networkHandle == underlyingNetwork.networkHandle &&
            connectivityManager.getNetworkCapabilities(underlyingNetwork) != null
        val accepted = http.success && dns.success && transferAccepted && txDelta > 0L && rxDelta > 0L && networkStable
        val detail = buildString {
            append("nativeMtu=${settings.tunMtu}")
            append(" http=${http.succeededTargets}/${http.attemptedTargets}")
            append(" dns=${dns.answerCount}@${dns.latencyMs ?: -1}ms")
            append(" upload=${transfer.uploadBytes}@${transfer.uploadKbps}Kbps")
            append(" download=${transfer.downloadBytes}@${transfer.downloadKbps}Kbps")
            append(" txDelta=$txDelta rxDelta=$rxDelta networkStable=$networkStable accepted=$accepted")
            transfer.endpointFailure?.let { append(" endpoint=${it.kind}:${it.statusCode}") }
            transfer.candidateFailure?.let { append(" failure=[$it]") }
        }
        AppLogRepository.info(LogSource.TUN, "Route Speed native result candidate=${candidate.id} $detail")
        return RouteNativeMtuProbeResult(
            accepted = accepted,
            transfer = transfer,
            httpSucceeded = http.succeededTargets,
            httpAttempted = http.attemptedTargets,
            httpDetail = http.detail,
            dnsSucceeded = dns.success,
            dnsLatencyMs = dns.latencyMs.takeIf { dns.success },
            dnsAnswers = dns.answerCount,
            txDelta = txDelta,
            rxDelta = rxDelta,
            detail = detail,
        )
    }

    private fun establishRouteProbeTun(
        settings: AdvancedSettingsData,
        underlyingNetwork: Network,
    ): android.os.ParcelFileDescriptor? {
        return Builder()
            .setSession("UAC Route MTU Probe")
            .setBlocking(false)
            .setMtu(settings.tunMtu)
            .addAddress(settings.tunAddress, 32)
            .routeAroundPrivateLan(settings.tunRoute)
            .addDnsServer(settings.nativeDns)
            .addDisallowedApplication(packageName)
            .apply {
                setUnderlyingNetworks(arrayOf(underlyingNetwork))
                if (settings.ipv4Only) allowFamily(OsConstants.AF_INET)
            }
            .establish()
    }

    private suspend fun awaitRouteProbeNetwork(
        connectivityManager: ConnectivityManager,
        existingVpnNetworks: Set<Network>,
    ): Network {
        val deadline = SystemClock.elapsedRealtime() + ROUTE_VPN_NETWORK_TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            val available = vpnNetworks(connectivityManager)
            available.firstOrNull { it !in existingVpnNetworks }?.let { return it }
            delay(ROUTE_VPN_NETWORK_POLL_MS)
        }
        error("Android did not expose a new Route MTU VPN network")
    }

    private fun vpnNetworks(connectivityManager: ConnectivityManager): List<Network> =
        connectivityManager.allNetworks.filter { network ->
            connectivityManager.getNetworkCapabilities(network)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }

    private fun finishIdleForegroundStart(startId: Int) {
        val foregroundStarted = runCatching { startForegroundNotification(connected = false) }.isSuccess
        val stopped = stopSelfResult(startId)
        if (foregroundStarted && stopped) stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun cancelRouteMtuProbe(requestId: String?, startId: Int) {
        val id = requestId
        if (id == null || activeRouteProbeId != id) {
            if (!resourcesActive && connectJob?.isActive != true && routeProbeJob?.isActive != true) {
                stopSelfResult(startId)
            }
            return
        }
        activeRouteProbeStartId = startId
        routeProbeJob?.cancel()
    }

    private fun requestConnect() {
        VpnPauseStore.clear()
        PowSocksConnectOnly.setTrafficPaused(false)
        DomesticSocksSplit.setTrafficPaused(false)
        activeRouteProbeId?.let {
            routeProbeJob?.cancel()
        }
        if (disconnectInFlight) {
            // Connect pressed while a stop is still unwinding: run it as soon as the stop
            // finishes (normally or via the hard timeout) instead of silently dropping it.
            reconnectAfterDisconnect = true
            runCatching { startForegroundNotification(connected = false) }
            AppLogRepository.info(LogSource.SERVICE, "Connect queued until the current disconnect finishes")
            return
        }
        if (resourcesActive || connectJob?.isActive == true) return
        val settings = advancedSettingsStore.snapshot()
        activeConnectionMode = settings.connectionMode
        activeEngine = engineModeStore.snapshot()
        val autoMode = AutoModeStore.get(this).snapshot()
        val fallbackEngine = activeEngine
        sessionTunBackend = TunBackendStore(this).selected()
        if (!isProxyMode() && !activeEngine.isDirect) {
            AppLogRepository.info(LogSource.TUN, "[TUN] Selected backend: ${sessionTunBackend.label}")
        }
        ConnectRescueStore.hide()
        NetworkGuardStore.clearUserStopped()
        autoReconnectJob?.cancel()
        AppLogRepository.info(
            LogSource.SERVICE,
            if (autoMode) {
                "Connection requested engine=auto fallback=${fallbackEngine.id} mode=$activeConnectionMode"
            } else {
                "Connection requested engine=${activeEngine.id} mode=$activeConnectionMode"
            },
        )
        if (!autoMode && activeEngine.isXray) {
            profileStore.clearActive()
        }
        ConnectionStateStore.markConnecting()
        try {
            startForegroundNotification(connected = false)
        } catch (error: Throwable) {
            Log.e(TAG, "foreground start failed", error)
            AppLogRepository.error(LogSource.SERVICE, "Foreground service start failed", error)
            ConnectionStateStore.markError()
            stopSelf()
            return
        }

        val token = generation.incrementAndGet()
        val job = serviceScope.launch {
            try {
                lifecycleMutex.withLock {
                    if (autoMode) {
                        connectAutoRace(token, settings, fallbackEngine)
                    } else {
                        connectEngineByMode(activeEngine, token, settings)
                    }
                }
            } catch (_: CancellationException) {
                if (autoMode) AutoRaceStore.reset()
                if (activeEngine.isDirect && token != generation.get()) return@launch
                ConnectRescueStore.hide()
                if (
                    activeEngine.isTor &&
                    ConnectionStateStore.state.value != ConnectionState.CONNECTING
                ) {
                    TorStatusStore.reset()
                }
                if (
                    activeEngine.isPow &&
                    ConnectionStateStore.state.value != ConnectionState.CONNECTING
                ) {
                    PowStatusStore.reset()
                }
                if (activeEngine.isDirect && ConnectionStateStore.state.value != ConnectionState.CONNECTING) {
                    DirectStatusStore.reset()
                }
                if (activeEngine.isGeph && ConnectionStateStore.state.value != ConnectionState.CONNECTING) {
                    GephStatusStore.reset()
                }
                if (activeEngine.isPanel && ConnectionStateStore.state.value != ConnectionState.CONNECTING) {
                    PanelStatusStore.reset()
                }
                if (activeEngine.isSsh && ConnectionStateStore.state.value != ConnectionState.CONNECTING) {
                    SshStatusStore.reset()
                }
            } catch (error: Throwable) {
                if (activeEngine.isDirect && token != generation.get()) return@launch
                ConnectRescueStore.hide()
                // A failed connect must always tell the user why (the upstream build
                // toasts the reason for every engine). Native/linkage failures carry no
                // message at all, so fall back to a plain bilingual explanation instead
                // of leaving a blank FAILED state the user reads as "does not work".
                val toastReason = when {
                    error is AutoCountryLockException -> error.message
                    error is TunBackendStartException -> error.message
                    activeEngine.isGeph && error is GephMissingException ->
                        "هسته‌ی Geph داخل این نسخه نیست. نسخه‌ی کامل را نصب کن."
                    activeEngine.isGeph ->
                        error.message.orEmpty().ifBlank { "اتصال ناموفق بود" }
                    else -> null
                }
                if (!toastReason.isNullOrBlank()) {
                    withContext(Dispatchers.Main) {
                        runCatching {
                            android.widget.Toast.makeText(this@UacVpnService, toastReason, android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                }
                if (activeEngine.isTor) {
                    TorStatusStore.update(TorPhase.FAILED, 0, error.message.orEmpty().ifBlank { "Tor connect failed" })
                }
                if (activeEngine.isPow) {
                    PowStatusStore.update(PowPhase.FAILED, 0, error.message.orEmpty().ifBlank { "UAC PoW connect failed" })
                }
                if (activeEngine.isDirect) {
                    DirectStatusStore.update(DirectPhase.FAILED, 0, error.message.orEmpty().ifBlank { "UAC Direct connect failed" })
                }
                if (activeEngine.isGeph) {
                    val detail = if (error is GephMissingException) {
                        "هسته‌ی Geph داخل این نسخه نیست. نسخه‌ی کامل را نصب کن."
                    } else {
                        error.message.orEmpty().ifBlank { "Geph connect failed" }
                    }
                    GephStatusStore.update { it.copy(phase = GephPhase.FAILED, detail = detail.take(160)) }
                }
                if (activeEngine.isPanel) {
                    val detail = error.message.orEmpty().ifBlank { "TIP Panel connect failed" }
                    PanelStatusStore.update {
                        it.copy(phase = PanelPhase.FAILED, detail = detail.take(160))
                    }
                }
                if (activeEngine.isSsh) {
                    val detail = error.message.orEmpty().ifBlank { "TIP SSH connect failed" }
                    SshStatusStore.update {
                        it.copy(phase = SshPhase.FAILED, detail = detail.take(160))
                    }
                }
                Log.e(TAG, "connection worker failed", error)
                AppLogRepository.error(LogSource.SERVICE, "Connection worker failed", error)
                lifecycleMutex.withLock {
                    failClosedLocked(token)
                }
            }
        }
        connectJob = job
        job.invokeOnCompletion { if (connectJob === job) connectJob = null }
    }

    
    private fun requestPauseToggle() {
        if (ConnectionStateStore.state.value != ConnectionState.CONNECTED || !resourcesActive) {
            AppLogRepository.info(LogSource.SERVICE, "Pause ignored; not connected")
            return
        }
        val nowPaused = VpnPauseStore.toggle()
        AppLogRepository.info(LogSource.SERVICE, if (nowPaused) "Tunnel paused (direct)" else "Tunnel resumed")
        serviceScope.launch {
            runCatching { applyPauseRouting(nowPaused) }
                .onFailure {
                    AppLogRepository.error(LogSource.SERVICE, "Pause apply failed; reverting", it)
                    VpnPauseStore.setPaused(!nowPaused)
                    PowSocksConnectOnly.setTrafficPaused(!nowPaused)
                    DomesticSocksSplit.setTrafficPaused(!nowPaused)
                }
            updateNotification(connected = true)
        }
    }

    /**
     * Apply / lift pause without tearing down the VPN session.
     * PoW/Tor: SOCKS-layer direct. Xray/Direct: reload core config on the same TUN/process.
     */
    private suspend fun applyPauseRouting(paused: Boolean) {
        PowSocksConnectOnly.setTrafficPaused(paused)
        DomesticSocksSplit.setTrafficPaused(paused)
        when {
            activeEngine.isGeph -> {
                // Pause is the Iran split's direct-only mode (the flag was set above).
                check(gephCoordinator.supportsPause()) { "Pause needs «Iranian sites direct» for Geph" }
                AppLogRepository.info(LogSource.SERVICE, "[GEPH] pause=$paused via the Iran split")
            }
            activeEngine.isPow || activeEngine.isTor -> {
                // SOCKS split already honors the flag; live sockets were dropped in setTrafficPaused.
                AppLogRepository.info(
                    LogSource.SERVICE,
                    if (paused) "Pause applied (PoW/Tor SOCKS direct-only)" else "Resume applied (PoW/Tor tunnel restored)",
                )
            }
            activeEngine.isDirect -> {
                val settings = advancedSettingsStore.snapshot()
                if (isProxyMode()) {
                    // Rebuild process config on the same session path.
                    directCoordinator.reloadForPause(settings, proxyMode = true)
                } else {
                    directCoordinator.reloadKeepingTun(settings)
                }
                AppLogRepository.info(
                    LogSource.SERVICE,
                    "Direct config reloaded pause=$paused (default route plain/direct)",
                )
            }
            activeEngine.isPanel -> {
                panelCoordinator.reload(advancedSettingsStore.snapshot())
                AppLogRepository.info(
                    LogSource.SERVICE,
                    "[PANEL] config reloaded pause=$paused (default route plain/direct)",
                )
            }
            activeEngine.isSsh -> {
                // Pause is the Iran split's direct-only mode (flag set above).
                check(sshCoordinator.supportsPause()) { "Pause needs the SSH Iran split" }
                AppLogRepository.info(LogSource.SERVICE, "[SSH] pause=$paused via the Iran split")
            }
            else -> {
                val edge = activeEdge
                val candidate = activeCandidate
                if (edge == null || candidate == null) {
                    // Do not leave the UI in "Paused" with the old proxy config still loaded.
                    error("Pause: missing active edge/candidate while connected")
                }
                val profile = profileStore.activeProfile() ?: profileStore.selectedProfile()
                if (isProxyMode()) {
                    proxyCore.start(
                        edge, candidate.settings, profile, candidate.runtimeOptions,
                        BpbSettingsStore.get(this).snapshot(),
                    )
                } else {
                    nativeTunEngine.reloadKeepingTun(
                        edge,
                        candidate.settings,
                        profile,
                        candidate.runtimeOptions,
                        aiRoute = aiRoutePlan,
                    )
                }
                AppLogRepository.info(
                    LogSource.SERVICE,
                    if (paused) "Xray reloaded: all traffic -> direct (pause)" else "Xray reloaded: tunnel routing restored",
                )
            }
        }
    }

    /** Live-apply manual direct domains without tearing the VPN down. */
    private fun requestApplyDirectWhitelist() {
        if (ConnectionStateStore.state.value != ConnectionState.CONNECTED || !resourcesActive) {
            AppLogRepository.info(LogSource.SERVICE, "Direct whitelist apply skipped; not connected")
            return
        }
        serviceScope.launch {
            runCatching { applyDirectWhitelistRouting() }
                .onFailure {
                    AppLogRepository.error(LogSource.SERVICE, "Direct whitelist apply failed", it)
                }
        }
    }

    /**
     * Rebuild Xray/Direct routing on the same TUN so whitelist adds/removes take effect now.
     * PoW/Tor already read [DirectDomainWhitelist] / DomesticDirect live per CONNECT.
     */
    private suspend fun applyDirectWhitelistRouting() {
        val hosts = com.tipstopnetwork.app.settings.DirectDomainWhitelist.snapshotOrEmpty()
        AppLogRepository.info(
            LogSource.SERVICE,
            "Applying direct whitelist (${hosts.size}): ${hosts.take(8).joinToString()}",
        )
        when {
            activeEngine.isPow || activeEngine.isTor || activeEngine.isGeph || activeEngine.isSsh -> {
                // SOCKS match is live; nothing to rebuild.
                AppLogRepository.info(LogSource.SERVICE, "Whitelist live for PoW/Tor/SSH SOCKS (no reload)")
            }
            activeEngine.isDirect -> {
                val settings = advancedSettingsStore.snapshot()
                if (isProxyMode()) {
                    directCoordinator.reloadForPause(settings, proxyMode = true)
                } else {
                    directCoordinator.reloadKeepingTun(settings)
                }
            }
            activeEngine.isPanel -> {
                panelCoordinator.reload(advancedSettingsStore.snapshot())
            }
            else -> {
                val edge = activeEdge
                val candidate = activeCandidate
                if (edge == null || candidate == null) {
                    AppLogRepository.warning(LogSource.SERVICE, "Whitelist apply: missing edge/candidate")
                    return
                }
                val profile = profileStore.activeProfile() ?: profileStore.selectedProfile()
                if (isProxyMode()) {
                    proxyCore.start(
                        edge, candidate.settings, profile, candidate.runtimeOptions,
                        BpbSettingsStore.get(this).snapshot(),
                    )
                } else {
                    nativeTunEngine.reloadKeepingTun(
                        edge,
                        candidate.settings,
                        profile,
                        candidate.runtimeOptions,
                        aiRoute = aiRoutePlan,
                    )
                }
            }
        }
    }

    private fun requestDisconnect(closeAppTasks: Boolean = false) {
        VpnPauseStore.clear()
        PowSocksConnectOnly.setTrafficPaused(false)
        DomesticSocksSplit.setTrafficPaused(false)
        AppLogRepository.info(LogSource.SERVICE, "Disconnect requested")
        NetworkGuardStore.markUserStopped()
        autoReconnectJob?.cancel()
        ConnectRescueStore.hide()
        reconnectAfterDisconnect = false
        if (closeAppTasks) closeTasksAfterDisconnect = true
        if (disconnectInFlight && disconnectJob?.isActive == true) {
            // Idempotent: a second tap (or notification + app) must not start a second teardown.
            AppLogRepository.info(LogSource.SERVICE, "Disconnect already in progress")
            if (activeEngine.isPow) runCatching { powCoordinator.signalStop() }
            return
        }
        activeRouteProbeId?.let {
            routeProbeJob?.cancel()
        }
        ConnectionStateStore.tryBeginDisconnect()
        val stopToken = generation.incrementAndGet()
        disconnectInFlight = true
        // Tell the PoW engine right away so a blocking native step (key race, certificate
        // renewal, address scan, MASQUE dial) aborts before we start joining jobs.
        if (activeEngine.isPow) runCatching { powCoordinator.signalStop() }
        // Auto race probes may be inside any engine (Tor bootstrap
        // blocked Armin's disconnect for 5s): signal them all now so
        // blocking native steps abort before we join the connect job.
        runCatching { powCoordinator.signalStop() }
        runCatching { torCoordinator.stop() }
        runCatching { gephCoordinator.stop() }
        val pendingConnect = connectJob
        val pendingHealth = healthJob
        val pendingStats = statsJob
        val pendingLatency = latencyJob
        val pendingLearning = adaptiveLearningJob
        val pendingNetworkWatch = networkWatchJob
        val pendingRouteProbe = routeProbeJob
        val job = serviceScope.launch {
            try {
                pendingRouteProbe?.cancelAndJoin()
                pendingConnect?.cancel()
                // Never let a stuck probe/connect hold disconnect
                // hostage: 1.5s grace, then teardown proceeds and the
                // hard-timeout force path cleans any remainder.
                if (withTimeoutOrNull(1_500L) { pendingConnect?.join() } == null &&
                    pendingConnect?.isActive == true
                ) {
                    AppLogRepository.warning(
                        LogSource.SERVICE,
                        "Connect job did not stop in 1.5s; continuing teardown",
                    )
                }
                pendingHealth?.cancelAndJoin()
                pendingStats?.cancelAndJoin()
                pendingLatency?.cancelAndJoin()
                pendingLearning?.cancelAndJoin()
                pendingNetworkWatch?.cancelAndJoin()
                healthJob = null
                statsJob = null
                latencyJob = null
                adaptiveLearningJob = null
                networkWatchJob = null
                lifecycleMutex.withLock {
                    if (generation.get() == stopToken) {
                        cleanupRoute()
                        resourcesActive = false
                    }
                }
                AppLogRepository.info(LogSource.SERVICE, "Disconnected; connection resources released")
            } catch (cancelled: CancellationException) {
                AppLogRepository.info(LogSource.SERVICE, "Disconnect teardown interrupted")
            } catch (error: Throwable) {
                AppLogRepository.error(LogSource.SERVICE, "Disconnect teardown failed", error)
            } finally {
                withContext(NonCancellable) { finishDisconnect(stopToken, forced = false) }
            }
        }
        disconnectJob = job
        serviceScope.launch {
            delay(DISCONNECT_HARD_TIMEOUT_MS)
            if (job.isCompleted || finishedStopToken.get() == stopToken) return@launch
            AppLogRepository.warning(
                LogSource.SERVICE,
                "Disconnect did not finish in ${DISCONNECT_HARD_TIMEOUT_MS / 1000}s; forcing teardown",
            )
            forceTeardown(stopToken)
        }
    }

    /**
     * Hard-timeout path: releases the VPN interface and native engines without waiting on
     * [lifecycleMutex] or the stuck jobs, then reports DISCONNECTED so the UI never hangs.
     */
    private fun forceTeardown(stopToken: Long) {
        if (generation.get() != stopToken) return
        if (activeEngine.isPow) runCatching { powCoordinator.forceRelease() }
        // Geph runs an external process holding its SOCKS port and cache DB; never leave it behind.
        runCatching { gephCoordinator.stop() }
        runCatching { torCoordinator.stop() }
        runCatching { panelCoordinator.stop() }
        runCatching { sshCoordinator.stop() }
        connectJob?.cancel()
        connectJob = null
        healthJob?.cancel()
        statsJob?.cancel()
        latencyJob?.cancel()
        networkWatchJob?.cancel()
        adaptiveLearningJob?.cancel()
        runCatching { LanShareProxy.stop() }
        runCatching { TunPacketFilter.stop() }
        closeKillSwitchTun()
        NetworkGuardStore.setBlocking(false)
        finishDisconnect(stopToken, forced = true)
    }

    /** Idempotent per stop request; whichever of the normal or forced path gets here first wins. */
    private fun finishDisconnect(stopToken: Long, forced: Boolean) {
        if (finishedStopToken.getAndSet(stopToken) == stopToken) return
        disconnectInFlight = false
        if (generation.get() != stopToken) {
            // A newer connect/reconnect took over; it owns the state now.
            return
        }
        resourcesActive = false
        ConnectionStateStore.markDisconnected()
        if (forced) {
            AppLogRepository.warning(LogSource.SERVICE, "Disconnected (forced after timeout)")
        }
        if (reconnectAfterDisconnect) {
            reconnectAfterDisconnect = false
            closeTasksAfterDisconnect = false
            AppLogRepository.info(LogSource.SERVICE, "Running the connect that was queued during disconnect")
            requestConnect()
            return
        }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        if (closeTasksAfterDisconnect) {
            closeTasksAfterDisconnect = false
            runCatching { finishAppTasks() }
        }
        stopSelf()
    }

    private fun finishAppTasks() {
        getSystemService(ActivityManager::class.java).appTasks.forEach { task ->
            runCatching { task.finishAndRemoveTask() }
        }
    }

    private fun requestSwitchProfile() {
        if (engineModeStore.snapshot().isTor || engineModeStore.snapshot().isPow || engineModeStore.snapshot().isGeph || engineModeStore.snapshot().isPanel || engineModeStore.snapshot().isSsh) {
            AppLogRepository.info(LogSource.SERVICE, "Profile switch ignored while a dedicated engine is selected")
            return
        }
        val selected = profileStore.selectedProfile()
        val active = profileStore.activeProfile()
        if (active?.id == selected.id) {
            AppLogRepository.info(LogSource.SERVICE, "Profile switch skipped; ${selected.name} is already active")
            return
        }
        if (ConnectionStateStore.state.value != ConnectionState.CONNECTED || !resourcesActive) {
            AppLogRepository.info(LogSource.SERVICE, "Profile switch deferred; ${selected.name} is selected for the next connection")
            return
        }

        AppLogRepository.info(LogSource.SERVICE, "Switching active profile to ${selected.name}")
        val token = generation.incrementAndGet()
        ConnectionStateStore.markConnecting()
        runCatching { updateNotification(connected = false) }

        val pendingHealth = healthJob
        val pendingStats = statsJob
        val pendingLatency = latencyJob
        val pendingLearning = adaptiveLearningJob
        val pendingNetworkWatch = networkWatchJob
        val job = serviceScope.launch {
            try {
                pendingHealth?.cancelAndJoin()
                pendingStats?.cancelAndJoin()
                pendingLatency?.cancelAndJoin()
                pendingLearning?.cancelAndJoin()
                pendingNetworkWatch?.cancelAndJoin()
                healthJob = null
                statsJob = null
                latencyJob = null
                adaptiveLearningJob = null
                networkWatchJob = null
                lifecycleMutex.withLock {
                    cleanupRoute(holdVpn = true)
                    resourcesActive = false
                    profileStore.clearActive()
                    val settings = advancedSettingsStore.snapshot()
                    val latestSelection = profileStore.selectedProfile()
                    AppLogRepository.info(LogSource.SERVICE, "Reconnecting with ${latestSelection.name}")
                    connectXray(token, settings, latestSelection)
                }
            } catch (_: CancellationException) {
                
            } catch (error: Throwable) {
                Log.e(TAG, "profile switch failed", error)
                AppLogRepository.error(LogSource.SERVICE, "Profile switch failed", error)
                lifecycleMutex.withLock {
                    failClosedLocked(token)
                }
            }
        }
        connectJob = job
        job.invokeOnCompletion { if (connectJob === job) connectJob = null }
    }

    private fun requestApplyTorExit() {
        if (!engineModeStore.snapshot().isTor) return
        val state = ConnectionStateStore.state.value
        if (state != ConnectionState.CONNECTED && state != ConnectionState.CONNECTING) {
            AppLogRepository.info(LogSource.TOR, "Exit country saved for the next Tor connection")
            return
        }
        val raw = torEngineStore.snapshot()
        val torSettings = if (raw.validated().exitCountryCode.isNotEmpty() && !raw.exitStrict) {
            raw.copy(exitStrict = true).validated().also { torEngineStore.save(it) }
        } else {
            raw
        }
        val country = torSettings.validated().exitCountryCode.ifBlank { if (torSettings.fastExit) "fast" else "auto" }
        if (state == ConnectionState.CONNECTED && torCoordinator.isDaemonRunning()) {
            // Control-port SETCONF ExitNodes + NEWNYM: no Tor restart, no TUN rebuild.
            serviceScope.launch {
                runCatching { torCoordinator.applyExitCountry(torSettings) }
                    .onFailure { AppLogRepository.error(LogSource.TOR, "Live ExitNodes={$country} failed", it) }
            }
            return
        }
        AppLogRepository.info(LogSource.TOR, "Reconnecting Tor engine for ExitNodes={$country}")
        ConnectRescueStore.hide()
        activeEngine = EngineMode.TOR_WEBTUNNEL
        val token = generation.incrementAndGet()
        ConnectionStateStore.markConnecting()
        TorStatusStore.update(TorPhase.STARTING, 0, "Reconnecting for ExitNodes={$country}")
        runCatching { updateNotification(connected = false) }

        val pendingConnect = connectJob
        val pendingHealth = healthJob
        val pendingStats = statsJob
        val pendingLatency = latencyJob
        val pendingLearning = adaptiveLearningJob
        val pendingNetworkWatch = networkWatchJob
        val pendingRouteProbe = routeProbeJob
        val job = serviceScope.launch {
            try {
                pendingRouteProbe?.cancelAndJoin()
                pendingConnect?.cancelAndJoin()
                pendingHealth?.cancelAndJoin()
                pendingStats?.cancelAndJoin()
                pendingLatency?.cancelAndJoin()
                pendingLearning?.cancelAndJoin()
                pendingNetworkWatch?.cancelAndJoin()
                healthJob = null
                statsJob = null
                latencyJob = null
                adaptiveLearningJob = null
                networkWatchJob = null
                routeProbeJob = null
                if (token != generation.get()) return@launch
                lifecycleMutex.withLock {
                    if (token != generation.get()) return@withLock
                    cleanupRoute(holdVpn = true)
                    resourcesActive = false
                    TorStatusStore.update(
                        TorPhase.STARTING,
                        0,
                        "Reconnecting for ExitNodes={$country}",
                    )
                    AppLogRepository.info(LogSource.TOR, "Starting Tor connect cycle for ExitNodes={$country}")
                    connectTorEngine(token, advancedSettingsStore.snapshot())
                }
            } catch (_: CancellationException) {
                ConnectRescueStore.hide()
            } catch (error: Throwable) {
                ConnectRescueStore.hide()
                TorStatusStore.update(
                    TorPhase.FAILED,
                    0,
                    error.message.orEmpty().ifBlank { "Tor reconnect failed" },
                )
                Log.e(TAG, "Tor exit country reconnect failed", error)
                AppLogRepository.error(LogSource.TOR, "Tor exit country reconnect failed", error)
                lifecycleMutex.withLock {
                    failClosedLocked(token)
                }
            }
        }
        connectJob = job
        job.invokeOnCompletion { if (connectJob === job) connectJob = null }
    }

    private fun requestLatencyRefresh() {
        if (
            ConnectionStateStore.state.value != ConnectionState.CONNECTED ||
            !resourcesActive
        ) {
            return
        }

        latencyJob?.cancel()
        ConnectionMetricsStore.beginLatencyMeasurement()
        val job = serviceScope.launch {
            try {
                LivePing.awaitChipSlot(this@UacVpnService) {
                    resourcesActive &&
                        ConnectionStateStore.state.value == ConnectionState.CONNECTED
                }
                if (!resourcesActive) return@launch
                val sample = runCatching { LivePing.measure(this@UacVpnService) }.getOrNull()
                if (sample != null) ConnectionMetricsStore.publishLivePing(sample)
                else ConnectionMetricsStore.finishLatencyMeasurement()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLogRepository.warning(LogSource.SERVICE, "Latency sampling failed", error)
                ConnectionMetricsStore.finishLatencyMeasurement()
            }
        }
        latencyJob = job
        job.invokeOnCompletion { if (latencyJob === job) latencyJob = null }
    }

    /** Engine 1 entry: Auto resolves to a tested Patterniha config, anything else connects as before. */
    private suspend fun connectXray(
        token: Long,
        settings: AdvancedSettingsData,
        profile: ProxyProfile,
        recovering: Boolean = false,
        lockCountry: String = "",
    ) {
        if (!profile.isAuto) {
            val lock = lockCountry.trim().uppercase()
            if (lock.isNotEmpty()) {
                val country = runCatching {
                    val direct = DirectCompatProfileParser.parse(profile)
                    direct?.let {
                        ProfileCountryRepository.get(this)
                            .resolutionFor(profile, ProfileEndpoint(it.address, it.port))
                            ?.country?.countryCode
                    }
                }.getOrNull() ?: profile.country.countryCode
                if (country?.trim()?.uppercase() != lock) {
                    throw AutoCountryLockException(lock)
                }
            }
            AutoBootstrapStore.reset()
            activeAutoUri = null
            com.tipstopnetwork.app.auto.XrayLiveFlow.beginManual(profile.name)
            com.tipstopnetwork.app.auto.XrayLiveFlow.start(com.tipstopnetwork.app.auto.XrayFlowStageId.CONNECT, profile.name)
            connectRoutes(token, settings, profile)
            return
        }
        connectAuto(token, settings, recovering, lockCountry)
    }

    private var autoSpeedJob: kotlinx.coroutines.Job? = null
    private var stabilityJob: kotlinx.coroutines.Job? = null

    /**
     * Stability (Armin, friends disconnecting): while connected, rescan
     * clean IPs/configs every 10 minutes in the background so a verified
     * replacement is always ready, and watchdog the live tunnel quality.
     * Two bad checks (or a very slow ping with a better verified config
     * ranked) switch seamlessly via runtime recovery to the verified
     * clean config instead of dropping. Auto-reconnect default is ON
     * (NetworkGuardStore) as the last resort.
     */
    private fun scheduleStabilityRescan(
        token: Long,
        settings: AdvancedSettingsData,
        lockCountry: String = "",
    ) {
        stabilityJob?.cancel()
        stabilityJob = serviceScope.launch {
            var badChecks = 0
            while (true) {
                delay(STABILITY_RESCAN_INTERVAL_MS)
                if (token != generation.get() || !resourcesActive) return@launch
                if (!isScreenInteractive() || VpnPauseStore.isPaused()) continue
                val snap = runCatching { fingerprintResolver.captureAdaptiveContext() }.getOrNull()
                    ?: continue
                val systemDns = runCatching {
                    val cm = getSystemService(android.net.ConnectivityManager::class.java)
                    snap.network?.let { cm?.getLinkProperties(it)?.dnsServers }.orEmpty()
                        .filterIsInstance<java.net.Inet4Address>()
                }.getOrDefault(emptyList())
                // Throttled while connected: a full clean-IP/config
                // scan steals bandwidth from the live tunnel (Tor at
                // 136KB/s in the US log). Only an Xray winner needs a
                // verified replacement ready; other winners keep their
                // own watchdogs and the scan stays paused.
                val ranked = if (!activeEngine.isXray) {
                    AppLogRepository.info(
                        LogSource.ADAPTIVE,
                        "[STABILITY] background scan paused while ${activeEngine.id} is connected",
                    )
                    emptyList()
                } else {
                    runCatching {
                        autoBootstrapper.backgroundScan(
                            snap, settings, systemDns, lockCountry,
                            { note -> AppLogRepository.info(LogSource.ADAPTIVE, "[STABILITY] $note") },
                            force = true,
                        )
                        autoBootstrapper.healthy(snap, lockCountry = lockCountry)
                    }.getOrDefault(emptyList())
                }
                if (token != generation.get() || !resourcesActive) return@launch
                // Quality watchdog on the live Xray SOCKS path.
                if (activeEngine.isXray) {
                    val ping = runCatching {
                        LivePing.measure(
                            "127.0.0.1", settings.socksPort, 6_000,
                        )
                    }.getOrNull()
                    val betterReady = ranked.firstOrNull()?.let { it.delayMs in 1..600 } == true
                    when {
                        ping == null -> {
                            badChecks += 1
                            AppLogRepository.warning(
                                LogSource.ADAPTIVE,
                                "[STABILITY] watchdog: no traffic through tunnel (bad $badChecks/2, ${ranked.size} verified configs ready)",
                            )
                        }
                        ping > 1_500 && betterReady -> {
                            badChecks += 1
                            AppLogRepository.warning(
                                LogSource.ADAPTIVE,
                                "[STABILITY] watchdog: slow ping ${ping}ms, better verified config ready (bad $badChecks/2)",
                            )
                        }
                        else -> badChecks = 0
                    }
                    if (badChecks >= 2 && ranked.isNotEmpty()) {
                        AppLogRepository.warning(
                            LogSource.ADAPTIVE,
                            "[STABILITY] seamless switch to verified clean config before drop",
                        )
                        scheduleRuntimeRecovery(token, "stability watchdog: switching to verified clean config")
                        return@launch
                    }
                }
            }
        }
    }

    /** Background, after connect only: real-speed sample of the top cached configs for next time. */
    private fun scheduleAutoSpeedRanking(
        token: Long,
        snapshot: UnderlyingNetworkSnapshot,
        settings: AdvancedSettingsData,
        systemDns: List<java.net.InetAddress>,
    ) {
        autoSpeedJob?.cancel()
        val power = getSystemService(PowerManager::class.java)
        fun wanted() = token == generation.get() && power?.isInteractive != false
        autoSpeedJob = serviceScope.launch {
            delay(AUTO_SPEED_DELAY_MS)
            if (!wanted()) return@launch
            com.tipstopnetwork.app.auto.XrayLiveFlow.start(com.tipstopnetwork.app.auto.XrayFlowStageId.SPEED_RANK, "دانلود ۲۵۶KB از کانفیگ‌های برتر")
            val self = coroutineContext[Job]
            val watcher = launch {
                while (wanted()) delay(1_000)
                self?.cancel()
            }
            try {
                runCatching { autoBootstrapper.measureSpeeds(snapshot, settings, systemDns, ::wanted) }
            } finally {
                watcher.cancel()
                com.tipstopnetwork.app.auto.XrayLiveFlow.done(com.tipstopnetwork.app.auto.XrayFlowStageId.SPEED_RANK)
            }
        }
    }

    private suspend fun connectAuto(
        token: Long,
        settings: AdvancedSettingsData,
        recovering: Boolean,
        lockCountry: String = "",
    ) {
        AutoBootstrapStore.begin()
        com.tipstopnetwork.app.auto.XrayLiveFlow.reset()
        if (recovering) com.tipstopnetwork.app.auto.XrayLiveFlow.branch("پایش سلامت", "کانفیگ فعلی جواب نداد", "۳ کانفیگ بعدی")
        val snapshot = fingerprintResolver.captureAdaptiveContext()
        val systemDns = runCatching {
            val cm = getSystemService(android.net.ConnectivityManager::class.java)
            snapshot.network?.let { cm?.getLinkProperties(it)?.dnsServers }.orEmpty()
                .filterIsInstance<java.net.Inet4Address>()
        }.getOrDefault(emptyList())
        val failedUri = activeAutoUri.takeIf { recovering }
        activeAutoUri = null
        if (failedUri != null) {
            autoBootstrapper.recordFailure(snapshot, failedUri, lockCountry)
            AppLogRepository.warning(LogSource.ADAPTIVE, "AUTO config failed health check; trying the next cached configs")
        }

        suspend fun tryEntries(uris: List<String>): Boolean {
            for (uri in uris) {
                coroutineContext.ensureActive()
                if (token != generation.get()) throw CancellationException("stale connect generation")
                val candidate = autoBootstrapper.profileFor(uri, snapshot, systemDns) ?: continue
                AutoBootstrapStore.stage(AutoStage.CONNECT, AutoStageState.RUNNING, candidate.name.removePrefix("Auto · "))
                com.tipstopnetwork.app.auto.XrayLiveFlow.start(com.tipstopnetwork.app.auto.XrayFlowStageId.CONNECT, candidate.name.removePrefix("Auto · "))
                AppLogRepository.info(LogSource.ADAPTIVE, "AUTO connecting with ${candidate.name}")
                if (connectRoutes(token, settings, candidate, failClosed = false, allowRescue = false)) {
                    activeAutoUri = uri
                    autoBootstrapper.recordSuccess(snapshot, uri, lockCountry)
                    AutoBootstrapStore.stage(AutoStage.CONNECT, AutoStageState.DONE)
                    scheduleAutoSpeedRanking(token, snapshot, settings, systemDns)
                    scheduleStabilityRescan(token, settings, lockCountry)
                    return true
                }
                autoBootstrapper.recordFailure(snapshot, uri, lockCountry)
                com.tipstopnetwork.app.auto.XrayLiveFlow.branch("اتصال", candidate.name.removePrefix("Auto · "), "کانفیگ بعدی")
            }
            return false
        }

        // A user-pinned Auto server (picked from the server list) goes first;
        // the rest of the ranking still applies as failover.
        val pinnedAuto = autoBootstrapper.store.pinnedUri()
        fun List<String>.pinnedFirst(): List<String> {
            val p = pinnedAuto ?: return this
            return if (p in this) listOf(p) + filter { it != p } else this
        }
        if (pinnedAuto != null) AppLogRepository.info(LogSource.ADAPTIVE, "AUTO pinned server preferred: ${pinnedAuto.take(60)}")

        // Country lock: when the user locked Auto to specific countries, only
        // candidates resolved to a locked country stay eligible; candidates with
        // an unknown country are kept only when nothing resolves into the lock.
        // The pinned server stays first even when the lock filters it out.
        val raceLock = lockCountry.trim().uppercase()
        val lockedCountries = if (raceLock.isNotEmpty()) {
            setOf(raceLock)
        } else {
            autoBootstrapper.store.lockedCountries()
        }
        fun List<String>.countryLocked(): List<String> {
            if (lockedCountries.isEmpty() || isEmpty()) return this
            val codes = associateWith { autoCandidateCountryCode(it) }
            val inLock = filter { val code = codes[it]; code != null && code in lockedCountries }
            val unknown = filter { codes[it] == null }
            // The Auto-race country lock is strict: unknown-country
            // candidates and a pinned server outside the lock stay out.
            // The older Xray-Auto lock keeps its lenient fallback.
            var eligible = if (raceLock.isNotEmpty() && inLock.isNotEmpty()) {
                inLock
            } else if (raceLock.isNotEmpty()) {
                // No metadata match (Cloudflare configs): keep unknown
                // candidates; real exit is verified after connect and a
                // wrong country tears the tunnel down.
                unknown
            } else if (inLock.isNotEmpty()) {
                inLock
            } else {
                unknown
            }
            val p = pinnedAuto
            if (raceLock.isEmpty() && p != null && p in this && p !in eligible) {
                eligible = listOf(p) + eligible
            }
            AppLogRepository.info(
                LogSource.ADAPTIVE,
                "AUTO country lock ${lockedCountries.sorted().joinToString(", ", "[", "]")}: " +
                    "${eligible.size} of $size candidates eligible",
            )
            return eligible
        }

        val cached = autoBootstrapper.healthy(snapshot, lockCountry = raceLock).map(AutoRankedEntry::uri).filter { it != failedUri }.countryLocked().pinnedFirst()
        if (cached.isNotEmpty()) {
            AppLogRepository.info(LogSource.ADAPTIVE, "AUTO using ${cached.size} cached configs for this network")
            listOf(AutoStage.OPERATOR, AutoStage.LIST, AutoStage.CLEAN_IP, AutoStage.TEST).forEach {
                AutoBootstrapStore.stage(it, AutoStageState.SKIPPED)
            }
            com.tipstopnetwork.app.auto.XrayLiveFlow.AUTO_STAGES.forEach {
                com.tipstopnetwork.app.auto.XrayLiveFlow.skip(it, "از رتبه‌بندی ذخیره‌شده‌ی این شبکه (${cached.size})")
            }
            if (tryEntries(cached.take(AUTO_FAILOVER_TRIES))) return
            AppLogRepository.warning(LogSource.ADAPTIVE, "AUTO cached configs failed; re-bootstrapping")
            AutoBootstrapStore.begin()
            com.tipstopnetwork.app.auto.XrayLiveFlow.branch("کانفیگ‌های ذخیره‌شده", "هیچ‌کدام وصل نشد", "جستجوی تازه")
        }

        cleanupRoute(holdVpn = true)
        val ranked = autoBootstrapper.bootstrap(snapshot, settings, systemDns, raceLock)
            .map(AutoRankedEntry::uri)
            .filter { it != failedUri }
            .countryLocked()
            .pinnedFirst()
        if (ranked.isNotEmpty() && tryEntries(ranked.take(AUTO_FAILOVER_TRIES))) return
        if (AutoBootstrapStore.snapshot.value.error.isBlank()) {
            AutoBootstrapStore.fail("اتصال به کانفیگ‌های تست‌شده ناموفق بود؛ دوباره تلاش کنید یا کانفیگ خودتان را وارد کنید")
        }
        AppLogRepository.error(LogSource.SERVICE, "AUTO found no working config for this network")
        if (raceLock.isNotEmpty()) throw AutoCountryLockException(raceLock)
        failClosedLocked(token)
    }

    /**
     * Country code of an Auto candidate URI, resolved through the shared
     * profile-country machinery: the [ProfileCountryRepository] resolution for
     * the profile/endpoint built from the URI (the same construction the Auto
     * bootstrapper uses), falling back to the country metadata embedded in the
     * link itself. Null when the country is unknown; no new geo lookup is made.
     */
    private fun autoCandidateCountryCode(uri: String): String? {
        val profile = runCatching { ProfileUriParser.parse(uri) }.getOrNull() ?: return null
        val direct = runCatching { DirectCompatProfileParser.parse(profile) }.getOrNull() ?: return null
        val endpoint = ProfileEndpoint(direct.address, direct.port)
        val resolved = runCatching {
            ProfileCountryRepository.get(this).resolutionFor(profile, endpoint)
        }.getOrNull()
        return resolved?.country?.countryCode ?: profile.country.countryCode
    }

    /**
     * Returns true once connected. With [failClosed] false a failed attempt leaves the state for the
     * caller (Auto tries its next config); [allowRescue] gates the clean-IP rescue search.
     */
    private suspend fun connectRoutes(
        token: Long,
        settings: AdvancedSettingsData,
        profile: ProxyProfile,
        failClosed: Boolean = true,
        allowRescue: Boolean = true,
    ): Boolean {
        activeConnectionMode = settings.connectionMode
        var lastFailure: Throwable? = null
        var bestReport: AdaptiveProbeReport? = null
        val networkContext = fingerprintResolver.captureAdaptiveContext()
        val fingerprint = networkContext.fingerprint
        val signature = adaptivePlanner.signature(settings, profile)
        val savedChampionId = adaptiveProfileStore.savedRoute(fingerprint, profile, signature)?.id
        val savedBackupId = adaptiveProfileStore.savedBackupRoute(fingerprint, profile, signature)?.id
        val learnedWinnerId = adaptiveProfileStore.winner(fingerprint, profile, signature)
        fun routeSource(candidate: AdaptiveCandidate): String = when (candidate.id) {
            savedChampionId -> "SAVED_CHAMPION"
            savedBackupId -> "SAVED_BACKUP"
            AdaptiveCandidatePlanner.CONNECT_LAST_GOOD_ID -> "CONNECT_LAST_GOOD"
            learnedWinnerId -> "LEARNED_WINNER"
            else -> "ADAPTIVE_FALLBACK"
        }
        fun persistWorkingPool(pool: ConnectPoolSelection, candidate: AdaptiveCandidate) {
            val workingEdge = candidate.edge.takeIf(::persistableConnectEdge)
            if (workingEdge != null) {
                connectEdgePoolStore.saveChampion(fingerprint, profile.id, workingEdge)
            }
            val usedPoolEdge = pool.edges.any { edge ->
                canonicalEndpointKey(edge.address, edge.port) ==
                    canonicalEndpointKey(candidate.edge.address, candidate.edge.port)
            }
            val poolToSave = poolWithChampionFirst(
                pool = if (usedPoolEdge) pool.edges else emptyList(),
                champion = workingEdge,
            )
            if (poolToSave.isEmpty()) return
            connectEdgePoolStore.save(fingerprint, profile.id, poolToSave)
            AppLogRepository.info(
                LogSource.ADAPTIVE,
                "Saved connect edge pool profile=${profile.id} operator=${fingerprint.learningKey()} " +
                    "source=${pool.source} champion=${workingEdge?.let { "${it.address}:${it.port}" } ?: "none"} " +
                    "edges=${poolToSave.joinToString { "${it.address}:${it.port}" }}",
            )
        }
        suspend fun tryCandidateBatch(
            candidates: List<AdaptiveCandidate>,
            pool: ConnectPoolSelection,
            rescueGeneration: Long = 0L,
            progressOffset: Int = 0,
        ): Boolean {
            val progressTotal = progressOffset + candidates.size
            for ((index, candidate) in candidates.withIndex()) {
                coroutineContext.ensureActive()
                if (token != generation.get()) throw CancellationException("stale connect generation")
                ConnectionStateStore.updateConnectRouteProgress(progressOffset + index + 1, progressTotal)
                try {
                    cleanupRoute(holdVpn = true)
                    val edge = candidate.edge
                    if (rescueGeneration != 0L) {
                        ConnectRescueStore.update(rescueGeneration) { current ->
                            current.copy(
                                phase = ConnectRescuePhase.RETRYING,
                                retryIndex = index + 1,
                                retryTotal = candidates.size,
                                currentTarget = "${edge.address}:${edge.port}",
                                foundCount = pool.edges.size,
                            )
                        }
                    }
                    val candidateSettings = candidate.settings
                    val source = routeSource(candidate)
                    val routeAttempt =
                        "ROUTE TRY source=$source position=${index + 1}/${candidates.size} " +
                            "id=${candidate.id} label=${candidate.label} edge=${edge.address}:${edge.port} " +
                            "resolver=${AdaptiveDnsResolvers.idFor(candidate.settings.dnsResolverUrl)}"
                    when (source) {
                        "SAVED_CHAMPION", "LEARNED_WINNER", "CONNECT_LAST_GOOD" ->
                            AppLogRepository.success(LogSource.ADAPTIVE, routeAttempt)
                        "SAVED_BACKUP" ->
                            AppLogRepository.warning(LogSource.ADAPTIVE, routeAttempt)
                        else -> AppLogRepository.info(LogSource.ADAPTIVE, routeAttempt)
                    }
                    Log.i(TAG, "starting adaptive candidate ${candidate.id} ${edge.role}=${edge.address}:${edge.port}")
                    AppLogRepository.info(
                        LogSource.ADAPTIVE,
                        "Candidate ${index + 1}/${candidates.size} start ${candidate.summary()}",
                    )
                    // fix368: visible Xray config/edge scan, honest counts
                    // (per-operator edge pool + adaptive candidates; the
                    // clean-IP rescue scan reports separately on exhaust).
                    EngineScanStore.report(
                        EngineScanReport(
                            "xray_cf", candidates.size, index + 1, 0,
                            selected = "${edge.address}:${edge.port}",
                            source = routeSource(candidate).lowercase(),
                            networkKey = fingerprint.learningKey(),
                            running = true,
                            detail = candidate.id,
                        ),
                        LogSource.ADAPTIVE,
                    )
                    activeConnectionMode = candidateSettings.connectionMode
                    if (isProxyMode()) {
                        val bpbSettings = BpbSettingsStore.get(this).snapshot()
                        UdpNoiseMaker.sendBurst(bpbSettings, edge.address, edge.port) { protect(it) }
                        val timing = proxyCore.start(
                            edge, candidateSettings, profile, candidate.runtimeOptions, bpbSettings,
                        )
                        AppLogRepository.info(
                            LogSource.PROXY,
                            "Local SOCKS5 ready ${candidateSettings.socksAddress}:${candidateSettings.socksPort} " +
                                "config=${timing.configPrepareMs}ms core=${timing.coreStartupMs}ms ready=${timing.proxyReadyMs}ms",
                        )
                    } else {
                        aiRoutePlan = runCatching { aiRouteController.planFor(profile, edge) }.getOrNull()
                        nativeTunEngine.start(
                            edge = edge,
                            settings = candidateSettings,
                            profile = profile,
                            runtimeOptions = candidate.runtimeOptions,
                            aiRoute = aiRoutePlan,
                            backend = sessionTunBackend,
                        ) { establishTun(candidateSettings) }
                    }
                    delay(ADAPTIVE_PROBE_WARMUP_MS)
                    val report = adaptiveProbe.verify(candidate)
                    if (bestReport == null || report.score > bestReport!!.score) bestReport = report
                    AppLogRepository.info(LogSource.ADAPTIVE, "Candidate ${candidate.id} result ${report.detail()}")
                    check(report.accepted) { report.detail() }
                    coroutineContext.ensureActive()
                    if (token != generation.get()) throw CancellationException("stale connect generation")

                    resourcesActive = true
                    runtimeHealthSuccesses.set(0L)
                    activeEdge = edge
                    activeCandidate = candidate
                    activeFingerprint = fingerprint
                    activeSignature = signature
                    profileStore.markActive(
                        profile.id,
                        com.tipstopnetwork.app.profiles.ProfileEndpoint(edge.address, edge.port),
                    )
                    if (!ConnectionStateStore.markConnected()) {
                        cleanupRoute()
                        resourcesActive = false
                        return true
                    }
                    persistWorkingPool(pool, candidate)
                    if (activeEngine.isXray) publishXrayConnected(profile, candidate, candidateSettings)
                    startAiRouteMaintenance(candidateSettings)
                    if (rescueGeneration != 0L) {
                        ConnectRescueStore.update(rescueGeneration) { current ->
                            current.copy(
                                phase = ConnectRescuePhase.SUCCEEDED,
                                retryIndex = index + 1,
                                retryTotal = candidates.size,
                                currentTarget = "${edge.address}:${edge.port}",
                                foundCount = pool.edges.size.coerceAtLeast(1),
                            )
                        }
                    }
                    adaptiveProfileStore.recordWinner(
                        network = fingerprint,
                        profile = profile,
                        signature = signature,
                        candidate = candidate,
                        score = report.score,
                    )
                    AppLogRepository.info(
                        LogSource.ADAPTIVE,
                        "Stored probe winner ${candidate.id} fingerprint=${fingerprint.key} " +
                            "cohort=${fingerprint.learningKey()} score=${report.score}",
                    )
                    Log.i(TAG, "adaptive connectivity gate passed on ${candidate.id}: ${report.detail()}")
                    AppLogRepository.info(
                        LogSource.SERVICE,
                        "Connected with ${candidate.label}: score=${report.score}, ${report.http.detail}",
                    )
                    EngineScanStore.report(
                        EngineScanReport(
                            "xray_cf", candidates.size, index + 1, 1,
                            selected = "${edge.address}:${edge.port}",
                            source = routeSource(candidate).lowercase(),
                            networkKey = fingerprint.learningKey(),
                            detail = "score=${report.score} real-traffic verified",
                        ),
                        LogSource.ADAPTIVE,
                    )
                    AppLogRepository.success(
                        LogSource.ADAPTIVE,
                        "ROUTE ACTIVE source=${routeSource(candidate)} id=${candidate.id} " +
                            "label=${candidate.label} score=${report.score} edge=${edge.address}:${edge.port}",
                    )
                    runCatching { updateNotification(connected = true) }
                        .onFailure { Log.w(TAG, "connected notification update failed", it) }
                    startHealthMonitor(token)
                    startStatsMonitor(token)
                    startAdaptiveLearningMonitor(token, candidate, fingerprint, profile, signature, report.score)
                    startNetworkWatch(token, fingerprint)
                    onSessionUp()
                    return true
                } catch (cancelled: CancellationException) {
                    cleanupRoute()
                    resourcesActive = false
                    throw cancelled
                } catch (error: Throwable) {
                    if (error is TunBackendStartException) throw error
                    lastFailure = error
                    adaptiveProfileStore.recordFailure(fingerprint, profile, signature, candidate.id)
                    Log.w(TAG, "adaptive candidate ${candidate.id} failed", error)
                    AppLogRepository.warning(LogSource.ADAPTIVE, "Candidate ${candidate.id} rejected", error)
                    cleanupRoute(holdVpn = true)
                    resourcesActive = false
                    if (index + 1 < candidates.size) {
                        val next = candidates[index + 1]
                        val reason = error.message
                            ?.substringBefore('\n')
                            ?.take(220)
                            ?.ifBlank { error.javaClass.simpleName }
                            ?: error.javaClass.simpleName
                        AppLogRepository.warning(
                            LogSource.ADAPTIVE,
                            "ROUTE SWITCH from=${routeSource(candidate)}:${candidate.id} " +
                                "to=${routeSource(next)}:${next.id} reason=[$reason]",
                        )
                        val settleDelayMs = candidateRouteSettleDelayMs(fingerprint.transport)
                        delay(settleDelayMs)
                        AppLogRepository.debug(
                            LogSource.ADAPTIVE,
                            "Underlying ${fingerprint.transport} route settled for ${settleDelayMs}ms " +
                                "before candidate ${index + 2}/${candidates.size}",
                        )
                    }
                }
            }
            return false
        }

        AppLogRepository.info(LogSource.SERVICE, "Selected ${profile.protocol.name} profile: ${profile.name}")
        AppLogRepository.info(LogSource.ADAPTIVE, "Session=$token network fingerprint ${fingerprint.summary()}")
        AppLogRepository.debug(
            LogSource.ADAPTIVE,
            "ROUTE COLOR LEGEND green=SAVED/ACTIVE amber=BACKUP/SWITCH blue=ADAPTIVE red=FAILED",
        )
        if (savedChampionId != null) {
            AppLogRepository.success(
                LogSource.ADAPTIVE,
                "ROUTE SAVED_CHAMPION ready id=$savedChampionId fingerprint=${fingerprint.learningKey()}",
            )
        }
        if (savedBackupId != null) {
            AppLogRepository.warning(
                LogSource.ADAPTIVE,
                "ROUTE SAVED_BACKUP ready id=$savedBackupId fingerprint=${fingerprint.learningKey()}",
            )
        }
        val plan = adaptivePlanner.connectPlan(settings, fingerprint, profile)
        AppLogRepository.info(
            LogSource.ADAPTIVE,
            "Connect edge pool source=${plan.pool.source} profile=${profile.id} " +
                "operator=${fingerprint.learningKey()} " +
                "edges=${plan.pool.edges.joinToString { "${it.address}:${it.port}" }.ifEmpty { "hardcoded-default" }}",
        )
        AppLogRepository.info(
            LogSource.ADAPTIVE,
            "Planner signature=$signature candidates=${plan.candidates.joinToString(",") { it.id }}",
        )
        if (tryCandidateBatch(plan.candidates, plan.pool)) return true

        val pinnedIdentity = if (profile.usesAdvancedSettingsIdentity()) {
            null
        } else {
            DirectCompatProfileParser.parse(profile)?.identity
        }
        if (pinnedIdentity?.pinnedToOwnAddress == true) {
            AppLogRepository.warning(
                LogSource.ADAPTIVE,
                "ECH/REALITY profile failed on its own address; clean-IP rescue skipped (it would break the handshake)",
            )
            Log.e(TAG, "pinned-address profile failed", lastFailure)
            AppLogRepository.error(
                LogSource.SERVICE,
                "All adaptive candidates failed; best=${bestReport?.detail() ?: "none"}",
                lastFailure,
            )
            if (failClosed) failClosedLocked(token)
            return false
        }
        if (!allowRescue) {
            AppLogRepository.warning(LogSource.ADAPTIVE, "Candidates for ${profile.name} failed; rescue skipped")
            if (failClosed) failClosedLocked(token)
            return false
        }

        AppLogRepository.info(
            LogSource.ADAPTIVE,
            "Connect edge pool exhausted; searching for clean Cloudflare IPs",
        )
        val rescueGeneration = ConnectRescueStore.begin()
        if (activeEngine.isXray) {
            com.tipstopnetwork.app.auto.XrayLiveFlow.branch("همه مسیرها", "هیچ کاندیدی وصل نشد", "نجات با IP تمیز")
            com.tipstopnetwork.app.auto.XrayLiveFlow.start(com.tipstopnetwork.app.auto.XrayFlowStageId.RESCUE, "جستجوی IP تمیز Cloudflare")
        }
        val rescuedEdges = latencyTester.discoverConnectEdgePool(
            settings = settings,
            profile = profile,
            networkContext = networkContext,
            profileSignature = signature,
            rescueGeneration = rescueGeneration,
        )
        val triedEndpoints = plan.candidates
            .filter { it.id != AdaptiveCandidatePlanner.MCI_DIRECT_COMPAT_ID }
            .map { canonicalEndpointKey(it.edge.address, it.edge.port) }
            .toSet()
        val freshEdges = rescuedEdges.filter { edge ->
            canonicalEndpointKey(edge.address, edge.port) !in triedEndpoints
        }
        if (freshEdges.isNotEmpty()) {
            val rescuePlan = adaptivePlanner.connectPlan(
                base = settings,
                network = fingerprint,
                profile = profile,
                poolOverride = freshEdges,
                includeSavedRoutes = false,
            )
            AppLogRepository.info(
                LogSource.ADAPTIVE,
                "Connect rescue retry edges=${freshEdges.joinToString { "${it.address}:${it.port}" }} " +
                    "candidates=${rescuePlan.candidates.joinToString(",") { it.id }}",
            )
            if (tryCandidateBatch(
                    rescuePlan.candidates,
                    rescuePlan.pool,
                    rescueGeneration,
                    progressOffset = plan.candidates.size,
                )
            ) return true
        } else {
            AppLogRepository.warning(
                LogSource.ADAPTIVE,
                "Connect rescue found no new Cloudflare edges after the exhausted pool",
            )
        }
        ConnectRescueStore.update(rescueGeneration) { current ->
            current.copy(phase = ConnectRescuePhase.FAILED, foundCount = freshEdges.size)
        }

        Log.e(TAG, "all adaptive candidates failed", lastFailure)
        AppLogRepository.error(
            LogSource.SERVICE,
            "All adaptive candidates failed; best=${bestReport?.detail() ?: "none"}",
            lastFailure,
        )
        if (failClosed) failClosedLocked(token)
        return false
    }


    /** Live SOCKS port of [engine] right now (0 = none); exit-IP source of truth. */
    private fun activeSocksPort(engine: EngineMode, settings: AdvancedSettingsData): Int = when {
        engine.isPanel -> panelCoordinator.socksPort()
        engine.isSsh -> sshCoordinator.socksPort()
        engine.isGeph -> gephCoordinator.socksPort()
        engine.isTor -> torCoordinator.publicSocksPort()
        engine.isPow -> powCoordinator.socksPort()
        else -> settings.socksPort
    }

    private fun registerActiveExitSocks(engine: EngineMode, settings: AdvancedSettingsData) {
        val port = activeSocksPort(engine, settings)
        if (port > 0) ExitIpInfoRepository.get(this).registerActiveSocks(engine, port)
    }

    /** Existing per-engine connect path, shared by manual selection and the Auto race winner. */
    private suspend fun connectEngineByMode(
        mode: EngineMode,
        token: Long,
        settings: AdvancedSettingsData,
        lockCountry: String = "",
    ) {
        activeEngine = mode
        when {
            mode.isTor -> connectTorEngine(token, settings, lockCountry)
            mode.isPow -> connectPowEngine(token, settings, lockCountry)
            mode.isDirect -> connectDirectEngine(token, settings, lockCountry)
            mode.isGeph -> connectGephEngine(token, settings, lockCountry)
            mode.isPanel -> connectPanelEngine(token, settings, lockCountry)
            mode.isSsh -> connectSshEngine(token, settings, lockCountry)
            else -> {
                profileStore.clearActive()
                connectXray(
                    token,
                    settings,
                    profileStore.selectedProfile(),
                    lockCountry = lockCountry,
                )
            }
        }
        registerActiveExitSocks(mode, settings)
    }

    /**
     * Auto mode (Armin's request, 2026-12-10): probe every engine SOCKS-only
     * (no TUN), pick the lowest real ping, then hand the winner to the
     * existing connect path. Visible steps ride [AutoRaceStore] into the
     * connect overlay. A fresh per-network winner connects directly and the
     * race only runs when that connect fails. If every probe fails, the
     * user's previously selected engine is tried instead of dead-ending;
     * if the winner's real connect fails, the next-best probed engine gets
     * one attempt before the error surfaces.
     */
    /**
     * Upstream-like fast path: connect TIP Direct MASQUE+WARP directly
     * (no probe+reconnect, no scan, no Psiphon), verify real traffic
     * (ping through its SOCKS; Direct connect already gated on DNS+
     * HTTPS) and, for a US lock, the real WARP exit country. Success
     * is remembered like any Auto winner. Any failure returns false
     * and the caller runs the full scan/race — no feature removed.
     */
    private suspend fun tryAutoDirectFastPath(
        token: Long,
        settings: AdvancedSettingsData,
        lock: String,
        networkKey: String,
        autoStore: AutoModeStore,
    ): Boolean {
        val direct = EngineMode.UAC_DIRECT
        AutoRaceStore.probing(direct)
        AppLogRepository.info(
            LogSource.SERVICE,
            "[AUTO] fast path: TIP Direct MASQUE+WARP first " +
                "(lock=${lock.ifBlank { "none" }}, no Psiphon/scan/race)",
        )
        val started = System.currentTimeMillis()
        return try {
            val connected = withTimeoutOrNull(AUTO_FAST_DIRECT_TIMEOUT_MS) {
                connectDirectEngine(token, settings, lockCountry = "", fastAutomatic = true)
                true
            }
            if (connected != true) {
                AppLogRepository.warning(
                    LogSource.SERVICE,
                    "[AUTO] fast path Direct timed out after ${AUTO_FAST_DIRECT_TIMEOUT_MS}ms",
                )
                AutoRaceStore.failed(direct)
                return false
            }
            registerActiveExitSocks(direct, settings)
            val ping = com.tipstopnetwork.app.vpn.LivePing.measure(
                "127.0.0.1", settings.socksPort,
                com.tipstopnetwork.app.vpn.LivePing.TIMEOUT_MS,
            )
            if (ping == null || ping > AUTO_FAST_DIRECT_MAX_PING_MS) {
                AppLogRepository.warning(
                    LogSource.SERVICE,
                    "[AUTO] fast path Direct ping=${ping ?: -1}ms not excellent; racing instead",
                )
                AutoRaceStore.failed(direct)
                return false
            }
            val exit = withContext(Dispatchers.IO) {
                ExitIpInfoRepository.get(this@UacVpnService)
                    .lookupCountryFastBlocking(settings.socksPort, 6_000L)
            }
            val country = exit?.countryCode?.trim()?.uppercase().orEmpty()
            if (lock == "US" && country != "US") {
                AppLogRepository.warning(
                    LogSource.SERVICE,
                    "[AUTO] fast path WARP exit=${country.ifBlank { "unknown" }} is not US; racing for US lock",
                )
                AutoRaceStore.failed(direct)
                return false
            }
            if (lock.isEmpty() && exit == null) {
                // Ping proved real traffic; exit lookup is best-effort
                // without a lock (seeded later by the location card).
                AppLogRepository.info(
                    LogSource.SERVICE,
                    "[AUTO] fast path exit lookup unavailable; ping ${ping}ms verified traffic",
                )
            }
            AutoRaceStore.done(direct, ping, country.ifEmpty { null })
            autoStore.recordWinner(networkKey, direct, ping, lock)
            recordAutoMemory(autoStore, direct, settings, lock, networkKey, ping, exit)
            exit?.let { ExitIpInfoRepository.get(this).seedVerifiedExit(direct, it) }
            AutoRaceStore.finish(direct)
            AppLogRepository.success(
                LogSource.SERVICE,
                "[AUTO] fast path connected via TIP Direct MASQUE+WARP " +
                    "in ${System.currentTimeMillis() - started}ms ping=${ping}ms " +
                    "exit=${exit?.ipAddress ?: "?"} $country",
            )
            scheduleStabilityRescan(token, settings, lock)
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            AppLogRepository.warning(
                LogSource.SERVICE,
                "[AUTO] fast path Direct failed: " +
                    (error.message.orEmpty().ifBlank { error.javaClass.simpleName }).take(200),
            )
            AutoRaceStore.failed(direct)
            false
        }
    }

    private suspend fun connectAutoRace(
        token: Long,
        settings: AdvancedSettingsData,
        fallbackEngine: EngineMode,
    ) {
        val autoStore = AutoModeStore.get(this)
        val lock = autoStore.lockedCountrySnapshot()
        if (lock.isNotEmpty()) {
            AppLogRepository.info(LogSource.SERVICE, "[AUTO] country lock=$lock")
        }
        val snapshot = runCatching { fingerprintResolver.captureAdaptiveContext() }.getOrNull()
        val networkKey = snapshot?.let { autoBootstrapper.networkKey(it) }.orEmpty()

        // Fast reconnect (Armin's request, 2026-12-11): the last verified
        // Auto connection is remembered across restarts; try it directly
        // first — no race — with a bounded budget and the same exit
        // verification. Any failure falls through to the winner cache /
        // race below and counts as a strike against the memory.
        val memory = autoStore.lastConnection()
        // Remembered slow engines (Tor etc.) must not bypass the
        // upstream-like Direct MASQUE+WARP fast path for US/no-lock:
        // try fast first, remembered only if fast fails. Remembered
        // Direct itself is the fast path, so it stays instant.
        var fastPathTried = false
        if ((lock.isEmpty() || lock == "US") && memory != null &&
            autoMemoryStillValid(memory, lock) && !memory.engine.isDirect
        ) {
            fastPathTried = true
            AutoRaceStore.begin(listOf(EngineMode.UAC_DIRECT, memory.engine))
            if (tryAutoDirectFastPath(token, settings, lock, networkKey, autoStore)) return
            AppLogRepository.info(
                LogSource.SERVICE,
                "[AUTO] Direct fast path did not win; trying remembered ${memory.engine.id}",
            )
            runCatching { cleanupRoute() }
            ConnectionStateStore.markConnecting()
        }
        if (memory != null && autoMemoryStillValid(memory, lock)) {
            if (tryAutoFastReconnect(memory, token, settings, lock, networkKey)) return
        } else if (memory == null) {
            AppLogRepository.info(
                LogSource.SERVICE,
                "[AUTO] no remembered connection yet; racing (winner will be remembered)",
            )
        } else if (memory != null) {
            AppLogRepository.info(
                LogSource.SERVICE,
                "[AUTO] remembered connection ignored " +
                    "(lock or configuration changed since it was recorded)",
            )
        }

        // Fast path: this network already has a fresh winner (recorded
        // under the same country lock — the cache key includes it).
        val cached = autoStore.cachedWinner(networkKey, lock)
        if (!fastPathTried && (lock.isEmpty() || lock == "US") &&
            cached != null && !cached.isDirect
        ) {
            fastPathTried = true
            AutoRaceStore.begin(listOf(EngineMode.UAC_DIRECT, cached))
            if (tryAutoDirectFastPath(token, settings, lock, networkKey, autoStore)) return
            runCatching { cleanupRoute() }
            ConnectionStateStore.markConnecting()
        }
        if (cached != null) {
            AppLogRepository.info(LogSource.SERVICE, "[AUTO] cached winner=${cached.id} for this network")
            AutoRaceStore.begin(listOf(cached))
            AutoRaceStore.probing(cached)
            try {
                connectEngineByMode(cached, token, settings, lock)
                val verifiedExit = verifyAutoExitCountry(cached, settings, lock, strict = false)
                recordAutoMemory(autoStore, cached, settings, lock, networkKey, 0L, verifiedExit)
                verifiedExit?.let { ExitIpInfoRepository.get(this).seedVerifiedExit(cached, it) }
                AutoRaceStore.done(cached, 0L, lock.ifEmpty { null })
                AutoRaceStore.finish(cached)
                AppLogRepository.success(LogSource.SERVICE, "[AUTO] winner=${cached.id} (cached)")
                return
            } catch (cancelled: CancellationException) {
                AutoRaceStore.reset()
                throw cancelled
            } catch (error: Throwable) {
                AppLogRepository.warning(
                    LogSource.SERVICE,
                    "[AUTO] cached winner ${cached.id} failed (${error.message.orEmpty().take(120)}); racing",
                )
                autoStore.clearWinner(networkKey, lock)
                runCatching { cleanupRoute() }
                ConnectionStateStore.markConnecting()
            }
        }

        // Probe order: cheapest/most-likely first, Tor last (slowest
        // bootstrap). TIP Direct and TIP PoW share the Aether core, so they
        // are variants of one family: Direct (no Psiphon) is probed first
        // and an early-exit win there skips PoW entirely. TIP Panel sits
        // after Direct: its selected config is a real foreign exit but
        // depends on the panel server, so the cheap local engines go first;
        // with no imported config its probe fails fast and is skipped.
        // TIP SSH sits after Panel: a real foreign exit, but it depends on
        // the user's server; unconfigured, its probe returns null at once.
        // Under a lock, fast-fail engines go first and engines that
        // cannot deliver the locked country at all are skipped by
        // pre-check (no budget burned); probes share SOCKS ports and
        // native cores, so they stay sequential — the win is ordering
        // plus instant skips, not unsafe parallelism.
        val order = if (lock.isEmpty()) {
            listOf(
                EngineMode.XRAY_CF,
                EngineMode.GEPH,
                EngineMode.UAC_DIRECT,
                EngineMode.PANEL,
                EngineMode.SSH,
                EngineMode.UAC_POW,
                EngineMode.TOR_WEBTUNNEL,
            )
        } else {
            // Any locked country: engines that can deliver a chosen
            // exit by construction first — PoW (Psiphon region), Xray
            // (clean-IP/config scan with verified exit), Tor
            // (ExitNodes) — then user-config engines, Direct last
            // (same Psiphon chain as PoW, or a configured Gate/Riseup
            // relay). Unconfigured Panel/SSH skip instantly below.
            // Previously Panel>SSH>Geph burned the race budget before
            // the DE-capable engines even started.
            com.tipstopnetwork.app.auto.AutoLockScan.LOCKED_ENGINE_IDS.mapNotNull { id ->
                EngineMode.entries.firstOrNull { it.id == id }
            }
        }
        // Per-operator filtering profile (Armin): detected operator
        // (SIM MCC/MNC + network/ASN provider) drives engine order and
        // the clean-IP/config scan scope (per-network ranking keys).
        val operatorClass = snapshot?.fingerprint?.carrierClass.orEmpty()
        val operatorLabel = when (operatorClass) {
            "irancell" -> "Irancell / ایرانسل"
            "mci" -> "MCI / همراه اول"
            "rightel" -> "Rightel / رایتل"
            "shatel" -> "Shatel / شاتل"
            "tci" -> "TCI / مخابرات"
            "mobinnet" -> "MobinNet / مبین‌نت"
            "fixed" -> snapshot?.fingerprint?.networkProvider
                ?.takeIf { it.isNotBlank() && it != "fixed" } ?: "Fixed / ثابت"
            else -> snapshot?.fingerprint?.networkProvider
                ?.takeIf { it.isNotBlank() && it != "unknown" } ?: "Unknown / نامشخص"
        }
        val operatorPreferred = when (operatorClass) {
            // Irancell: MASQUE/PoW family historically strongest.
            "irancell" -> listOf(
                EngineMode.UAC_POW, EngineMode.UAC_DIRECT, EngineMode.XRAY_CF,
                EngineMode.GEPH, EngineMode.PANEL, EngineMode.SSH, EngineMode.TOR_WEBTUNNEL,
            )
            // MCI: heavy SNI filtering; Xray clean configs + Direct first.
            "mci" -> listOf(
                EngineMode.XRAY_CF, EngineMode.UAC_DIRECT, EngineMode.UAC_POW,
                EngineMode.GEPH, EngineMode.PANEL, EngineMode.SSH, EngineMode.TOR_WEBTUNNEL,
            )
            // Rightel/Shatel mobile: Xray + PoW first.
            "rightel", "shatel" -> listOf(
                EngineMode.XRAY_CF, EngineMode.UAC_POW, EngineMode.UAC_DIRECT,
                EngineMode.GEPH, EngineMode.PANEL, EngineMode.SSH, EngineMode.TOR_WEBTUNNEL,
            )
            // TCI/fixed lines: clean-IP Xray + Direct shine.
            "tci", "fixed", "mobinnet", "asiatech", "hiweb", "parsonline", "pishgaman" -> listOf(
                EngineMode.XRAY_CF, EngineMode.UAC_DIRECT, EngineMode.PANEL,
                EngineMode.SSH, EngineMode.UAC_POW, EngineMode.GEPH, EngineMode.TOR_WEBTUNNEL,
            )
            else -> order
        }
        val orderedForOperator = if (lock.isEmpty()) {
            // Xray first: parallel scan ranks verified configs in ~8s;
            // a <=800ms ranked config wins immediately instead of
            // burning PoW/Direct budgets first (127s race, 2026-12-12).
            listOf(EngineMode.XRAY_CF) + order
                .filter { it != EngineMode.XRAY_CF }
                .sortedBy { engine ->
                    operatorPreferred.indexOf(engine).takeIf { it >= 0 } ?: Int.MAX_VALUE
                }
        } else {
            // Locked: keep the location-capable order for any country;
            // operator awareness lives in the clean-IP/config scan
            // (per-operator pool) and PoW's carrier handling.
            order
        }
        AppLogRepository.info(
            LogSource.SERVICE,
            "[AUTO] operator=$operatorLabel class=$operatorClass " +
                "asn=${snapshot?.fingerprint?.networkAsn} order=" +
                orderedForOperator.joinToString(">") { it.id },
        )
        AutoRaceStore.begin(orderedForOperator)
        AutoRaceStore.operator(operatorLabel)
        // FAST PATH (Armin-approved, upstream-like): Auto no-lock — and
        // a US lock, where a verified WARP US exit satisfies it — tries
        // TIP Direct MASQUE+WARP (AUTOMATIC, no Psiphon) FIRST, before
        // any Xray scan/Tor/PoW race. Real-traffic verified (Direct's
        // own DNS/HTTPS gate + ping + exit lookup); only failure,
        // timeout, slow ping or a non-US WARP exit falls back to the
        // full scan/race below. Nothing is removed.
        if (!fastPathTried && (lock.isEmpty() || lock == "US")) {
            fastPathTried = true
            if (tryAutoDirectFastPath(token, settings, lock, networkKey, autoStore)) return
            AppLogRepository.info(
                LogSource.SERVICE,
                "[AUTO] Direct fast path did not win; falling back to full scan/race",
            )
            runCatching { cleanupRoute() }
            ConnectionStateStore.markConnecting()
            AutoRaceStore.begin(orderedForOperator)
            AutoRaceStore.operator(operatorLabel)
        }
        // Parallel clean-IP/config scan while engines probe (Armin):
        // verified configs + clean-IP champion feed this race's Xray
        // probe and the next connect; shown as a live step.
        AutoRaceStore.scan(
            if (lock.isEmpty()) {
                "در حال اسکن آی‌پی تمیز و کانفیگ برای اینترنت شما… / Scanning clean IPs & configs for your network…"
            } else {
                "در حال اسکن آی‌پی تمیز و کانفیگ $lock برای اینترنت شما… / Scanning clean IPs & $lock configs for your network…"
            },
        )
        if (snapshot == null) {
            AutoRaceStore.scan("اسکن موازی اجرا نشد: شبکه شناسایی نشد / scan skipped: no network snapshot")
            AppLogRepository.warning(LogSource.SERVICE, "[AUTO] parallel scan skipped: no network snapshot")
        }
        val parallelScan = snapshot?.let { snap ->
            serviceScope.launch {
                val systemDns = runCatching {
                    val cm = getSystemService(android.net.ConnectivityManager::class.java)
                    snap.network?.let { cm?.getLinkProperties(it)?.dnsServers }.orEmpty()
                        .filterIsInstance<java.net.Inet4Address>()
                }.getOrDefault(emptyList())
                runCatching {
                    autoBootstrapper.backgroundScan(snap, settings, systemDns, lock, onNote = { note ->
                        AutoRaceStore.scan(note)
                    })
                }
            }
        }
        val results = java.util.Collections.synchronizedList(mutableListOf<Pair<EngineMode, Long>>())
        val probed = java.util.Collections.synchronizedSet(mutableSetOf<EngineMode>())
        val failReasons = java.util.Collections.synchronizedList(mutableListOf<String>())
        var earlyWinner: EngineMode? = null
        val raceDeadlineMs = System.currentTimeMillis() +
            if (lock.isEmpty()) AUTO_RACE_DEADLINE_MS else AUTO_LOCK_RACE_DEADLINE_MS

        suspend fun probeOne(engine: EngineMode): Boolean {
            // Returns true on an excellent verified ping (early exit).
            if (token != generation.get()) throw CancellationException("stale connect generation")
            probed += engine
            if (fastPathTried && lock.isEmpty() && engine.isDirect) {
                AutoRaceStore.skipped(engine)
                failReasons += "TIP Direct: مسیر سریع قبلاً تست شد (fast path already tried)"
                return false
            }
            val skipReason = autoLockSkipReason(engine, lock)
            if (skipReason != null) {
                AutoRaceStore.skipped(engine)
                failReasons += "${autoEngineLabel(engine)}: $skipReason"
                AppLogRepository.info(
                    LogSource.SERVICE,
                    "[AUTO] probe engine=${engine.id} skipped ($skipReason)",
                )
                return false
            }
            val remainingMs = raceDeadlineMs - System.currentTimeMillis()
            if (remainingMs < AUTO_MIN_PROBE_BUDGET_MS) {
                AutoRaceStore.skipped(engine)
                failReasons += "${autoEngineLabel(engine)}: " +
                    "بودجه کافی برای تلاش واقعی نمونده (insufficient race budget: ${remainingMs}ms)"
                AppLogRepository.warning(
                    LogSource.SERVICE,
                    "[AUTO] probe engine=${engine.id} skipped (insufficient budget ${remainingMs}ms)",
                )
                return false
            }
            AutoRaceStore.probing(engine)
            val outcome = probeEngine(engine, settings, snapshot, lock, remainingMs)
            val ping = outcome?.pingMs
            if (outcome != null && ping != null) {
                AutoRaceStore.done(engine, ping, outcome.exitCountry)
                results += engine to ping
                AppLogRepository.info(
                    LogSource.SERVICE,
                    "[AUTO] probe engine=${engine.id} ping=${ping}ms" +
                        (outcome.exitCountry?.let { " exit=$it" } ?: ""),
                )
                val earlyExitMs = if (lock.isEmpty()) {
                    AUTO_EARLY_EXIT_PING_MS
                } else {
                    AUTO_LOCK_EARLY_EXIT_PING_MS
                }
                val lockVerified = lock.isEmpty() ||
                    outcome.exitCountry?.trim()?.uppercase() == lock
                if (lockVerified && ping <= earlyExitMs) {
                    AppLogRepository.info(
                        LogSource.SERVICE,
                        "[AUTO] early exit: ${engine.id} at ${ping}ms is good enough",
                    )
                    return true
                }
            } else {
                AutoRaceStore.failed(engine)
                failReasons += "${autoEngineLabel(engine)}: " +
                    "خروجی ${lock.ifBlank { "آزاد" }} تأیید نشد (no verified ${lock.ifBlank { "exit" }})"
                AppLogRepository.warning(LogSource.SERVICE, "[AUTO] probe engine=${engine.id} failed (no verified ${lock.ifBlank { "exit" }} within budget; see engine log above)")
            }
            return false
        }

        // Parallel lanes (was fully serial: PoW 25s + Xray scans + Tor
        // bootstrap stacked to ~85s). Lane A owns settings.socksPort +
        // the Aether core (PoW, Direct, Panel); lane B uses only
        // dedicated/free ports (Xray batch, Tor own SOCKS, SSH, Geph).
        // An excellent verified ping in either lane cancels the other.
        val laneA = orderedForOperator.filter {
            it.isPow || it.isDirect || it.isPanel
        }
        val laneB = orderedForOperator.filter { it !in laneA }
        AppLogRepository.info(
            LogSource.SERVICE,
            "[AUTO] race lanes A=${laneA.joinToString(">") { it.id }} " +
                "B=${laneB.joinToString(">") { it.id }}",
        )
        supervisorScope {
            val excellent = Channel<EngineMode?>(Channel.UNLIMITED)
            val lanes = listOf(laneA, laneB).filter { it.isNotEmpty() }.map { lane ->
                async {
                    for (engine in lane) {
                        if (probeOne(engine)) {
                            excellent.trySend(engine)
                            break
                        }
                    }
                }
            }
            val winnerJob = async {
                val winner = withTimeoutOrNull(
                    (raceDeadlineMs - System.currentTimeMillis()).coerceAtLeast(1_000L),
                ) { excellent.receive() }
                winner
            }
            // Wait for excellent winner or both lanes to finish.
            var lanesDone = false
            val laneWatcher = async {
                lanes.forEach { runCatching { it.await() } }
                lanesDone = true
                excellent.trySend(null) // wake receiver: lanes finished, no excellent winner
            }
            val received = winnerJob.await()
            laneWatcher.cancel()
            if (received != null && results.any { it.first == received }) {
                earlyWinner = received
                lanes.forEach { it.cancel() }
                // Give cancelled probes a short grace to stop their
                // cores before the winner connect reuses ports.
                withTimeoutOrNull(2_000L) { lanes.forEach { runCatching { it.join() } } }
            } else {
                lanes.forEach { runCatching { it.await() } }
            }
            excellent.close()
        }
        order.filter { it !in probed }.forEach { AutoRaceStore.skipped(it) }

        val ranked = synchronized(results) { results.toList() }.sortedBy { it.second }.map { it.first }
        // Under a country lock the fallback engine is only a candidate
        // when it was probed into the locked country, or when every probe
        // failed — then it connects under the same lock constraints and
        // its exit is verified strictly, so it can never silently land
        // in another country.
        val candidates = when {
            earlyWinner != null -> listOf(earlyWinner) + ranked.filter { it != earlyWinner }
            ranked.isNotEmpty() -> ranked +
                listOf(fallbackEngine).filter { it !in ranked && lock.isEmpty() }
            else -> listOf(fallbackEngine)
        }
        if (ranked.isEmpty() && earlyWinner == null && lock.isNotEmpty()) {
            // Every engine just failed its probe under this lock;
            // retrying the fallback would burn the same budgets again
            // for the same answer. Fail honestly, with reasons.
            AutoRaceStore.finish(null)
            val detail = synchronized(failReasons) { failReasons.toList() }.joinToString("؛ ")
            AppLogRepository.warning(
                LogSource.SERVICE,
                "[AUTO] no engine could exit in locked country $lock: $detail",
            )
            throw AutoCountryLockException(lock, detail = detail)
        }
        if (ranked.isEmpty() && earlyWinner == null) {
            AppLogRepository.warning(
                LogSource.SERVICE,
                "[AUTO] every probe failed; falling back to ${fallbackEngine.id}",
            )
        }

        var lastError: Throwable? = null
        for ((index, candidate) in candidates.withIndex()) {
            if (index > 1) break // winner + one fallback attempt, then surface the error
            coroutineContext.ensureActive()
            if (token != generation.get()) throw CancellationException("stale connect generation")
            try {
                AppLogRepository.info(LogSource.SERVICE, "[AUTO] winner=${candidate.id}")
                connectEngineByMode(candidate, token, settings, lock)
                // Safety net: a probed winner was already verified, so an
                // unverifiable lookup only logs; the unprobed fallback
                // must prove the locked country or fail honestly.
                val verifiedExit = verifyAutoExitCountry(
                    candidate,
                    settings,
                    lock,
                    strict = candidate !in ranked && earlyWinner == null,
                )
                val ping = results.firstOrNull { it.first == candidate }?.second ?: 0L
                autoStore.recordWinner(networkKey, candidate, ping, lock)
                recordAutoMemory(autoStore, candidate, settings, lock, networkKey, ping, verifiedExit)
                verifiedExit?.let { ExitIpInfoRepository.get(this).seedVerifiedExit(candidate, it) }
                AutoRaceStore.finish(candidate)
                AppLogRepository.success(
                    LogSource.SERVICE,
                    "[AUTO] connected via ${candidate.id}" + if (ping > 0) " (probe ${ping}ms)" else "",
                )
                if (!candidate.isTor) runCatching { torCoordinator.stop() }
                scheduleStabilityRescan(token, settings, lock)
                return
            } catch (cancelled: CancellationException) {
                AutoRaceStore.reset()
                throw cancelled
            } catch (error: Throwable) {
                lastError = error
                AppLogRepository.warning(
                    LogSource.SERVICE,
                    "[AUTO] ${candidate.id} connect failed (${error.message.orEmpty().take(120)})" +
                        if (index == 0 && candidates.size > 1) "; trying next best" else "",
                )
                if (index == 0 && candidates.size > 1) {
                    runCatching { cleanupRoute() }
                    ConnectionStateStore.markConnecting()
                }
            }
        }
        AutoRaceStore.finish(null)
        if (lock.isNotEmpty() && lastError !is AutoCountryLockException) {
            AppLogRepository.warning(
                LogSource.SERVICE,
                "[AUTO] no engine could exit in locked country $lock: " +
                    lastError?.message.orEmpty().take(160),
            )
            throw AutoCountryLockException(lock, lastError, failReasons.joinToString("؛ "))
        }
        throw lastError ?: IllegalStateException("Auto connect failed")
    }

    /**
     * Opaque fingerprint of the configuration [engine] would connect
     * with right now, stored in the last-connection memory so the fast
     * reconnect only runs while that exact configuration still exists
     * and is still selected. Never contains credentials: the SSH
     * endpoint is hashed, Panel/Xray use their config/profile ids.
     */
    private fun autoConfigIdentity(engine: EngineMode): String = when {
        engine.isPanel -> {
            val state = PanelStore.get(this).snapshot()
            "panel:" + (state.selectedConfig?.id ?: "")
        }
        engine.isSsh -> {
            val ssh = SshSettingsStore.get(this).snapshot()
            if (!ssh.isConfigured) {
                "ssh:unconfigured"
            } else {
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest("${ssh.host}:${ssh.port}:${ssh.username}".toByteArray())
                    .joinToString("") { "%02x".format(it) }
                "ssh:$digest"
            }
        }
        engine.isGeph -> {
            val geph = GephStore.get(this).snapshot()
            "geph:${geph.countryCode}:${geph.city}"
        }
        engine.isDirect -> {
            val direct = DirectEngineStore.get(this).snapshot().validated()
            "direct:${direct.exitCountryCode}:${direct.wireGuardOverDirect}:${direct.scanMode.id}"
        }
        engine.isPow -> {
            val pow = PowEngineStore.get(this).snapshot().validated()
            "pow:${pow.exitCountryCode}:${pow.exitMode}"
        }
        engine.isTor -> {
            val tor = TorEngineStore.get(this).snapshot().validated()
            "tor:${tor.exitCountryCode}:${tor.fastExit}"
        }
        else -> {
            // Xray: the selected profile, plus the endpoint that actually
            // connected last time when the Auto profile picked a candidate.
            val profile = profileStore.selectedProfile()
            val endpoint = profileStore.activeEndpoint()
            if (profile.isAuto && endpoint != null) {
                "xray:${profile.id}:${endpoint.host}:${endpoint.port}"
            } else {
                "xray:${profile.id}:${profile.serverHost}:${profile.serverPort}"
            }
        }
    }

    /**
     * The remembered connection may be retried only under the same
     * country lock it was recorded with and while its configuration is
     * still the selected one (a deleted Panel config, a changed SSH
     * server or a different Xray profile all change the identity).
     */
    private fun autoMemoryStillValid(memory: AutoLastConnection, lock: String): Boolean {
        if (memory.lockCountry != lock) return false
        if (memory.configIdentity.isBlank()) return false
        if (memory.engine.isPanel) {
            val configId = memory.configIdentity.removePrefix("panel:")
            val exists = PanelStore.get(this).snapshot().configs.any { it.id == configId }
            if (!exists) return false
        }
        if (memory.engine.isSsh && !SshSettingsStore.get(this).snapshot().isConfigured) {
            return false
        }
        return autoConfigIdentity(memory.engine) == memory.configIdentity
    }

    /**
     * Bounded budget for one fast-reconnect attempt. Cheap engines get
     * 12 s; the Aether family and Tor legitimately need longer to bring
     * their tunnels up even on the remembered path, so their cap is
     * higher — the saving versus a race is skipping every other
     * engine's probe, not rushing the winner's own startup.
     */
    private fun autoFastBudgetMs(engine: EngineMode): Long = when (engine) {
        EngineMode.XRAY_CF, EngineMode.PANEL, EngineMode.SSH -> 12_000L
        EngineMode.GEPH -> 15_000L
        EngineMode.UAC_DIRECT, EngineMode.UAC_POW -> 30_000L
        EngineMode.TOR_WEBTUNNEL -> 45_000L
    }

    /**
     * Try the remembered connection directly. Returns true when it
     * connected and verified; false after cleaning up so the caller
     * falls through to the winner cache / race. Connected is only ever
     * published by the engine connect path itself after real traffic,
     * and a verified wrong-country exit under a lock tears it down.
     */
    private suspend fun tryAutoFastReconnect(
        memory: AutoLastConnection,
        token: Long,
        settings: AdvancedSettingsData,
        lock: String,
        networkKey: String,
    ): Boolean {
        val engine = memory.engine
        val budgetMs = autoFastBudgetMs(engine)
        AppLogRepository.info(
            LogSource.SERVICE,
            "[AUTO] fast reconnect via ${engine.id} " +
                "(remembered exit ${memory.exitIp.ifBlank { "?" }}" +
                (memory.exitCountry.takeIf { it.isNotEmpty() }?.let { " $it" } ?: "") +
                ", budget ${budgetMs / 1000}s)",
        )
        AutoRaceStore.begin(listOf(engine))
        AutoRaceStore.probing(engine)
        val startedAt = System.currentTimeMillis()
        return try {
            // Holder so a null verified exit (no lock / Geph /
            // unverifiable) is not mistaken for a timeout.
            var verifiedExit: ExitIpInfo? = null
            val finished = withTimeoutOrNull(budgetMs) {
                connectEngineByMode(engine, token, settings, lock)
                // The memory was recorded under this same lock with a
                // verified exit, so an unverifiable lookup only logs;
                // a verified mismatch still tears the attempt down.
                verifiedExit = verifyAutoExitCountry(engine, settings, lock, strict = false)
                true
            }
            if (finished != true) {
                throw IllegalStateException(
                    "fast reconnect timed out after ${budgetMs / 1000}s",
                )
            }
            val elapsedMs = System.currentTimeMillis() - startedAt
            // No extra exit lookup here: the fast path stays inside
            // its budget and keeps the remembered exit when the
            // verification lookup did not produce a fresh one.
            recordAutoMemory(
                AutoModeStore.get(this), engine, settings, lock, networkKey,
                memory.pingMs, verifiedExit,
                captureIfMissing = false,
                fallbackExitIp = memory.exitIp,
                fallbackExitCountry = memory.exitCountry,
            )
            val seedExit = verifiedExit ?: memory.exitIp.takeIf { it.isNotBlank() }?.let { ip ->
                ExitIpInfo(
                    ipAddress = ip, isp = "", city = "", region = "",
                    country = "", countryCode = memory.exitCountry,
                    provider = "auto-memory", fetchedAtMs = System.currentTimeMillis(),
                )
            }
            seedExit?.let { ExitIpInfoRepository.get(this).seedVerifiedExit(engine, it) }
            AutoRaceStore.done(engine, memory.pingMs, lock.ifEmpty { null })
            AutoRaceStore.finish(engine)
            AppLogRepository.success(
                LogSource.SERVICE,
                "[AUTO] fast reconnect connected via ${engine.id} in ${elapsedMs}ms",
            )
            true
        } catch (cancelled: CancellationException) {
            AutoRaceStore.reset()
            throw cancelled
        } catch (error: Throwable) {
            val strikes = AutoModeStore.get(this).recordLastConnectionFailure()
            AppLogRepository.warning(
                LogSource.SERVICE,
                "[AUTO] fast reconnect via ${engine.id} failed " +
                    "(${error.message.orEmpty().take(120)}); strike $strikes" +
                    if (strikes >= AutoModeStore.LAST_CONNECTION_MAX_FAILURES) {
                        ", memory dropped"
                    } else {
                        ""
                    } + "; racing",
            )
            runCatching { cleanupRoute() }
            ConnectionStateStore.markConnecting()
            false
        }
    }

    /**
     * Best-effort exit capture for the memory record. Geph is skipped:
     * IP sites mis-geolocate its exits and its broker country is the
     * ground truth, so only the country is remembered for it.
     */
    private suspend fun captureAutoExit(
        engine: EngineMode,
        settings: AdvancedSettingsData,
    ): ExitIpInfo? {
        if (engine.isGeph) return null
        val port = activeSocksPort(engine, settings)
        if (port <= 0) return null
        return withTimeoutOrNull(6_000L) {
            withContext(Dispatchers.IO) {
                ExitIpInfoRepository.get(this@UacVpnService).lookupViaBlocking(port)
            }
        }
    }

    /** Persist a verified Auto success as the new last-connection memory. */
    private suspend fun recordAutoMemory(
        autoStore: AutoModeStore,
        engine: EngineMode,
        settings: AdvancedSettingsData,
        lock: String,
        networkKey: String,
        pingMs: Long,
        verifiedExit: ExitIpInfo?,
        captureIfMissing: Boolean = true,
        fallbackExitIp: String = "",
        fallbackExitCountry: String = "",
    ) {
        val exit = verifiedExit
            ?: if (captureIfMissing) captureAutoExit(engine, settings) else null
        val exitCountry = when {
            exit != null -> exit.countryCode.trim().uppercase()
            fallbackExitCountry.isNotEmpty() -> fallbackExitCountry
            engine.isGeph -> lock.ifEmpty { GephStore.get(this).snapshot().countryCode }
            else -> lock
        }
        autoStore.recordLastConnection(
            engine = engine,
            configIdentity = autoConfigIdentity(engine),
            lockCountry = lock,
            exitIp = exit?.ipAddress?.ifBlank { fallbackExitIp } ?: fallbackExitIp,
            exitCountry = exitCountry,
            pingMs = pingMs,
            networkKey = networkKey,
        )
        AppLogRepository.info(
            LogSource.SERVICE,
            "[AUTO] remembered connection engine=${engine.id} " +
                "exit=${exit?.ipAddress?.ifBlank { "?" } ?: "?"}" +
                (exitCountry.takeIf { it.isNotEmpty() }?.let { " $it" } ?: ""),
        )
    }

    /**
     * Post-connect exit check for the Auto country lock. A verified
     * mismatch always tears the candidate down (the caller tries the next
     * one); an unverifiable lookup only fails when [strict] — the
     * unprobed fallback — because a probed winner already proved its
     * exit country during the probe. Geph is exempt from the IP lookup:
     * its broker-reported session country is the ground truth (IP sites
     * mis-geolocate Geph exits) and was checked in probe/connect.
     */
    private suspend fun verifyAutoExitCountry(
        engine: EngineMode,
        settings: AdvancedSettingsData,
        lock: String,
        strict: Boolean,
    ): ExitIpInfo? {
        if (lock.isEmpty() || engine.isGeph) return null
        val port = activeSocksPort(engine, settings)
        if (port <= 0) {
            if (strict) throw AutoCountryLockException(lock)
            AppLogRepository.warning(
                LogSource.SERVICE,
                "[AUTO] exit country unverifiable for ${engine.id} (no SOCKS port); " +
                    "probe had verified lock $lock",
            )
            return null
        }
        val verified = withContext(Dispatchers.IO) {
            ExitIpInfoRepository.get(this@UacVpnService).lookupCountryFastBlocking(port, 6_000L)
        }
        val rawCountry = verified?.countryCode?.trim()?.uppercase().orEmpty()
        // T1/A1/A2 are Tor/anonymous-proxy geo codes, not a country:
        // treat as unknown, never a lock mismatch/teardown/strike.
        val country = if (rawCountry in setOf("T1", "A1", "A2", "XX", "UNKNOWN")) "" else rawCountry
        if (country.isEmpty() && rawCountry.isNotEmpty() && engine.isTor) {
            AppLogRepository.info(
                LogSource.SERVICE,
                "[AUTO] Tor exit geo=$rawCountry unknown; ExitNodes={$lock} strict pinned, " +
                    "requesting new circuit instead of tearing down",
            )
            runCatching { torCoordinator.requestNewCircuit() }
        }
        when {
            country == lock -> AppLogRepository.info(
                LogSource.SERVICE,
                "[AUTO] verified exit country=$country via ${engine.id} (lock $lock)",
            )
            country.isNotEmpty() -> {
                AppLogRepository.warning(
                    LogSource.SERVICE,
                    "[AUTO] ${engine.id} exit country=$country does not match lock $lock; tearing down",
                )
                runCatching { cleanupRoute() }
                ConnectionStateStore.markConnecting()
                throw AutoCountryLockException(lock)
            }
            strict -> {
                runCatching { cleanupRoute() }
                ConnectionStateStore.markConnecting()
                throw AutoCountryLockException(lock)
            }
            else -> AppLogRepository.warning(
                LogSource.SERVICE,
                "[AUTO] exit country unverifiable via ${engine.id}; probe had verified lock $lock",
            )
        }
        return verified
    }

    private fun autoEngineLabel(engine: EngineMode): String = when {
        engine.isPow -> "TIP PoW"
        engine.isDirect -> "TIP Direct"
        engine.isGeph -> "Geph"
        engine.isPanel -> "TIP Panel"
        engine.isSsh -> "TIP SSH"
        engine.isTor -> "Tor"
        else -> "Xray"
    }

    /**
     * Instant lock pre-check: a bilingual reason when [engine] cannot
     * deliver [lock] at all, so its probe is skipped with zero budget
     * burned (Armin's TR hang: Psiphon has no TR egress, Geph listed
     * no TR exit, Tor has no usable TR exit). Null = worth probing.
     * Xray/Panel/SSH depend on user configs, so they always probe
     * (Xray candidates are pre-filtered inside the bootstrapper).
     */
    private fun autoLockSkipReason(engine: EngineMode, lock: String): String? {
        if (lock.isEmpty()) return null
        return when {
            engine.isPow -> {
                val cached = PowEngineStore.get(this).availableRegions()
                if (PowRegions.hasEgress(lock, cached)) {
                    null
                } else {
                    "سایفون خروجی $lock نداره (Psiphon has no $lock exit)"
                }
            }
            engine.isDirect -> {
                // Direct can guarantee a locked country two ways: a
                // user-configured VPN Gate / Riseup relay for that
                // country (verified in GateExit), or its Psiphon chain
                // (region-verified). Only skip when neither can.
                val provider = DirectEngineStore.get(this).snapshot().validated().exitProvider
                val gateLike = provider == com.tipstopnetwork.app.engine.direct.DirectExitProvider.VPN_GATE ||
                    provider == com.tipstopnetwork.app.engine.direct.DirectExitProvider.RISEUP
                val cached = PowEngineStore.get(this).availableRegions()
                when {
                    gateLike -> null
                    PowRegions.hasEgress(lock, cached) -> null
                    else -> "دایرکت خروجی تضمینی $lock نداره " +
                        "(Direct has no guaranteed $lock exit: no Gate/Riseup relay, no Psiphon egress)"
                }
            }
            engine.isTor ->
                if (lock in AutoLockCountries.TOR_EXIT_COUNTRIES) {
                    null
                } else {
                    "تور خروجی قابل‌استفاده $lock نداره (no usable Tor $lock exit)"
                }
            engine.isGeph -> {
                val exits = GephStore.get(this).exits.value
                when {
                    exits.isEmpty() -> null // unknown yet; probe decides
                    exits.any { it.country == lock } -> null
                    else -> "Geph خروجی $lock نداره (Geph has no $lock exit)"
                }
            }
            engine.isPanel ->
                if (PanelStore.get(this).snapshot().configs.isEmpty()) {
                    "کانفیگ پنلی وارد نشده (no panel config)"
                } else {
                    null
                }
            engine.isSsh ->
                if (SshSettingsStore.get(this).snapshot().isConfigured) {
                    null
                } else {
                    "سرور SSH تنظیم نشده (SSH not configured)"
                }
            else -> null
        }
    }

    /** One engine probe with its budget; null on failure/timeout. Always leaves the core stopped. */
    private suspend fun probeEngine(
        engine: EngineMode,
        settings: AdvancedSettingsData,
        snapshot: UnderlyingNetworkSnapshot?,
        lockCountry: String = "",
        capMs: Long = Long.MAX_VALUE,
    ): AutoProbeOutcome? = coroutineScope {
        // Under a lock budgets shrink: a locked exit either comes up
        // promptly or the country is simply not deliverable now, and
        // the user must not stare at «در حال اتصال» for minutes.
        val locked = lockCountry.isNotBlank()
        val budgetMs = when (engine) {
            EngineMode.GEPH -> if (locked) 20_000L else 20_000L
            EngineMode.UAC_POW -> if (locked) 150_000L else 20_000L
            EngineMode.UAC_DIRECT -> if (locked) 160_000L else 18_000L
            EngineMode.XRAY_CF -> if (locked) 60_000L else 20_000L
            EngineMode.TOR_WEBTUNNEL -> if (locked) 45_000L else 40_000L
            EngineMode.PANEL -> if (locked) 15_000L else 25_000L
            EngineMode.SSH -> if (locked) 15_000L else 25_000L
        }
        val timeoutMs = minOf(budgetMs, capMs).coerceAtLeast(1_000L)
        val deferred = async {
            runCatching {
                when (engine) {
                    EngineMode.GEPH -> gephCoordinator.probe(timeoutMs, lockCountry)
                    EngineMode.UAC_POW -> powCoordinator.probe(settings, lockCountry)
                    EngineMode.UAC_DIRECT -> directCoordinator.probe(settings, lockCountry)
                    EngineMode.TOR_WEBTUNNEL -> torCoordinator.probe(settings, lockCountry)
                    EngineMode.XRAY_CF -> probeXray(settings, snapshot, lockCountry)
                    EngineMode.PANEL -> panelCoordinator.probe(settings, timeoutMs, lockCountry)
                    EngineMode.SSH -> sshCoordinator.probe(settings, timeoutMs, lockCountry)
                }
            }.getOrNull()
        }
        val outcome = withTimeoutOrNull(timeoutMs) { deferred.await() }
        if (outcome == null && !deferred.isCompleted) {
            // Timed out: cancel and give blocking native calls a grace window
            // to unwind, then force the core down so the next probe starts
            // from a clean slate (several probes share the SOCKS port).
            deferred.cancel()
            // Short grace only: disconnect/race must move on promptly
            // (<2s); the force-stop below unwinds blocking native work.
            withTimeoutOrNull(1_500L) { deferred.join() }
            runCatching {
                when (engine) {
                    EngineMode.GEPH -> gephCoordinator.stop()
                    EngineMode.UAC_POW -> powCoordinator.stop()
                    EngineMode.UAC_DIRECT -> directCoordinator.stop()
                    EngineMode.TOR_WEBTUNNEL -> torCoordinator.stop()
                    EngineMode.XRAY_CF -> Unit
                    EngineMode.PANEL -> panelCoordinator.stop()
                    EngineMode.SSH -> sshCoordinator.stop()
                }
            }
        }
        outcome?.takeIf { it.pingMs > 0 }
    }

    /**
     * Xray probe: a manual profile is measured with the existing temporary-
     * SOCKS latency tester; the Auto profile reuses the per-network ranking
     * when fresh, else runs the capped bootstrap screening once.
     */
    private suspend fun probeXray(
        settings: AdvancedSettingsData,
        snapshot: UnderlyingNetworkSnapshot?,
        lockCountry: String = "",
    ): AutoProbeOutcome? {
        val lock = lockCountry.trim().uppercase()
        val profile = profileStore.selectedProfile()
        if (!profile.isAuto) {
            if (lock.isNotEmpty()) {
                val country = runCatching {
                    val direct = DirectCompatProfileParser.parse(profile)
                    direct?.let {
                        ProfileCountryRepository.get(this)
                            .resolutionFor(profile, ProfileEndpoint(it.address, it.port))
                            ?.country?.countryCode
                    }
                }.getOrNull() ?: profile.country.countryCode
                if (country?.trim()?.uppercase() != lock) {
                    AppLogRepository.warning(
                        LogSource.SERVICE,
                        "[AUTO] Xray manual profile country=" +
                            "${country?.trim()?.uppercase().orEmpty().ifBlank { "unknown" }} " +
                            "does not match lock $lock",
                    )
                    return null
                }
            }
            val ping = runCatching { latencyTester.measure(profile) }.getOrNull()
                ?: return null
            return AutoProbeOutcome(ping, lock.ifEmpty { null })
        }
        val snap = snapshot ?: return null
        // The per-network+location ranking only ever contains
        // candidates whose real exit was verified in the locked
        // country (bootstrap's verdict step), so a healthy entry for
        // this lock wins directly — no re-screening, no duplicate
        // batch, no second exit verification.
        autoBootstrapper.healthy(snap, lockCountry = lock).firstOrNull()?.let {
            return AutoProbeOutcome(it.delayMs, lock.ifEmpty { null })
        }
        val systemDns = runCatching {
            val cm = getSystemService(android.net.ConnectivityManager::class.java)
            snap.network?.let { cm?.getLinkProperties(it)?.dnsServers }.orEmpty()
                .filterIsInstance<java.net.Inet4Address>()
        }.getOrDefault(emptyList())
        // Single-flight inside the bootstrapper: this shares the
        // parallel scan's screening instead of duplicating it.
        val ranked = runCatching { autoBootstrapper.bootstrap(snap, settings, systemDns, lock) }
            .getOrDefault(emptyList())
        AutoBootstrapStore.reset()
        if (lock.isNotEmpty() && ranked.isEmpty()) {
            AppLogRepository.warning(
                LogSource.SERVICE,
                "[AUTO] Xray scan found no verified $lock-exit config on this network",
            )
            return null
        }
        return ranked.firstOrNull()?.let {
            AutoProbeOutcome(it.delayMs, lock.ifEmpty { null })
        }
    }

    private suspend fun connectTorEngine(token: Long, settings: AdvancedSettingsData, lockCountry: String = "") {
        coroutineContext.ensureActive()
        if (token != generation.get()) throw CancellationException("stale connect generation")
        torCoordinator.connect(settings, sessionTunBackend, lockCountry) { candidateSettings ->
            establishTun(candidateSettings)
        }
        coroutineContext.ensureActive()
        if (token != generation.get()) throw CancellationException("stale connect generation")
        resourcesActive = true
        if (!ConnectionStateStore.markConnected()) {
            cleanupRoute()
            resourcesActive = false
            return
        }
        runCatching { updateNotification(connected = true) }
            .onFailure { Log.w(TAG, "connected notification update failed", it) }
        if (!isProxyMode()) startStatsMonitor(token)
        startHealthMonitor(token)
        onSessionUp()
        AppLogRepository.success(LogSource.TOR, "Tor / WebTunnel engine is active")
    }

    private suspend fun connectPowEngine(token: Long, settings: AdvancedSettingsData, lockCountry: String = "") {
        coroutineContext.ensureActive()
        if (token != generation.get()) throw CancellationException("stale connect generation")
        activeEngine = EngineMode.UAC_POW
        powCoordinator.connect(
            settings,
            sessionTunBackend,
            { address, mtu -> establishPowTun(address, mtu) },
            lockCountry = lockCountry,
        )
        coroutineContext.ensureActive()
        if (token != generation.get()) throw CancellationException("stale connect generation")
        resourcesActive = true
        if (!ConnectionStateStore.markConnected()) {
            cleanupRoute()
            resourcesActive = false
            return
        }
        runCatching { updateNotification(connected = true) }
            .onFailure { Log.w(TAG, "connected notification update failed", it) }
        if (!isProxyMode()) startStatsMonitor(token)
        startHealthMonitor(token)
        onSessionUp()
        AppLogRepository.success(LogSource.POW, "UAC PoW engine is active")
    }

    private suspend fun connectDirectEngine(
        token: Long,
        settings: AdvancedSettingsData,
        lockCountry: String = "",
        fastAutomatic: Boolean = false,
    ) {
        coroutineContext.ensureActive()
        if (token != generation.get()) throw CancellationException("stale connect generation")
        activeEngine = EngineMode.UAC_DIRECT
        DirectStatusStore.reset()
        // Drop any leftover Tor / PoW / Xray listeners before Direct starts.
        runCatching { torCoordinator.stop() }
        runCatching { powCoordinator.stop() }
        runCatching { nativeTunEngine.stop() }
        runCatching { proxyCore.stop() }
        directCoordinator.connect(settings, isProxyMode(), lockCountry, { establishTun(settings) }, fastAutomatic)
        coroutineContext.ensureActive()
        if (token != generation.get()) throw CancellationException("stale connect generation")
        resourcesActive = true
        if (!ConnectionStateStore.markConnected()) {
            cleanupRoute()
            resourcesActive = false
            return
        }
        directCoordinator.markConnected()
        runCatching { updateNotification(connected = true) }
            .onFailure { Log.w(TAG, "connected notification update failed", it) }
        if (!isProxyMode()) startStatsMonitor(token)
        startHealthMonitor(token)
        onSessionUp()
        AppLogRepository.success(LogSource.XRAY, DirectStatusStore.status.value.detail)
    }

    /** Engine 5: Geph (geph5-client) behind its own TUN relay. Ported from Blackdey (AGPL-3.0). */
    private suspend fun connectGephEngine(token: Long, settings: AdvancedSettingsData, lockCountry: String = "") {
        coroutineContext.ensureActive()
        if (token != generation.get()) throw CancellationException("stale connect generation")
        activeEngine = EngineMode.GEPH
        gephHealthFailures = 0
        GephStatusStore.reset()
        runCatching { torCoordinator.stop() }
        runCatching { powCoordinator.stop() }
        runCatching { directCoordinator.stop() }
        runCatching { nativeTunEngine.stop() }
        runCatching { proxyCore.stop() }
        try {
            gephCoordinator.connect(settings, sessionTunBackend, { candidateSettings -> establishTun(candidateSettings) }, lockCountry)
        } catch (error: Throwable) {
            runCatching { gephCoordinator.stop() }
            throw error
        }
        coroutineContext.ensureActive()
        if (token != generation.get()) throw CancellationException("stale connect generation")
        resourcesActive = true
        if (!ConnectionStateStore.markConnected()) {
            cleanupRoute()
            resourcesActive = false
            return
        }
        runCatching { updateNotification(connected = true) }
            .onFailure { Log.w(TAG, "connected notification update failed", it) }
        if (!isProxyMode()) startStatsMonitor(token)
        startHealthMonitor(token)
        onSessionUp()
        AppLogRepository.success(LogSource.SERVICE, "[GEPH] Geph active ${gephCoordinator.activeLabel()}")
    }

    /** Engine 6: TIP Panel — selected BPB panel subscription config behind its TUN relay. */
    private suspend fun connectPanelEngine(token: Long, settings: AdvancedSettingsData, lockCountry: String = "") {
        coroutineContext.ensureActive()
        if (token != generation.get()) throw CancellationException("stale connect generation")
        activeEngine = EngineMode.PANEL
        panelHealthFailures = 0
        PanelStatusStore.reset()
        runCatching { torCoordinator.stop() }
        runCatching { powCoordinator.stop() }
        runCatching { directCoordinator.stop() }
        runCatching { gephCoordinator.stop() }
        runCatching { sshCoordinator.stop() }
        runCatching { nativeTunEngine.stop() }
        runCatching { proxyCore.stop() }
        try {
            panelCoordinator.connect(settings, sessionTunBackend, lockCountry) { candidateSettings ->
                establishTun(candidateSettings)
            }
        } catch (error: Throwable) {
            runCatching { panelCoordinator.stop() }
            throw error
        }
        coroutineContext.ensureActive()
        if (token != generation.get()) throw CancellationException("stale connect generation")
        resourcesActive = true
        if (!ConnectionStateStore.markConnected()) {
            cleanupRoute()
            resourcesActive = false
            return
        }
        runCatching { updateNotification(connected = true) }
            .onFailure { Log.w(TAG, "connected notification update failed", it) }
        if (!isProxyMode()) startStatsMonitor(token)
        startHealthMonitor(token)
        onSessionUp()
        AppLogRepository.success(
            LogSource.SERVICE,
            "[PANEL] TIP Panel active ${panelCoordinator.activeLabel()}",
        )
    }

    /** Engine 7: TIP SSH — the user's SSH server behind its TUN relay (TCP only). */
    private suspend fun connectSshEngine(token: Long, settings: AdvancedSettingsData, lockCountry: String = "") {
        coroutineContext.ensureActive()
        if (token != generation.get()) throw CancellationException("stale connect generation")
        activeEngine = EngineMode.SSH
        sshHealthFailures = 0
        SshStatusStore.reset()
        runCatching { torCoordinator.stop() }
        runCatching { powCoordinator.stop() }
        runCatching { directCoordinator.stop() }
        runCatching { gephCoordinator.stop() }
        runCatching { panelCoordinator.stop() }
        runCatching { nativeTunEngine.stop() }
        runCatching { proxyCore.stop() }
        try {
            sshCoordinator.connect(settings, sessionTunBackend, lockCountry) { candidateSettings ->
                establishTun(candidateSettings)
            }
        } catch (error: Throwable) {
            runCatching { sshCoordinator.stop() }
            throw error
        }
        coroutineContext.ensureActive()
        if (token != generation.get()) throw CancellationException("stale connect generation")
        resourcesActive = true
        if (!ConnectionStateStore.markConnected()) {
            cleanupRoute()
            resourcesActive = false
            return
        }
        runCatching { updateNotification(connected = true) }
            .onFailure { Log.w(TAG, "connected notification update failed", it) }
        if (!isProxyMode()) startStatsMonitor(token)
        startHealthMonitor(token)
        onSessionUp()
        AppLogRepository.success(
            LogSource.SERVICE,
            "[SSH] TIP SSH active ${sshCoordinator.activeLabel()}",
        )
    }

    private fun requestApplyDirectExit() {
        if (!activeEngine.isDirect || disconnectInFlight) return
        val state = ConnectionStateStore.state.value
        if (state != ConnectionState.CONNECTED && state != ConnectionState.CONNECTING) return
        scheduleRuntimeRecovery(
            generation.get(), "Direct exit selection changed",
            penalizeCandidate = false, replacePendingConnect = true,
        )
    }

    private fun requestApplyPowExit() {
        if (!engineModeStore.snapshot().isPow) return
        val state = ConnectionStateStore.state.value
        if (state != ConnectionState.CONNECTED && state != ConnectionState.CONNECTING) {
            AppLogRepository.info(LogSource.POW, "Exit country saved for the next UAC PoW connection")
            return
        }
        val country = powEngineStore.snapshot().exitCountryCode.ifBlank { "auto" }
        AppLogRepository.info(LogSource.POW, "Reconnecting UAC PoW for egress=$country")
        ConnectRescueStore.hide()
        activeEngine = EngineMode.UAC_POW
        val token = generation.incrementAndGet()
        ConnectionStateStore.markConnecting()
        PowStatusStore.update(PowPhase.STARTING, 0, "Reconnecting for country $country")
        runCatching { updateNotification(connected = false) }

        val pendingConnect = connectJob
        val pendingHealth = healthJob
        val pendingStats = statsJob
        val pendingLatency = latencyJob
        val pendingLearning = adaptiveLearningJob
        val pendingNetworkWatch = networkWatchJob
        val pendingRouteProbe = routeProbeJob
        val job = serviceScope.launch {
            try {
                pendingRouteProbe?.cancelAndJoin()
                pendingConnect?.cancelAndJoin()
                pendingHealth?.cancelAndJoin()
                pendingStats?.cancelAndJoin()
                pendingLatency?.cancelAndJoin()
                pendingLearning?.cancelAndJoin()
                pendingNetworkWatch?.cancelAndJoin()
                healthJob = null
                statsJob = null
                latencyJob = null
                adaptiveLearningJob = null
                networkWatchJob = null
                routeProbeJob = null
                if (token != generation.get()) return@launch
                lifecycleMutex.withLock {
                    if (token != generation.get()) return@withLock
                    cleanupRoute(holdVpn = true)
                    resourcesActive = false
                    connectPowEngine(token, advancedSettingsStore.snapshot())
                }
            } catch (_: CancellationException) {
                if (ConnectionStateStore.state.value != ConnectionState.CONNECTING) {
                    PowStatusStore.reset()
                }
            } catch (error: Throwable) {
                PowStatusStore.update(
                    PowPhase.FAILED,
                    0,
                    error.message.orEmpty().ifBlank { "UAC PoW reconnect failed" },
                )
                Log.e(TAG, "pow reconnect failed", error)
                AppLogRepository.error(LogSource.POW, "UAC PoW reconnect failed", error)
                lifecycleMutex.withLock {
                    failClosedLocked(token)
                }
            }
        }
        connectJob = job
        job.invokeOnCompletion { if (connectJob === job) connectJob = null }
    }

    private fun establishTun(
        settings: AdvancedSettingsData,
    ): android.os.ParcelFileDescriptor? {
        val routing = AppRoutingPreferences.snapshot(this)
        val torRelay = activeEngine.isTor || activeEngine.isGeph || activeEngine.isPanel || activeEngine.isSsh
        val dns = if (torRelay) TorTunRelayConfig.MAP_DNS else settings.nativeDns
        AppLogRepository.debug(
            LogSource.TUN,
            "Establish request mtu=${settings.tunMtu} address=${settings.tunAddress} route=${settings.tunRoute} " +
                "dns=$dns ipv4Only=${settings.ipv4Only || torRelay} " +
                "routing=${routing.mode.name.lowercase()} selected=${routing.selectedPackages.size}",
        )
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .setBlocking(false)
            .setMtu(settings.tunMtu)
            .addAddress(settings.tunAddress, 32)
            .routeAroundPrivateLan(settings.tunRoute)
            .addDnsServer(dns)
            .apply { if (settings.ipv4Only || torRelay) allowFamily(OsConstants.AF_INET) }
        AppRoutingPreferences.applyTo(builder, this)
        return attachPacketFilter(builder.establish(), settings.tunMtu)
    }

    private fun establishPowTun(
        address: PowTun2Socks.PrivateAddress,
        mtu: Int,
    ): android.os.ParcelFileDescriptor? {
        val routing = AppRoutingPreferences.snapshot(this)
        val tunMtu = PowTunRelayConfig.mtuForChain(mtu, ceiling = PowTunRelayConfig.MAX_CUSTOM_MTU)
        AppLogRepository.debug(
            LogSource.TUN,
            "PoW TUN mtu=$tunMtu address=${address.ipAddress}/${address.prefixLength} " +
                "router=${address.router} routing=${routing.mode.name.lowercase()} " +
                "selected=${routing.selectedPackages.size}",
        )
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .setBlocking(false)
            .setMtu(tunMtu)
            .addAddress(address.ipAddress, address.prefixLength)
            .routeAroundPrivateLan("0.0.0.0/0")
            .addDnsServer(address.router)
            .allowFamily(OsConstants.AF_INET)
        AppRoutingPreferences.applyTo(builder, this)
        return attachPacketFilter(builder.establish(), tunMtu)
    }

    private fun Builder.routeAroundPrivateLan(configured: String): Builder {
        TunLanBypass.routesFor(configured).forEach { (address, prefix) ->
            addRoute(address, prefix)
        }
        return this
    }

    private fun attachPacketFilter(
        pfd: ParcelFileDescriptor?,
        mtu: Int,
    ): ParcelFileDescriptor? {
        val adopted = adoptEstablishedTun(pfd) ?: return null
        if (activeEngine.isDirect) {
            // Upstream-identical Direct: no userspace packet-filter splice
            // in front of Xray's TUN (sinkhole/WebRTC/QUIC/IPv6 policy is
            // handled by the Xray config itself for this engine).
            AppLogRepository.info(LogSource.TUN, "[DIRECT] stage=tun packet_filter=bypassed (upstream-identical)")
            return adopted
        }
        TunPacketFilter.applyFlags(networkGuardStore.snapshot())
        // Reject QUIC at the TUN so browsers can immediately fall back to TCP.
        val rejectQuic = activeEngine.isDirect && !VpnPauseStore.isPaused() &&
            DirectEngineStore.get(this).snapshot().blockQuic
        return runCatching { TunPacketFilter.attach(adopted, mtu, rejectQuic) }
            .onFailure { error ->
                AppLogRepository.warning(LogSource.TUN, "Packet filter unavailable; passing TUN through", error)
            }
            .getOrDefault(adopted)
    }

    /**
     * Grades the AI exit this connect carried, always after the tunnel is up so the connect
     * path never waits on it and the probe travels through the finished tunnel.
     */
    private fun startAiRouteMaintenance(settings: AdvancedSettingsData) {
        if (isProxyMode()) return
        aiRouteJob?.cancel()
        val plan = aiRoutePlan
        val job = serviceScope.launch {
            delay(AI_ROUTE_SETTLE_MS)
            runCatching {
                aiRouteController.verifyAfterConnect(plan, settings.socksAddress, settings.socksPort)
            }
        }
        aiRouteJob = job
        job.invokeOnCompletion { if (aiRouteJob === job) aiRouteJob = null }
    }

    private suspend fun cleanupRoute(holdVpn: Boolean = false) {
        val armed = holdVpn && shouldHoldKillSwitch()
        if (armed) {
            establishKillSwitchTun()
        }
        LanShareProxy.stop()
        profileStore.clearActive()
        aiRouteJob?.cancel()
        aiRouteJob = null
        aiRoutePlan = null
        adaptiveLearningJob?.cancel()
        adaptiveLearningJob = null
        networkWatchJob?.cancel()
        networkWatchJob = null
        statsJob?.cancel()
        statsJob = null
        stopNotificationTraffic(resetCounters = true)
        latencyJob?.cancel()
        latencyJob = null
        runCatching { torCoordinator.stop() }
        runCatching { directCoordinator.stop() }
        runCatching { powCoordinator.stop() }
        runCatching { gephCoordinator.stop() }
        runCatching { panelCoordinator.stop() }
        runCatching { sshCoordinator.stop() }
        nativeTunEngine.stop()
        proxyCore.stop()
        TunPacketFilter.stop()
        activeEdge = null
        activeCandidate = null
        activeFingerprint = null
        activeSignature = null
        runtimeHealthSuccesses.set(0L)
        ConnectionMetricsStore.reset()
        TrafficStatsStore.reset()
        runCatching { MonthlyTrafficStore.get(this).flush() }
        if (!armed) {
            closeKillSwitchTun()
            NetworkGuardStore.setBlocking(false)
        }
    }

    private fun activeStats(): TunStats = when {
        isProxyMode() -> TunStats.ZERO
        activeEngine.isTor -> torCoordinator.tunStats()
        activeEngine.isPow -> powCoordinator.tunStats()
        activeEngine.isDirect -> directCoordinator.tunStats()
        activeEngine.isGeph -> gephCoordinator.tunStats()
        activeEngine.isPanel -> panelCoordinator.tunStats()
        activeEngine.isSsh -> sshCoordinator.tunStats()
        else -> nativeTunEngine.stats()
    }

    private fun activeProbeStats(): TunStats = when {
        isProxyMode() -> TunStats.ZERO
        activeEngine.isTor -> TunStats.ZERO
        activeEngine.isPow -> TunStats.ZERO
        activeEngine.isDirect -> TunStats.ZERO
        activeEngine.isGeph -> TunStats.ZERO
        activeEngine.isPanel -> TunStats.ZERO
        activeEngine.isSsh -> TunStats.ZERO
        else -> nativeTunEngine.probeStats()
    }

    private fun activeCoreRunning(): Boolean = when {
        activeEngine.isTor && isProxyMode() -> torCoordinator.isDaemonRunning()
        activeEngine.isTor -> torCoordinator.isDaemonRunning() && torCoordinator.isRelayRunning()
        activeEngine.isPow && isProxyMode() -> powCoordinator.isOuterRunning() && powCoordinator.isRunning()
        activeEngine.isPow -> powCoordinator.isRunning()
        activeEngine.isDirect -> directCoordinator.isRunning()
        activeEngine.isGeph -> gephCoordinator.isRunning()
        activeEngine.isPanel -> panelCoordinator.isRunning()
        activeEngine.isSsh -> sshCoordinator.isRunning()
        isProxyMode() -> proxyCore.isRunning()
        else -> nativeTunEngine.isRunning()
    }

    private fun isProxyMode(): Boolean = activeConnectionMode == CONNECTION_MODE_PROXY

    private fun activeModeLabel(): String = if (isProxyMode()) "proxy" else "tunnel"

    private fun startAdaptiveLearningMonitor(
        token: Long,
        candidate: AdaptiveCandidate,
        fingerprint: NetworkFingerprint,
        profile: ProxyProfile,
        signature: String,
        initialScore: Int,
    ) {
        adaptiveLearningJob?.cancel()
        val initialStats = activeStats()
        val job = serviceScope.launch {
            delay(ADAPTIVE_STABILITY_WINDOW_MS)
            if (token != generation.get() || !resourcesActive || activeCandidate?.id != candidate.id) return@launch
            val currentNetwork = fingerprintResolver.captureAdaptive()
            if (!currentNetwork.isSameUnderlyingNetwork(fingerprint)) {
                AppLogRepository.warning(
                    LogSource.ADAPTIVE,
                    "Learning skipped for ${candidate.id}; network changed ${fingerprint.key}->${currentNetwork.key}",
                )
                return@launch
            }
            val currentStats = activeStats()
            val stable = if (candidate.settings.connectionMode == CONNECTION_MODE_PROXY) {
                try {
                    val http = connectivityProbe.verifyRuntime()
                    val dns = dnsProbe.verify(candidate.settings)
                    AppLogRepository.debug(
                        LogSource.ADAPTIVE,
                        "Proxy stability gate candidate=${candidate.id} http=${http.success} dns=${dns.success} " +
                            "detail=[${http.detail}; ${dns.detail}]",
                    )
                    http.success && dns.success
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    AppLogRepository.warning(LogSource.ADAPTIVE, "Proxy stability gate failed", error)
                    false
                }
            } else {
                currentStats.hasBidirectionalGrowthSince(initialStats) || runtimeHealthSuccesses.get() >= 2L
            }
            if (!activeCoreRunning()) {
                adaptiveProfileStore.recordFailure(fingerprint, profile, signature, candidate.id)
                AppLogRepository.warning(
                    LogSource.ADAPTIVE,
                    "Candidate ${candidate.id} was not learned because the ${activeModeLabel()} core stopped",
                )
                return@launch
            }
            if (!stable) {
                AppLogRepository.info(
                    LogSource.ADAPTIVE,
                    "Learning deferred for ${candidate.id}; ${activeModeLabel()} stability gate was not satisfied",
                )
                return@launch
            }
            adaptiveProfileStore.recordWinner(currentNetwork, profile, signature, candidate, initialScore)
            if (currentNetwork.learningKey() != fingerprint.learningKey()) {
                adaptiveProfileStore.recordWinner(fingerprint, profile, signature, candidate, initialScore)
            }
            AppLogRepository.info(
                LogSource.ADAPTIVE,
                "Learned stable candidate ${candidate.id} mode=${candidate.settings.connectionMode} " +
                    "network=${currentNetwork.key} cohort=${currentNetwork.learningKey()} score=$initialScore " +
                    "healthPasses=${runtimeHealthSuccesses.get()} tx=${currentStats.txBytes - initialStats.txBytes} " +
                    "rx=${currentStats.rxBytes - initialStats.rxBytes}",
            )
        }
        adaptiveLearningJob = job
        job.invokeOnCompletion { if (adaptiveLearningJob === job) adaptiveLearningJob = null }
    }

    private fun startNetworkWatch(token: Long, initial: NetworkFingerprint) {
        networkWatchJob?.cancel()
        val job = serviceScope.launch {
            var mismatchKey: String? = null
            var mismatchCount = 0
            var observedIdentity = "${initial.carrierClass}|${initial.networkAsn}|${initial.networkProvider}"
            while (true) {
                delay(NETWORK_WATCH_INTERVAL_MS)
                if (token != generation.get() || !resourcesActive) return@launch
                val current = fingerprintResolver.captureAdaptive()
                if (current.isSameUnderlyingNetwork(initial)) {
                    val currentIdentity = "${current.carrierClass}|${current.networkAsn}|${current.networkProvider}"
                    if (currentIdentity != observedIdentity) {
                        observedIdentity = currentIdentity
                        AppLogRepository.info(
                            LogSource.ADAPTIVE,
                            "Underlying network metadata updated without reconnect carrier=${current.carrierClass} " +
                                "asn=${current.networkAsn} provider=${current.networkProvider}",
                        )
                    }
                    mismatchKey = null
                    mismatchCount = 0
                    if (LanShareProxy.isRunning) LanShareProxy.refreshAdvertisedAddress()
                    continue
                }
                val currentMismatchKey = "${current.networkHandle}:${current.key}"
                if (mismatchKey == currentMismatchKey) {
                    mismatchCount += 1
                } else {
                    mismatchKey = currentMismatchKey
                    mismatchCount = 1
                }
                AppLogRepository.debug(
                    LogSource.ADAPTIVE,
                    "Underlying network mismatch sample=$mismatchCount old=${initial.key} new=${current.key} transport=${current.transport}",
                )
                if (mismatchCount >= NETWORK_CHANGE_CONFIRMATIONS) {
                    AppLogRepository.info(
                        LogSource.ADAPTIVE,
                        "Underlying network changed; adaptive reconnect old=${initial.key} new=${current.key}",
                    )
                    scheduleRuntimeRecovery(token, "underlying network changed", penalizeCandidate = false)
                    return@launch
                }
            }
        }
        networkWatchJob = job
        job.invokeOnCompletion { if (networkWatchJob === job) networkWatchJob = null }
    }

    private fun startStatsMonitor(token: Long) {
        statsJob?.cancel()
        TrafficStatsStore.reset()
        val job = serviceScope.launch {
            while (true) {
                if (token != generation.get() || !resourcesActive) return@launch
                TrafficStatsStore.update(activeStats(), SystemClock.elapsedRealtime())
                delay(statsIntervalMs())
            }
        }
        statsJob = job
        job.invokeOnCompletion { if (statsJob === job) statsJob = null }
    }

    private fun statsIntervalMs(): Long =
        if (
            (batterySettings.snapshot().slowBackgroundStats ||
                (activeEngine.isPow && powEngineStore.snapshot().optimizedMode)) &&
            !isScreenInteractive()
        ) {
            STATS_INTERVAL_SCREEN_OFF_MS
        } else {
            STATS_INTERVAL_MS
        }

    @Volatile private var lastPrewarmAt = 0L

    private fun publishXrayConnected(profile: ProxyProfile, candidate: AdaptiveCandidate, s: AdvancedSettingsData) {
        val flow = com.tipstopnetwork.app.auto.XrayLiveFlow
        val identity = candidate.runtimeOptions.identityOverride
        val type = when {
            identity?.usesEch == true -> "ECH"
            identity?.finalmask?.isNotBlank() == true -> "fm+cs"
            candidate.edge.address.contains(':') -> "IPv6"
            else -> identity?.network ?: "built-in"
        }
        if (flow.isRunning(com.tipstopnetwork.app.auto.XrayFlowStageId.RESCUE)) flow.done(com.tipstopnetwork.app.auto.XrayFlowStageId.RESCUE, candidate.edge.address)
        flow.done(
            com.tipstopnetwork.app.auto.XrayFlowStageId.CONNECT,
            profile.name.removePrefix("Auto · "),
            listOf(
                "type" to type,
                "server" to "${candidate.edge.address}:${candidate.edge.port}",
                "route" to candidate.id,
            ) + xrayConfigSpecs(profile, candidate, s),
        )
        flow.done(
            com.tipstopnetwork.app.auto.XrayFlowStageId.DNS_ROUTING,
            AdaptiveDnsResolvers.idFor(s.dnsResolverUrl),
            listOf(
                "DoH" to AdaptiveDnsResolvers.idFor(s.dnsResolverUrl),
                "Iran direct" to s.iranDirect.toString(),
                "IPv6" to if (s.ipv4Only) "block" else "allow",
                "mode" to s.connectionMode,
            ),
        )
        flow.start(com.tipstopnetwork.app.auto.XrayFlowStageId.HEALTH, "هر ۳۰ ثانیه در بیکاری")
        flow.finish(profile.name.removePrefix("Auto · "))
    }

    private fun xrayConfigSpecs(profile: ProxyProfile, candidate: AdaptiveCandidate, s: AdvancedSettingsData): List<Pair<String, String>> {
        val id = candidate.runtimeOptions.identityOverride ?: runCatching { profile.runtimeIdentity(s) }.getOrNull() ?: return emptyList()
        val opts = candidate.runtimeOptions
        val fragment = when {
            id.finalmask.isNotBlank() -> "fm: " + id.finalmask.take(180)
            opts.finalmaskEnabled && id.usesTls -> "fragment ${s.finalmaskPacket} · len ${s.finalmaskLength} · delay ${s.finalmaskDelayMs}"
            else -> ""
        }
        val path = when (id.network) {
            "grpc" -> id.serviceName
            else -> id.path
        }
        return listOf(
            "protocol" to id.protocol.name.lowercase(),
            "network" to id.network + if (id.network == "xhttp" && id.xhttpMode.isNotBlank()) " (${id.xhttpMode})" else "",
            "security" to id.security.ifBlank { "none" },
            "ECH" to if (id.usesEch) "yes" else "no",
            "fingerprint" to id.fingerprint,
            "SNI" to id.sni,
            "ALPN" to id.alpn,
            "host" to id.host.ifBlank { id.authority },
            "path" to path,
            "fragment" to fragment,
            "cipher suites" to id.cipherSuites,
            "Mux" to if (opts.muxEnabledOverride ?: s.muxEnabled) "on · ${s.muxConcurrency}" else "off",
            "port" to candidate.edge.port.toString(),
            "flow" to id.flow,
            "REALITY sid" to (if (id.usesReality) id.realityShortId else ""),
            "header" to id.headerType,
        ).filter { it.second.isNotBlank() }
    }

    /** Screen on after a pause: one light request through Xray so DNS, route and NAT are warm before the user taps. */
    private val screenOnReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            maybePrewarm("screen-on")
        }
    }

    private fun maybePrewarm(reason: String) {
        if (!resourcesActive || ConnectionStateStore.state.value != ConnectionState.CONNECTED) return
        if (activeEngine.isTor || activeEngine.isPow || activeEngine.isDirect || activeEngine.isGeph || activeEngine.isPanel || activeEngine.isSsh) return
        if (!advancedSettingsStore.snapshot().prewarm) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastPrewarmAt < PREWARM_MIN_GAP_MS) return
        lastPrewarmAt = now
        serviceScope.launch {
            val (host, port) = LivePing.socksEndpoint(this@UacVpnService)
            val ms = runCatching { LivePing.measureChip(host, port, PREWARM_TIMEOUT_MS) }.getOrNull()
            AppLogRepository.debug(LogSource.SERVICE, "Pre-warm $reason ${ms ?: -1} ms")
            com.tipstopnetwork.app.auto.XrayLiveFlow.fact(com.tipstopnetwork.app.auto.XrayFlowStageId.HEALTH, "Pre-warm", if (ms != null) "$ms ms" else "—")
        }
    }

    private fun isScreenInteractive(): Boolean = runCatching {
        getSystemService(PowerManager::class.java)?.isInteractive ?: true
    }.getOrDefault(true)

    private fun startHealthMonitor(token: Long) {
        healthJob?.cancel()
        val job = serviceScope.launch {
            val guard = RuntimeHealthGuard(MciConfig.RUNTIME_HEALTH_MAX_FAILURES)
            var nextDelayMs = POST_CONNECT_HEALTH_DELAY_MS
            var previousStats = activeStats()
            var lastHealthyDirectNetwork: NetworkFingerprint? = null
            var consecutiveLightDirectChecks = 0
            while (true) {
                delay(nextDelayMs)
                if (token != generation.get() || !resourcesActive) return@launch
                // Intentional teardown (lock mismatch, race cleanup)
                // stops cores while state is CONNECTING: never
                // self-heal that; only a published CONNECTED session.
                if (ConnectionStateStore.state.value != ConnectionState.CONNECTED) {
                    nextDelayMs = 2_000L
                    continue
                }

                if (activeEngine.isTor) {
                    if (!activeCoreRunning()) {
                        AppLogRepository.warning(LogSource.TOR, "Tor engine process exited; recovering")
                        scheduleRuntimeRecovery(token, "Tor engine process exited", penalizeCandidate = false)
                        return@launch
                    }
                    // Light watchdog: one SOCKS stream per minute, screen on only.
                    if (!torCoordinator.watchdogTick(isScreenInteractive())) {
                        if (token != generation.get() || !resourcesActive) return@launch
                        AppLogRepository.warning(LogSource.TOR, "Tor watchdog: no stream gets through; recovering")
                        scheduleRuntimeRecovery(token, "Tor watchdog failed", penalizeCandidate = false)
                        return@launch
                    }
                    nextDelayMs = TOR_WATCHDOG_INTERVAL_MS
                    continue
                }
                if (activeEngine.isGeph) {
                    if (!activeCoreRunning()) {
                        AppLogRepository.warning(LogSource.SERVICE, "[GEPH] engine or relay exited; recovering")
                        scheduleRuntimeRecovery(token, "Geph exited", penalizeCandidate = false)
                        return@launch
                    }
                    nextDelayMs = GEPH_WATCHDOG_INTERVAL_MS
                    if (VpnPauseStore.isPaused() || !isScreenInteractive()) continue
                    val ok = runCatching { gephCoordinator.healthy() }.getOrDefault(false)
                    if (token != generation.get() || !resourcesActive) return@launch
                    gephHealthFailures = if (ok) 0 else gephHealthFailures + 1
                    if (gephHealthFailures >= 3) {
                        AppLogRepository.warning(LogSource.SERVICE, "[GEPH] 3 failed checks through the tunnel; reconnecting")
                        scheduleRuntimeRecovery(token, "Geph watchdog failed", penalizeCandidate = false)
                        return@launch
                    }
                    if (!ok) nextDelayMs = 15_000L
                    continue
                }
                if (activeEngine.isPanel) {
                    if (!activeCoreRunning()) {
                        AppLogRepository.warning(LogSource.SERVICE, "[PANEL] core or relay exited; recovering")
                        scheduleRuntimeRecovery(token, "Panel exited", penalizeCandidate = false)
                        return@launch
                    }
                    nextDelayMs = GEPH_WATCHDOG_INTERVAL_MS
                    if (VpnPauseStore.isPaused() || !isScreenInteractive()) continue
                    val ok = runCatching { panelCoordinator.healthy() }.getOrDefault(false)
                    if (token != generation.get() || !resourcesActive) return@launch
                    panelHealthFailures = if (ok) 0 else panelHealthFailures + 1
                    if (panelHealthFailures >= 3) {
                        AppLogRepository.warning(LogSource.SERVICE, "[PANEL] 3 failed checks; reconnecting")
                        scheduleRuntimeRecovery(token, "Panel watchdog failed", penalizeCandidate = false)
                        return@launch
                    }
                    if (!ok) nextDelayMs = 15_000L
                    continue
                }
                if (activeEngine.isSsh) {
                    if (!activeCoreRunning()) {
                        AppLogRepository.warning(LogSource.SERVICE, "[SSH] session or relay exited; recovering")
                        scheduleRuntimeRecovery(token, "SSH exited", penalizeCandidate = false)
                        return@launch
                    }
                    nextDelayMs = GEPH_WATCHDOG_INTERVAL_MS
                    if (VpnPauseStore.isPaused() || !isScreenInteractive()) continue
                    val ok = runCatching { sshCoordinator.healthy() }.getOrDefault(false)
                    if (token != generation.get() || !resourcesActive) return@launch
                    sshHealthFailures = if (ok) 0 else sshHealthFailures + 1
                    if (sshHealthFailures >= 3) {
                        AppLogRepository.warning(LogSource.SERVICE, "[SSH] 3 failed checks; reconnecting")
                        scheduleRuntimeRecovery(token, "SSH watchdog failed", penalizeCandidate = false)
                        return@launch
                    }
                    if (!ok) nextDelayMs = 15_000L
                    continue
                }
                if (activeEngine.isPow) {
                    if (
                        powCoordinator.isAwaitingNetworkRestore() ||
                        powCoordinator.isRetuning()
                    ) {
                        nextDelayMs = 2_000L
                        continue
                    }
                    nextDelayMs = MciConfig.HEALTH_CHECK_INTERVAL_MS
                    continue
                }
                if (activeEngine.isDirect) {
                    if (!activeCoreRunning()) {
                        scheduleRuntimeRecovery(token, "UAC Direct core exited", penalizeCandidate = false)
                        return@launch
                    }
                    nextDelayMs = MciConfig.HEALTH_CHECK_INTERVAL_MS
                    if (VpnPauseStore.isPaused()) {
                        lastHealthyDirectNetwork = null
                        continue
                    }
                    val network = if (batterySettings.snapshot().lightDirectChecks && !isScreenInteractive()) {
                        runCatching { fingerprintResolver.capture() }.getOrNull()?.takeIf { it.networkHandle >= 0 }
                    } else {
                        null
                    }
                    val lightCheck = network != null &&
                        lastHealthyDirectNetwork?.isSameUnderlyingNetwork(network) == true &&
                        consecutiveLightDirectChecks < MAX_LIGHT_DIRECT_CHECKS
                    consecutiveLightDirectChecks = if (lightCheck) consecutiveLightDirectChecks + 1 else 0
                    directCoordinator.setBackgroundIdle(!isScreenInteractive())
                    val directSettings = advancedSettingsStore.snapshot()
                    val result = directCoordinator.verify(directSettings, tryLightCheck = lightCheck)
                    if (token != generation.get() || !resourcesActive) return@launch
                    lastHealthyDirectNetwork = network.takeIf { result.ok }
                    if (result.ok) {
                        guard.recordHealthy()
                        continue
                    }
                    // Upstream Direct repair: rebuild only the failed layer
                    // (exit / DNS / Xray route) before a full reconnect.
                    val repaired = runCatching {
                        directCoordinator.repair(directSettings, isProxyMode(), result)
                    }.getOrNull()
                    if (token != generation.get() || !resourcesActive) return@launch
                    if (repaired?.ok == true) {
                        AppLogRepository.info(LogSource.XRAY, "TIP Direct repaired in place: ${repaired.detail}")
                        guard.recordHealthy()
                        continue
                    }
                    AppLogRepository.warning(LogSource.XRAY, "UAC Direct payload check failed: ${result.detail}")
                    if (guard.recordFailure(coreRunning = true) == RuntimeHealthAction.RECOVER) {
                        scheduleRuntimeRecovery(token, result.detail, penalizeCandidate = false)
                        return@launch
                    }
                    nextDelayMs = 10_000L
                    continue
                }

                if (!activeCoreRunning()) {
                    AppLogRepository.warning(LogSource.SERVICE, "Active ${activeModeLabel()} core exited; recovering")
                    scheduleRuntimeRecovery(token, "active ${activeModeLabel()} core exited")
                    return@launch
                }

                val currentStats = activeStats()
                val hasUplink = currentStats.hasUplinkGrowthSince(previousStats)
                val hasDownlink = currentStats.hasDownlinkGrowthSince(previousStats)
                if (hasDownlink) {
                    previousStats = currentStats
                    guard.recordHealthy()
                    runtimeHealthSuccesses.incrementAndGet()
                    nextDelayMs = MciConfig.HEALTH_CHECK_INTERVAL_MS
                    AppLogRepository.debug(
                        LogSource.TUN,
                        "Runtime user traffic healthy tx=${currentStats.txBytes} rx=${currentStats.rxBytes}",
                    )
                    continue
                }
                previousStats = currentStats

                val settings = activeCandidate?.settings ?: advancedSettingsStore.snapshot()
                val control = try {
                    val http = connectivityProbe.verifyRuntime()
                    val dns = dnsProbe.verify(settings)
                    val tun = if (isProxyMode()) null else tunConnectivityProbe.verifyTunRuntime()
                    val tunReady = tun == null || tun.success || tun.hasSuccessfulPayload()
                    val dnsReady = dns.success || (!isProxyMode() && http.success && tunReady)
                    RuntimeControlGate(
                        healthy = isRuntimeControlHealthy(isProxyMode(), http, dns, tun),
                        latencyMs = tun?.latencyMs ?: http.latencyMs,
                        detail = "http=[${http.detail}] dns=[${dns.detail}] " +
                            "dnsDegraded=${!dns.success && dnsReady} " +
                            "tun=[${tun?.detail ?: "proxy-mode"}] tunCounters=${tun?.success ?: true}",
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    RuntimeControlGate(false, null, "${error.javaClass.simpleName}: ${error.message.orEmpty()}")
                }

                if (control.healthy) {
                    guard.recordHealthy()
                    runtimeHealthSuccesses.incrementAndGet()
                    ConnectionMetricsStore.updateLatency(control.latencyMs)
                    nextDelayMs = MciConfig.HEALTH_CHECK_INTERVAL_MS
                    AppLogRepository.debug(
                        LogSource.SERVICE,
                        "Runtime control gate passed uplinkOnly=$hasUplink ${control.detail}",
                    )
                    continue
                }

                val failureDetail = if (hasUplink) {
                    "user TUN uplink advanced without downlink and control gate failed; ${control.detail}"
                } else {
                    control.detail
                }

                when (guard.recordFailure(coreRunning = true)) {
                    RuntimeHealthAction.KEEP_CONNECTED -> {
                        nextDelayMs = MciConfig.RUNTIME_HEALTH_RETRY_DELAY_MS
                        AppLogRepository.warning(
                            LogSource.SERVICE,
                            "Transient health failure ${guard.consecutiveFailures}/${MciConfig.RUNTIME_HEALTH_MAX_FAILURES}; ${activeModeLabel()} kept active: $failureDetail",
                        )
                    }
                    RuntimeHealthAction.RECOVER -> {
                        AppLogRepository.warning(
                            LogSource.SERVICE,
                            "Runtime health failed ${guard.consecutiveFailures} times; reconnecting: $failureDetail",
                        )
                        scheduleRuntimeRecovery(token, failureDetail)
                        return@launch
                    }
                }
            }
        }
        healthJob = job
        job.invokeOnCompletion { if (healthJob === job) healthJob = null }
    }

    
    private fun scheduleRuntimeRecovery(
        failedToken: Long,
        reason: String,
        penalizeCandidate: Boolean = true,
        replacePendingConnect: Boolean = false,
    ) {
        val recoveryToken = failedToken + 1L
        if (!generation.compareAndSet(failedToken, recoveryToken)) return
        val pendingConnect = if (replacePendingConnect) connectJob else null
        pendingConnect?.cancel()

        val failedEdge = activeEdge
        val failedCandidate = activeCandidate
        val failedFingerprint = activeFingerprint
        val failedSignature = activeSignature
        val profile = profileStore.activeProfile() ?: profileStore.selectedProfile()
        if (activeEngine.isXray) {
            com.tipstopnetwork.app.auto.XrayLiveFlow.fail(com.tipstopnetwork.app.auto.XrayFlowStageId.HEALTH, reason)
            com.tipstopnetwork.app.auto.XrayLiveFlow.branch("پایش سلامت", reason, "اتصال دوباره / کانفیگ بعدی")
        }
        if (activeEngine.isXray && penalizeCandidate && failedCandidate != null && failedFingerprint != null && failedSignature != null) {
            adaptiveProfileStore.recordFailure(failedFingerprint, profile, failedSignature, failedCandidate.id)
            AppLogRepository.warning(
                LogSource.ADAPTIVE,
                "Runtime failure recorded candidate=${failedCandidate.id} network=${failedFingerprint.key} reason=$reason",
            )
        }
        ConnectionStateStore.markConnecting()
        runCatching { updateNotification(connected = false) }
        AppLogRepository.warning(
            LogSource.SERVICE,
            "Self-healing connection${failedEdge?.let { " from ${it.role}" }.orEmpty()}: $reason",
        )

        val job = serviceScope.launch(start = CoroutineStart.LAZY) {
            try {
                pendingConnect?.join()
                lifecycleMutex.withLock {
                    if (recoveryToken != generation.get()) return@withLock
                    cleanupRoute(holdVpn = true)
                    resourcesActive = false
                    delay(MciConfig.RUNTIME_RECOVERY_BACKOFF_MS)
                    if (recoveryToken != generation.get()) throw CancellationException("stale recovery generation")
                    val settings = advancedSettingsStore.snapshot()
                    // An Auto-locked session recovers under the same lock,
                    // never silently into another country.
                    val autoStore = AutoModeStore.get(this@UacVpnService)
                    val recoveryLock = if (autoStore.snapshot()) {
                        autoStore.lockedCountrySnapshot()
                    } else {
                        ""
                    }
                    when {
                        activeEngine.isTor -> connectTorEngine(recoveryToken, settings, recoveryLock)
                        activeEngine.isPow -> connectPowEngine(recoveryToken, settings, recoveryLock)
                        activeEngine.isDirect -> connectDirectEngine(recoveryToken, settings, recoveryLock)
                        activeEngine.isGeph -> connectGephEngine(recoveryToken, settings, recoveryLock)
                        activeEngine.isPanel -> connectPanelEngine(recoveryToken, settings, recoveryLock)
                        activeEngine.isSsh -> connectSshEngine(recoveryToken, settings, recoveryLock)
                        else -> connectXray(
                            recoveryToken,
                            settings,
                            profile,
                            recovering = true,
                            lockCountry = recoveryLock,
                        )
                    }
                }
            } catch (_: CancellationException) {
                
            } catch (error: Exception) {
                Log.e(TAG, "runtime recovery failed", error)
                AppLogRepository.error(LogSource.SERVICE, "Runtime recovery failed", error)
                lifecycleMutex.withLock {
                    if (recoveryToken == generation.get() && activeEngine.isDirect) {
                        DirectStatusStore.update(DirectPhase.FAILED, 0, error.message.orEmpty())
                    }
                    if (recoveryToken == generation.get() && activeEngine.isPanel) {
                        PanelStatusStore.update {
                            it.copy(
                                phase = PanelPhase.FAILED,
                                detail = error.message.orEmpty().take(160),
                            )
                        }
                    }
                    if (recoveryToken == generation.get() && activeEngine.isSsh) {
                        SshStatusStore.update {
                            it.copy(
                                phase = SshPhase.FAILED,
                                detail = error.message.orEmpty().take(160),
                            )
                        }
                    }
                    failClosedLocked(recoveryToken)
                }
            }
        }
        connectJob = job
        job.invokeOnCompletion { if (connectJob === job) connectJob = null }
        job.start()
    }

    private fun shouldHoldKillSwitch(): Boolean =
        NetworkGuardPolicy.holdOnFailure(networkGuardStore.snapshot().killSwitch, isProxyMode())

    private fun adoptEstablishedTun(pfd: ParcelFileDescriptor?): ParcelFileDescriptor? {
        if (pfd == null) return null
        val previous = killSwitchFd
        killSwitchFd = null
        if (previous != null && previous !== pfd && previous.fd != pfd.fd) {
            runCatching { previous.close() }
        }
        NetworkGuardStore.setBlocking(false)
        return pfd
    }

    private fun establishKillSwitchTun(): Boolean {
        if (isProxyMode()) return false
        return runCatching {
            val builder = Builder()
                .setSession("${getString(R.string.app_name)} Kill Switch")
                .setBlocking(true)
                .setMtu(1280)
                .addAddress("10.255.255.1", 32)
                .routeAroundPrivateLan("0.0.0.0/0")
                .addDnsServer("192.0.2.1")
                .allowFamily(OsConstants.AF_INET)
                .addDisallowedApplication(packageName)
            val next = builder.establish() ?: return@runCatching false
            val previous = killSwitchFd
            killSwitchFd = next
            if (previous != null && previous !== next && previous.fd != next.fd) {
                runCatching { previous.close() }
            }
            AppLogRepository.warning(LogSource.TUN, "Kill switch is holding the VPN interface")
            true
        }.getOrElse {
            AppLogRepository.error(LogSource.TUN, "Kill switch TUN failed", it)
            false
        }
    }

    private fun closeKillSwitchTun() {
        val held = killSwitchFd
        killSwitchFd = null
        runCatching { held?.close() }
    }

    private suspend fun failClosedLocked(token: Long) {
        if (token != generation.get()) return
        cleanupRoute(holdVpn = true)
        resourcesActive = false
        if (token != generation.get()) return
        ConnectionStateStore.markError()
        if (activeEngine.isXray) com.tipstopnetwork.app.auto.XrayLiveFlow.failRunning("اتصال ناموفق بود")
        val held = shouldHoldKillSwitch() && killSwitchFd != null
        if (held) {
            NetworkGuardStore.setBlocking(true)
            runCatching { updateKillSwitchNotification() }
            maybeScheduleAutoReconnect()
        } else if (maybeScheduleAutoReconnect()) {
            // Auto-reconnect is armed: stay in the foreground so the scheduled
            // retry can run; the failure notification tells the user.
            runCatching { updateFailureNotification() }
        } else {
            runCatching { updateFailureNotification() }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    /** Returns true when a reconnect attempt was scheduled. */
    private fun maybeScheduleAutoReconnect(): Boolean {
        autoReconnectJob?.cancel()
        // Never retry an unconfigured Panel/SSH on a backoff loop: setup is
        // required first (the 3s/6s retries in Armin's 2026-12-11 log).
        if (com.tipstopnetwork.app.core.EngineSetupGuard.unconfiguredEngine(this) != null) {
            return false
        }
        if (!networkGuardStore.snapshot().autoReconnect) return false
        if (NetworkGuardStore.userStoppedThisProcess) return false
        if (autoReconnectAttempts >= 8) return false
        val delayMs = (3_000L * (1L shl autoReconnectAttempts.coerceAtMost(4))).coerceAtMost(60_000L)
        autoReconnectAttempts += 1
        val job = serviceScope.launch {
            delay(delayMs)
            if (resourcesActive || connectJob?.isActive == true) return@launch
            if (!networkGuardStore.snapshot().autoReconnect) return@launch
            if (NetworkGuardStore.userStoppedThisProcess) return@launch
            val state = ConnectionStateStore.state.value
            if (state != ConnectionState.ERROR && state != ConnectionState.DISCONNECTED) return@launch
            if (com.tipstopnetwork.app.core.EngineSetupGuard
                    .unconfiguredEngine(this@UacVpnService) != null
            ) {
                return@launch
            }
            requestConnect()
        }
        autoReconnectJob = job
        return true
    }

    private fun onSessionUp() {
        NetworkGuardStore.setBlocking(false)
        autoReconnectAttempts = 0
        autoReconnectJob?.cancel()
        startLanShare()
    }

    private fun lanShareUpstreamPort(): Int = when {
        activeEngine.isPow -> powCoordinator.socksPort().takeIf { it > 0 } ?: PowCoreConfig.SOCKS_PORT
        activeEngine.isDirect -> directCoordinator.socksPort()
        activeEngine.isGeph -> gephCoordinator.socksPort().takeIf { it > 0 } ?: advancedSettingsStore.snapshot().socksPort
        activeEngine.isPanel -> panelCoordinator.socksPort().takeIf { it > 0 } ?: advancedSettingsStore.snapshot().socksPort
        activeEngine.isSsh -> sshCoordinator.socksPort().takeIf { it > 0 } ?: advancedSettingsStore.snapshot().socksPort
        activeEngine.isTor -> torCoordinator.publicSocksPort().takeIf { it > 0 }
            ?: torEngineStore.snapshot().socksPort
        else -> advancedSettingsStore.snapshot().socksPort
    }

    private fun startLanShare() {
        val guard = networkGuardStore.snapshot()
        if (!guard.lanShare || !resourcesActive) {
            LanShareProxy.stop()
            return
        }
        runCatching {
            LanShareProxy.start(
                listenPort = guard.lanSharePort,
                mode = guard.lanShareMode,
                upstreamHost = "127.0.0.1",
                upstreamPort = lanShareUpstreamPort(),
                protect = { socket -> protectOutbound(socket) },
            )
        }.onFailure { error ->
            AppLogRepository.warning(LogSource.SERVICE, "LAN share failed", error)
            LanShareStatus.update(LanShareEndpoint(port = guard.lanSharePort, detail = error.message.orEmpty(), mode = guard.lanShareMode))
        }
    }

    private fun applyNetworkGuard() {
        TunPacketFilter.applyFlags(networkGuardStore.snapshot())
        serviceScope.launch {
            lifecycleMutex.withLock {
                if (resourcesActive) {
                    startLanShare()
                } else {
                    LanShareProxy.stop()
                }
                if (
                    !resourcesActive &&
                    connectJob?.isActive != true &&
                    NetworkGuardStore.blocking.value &&
                    !networkGuardStore.snapshot().killSwitch
                ) {
                    closeKillSwitchTun()
                    NetworkGuardStore.setBlocking(false)
                    ConnectionStateStore.markDisconnected()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    private fun updateKillSwitchNotification() {
        stopNotificationTraffic()
        getSystemService(NotificationManager::class.java).notify(
            NOTIFICATION_ID,
            buildNotification(R.string.vpn_kill_switch_notification),
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL,
            getString(R.string.vpn_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.vpn_channel_description)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun startForegroundNotification(connected: Boolean) {
        val notification = buildNotification(
            connectionNotificationText(connected),
            trafficParts(connected),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(connected: Boolean) {
        val live = connected && !VpnPauseStore.isPaused()
        if (!live) stopNotificationTraffic()
        getSystemService(NotificationManager::class.java).notify(
            NOTIFICATION_ID,
            buildNotification(
                connectionNotificationText(connected),
                trafficParts(connected),
            ),
        )
        if (live) startNotificationTraffic()
    }

    /** Download on the left, upload on the right. Totals only while paused. */
    private fun trafficParts(connected: Boolean): Pair<String, String>? {
        if (!connected) return null
        val traffic = notificationTrafficMeter.last
        val live = !VpnPauseStore.isPaused()
        return NotificationTrafficMeter.downText(traffic, live) to NotificationTrafficMeter.upText(traffic, live)
    }

    /**
     * Refreshes the ongoing notification with traffic totals and speeds about once a
     * second while connected and not paused. Uses the engine's tunnel counters
     * ([activeStats]); falls back to the app's own TrafficStats counters when the
     * engine reports none (proxy mode). Skips work while the screen is off. Runs on
     * [serviceScope] (no Handler), and stops on pause, disconnect, failure or destroy.
     */
    private fun startNotificationTraffic() {
        synchronized(notificationTrafficLock) {
            val token = generation.get()
            notificationTrafficLive = true
            if (notificationTrafficJob?.isActive == true && notificationTrafficToken == token) return
            notificationTrafficJob?.cancel()
            notificationTrafficToken = token
            val uid = android.os.Process.myUid()
            val job = serviceScope.launch {
                while (true) {
                    if (token != generation.get() || !resourcesActive || !notificationTrafficLive) return@launch
                    val interactive = isScreenInteractive()
                    if (
                        ConnectionStateStore.state.value == ConnectionState.CONNECTED &&
                        !VpnPauseStore.isPaused() &&
                        interactive
                    ) {
                        val traffic = notificationTrafficMeter.sample(
                            activeStats(),
                            android.net.TrafficStats.getUidRxBytes(uid),
                            android.net.TrafficStats.getUidTxBytes(uid),
                            SystemClock.elapsedRealtime(),
                        )
                        val notification = buildNotification(
                            connectionNotificationText(true),
                            NotificationTrafficMeter.downText(traffic, true) to
                                NotificationTrafficMeter.upText(traffic, true),
                        )
                        synchronized(notificationTrafficLock) {
                            if (notificationTrafficLive && notificationTrafficToken == token) {
                                runCatching {
                                    getSystemService(NotificationManager::class.java)
                                        .notify(NOTIFICATION_ID, notification)
                                }
                            }
                        }
                    }
                    delay(
                        when {
                            !batterySettings.snapshot().slowNotification -> NOTIFICATION_TRAFFIC_INTERVAL_MS
                            interactive -> BATTERY_NOTIFICATION_INTERVAL_MS
                            else -> STATS_INTERVAL_SCREEN_OFF_MS
                        },
                    )
                }
            }
            notificationTrafficJob = job
            job.invokeOnCompletion {
                synchronized(notificationTrafficLock) {
                    if (notificationTrafficJob === job) notificationTrafficJob = null
                }
            }
        }
    }

    private fun stopNotificationTraffic(resetCounters: Boolean = false) {
        synchronized(notificationTrafficLock) {
            notificationTrafficLive = false
            notificationTrafficToken = -1L
            notificationTrafficJob?.cancel()
            notificationTrafficJob = null
        }
        if (resetCounters) notificationTrafficMeter.reset()
    }

    private fun connectionNotificationText(connected: Boolean): Int = when {
        connected && VpnPauseStore.isPaused() && isProxyMode() -> R.string.proxy_paused_notification
        connected && VpnPauseStore.isPaused() -> R.string.vpn_paused_notification
        isProxyMode() && connected -> R.string.proxy_connected_notification
        isProxyMode() -> R.string.proxy_connecting_notification
        connected -> R.string.vpn_connected_notification
        else -> R.string.vpn_connecting_notification
    }

    private fun updateFailureNotification() {
        stopNotificationTraffic()
        getSystemService(NotificationManager::class.java).notify(
            NOTIFICATION_ID,
            buildNotification(R.string.vpn_failed_notification),
        )
    }

    /**
     * The app name already shows in the system header, so the status is the title and
     * [detail] (the traffic line when connected) is the text.
     */
    private fun buildNotification(textRes: Int, traffic: Pair<String, String>? = null): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val disconnect = PendingIntent.getService(
            this,
            NOTIFICATION_DISCONNECT_REQUEST,
            Intent(this, UacVpnService::class.java).setAction(ACTION_DISCONNECT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val close = PendingIntent.getService(
            this,
            NOTIFICATION_CLOSE_REQUEST,
            Intent(this, UacVpnService::class.java).setAction(ACTION_CLOSE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val pause = PendingIntent.getService(
            this,
            NOTIFICATION_PAUSE_REQUEST,
            Intent(this, UacVpnService::class.java).setAction(ACTION_PAUSE_TOGGLE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val engineStatus = textRes == R.string.vpn_connected_notification ||
            textRes == R.string.proxy_connected_notification
        val message = if (engineStatus) engineConnectedLabel() else getString(textRes)
        val country = connectedCountryFor(textRes)
        val builder = NotificationCompat.Builder(this, NOTIFICATION_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_uac)
            .setContentTitle(message)
        if (country != null) {
            val label = countryLabel(country)
            val views = RemoteViews(packageName, R.layout.notification_vpn_status)
            val flag = CountryFlagResources.drawableFor(country.countryCode)
            if (flag != null) {
                views.setImageViewResource(R.id.notification_flag, flag)
                views.setViewVisibility(R.id.notification_flag, View.VISIBLE)
            } else {
                views.setViewVisibility(R.id.notification_flag, View.GONE)
            }
            views.setTextViewText(R.id.notification_country, label)
            views.setContentDescription(R.id.notification_flag, label)
            views.setTextViewText(R.id.notification_status, message)
            val detail = traffic?.let { (down, up) -> "$down   $up" }
            if (traffic == null) {
                views.setViewVisibility(R.id.notification_traffic, View.GONE)
            } else {
                views.setViewVisibility(R.id.notification_traffic, View.VISIBLE)
                views.setTextViewText(R.id.notification_down, traffic.first)
                views.setTextViewText(R.id.notification_up, traffic.second)
            }
            val marked = country.flagEmoji?.let { "$it  $label" } ?: label
            builder
                .setContentTitle("$marked  ·  $message")
                .setContentText(detail ?: message)
                .setCustomContentView(views)
                .setCustomBigContentView(views)
                .setStyle(NotificationCompat.DecoratedCustomViewStyle())
        } else if (traffic != null) {
            val detail = "${traffic.first}   ${traffic.second}"
            builder
                .setContentText(detail)
                .setStyle(NotificationCompat.BigTextStyle().setBigContentTitle(message).bigText(detail))
        }
        return builder
            .setContentIntent(openApp)
            .setColor(ContextCompat.getColor(this, R.color.notification_accent))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .addAction(
                R.drawable.ic_notification_disconnect,
                getString(R.string.notification_disconnect),
                disconnect,
            )
            .addAction(
                R.drawable.ic_notification_pause,
                getString(if (VpnPauseStore.isPaused()) R.string.notification_resume else R.string.notification_pause),
                pause,
            )
            .addAction(
                R.drawable.ic_notification_close,
                getString(R.string.notification_close),
                close,
            )
            .build()
    }

    private fun engineShortName(): String {
        val engine = engineModeStore.snapshot()
        return when {
            engine.isGeph -> "Geph"
            engine.isPanel -> "TIP Panel"
            engine.isSsh -> "TIP SSH"
            engine.isTor -> "Tor"
            engine.isPow -> "PoW"
            engine.isDirect -> "Direct"
            else -> "Xray"
        }
    }

    private fun engineConnectedLabel(): String =
        getString(R.string.notification_engine_connected, engineShortName())

    /** Country shown beside the connected title. Exit IP wins once the lookup matches this session. */
    private fun connectedCountryFor(textRes: Int): CountryMetadata? {
        if (textRes != R.string.vpn_connected_notification && textRes != R.string.proxy_connected_notification) {
            return null
        }
        return connectedCountry()
    }

    private fun connectedCountry(): CountryMetadata? {
        val engine = engineModeStore.snapshot()
        if (engine.isDirect) {
            val verified = DirectStatusStore.status.value.exitCountryCode
            if (verified.isNotEmpty()) return CountryMetadata.resolve(verified, null)
        }
        val exitState = ExitIpInfoRepository.get(this).state.value
        if (exitState.profileId == currentExitLookupId()) {
            val fromExit = exitState.info
                ?.let { CountryMetadata.resolve(it.countryCode, it.country) }
                ?.takeIf { it.isKnown }
            if (fromExit != null) return fromExit
        }
        val raw = when {
            engine.isPow -> PowStatusStore.status.value.exitRegion.ifBlank {
                powEngineStore.snapshot().exitCountryCode
            }
            engine.isTor -> torEngineStore.snapshot().exitCountryCode
            engine.isDirect -> ""
            engine.isPanel -> PanelStatusStore.status.value.countryCode
            engine.isSsh -> SshStatusStore.status.value.countryCode
            engine.isGeph -> ""
            else -> profileStore.selectedProfile().country.countryCode
        }
        return CountryMetadata.resolve(raw, null).takeIf { it.isKnown }
    }

    private fun currentExitLookupId(): String {
        val engine = engineModeStore.snapshot()
        val powWarpOnly = engine.isPow && PowLiveExit.warpOnly
        val exitCountry = when {
            engine.isTor -> torEngineStore.snapshot().exitCountryCode
            powWarpOnly -> ""
            engine.isPow -> powEngineStore.snapshot().exitCountryCode
            else -> ""
        }
        return ExitIpInfoRepository.lookupId(
            profileId = profileStore.selectedProfile().id,
            torEngine = engine.isTor,
            exitCountryCode = exitCountry,
            powEngine = engine.isPow,
            powWarpOnly = powWarpOnly,
            directModeKey = DirectStatusStore.status.value.exitLookupKey.takeIf { engine.isDirect },
            panelEngine = engine.isPanel,
            sshEngine = engine.isSsh,
        )
    }

    private fun countryLabel(country: CountryMetadata): String {
        val persian = resources.configuration.locales[0].language.equals("fa", ignoreCase = true)
        return GpsSpoofTarget.displayName(country.countryCode, persian).ifBlank { country.countryName }
    }

    fun protectSocket(fd: Int): Boolean = protectOutbound(fd)

    /** Gated VpnService.protect — when socket protect is OFF, returns true without calling protect. */
    fun protectOutbound(fd: Int): Boolean {
        if (!SocketProtectGate.isEnabled(this)) return true
        return protect(fd)
    }

    fun protectOutbound(socket: java.net.Socket): Boolean {
        if (!SocketProtectGate.isEnabled(this)) return true
        return protect(socket)
    }

    fun onEvent(json: String) {
        if (activeEngine.isPow) powCoordinator.onNativeEvent(json)
    }

    companion object {
        private const val DISCONNECT_HARD_TIMEOUT_MS = 2_500L
        const val ACTION_CONNECT = "com.tipstopnetwork.app.CONNECT"
        const val ACTION_DISCONNECT = "com.tipstopnetwork.app.DISCONNECT"
        const val ACTION_PAUSE_TOGGLE = "com.tipstopnetwork.app.PAUSE_TOGGLE"
        const val ACTION_CLOSE = "com.tipstopnetwork.app.CLOSE"
        const val ACTION_SWITCH_PROFILE = "com.tipstopnetwork.app.SWITCH_PROFILE"
        const val ACTION_APPLY_TOR_EXIT = "com.tipstopnetwork.app.APPLY_TOR_EXIT"
        const val ACTION_APPLY_POW_EXIT = "com.tipstopnetwork.app.APPLY_POW_EXIT"
        const val ACTION_APPLY_DIRECT_EXIT = "com.tipstopnetwork.app.APPLY_DIRECT_EXIT"
        const val ACTION_APPLY_NETWORK_GUARD = "com.tipstopnetwork.app.APPLY_NETWORK_GUARD"
        const val ACTION_APPLY_DIRECT_WHITELIST = "com.tipstopnetwork.app.APPLY_DIRECT_WHITELIST"
        const val ACTION_ROUTE_MTU_PROBE = "com.tipstopnetwork.app.ROUTE_MTU_PROBE"
        const val ACTION_CANCEL_ROUTE_MTU_PROBE = "com.tipstopnetwork.app.CANCEL_ROUTE_MTU_PROBE"
        const val ACTION_REFRESH_LATENCY = "com.tipstopnetwork.app.REFRESH_LATENCY"
        const val EXTRA_ROUTE_PROBE_ID = "route_probe_id"

        private const val TAG = "UAC-SNI"
        /** Auto failover: cached configs tried before re-bootstrapping. */
        private const val AUTO_FAILOVER_TRIES = 3
        /** Auto race: a probe at or under this ping wins immediately, no more probing. */
        private const val AUTO_EARLY_EXIT_PING_MS = 800L
        /** Under a lock, a verified locked exit at/under this ping wins at once (skips Tor). */
        private const val AUTO_LOCK_EARLY_EXIT_PING_MS = 800L
        private const val AUTO_RACE_DEADLINE_MS = 75_000L
        // Direct MASQUE+WARP fast path: upstream connects in seconds;
        // cap the attempt so a dead path falls back to the race fast.
        private const val AUTO_FAST_DIRECT_TIMEOUT_MS = 20_000L
        private const val AUTO_FAST_DIRECT_MAX_PING_MS = 1_500L
        private const val AUTO_LOCK_RACE_DEADLINE_MS = 240_000L
        private const val AUTO_MIN_PROBE_BUDGET_MS = 15_000L
        private const val STABILITY_RESCAN_INTERVAL_MS = 10L * 60 * 1000
        /** Lets the first page loads finish before the background speed sample starts. */
        private const val AUTO_SPEED_DELAY_MS = 20_000L
        private const val NOTIFICATION_CHANNEL = "uac_mci_vpn"
        private const val NOTIFICATION_ID = 1001
        private const val NOTIFICATION_DISCONNECT_REQUEST = 1002
        private const val NOTIFICATION_PAUSE_REQUEST = 1004
        private const val NOTIFICATION_CLOSE_REQUEST = 1003
        private const val STATS_INTERVAL_MS = 5_000L
        private const val NOTIFICATION_TRAFFIC_INTERVAL_MS = 1_000L
        private const val BATTERY_NOTIFICATION_INTERVAL_MS = 3_000L
        private const val MAX_LIGHT_DIRECT_CHECKS = 3
        private const val STATS_INTERVAL_SCREEN_OFF_MS = 15_000L
        private const val ADAPTIVE_STABILITY_WINDOW_MS = 60_000L
        private const val ADAPTIVE_PROBE_WARMUP_MS = 800L
        private const val TOR_WATCHDOG_INTERVAL_MS = 60_000L
        private const val GEPH_WATCHDOG_INTERVAL_MS = 60_000L
        private const val POST_CONNECT_HEALTH_DELAY_MS = 8_000L
        private const val PREWARM_MIN_GAP_MS = 60_000L
        private const val PREWARM_TIMEOUT_MS = 4_000
        private const val NETWORK_WATCH_INTERVAL_MS = 3_000L
        private const val NETWORK_CHANGE_CONFIRMATIONS = 2
        private const val AI_ROUTE_SETTLE_MS = 2_500L
        private const val ROUTE_MTU_PROBE_WARMUP_MS = 300L
        private const val ROUTE_STATS_SETTLE_MS = 50L
        private const val ROUTE_VPN_NETWORK_TIMEOUT_MS = 5_000L
        private const val ROUTE_VPN_NETWORK_POLL_MS = 50L

    }
}

private data class RuntimeControlGate(
    val healthy: Boolean,
    val latencyMs: Long?,
    val detail: String,
)
