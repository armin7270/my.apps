package ir.tipstopnetwork.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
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
    @Volatile private var tunSocksPort = -1
    @Volatile private var tunDisallowOwnPackage = false
    @Volatile private var tunUdpBlocked = false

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
        stopTun()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopTun()
        if (instance === this) instance = null
        super.onDestroy()
    }

    /**
     * Socket protection for the native core. The exact name/signature
     * protectSocket(I)Z is looked up by libdirect_jni.so
     * (core/direct/android/jni.cpp) at attach time — renaming it breaks
     * Direct silently (core sockets would loop into the TUN). Keep it.
     */
    fun protectSocket(fd: Int): Boolean = protect(fd)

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
    ) {
        if (tunFd != null && hevRunning) {
            // Idempotent ONLY for the same route: a stale TUN from a
            // previous engine must never silently keep forwarding
            // to the old SOCKS port (Auto fallback rebuilds here).
            if (tunSocksPort == socksPort &&
                tunDisallowOwnPackage == disallowOwnPackage &&
                tunUdpBlocked == udpBlocked
            ) return
            stopTun()
        }
        if (killSwitchBlocking) {
            // Reconnect: block TUN is replaced by the real tunnel.
            killSwitchBlocking = false
            try { tunFd?.close() } catch (_: Exception) {}
            tunFd = null
        }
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
        val relayMtu = mtu.coerceIn(1280, 1500)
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
        // Split tunneling: user-selected apps stay out of the TUN.
        for (pkg in SplitKill.splitPackages(this)) {
            if (pkg != packageName) {
                runCatching { builder.addDisallowedApplication(pkg) }
            }
        }

        val configFile = File(filesDir, "hev-direct.yaml")
        try {
            configFile.writeText(hevYaml(relayMtu, socksPort, udpBlocked))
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
            throw EngineException(
                "TUN_FAILED",
                "hev-socks5-tunnel failed to forward TUN to SOCKS 127.0.0.1:$socksPort: ${e.message}",
            )
        }
        tunFd = fd
        hevRunning = true
        tunSocksPort = socksPort
        tunDisallowOwnPackage = disallowOwnPackage
        tunUdpBlocked = udpBlocked
        startForegroundCompat()
    }

    /** Idempotent: safe when never started, safe twice. */
    @Synchronized
    fun stopTun() {
        killSwitchBlocking = false
        if (hevRunning) {
            hevRunning = false
            if (HevSocks5Tunnel.isLoaded()) {
                runCatching { HevSocks5Tunnel.TProxyStopService() }
            }
        }
        try { tunFd?.close() } catch (_: Exception) {}
        tunFd = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    val isTunUp: Boolean get() = tunFd != null && hevRunning

    @Volatile var killSwitchBlocking: Boolean = false
        private set

    /**
     * Blocking TUN: routes everything into a fd nobody forwards, so
     * traffic dies instead of leaking direct. Split-selected apps and
     * our own package stay out (app must reconnect; split preserved).
     */
    @Synchronized
    fun engageKillSwitch() {
        if (killSwitchBlocking) { startForegroundCompat(); return }
        if (prepare(this) != null) {
            CrashLog.note(this, "kill switch could not engage: VPN consent missing")
            return
        }
        // Tear down forwarding first; the block replaces it.
        if (hevRunning) {
            hevRunning = false
            if (HevSocks5Tunnel.isLoaded()) {
                runCatching { HevSocks5Tunnel.TProxyStopService() }
            }
        }
        try { tunFd?.close() } catch (_: Exception) {}
        tunFd = null
        val builder = Builder()
            .setSession("TipFree Kill Switch")
            .setBlocking(false)
            .setMtu(1500)
            .addAddress(TUN_ADDRESS, 32)
            .addRoute("0.0.0.0", 0)
            .addDnsServer(MAP_DNS)
            .allowFamily(OsConstants.AF_INET)
        runCatching { builder.addDisallowedApplication(packageName) }
        for (pkg in SplitKill.splitPackages(this)) {
            if (pkg != packageName) {
                runCatching { builder.addDisallowedApplication(pkg) }
            }
        }
        val fd = builder.establish()
        if (fd == null) {
            CrashLog.note(this, "kill switch TUN establish returned null")
            return
        }
        tunFd = fd
        killSwitchBlocking = true
        CrashLog.breadcrumb(this, "kill switch blocking TUN up")
        startForegroundCompat()
    }

    @Synchronized
    fun disengageKillSwitch() {
        if (!killSwitchBlocking) return
        killSwitchBlocking = false
        stopTun()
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
    private fun hevYaml(mtu: Int, socksPort: Int, udpBlocked: Boolean = false): String = """
        tunnel:
          name: tun0
          mtu: $mtu
          ipv4: '$TUN_ADDRESS'
          icmp: 'off'
        socks5:
          port: ${socksPort.coerceIn(1024, 65_535)}
          address: '127.0.0.1'
          udp: 'udp'
        mapdns:
          address: '$MAP_DNS'
          port: 53
          network: '100.64.0.0'
          netmask: '255.192.0.0'
          cache-size: 10000
        misc:
          log-level: warn
          connect-timeout: 15000
          tcp-read-write-timeout: 120000
          udp-read-write-timeout: ${if (udpBlocked) 1000 else 15000}
          max-session-count: 512
          tcp-buffer-size: 65536
    """.trimIndent() + "\n"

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
                    if (killSwitchBlocking) {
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
                    if (killSwitchBlocking) {
                        "خاموش‌کردن Kill Switch"
                    } else {
                        "قطع · Disconnect"
                    },
                    if (killSwitchBlocking) killOffIntent() else disconnectIntent(),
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
        private const val CHANNEL_ID = "tipstopnetwork_vpn"
        private const val NOTIFICATION_ID = 7270
        private const val TUN_ADDRESS = "198.18.0.1"
        private const val MAP_DNS = "198.18.0.2"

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
