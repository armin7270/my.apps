package ir.tipstopnetwork.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.net.IpPrefix
import java.net.InetAddress
import android.system.OsConstants
import com.uacspoofer.mobile.engine.tor.HevSocks5Tunnel
import java.io.File

/**
 * TUN owner + packet forwarding for the redesign.
 *
 * Forwarding is real: the established TUN fd is handed to
 * hev-socks5-tunnel (libhev-socks5-tunnel.so, MIT, heiher — see
 * NOTICE.md), which terminates TCP/UDP locally and relays every flow
 * into the winning engine's local SOCKS5 (Direct today). The yaml
 * mirrors the proven TorTunRelayConfig shape from the current app:
 * TUN 198.18.0.1, mapdns 198.18.0.2 (fake-IP DNS resolved through the
 * SOCKS hop), IPv4-only relay.
 *
 * Access model: the system instantiates this service, so engines reach
 * it through the [instance] registry — set in onCreate, cleared in
 * onDestroy. DirectEngine starts the service with startService() and
 * waits for registration before attach(); there is no other singleton.
 *
 * Lifecycle contract:
 *  - Consent first: VpnService.prepare() must have returned RESULT_OK
 *    (MainActivity "requestVpnConsent"); without it startTun fails
 *    honestly with PERMISSION_DENIED and no TUN is established.
 *  - startTun is only called by the orchestrator AFTER scan, start,
 *    real-traffic probe and exit-country proof all passed. This service
 *    never decides "connected".
 *  - If libhev-socks5-tunnel.so is not packaged, startTun fails with
 *    TUN_FAILED and the real load error BEFORE establishing anything —
 *    never a black-hole TUN swallowing the user's traffic.
 *  - stopTun() is idempotent: hev stop + fd close, safe twice, safe
 *    when never started.
 *  - onRevoke() (user/system revoked the VPN) tears the TUN down; the
 *    engine stop is driven by the handler/orchestrator.
 */
class TipsVpnService : VpnService() {

    private var tunFd: ParcelFileDescriptor? = null
    @Volatile private var hevRunning: Boolean = false
    @Volatile var tunSocksPort: Int = -1
        private set
    @Volatile private var tunDisallowOwnPackage = false
    @Volatile private var tunUdpBlocked = false
    @Volatile private var tunPowThroughput = false
    @Volatile private var tunMtu = 1400

