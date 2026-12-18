package ir.tipstopnetwork.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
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

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Foreground immediately: Android kills background VPN services
        // that do not promote themselves promptly.
        startForegroundCompat()
        return START_STICKY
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
        if (tunFd != null && hevRunning) return // already up; idempotent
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
            .setSession("TipsTopNetwork")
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
        startForegroundCompat()
    }

    /** Idempotent: safe when never started, safe twice. */
    @Synchronized
    fun stopTun() {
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
                    "TipsTopNetwork",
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
                .setContentTitle("TipsTopNetwork")
                .setContentText("VPN tunnel active")
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setOngoing(true)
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

    companion object {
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