    /**
     * Pause/resume (مکث/ادامه): pausing tears the TUN down so traffic
     * goes direct for a bounded time while the engine SOCKS stays
     * alive; resuming re-establishes the same TUN route. The
     * auto-resume timer lives here, not in the UI, so closing the
     * app cannot strand the user unprotected past the deadline.
     */
    @Volatile var isPaused: Boolean = false
        private set
    private val pauseHandler = Handler(Looper.getMainLooper())
    private var pauseResumeTask: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DISCONNECT) {
            // Only the in-app button or this notification action may
            // disconnect; swiping the app from Recents must not.
            CrashLog.breadcrumb(this, "disconnect from notification")
            clearPause()
            Thread { EngineRegistry.stopAll() }.start()
            ConnectionState.markDisconnected(this)
            if (SplitKill.killSwitch(this)) {
                // Kill Switch on: block instead of leaking direct.
                engageKillSwitch()
            } else {
                stopTun()
            }
            return START_STICKY
        }
        if (intent?.action == ACTION_RESUME) {
            resumeTun()
            return START_STICKY
        }
        if (intent?.action == ACTION_KILL_OFF) {
            SplitKill.setKillSwitch(this, false)
            CrashLog.breadcrumb(this, "kill switch turned off manually")
            stopTun()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_KILL_ENGAGE) {
            engageKillSwitch()
            return START_STICKY
        }
        if (intent?.action == ACTION_KILL_CONNECTING) {
            engageKillConnecting()
            return START_STICKY
        }
        if (intent == null && !isTunUp && ConnectionState.persistedConnected(this)) {
            // Process death while connected (Armin, 2026-12-18: app
            // force-closed mid-call and he was talking without VPN).
            // START_STICKY restarted us, but the engine/TUN are dead:
            // never claim connected, never show a fake "active"
            // notification. Record it, clear state honestly, stop.
            CrashLog.note(
                this,
                "process was killed while VPN was up; tunnel lost and " +
                    "state cleared honestly. Reconnect from the app; " +
                    "check battery restriction (MIUI/HyperOS) in Settings.",
            )
            ConnectionState.markDisconnected(this)
            if (SplitKill.killSwitch(this)) {
                // No leak after process death: blocking TUN up now.
                engageKillSwitch()
                return START_STICKY
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        // Foreground immediately: Android kills background VPN services
        // that do not promote themselves promptly.
        startForegroundCompat()
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping TipFree away from Recents must NOT disconnect the
        // VPN (MIUI/HyperOS kill aggressively). The foreground
        // service + ongoing notification keep the tunnel alive;
        // only the in-app button or the notification Disconnect
        // action stops it.
        if (isTunUp) {
            CrashLog.breadcrumb(this, "task removed from recents; VPN kept")
            startForegroundCompat()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onRevoke() {
        ConnectionState.markDisconnected(this)
        // User/system revoked the VPN: never re-establish a seal.
        stopTun(sealIfKillSwitch = false)
        super.onRevoke()
    }

    override fun onDestroy() {
        clearPause()
        stopTun(sealIfKillSwitch = false)
        if (instance === this) instance = null
        super.onDestroy()
    }

    /**
     * Socket protection for the native core. The exact name/signature
     * protectSocket(I)Z is looked up by libdirect_jni.so
     * (core/direct/android/jni.cpp) at attach time — renaming it breaks
     * Direct silently (core sockets would loop into the TUN). Keep it.
     */
    fun protectSocket(fd: Int): Boolean {
        // Kill Switch connecting/blocking TUN (and Tor/Geph TUNs)
        // disallow our own package, so every engine socket already
        // bypasses the TUN by package exclusion. protect() on an
        // excluded uid is not the mechanism that frees it and a
        // false from it must not kill the Direct/WARP core: on
        // device 2026-12-20 (3.0.24, KS on, Auto DE) the WARP leg
        // under PoW never became ready in 25s while Tor — a child
        // process that never calls protect() — won. Report the
        // socket as protected because it provably is: excluded.
        if (ownPackageDisallowed) return true
        return protect(fd)
    }

    /** True while the live TUN excludes our own package. */
    @Volatile var ownPackageDisallowed: Boolean = false
        private set

    /**
     * Establish the TUN and forward it into the SOCKS5 at
     * 127.0.0.1:[socksPort] via hev-socks5-tunnel.
     *
     * [dns] is accepted for contract compatibility but superseded by
     * hev mapdns (198.18.0.2): DNS must resolve through the tunnel with
     * fake-IP mapping, exactly as the current app's relay engines do,
     * so the builder advertises only the mapdns address.
     *
     * Throws [EngineException]: PERMISSION_DENIED (no consent /
     * establish returned null), TUN_FAILED (hev library missing, yaml
     * write failed, hev refused to start / not running).
     */
    @Synchronized
    fun startTun(
        mtu: Int,
        @Suppress("unused") dns: List<String>,
        socksPort: Int,
        disallowOwnPackage: Boolean = false,
        udpBlocked: Boolean = false,
        powThroughput: Boolean = false,
    ) {
        if (tunFd != null && hevRunning) {
            // Idempotent ONLY for the same route: a stale TUN from a
            // previous engine must never silently keep forwarding
            // to the old SOCKS port (Auto fallback rebuilds here).
            if (tunSocksPort == socksPort &&
                tunDisallowOwnPackage == disallowOwnPackage &&
                tunUdpBlocked == udpBlocked &&
                tunPowThroughput == powThroughput &&
                killMode == KillMode.NONE
            ) return
            // Different route: stop forwarding only. stopTun()
            // would also stopSelf() the service mid-rebuild.
            hevRunning = false
            if (HevSocks5Tunnel.isLoaded()) {
                runCatching { HevSocks5Tunnel.TProxyStopService() }
            }
        }
        // Reconnect/fallback: the previous TUN (Kill Switch
        // connecting/blocking or a stale engine route) is replaced
        // by the real tunnel below. The old fd stays open until
        // the new interface is established so user traffic never
        // leaks through the transition gap.
        val replacedFd = tunFd
        if (!HevSocks5Tunnel.isLoaded()) {
            throw EngineException(
                "TUN_FAILED",
                "libhev-socks5-tunnel.so is not packaged/loaded: " +
                    "${HevSocks5Tunnel.loadError()?.message}; " +
                    "CI must place it in android/app/src/main/jniLibs/<abi>/",
            )
        }
        if (prepare(this) != null) {
            throw EngineException(
                "PERMISSION_DENIED",
                "VPN consent not granted (VpnService.prepare() != null)",
            )
        }
        // Relay MTU: hev rebuilds TCP locally but forwards UDP whole
        // through the SOCKS hop + outer MASQUE encapsulation; 1500 made
        // full-size QUIC vanish on Iranian mobile paths (current app).
        // Original PoW chain ceiling is 1400; the shared 1500 default
        // fragments through MASQUE+Psiphon and hurts real throughput.
        val relayMtu = if (powThroughput) 1400 else mtu.coerceIn(1280, 1500)
        val builder = Builder()
            .setSession("TipFree")
            .setBlocking(false)
            .setMtu(relayMtu)
            .addAddress(TUN_ADDRESS, 32)
            .addRoute("0.0.0.0", 0)
            .addDnsServer(MAP_DNS)
            .allowFamily(OsConstants.AF_INET)
        // Engine/core sockets bypass the TUN via protect()/protectSocket;
        // the app package is NOT disallowed for Direct/PoW (that would
        // also exempt the SOCKS probe path and hide real failures).
        // Tor is the exception: its daemon/PT child processes cannot
        // protect() their sockets, so without disallowing our package
        // bridge traffic would loop straight back into the TUN.
        if (disallowOwnPackage) {
            runCatching { builder.addDisallowedApplication(packageName) }
        }
        // LAN sharing: keep private ranges out of the TUN so LAN
        // devices can reach the share proxy (and the phone can
        // reach them) while the VPN is up. excludeRoute is API 33+;
        // older Android keeps the full route and the proxy still
        // listens on the LAN address.
        if (ExtrasStore.lanShare(this) &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        ) {
            for ((addr, prefix) in listOf(
                "10.0.0.0" to 8, "172.16.0.0" to 12, "192.168.0.0" to 16,
            )) {
                runCatching {
                    builder.excludeRoute(
                        IpPrefix(InetAddress.getByName(addr), prefix),
                    )
                }
            }
        }
        // Split tunneling: user-selected apps stay out of the TUN.
        for (pkg in SplitKill.splitPackages(this)) {
            if (pkg != packageName) {
                runCatching { builder.addDisallowedApplication(pkg) }
            }
        }

        val configFile = File(filesDir, "hev-direct.yaml")
        try {
            configFile.writeText(hevYaml(relayMtu, socksPort, udpBlocked, powThroughput))
        } catch (e: Exception) {
            throw EngineException(
                "TUN_FAILED",
                "could not write hev config ${configFile.absolutePath}: ${e.message}",
            )
        }

        val fd = builder.establish()
            ?: throw EngineException(
                "PERMISSION_DENIED",
                "VpnService.Builder.establish() returned null",
            )
        try {
            val started = HevSocks5Tunnel.TProxyStartService(configFile.absolutePath, fd.fd)
            check(started) { "hev-socks5-tunnel TProxyStartService returned false" }
            check(HevSocks5Tunnel.TProxyIsRunning()) {
                "hev-socks5-tunnel did not enter running state"
            }
        } catch (e: Throwable) {
            // Never leave a black-hole TUN behind a failed relay.
            runCatching { HevSocks5Tunnel.TProxyStopService() }
            runCatching { fd.close() }
            tunFd = null
            killMode = KillMode.NONE
            // The failed establish replaced the sealed TUN; put
            // the seal back so Auto fallback never leaks.
            if (SplitKill.killSwitch(this)) engageKillConnecting()
            throw EngineException(
                "TUN_FAILED",
                "hev-socks5-tunnel failed to forward TUN to SOCKS 127.0.0.1:$socksPort: ${e.message}",
            )
        }
        if (replacedFd != null && replacedFd !== fd) {
            try { replacedFd.close() } catch (_: Exception) {}
        }
        tunFd = fd
        hevRunning = true
        // Stage log (UAC transparency law): TUN shape is a real
        // measured fact, never fake progress. DNS is hev mapdns
        // fake-IP resolved inside the tunnel by design.
        EngineProgress.emit(
            "tun",
            "TUN stage: mtu=$relayMtu dns=mapdns(198.18.0.2) " +
                "ipv4Only=true route=0.0.0.0/0 socks=127.0.0.1:$socksPort",
        )
        killMode = KillMode.NONE
        ownPackageDisallowed = disallowOwnPackage
        tunSocksPort = socksPort
        tunDisallowOwnPackage = disallowOwnPackage
        tunUdpBlocked = udpBlocked
        tunPowThroughput = powThroughput
        tunMtu = relayMtu
        clearPause()
        TrafficLedger.record(this)
        startForegroundCompat()
        LaunchActions.refreshSurfaces(this)
    }

    /**
     * Idempotent: safe when never started, safe twice.
     * With Kill Switch on, tearing the real TUN down re-seals
     * immediately (connecting phase) instead of leaking until
     * Dart notices: Auto fallback, engine death and manual
     * disconnect all pass through here. Dart then relabels the
     * seal BLOCKING on failure/cancel/disconnect. Only revoke,
     * destroy and explicit Kill Switch off pass false.
     */
    @Synchronized
    fun stopTun(sealIfKillSwitch: Boolean = true) {
        clearPause()
        TrafficLedger.record(this)
        val wasSealed = killMode != KillMode.NONE
        killMode = KillMode.NONE
        ownPackageDisallowed = false
        if (hevRunning) {
            hevRunning = false
            if (HevSocks5Tunnel.isLoaded()) {
                runCatching { HevSocks5Tunnel.TProxyStopService() }
            }
        }
        try { tunFd?.close() } catch (_: Exception) {}
        tunFd = null
        if (sealIfKillSwitch && !wasSealed && SplitKill.killSwitch(this) &&
            prepare(this) == null
        ) {
            engageKillConnecting()
            return
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    val isTunUp: Boolean get() = tunFd != null && hevRunning

    /**
     * Pause the tunnel for [minutes]: TUN down (traffic direct),
     * engine stays alive, auto-resume at the deadline. Refuses when
     * no real tunnel is up. Kill Switch sealing is intentionally
     * overridden by an explicit user pause; the deadline and the
     * notification keep it bounded and visible.
     */
    @Synchronized
    fun pauseTun(minutes: Int): Boolean {
        if (!isTunUp || killMode != KillMode.NONE) return false
        if (hevRunning) {
            hevRunning = false
            if (HevSocks5Tunnel.isLoaded()) {
                runCatching { HevSocks5Tunnel.TProxyStopService() }
            }
        }
        try { tunFd?.close() } catch (_: Exception) {}
        tunFd = null
        isPaused = true
        val deadline = System.currentTimeMillis() +
            minutes.coerceIn(1, 24 * 60) * 60_000L
        ExtrasStore.setPauseDeadlineMs(this, deadline)
        pauseResumeTask?.let { pauseHandler.removeCallbacks(it) }
        val task = Runnable { resumeTun() }
        pauseResumeTask = task
        pauseHandler.postDelayed(task, deadline - System.currentTimeMillis())
        CrashLog.breadcrumb(this, "VPN paused for $minutes min")
        TrafficLedger.record(this)
        startForegroundCompat()
        LaunchActions.refreshSurfaces(this)
        return true
    }

    /** Resume a paused tunnel on the same engine SOCKS route. */
    @Synchronized
    fun resumeTun(): Boolean {
        if (!isPaused) return isTunUp
        val port = tunSocksPort
        val disallow = tunDisallowOwnPackage
        val udp = tunUdpBlocked
        val pow = tunPowThroughput
        val mtu = tunMtu
        isPaused = false
        ExtrasStore.setPauseDeadlineMs(this, 0L)
        pauseResumeTask?.let { pauseHandler.removeCallbacks(it) }
        pauseResumeTask = null
        if (port <= 0) {
            CrashLog.note(this, "resume failed: no engine SOCKS route kept")
            if (SplitKill.killSwitch(this)) engageKillSwitch()
            LaunchActions.refreshSurfaces(this)
            return false
        }
        return try {
            startTun(mtu, emptyList(), port, disallow, udp, pow)
            CrashLog.breadcrumb(this, "VPN resumed from pause")
            true
        } catch (e: Exception) {
            CrashLog.note(this, "resume failed: ${e.message}")
            if (SplitKill.killSwitch(this)) engageKillSwitch()
            LaunchActions.refreshSurfaces(this)
            false
        }
    }

    private fun clearPause() {
        isPaused = false
        pauseResumeTask?.let { pauseHandler.removeCallbacks(it) }
        pauseResumeTask = null
        if (ExtrasStore.pauseDeadlineMs(this) != 0L) {
            ExtrasStore.setPauseDeadlineMs(this, 0L)
        }
    }

    /**
     * Kill Switch phases. CONNECTING and BLOCKING share one sealed
     * TUN shape: every app except our own package (the engines) and
     * the user's split-selected apps is routed into a fd nobody
     * forwards, so user traffic dies instead of leaking — during
     * the Auto race as well as after a disconnect/failure/cancel.
     * The difference is only the label/notification and what the
     * UI reports; the seal is identical.
     */
    enum class KillMode { NONE, CONNECTING, BLOCKING }

    @Volatile var killMode: KillMode = KillMode.NONE
        private set

    val killSwitchBlocking: Boolean get() = killMode == KillMode.BLOCKING
    val killSwitchConnecting: Boolean get() = killMode == KillMode.CONNECTING

    /** Sealed after disconnect / engine death / failure / cancel. */
    @Synchronized
    fun engageKillSwitch() = engageKill(KillMode.BLOCKING)

    /**
     * Sealed while connecting: user apps stay blocked, only our
     * own package (scan, Direct/WARP core, Psiphon, Tor/Geph child
     * processes) and split-selected apps bypass. Called BEFORE
     * the engines start so the race never runs with user traffic
     * leaking direct (Armin, 2026-12-20).
     */
    @Synchronized
    fun engageKillConnecting() = engageKill(KillMode.CONNECTING)

    private fun engageKill(mode: KillMode) {
        if (killMode == mode && tunFd != null) { startForegroundCompat(); return }
        if (killMode != KillMode.NONE && tunFd != null && !hevRunning) {
            // Already sealed (connecting <-> blocking): same TUN,
            // just relabel. No establish gap, no leak window.
            killMode = mode
            CrashLog.breadcrumb(this, "kill switch phase -> $mode (seal kept)")
            startForegroundCompat()
            return
        }
        if (prepare(this) != null) {
            CrashLog.note(this, "kill switch could not engage: VPN consent missing")
            return
        }
        // Tear down forwarding first; the seal replaces it. The old
        // fd stays open until the sealed interface is established.
        if (hevRunning) {
            hevRunning = false
            if (HevSocks5Tunnel.isLoaded()) {
                runCatching { HevSocks5Tunnel.TProxyStopService() }
            }
        }
        val oldFd = tunFd
        val fd = establishKillTun()
        if (fd == null) {
            CrashLog.note(this, "kill switch TUN establish returned null")
            return
        }
        if (oldFd != null && oldFd !== fd) {
            try { oldFd.close() } catch (_: Exception) {}
        }
        tunFd = fd
        killMode = mode
        ownPackageDisallowed = true
        CrashLog.breadcrumb(this, "kill switch sealed TUN up phase=$mode")
        startForegroundCompat()
    }

    /**
     * The sealed TUN builder. Two root-cause fixes vs 3.0.24:
     *  - DNS servers are the UNDERLYING network's real resolvers,
     *    never the fake mapdns 198.18.0.2. The old builder
     *    advertised mapdns while our package was disallowed, so
     *    engine DNS (WARP/MASQUE endpoint + Psiphon hostnames)
     *    was sent to a fake address that bypassed the TUN and
     *    black-holed on the real network; Tor bridges are IP
     *    literals and never noticed. User apps' DNS packets still
     *    enter the sealed TUN and die there — no DNS leak.
     *  - IPv6 is routed into the seal too (::/0); the old
     *    AF_INET-only builder let IPv6 leak direct while sealed.
     */
    private fun establishKillTun(): ParcelFileDescriptor? {
        val builder = Builder()
            .setSession("TipFree Kill Switch")
            .setBlocking(false)
            .setMtu(1500)
            .addAddress(TUN_ADDRESS, 32)
            .addRoute("0.0.0.0", 0)
            .addAddress(TUN_ADDRESS_V6, 128)
            .addRoute("::", 0)
            .allowFamily(OsConstants.AF_INET)
            .allowFamily(OsConstants.AF_INET6)
        for (dns in underlyingDnsServers()) {
            runCatching { builder.addDnsServer(dns) }
        }
        runCatching { builder.addDisallowedApplication(packageName) }
        for (pkg in SplitKill.splitPackages(this)) {
            if (pkg != packageName) {
                runCatching { builder.addDisallowedApplication(pkg) }
            }
        }
        return builder.establish()
    }

    /** Real resolvers of the non-VPN network, for engine DNS. */
    private fun underlyingDnsServers(): List<String> {
        val cm = getSystemService(ConnectivityManager::class.java)
        val found = mutableListOf<String>()
        if (cm != null) {
            for (net in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(net) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
                val props = cm.getLinkProperties(net) ?: continue
                for (dns in props.dnsServers) {
                    dns.hostAddress?.let { if (it !in found) found.add(it) }
                }
                if (found.isNotEmpty()) break
            }
        }
        // Fallback only when the system reports none; engine DNS
        // must never point at the fake mapdns while sealed.
        return found.ifEmpty { listOf("1.1.1.1", "8.8.8.8") }
    }

    @Synchronized
    fun disengageKillSwitch() {
        if (killMode == KillMode.NONE) return
        killMode = KillMode.NONE
        stopTun()
    }

    /**
     * Split selection changed: rebuild the live TUN (real or
     * sealed) with the new disallowed set immediately, instead of
     * silently waiting for a reconnect the user may never do.
     * Returns true when a TUN was rebuilt or none was up.
     */
    @Synchronized
    fun rebuildTunForSplitChange(): Boolean {
        return when {
            killMode != KillMode.NONE -> {
                val mode = killMode
                val oldFd = tunFd
                val fd = establishKillTun() ?: return false
                if (oldFd != null && oldFd !== fd) {
                    try { oldFd.close() } catch (_: Exception) {}
                }
                tunFd = fd
                killMode = mode
                ownPackageDisallowed = true
                CrashLog.breadcrumb(this, "kill switch TUN rebuilt for split change")
                startForegroundCompat()
                true
            }
            isTunUp -> {
                val port = tunSocksPort
                val disallow = tunDisallowOwnPackage
                val udp = tunUdpBlocked
                val pow = tunPowThroughput
                val mtu = tunMtu
                // Force re-establish with the new split set:
                // startTun's same-route idempotence would no-op.
                if (hevRunning) {
                    hevRunning = false
                    if (HevSocks5Tunnel.isLoaded()) {
                        runCatching { HevSocks5Tunnel.TProxyStopService() }
                    }
                }
                val oldFd = tunFd
                tunFd = null
                try {
                    startTun(mtu, emptyList(), port, disallow, udp, pow)
                } catch (e: Exception) {
                    CrashLog.note(this, "split rebuild failed: ${e.message}")
                    if (SplitKill.killSwitch(this)) engageKillSwitch()
                    return false
                } finally {
                    if (oldFd != null && oldFd !== tunFd) {
                        try { oldFd.close() } catch (_: Exception) {}
                    }
                }
                CrashLog.breadcrumb(this, "TUN rebuilt for split change")
                true
            }
            else -> true
        }
    }

    // ------------------------------------------------------------------

    /**
     * Session bounds are capped (512 sessions, 64KiB buffers, 120s):
     * unlimited sessions on a slow Tor circuit piled up until Android
     * killed the process mid-work (2026-12-18). Dead sessions must
     * die fast instead of accumulating.
     * hev-socks5-tunnel yaml, same shape as the current app's
     * TorTunRelayConfig.yaml but UDP left alive (Direct's SOCKS carries
     * UDP through WARP; only Tor needed the 1 s dead-session timeout)
     * and big TCP buffers for the main tunnel.
     */
    private fun hevYaml(
        mtu: Int,
        socksPort: Int,
        udpBlocked: Boolean = false,
        powThroughput: Boolean = false,
    ): String {
        // PoW values mirror the original PowTunRelayConfig exactly:
        // 256KiB TCP buffers, 4096 sessions, 32K mapdns cache,
        // UDP-over-TCP through the SOCKS chain. The shared profile
        // (64KiB/512) was the throughput bottleneck on device.
        val cache = if (powThroughput) 32768 else 10000
        val udpMode = if (powThroughput) "tcp" else "udp"
        val connect = if (powThroughput) 2000 else 15000
        val tcpTimeout = if (powThroughput) 300000 else 120000
        val udpTimeout = when {
            udpBlocked -> 1000
            powThroughput -> 20000
            else -> 15000
        }
        val sessions = if (powThroughput) 4096 else 512
        val buffer = if (powThroughput) 262144 else 65536
        val extra = if (powThroughput)
            "          task-stack-size: 262144\n          keepalive-timeout: 180000\n"
        else ""
        return """
        tunnel:
          name: tun0
          mtu: $mtu
          ipv4: '$TUN_ADDRESS'
          icmp: 'off'
        socks5:
          port: ${socksPort.coerceIn(1024, 65_535)}
          address: '127.0.0.1'
          udp: '$udpMode'
        mapdns:
          address: '$MAP_DNS'
          port: 53
          network: '100.64.0.0'
          netmask: '255.192.0.0'
          cache-size: $cache
        misc:
          log-level: warn
          connect-timeout: $connect
          tcp-read-write-timeout: $tcpTimeout
          udp-read-write-timeout: $udpTimeout
          max-session-count: $sessions
          tcp-buffer-size: $buffer
${extra}    """.trimIndent() + "\n"
    }

    private fun startForegroundCompat() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager?.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "TipFree VPN",
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
        val notification: Notification =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(this, CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION") Notification.Builder(this)
            }
                .setContentTitle("TipFree")
                .setContentText(
                    if (isPaused) {
                        "مکث · Paused — برای ادامه بزن"
                    } else if (killSwitchConnecting) {
                        "Kill Switch: در حال اتصال؛ اینترنت بقیه برنامه‌ها بسته است"
                    } else if (killSwitchBlocking) {
                        "Kill Switch: اینترنت بسته است تا اتصال دوباره"
                    } else {
                        "VPN متصل است · VPN connected"
                    },
                )
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setOngoing(true)
                .setContentIntent(openAppIntent())
                .addAction(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    when {
                        isPaused -> "ادامه · Resume"
                        killMode != KillMode.NONE -> "خاموش‌کردن Kill Switch"
                        else -> "قطع · Disconnect"
                    },
                    when {
                        isPaused -> resumeIntent()
                        killMode != KillMode.NONE -> killOffIntent()
                        else -> disconnectIntent()
                    },
                )
                .build()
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

    private fun openAppIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this, 1, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun disconnectIntent(): PendingIntent {
        val intent = Intent(this, TipsVpnService::class.java).apply {
            action = ACTION_DISCONNECT
        }
        return PendingIntent.getService(
            this, 2, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun resumeIntent(): PendingIntent {
        val intent = Intent(this, TipsVpnService::class.java).apply {
            action = ACTION_RESUME
        }
        return PendingIntent.getService(
            this, 4, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun killOffIntent(): PendingIntent {
        val intent = Intent(this, TipsVpnService::class.java).apply {
            action = ACTION_KILL_OFF
        }
        return PendingIntent.getService(
            this, 3, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val ACTION_DISCONNECT = "ir.tipstopnetwork.app.DISCONNECT"
        const val ACTION_KILL_OFF = "ir.tipstopnetwork.app.KILL_OFF"
        const val ACTION_KILL_ENGAGE = "ir.tipstopnetwork.app.KILL_ENGAGE"
        const val ACTION_KILL_CONNECTING = "ir.tipstopnetwork.app.KILL_CONNECTING"
        const val ACTION_RESUME = "ir.tipstopnetwork.app.RESUME"
        private const val CHANNEL_ID = "tipstopnetwork_vpn"
        private const val NOTIFICATION_ID = 7270
        private const val TUN_ADDRESS = "198.18.0.1"
        private const val MAP_DNS = "198.18.0.2"
        private const val TUN_ADDRESS_V6 = "fd00:7270::1"

        /**
         * The live service instance, registered by the system-created
         * service itself. Null until startService() has run onCreate,
         * and again after onDestroy. Engines must not cache it across
         * a stop/start cycle.
         */
        @Volatile
        var instance: TipsVpnService? = null
            private set
    }
}
