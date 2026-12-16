package ir.tipstopnetwork.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * TUN owner for the redesign. Skeleton only: it can establish the TUN
 * interface (mtu/dns/address/routes) and stop idempotently, but it does
 * NOT forward packets yet — forwarding plugs into the winning engine's
 * route (see below) and must never be faked.
 *
 * Lifecycle contract:
 *  - Consent first: Dart/native must call VpnService.prepare() and get
 *    RESULT_OK before startTun; without consent establish() returns null
 *    and startTun fails honestly with PERMISSION_DENIED.
 *  - startTun is only called by the orchestrator AFTER scan, start,
 *    real-traffic probe and exit-country proof all passed. This service
 *    never decides "connected".
 *  - stop() is idempotent: closing an already-closed TUN is a no-op.
 *  - onRevoke() (user/system revoked the VPN) tears everything down and
 *    the engine must be stopped by the handler/orchestrator.
 *
 * WHERE PACKET FORWARDING PLUGS IN (per winning engine):
 *  - Direct (MASQUE/WARP) / Xray / Panel / SSH: hand the TUN fd to the
 *    core's tun2socks-style inbound, or run the packet loop below and
 *    forward into the engine's local SOCKS. Engine sockets MUST call
 *    protect(socket) so core traffic bypasses the TUN (no loop).
 *  - PoW (Psiphon) / Tor+WebTunnel / Geph: same packet loop into the
 *    engine's local SOCKS; protect() every upstream socket.
 * Until one of those is wired, [startTun] throws NOT_IMPLEMENTED after
 * establishing nothing — see the guard at the end of startTun().
 */
class TipsVpnService : VpnService() {

    private var tunFd: ParcelFileDescriptor? = null
    private var tunIn: FileInputStream? = null
    private var tunOut: FileOutputStream? = null

    @Volatile
    private var forwardingWired: Boolean = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Foreground immediately: Android kills background VPN services
        // that do not promote themselves promptly.
        startForegroundCompat()
        return START_STICKY
    }

    override fun onRevoke() {
        stopTun()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopTun()
        super.onDestroy()
    }

    /**
     * Establish the TUN. Throws [EngineException] with a stable code:
     * PERMISSION_DENIED (no consent / establish returned null),
     * TUN_FAILED (builder rejected parameters), NOT_IMPLEMENTED
     * (forwarding to an engine route is not wired yet).
     */
    @Synchronized
    fun startTun(mtu: Int, dns: List<String>) {
        if (tunFd != null) return // already up; startTun is idempotent too
        if (prepare(this) != null) {
            throw EngineException(
                "PERMISSION_DENIED",
                "VPN consent not granted (VpnService.prepare() != null)",
            )
        }
        val builder = Builder()
            .setSession("TipsTopNetwork")
            .setMtu(mtu)
            .addAddress(TUN_ADDRESS, 32)
            .addRoute("0.0.0.0", 0)
            .addRoute("::", 0)
        dns.forEach { builder.addDnsServer(it) }
        // TODO(engine-wiring): exclude this app's own package only if the
        // core cannot protect() its sockets; protect() is preferred.
        // builder.addDisallowedApplication(packageName)

        if (!forwardingWired) {
            // Honest skeleton behaviour: do not establish a black-hole TUN
            // that swallows the user's traffic with nowhere to forward it.
            throw EngineException(
                "NOT_IMPLEMENTED",
                "TUN forwarding to an engine route is not wired yet",
            )
        }

        val fd = builder.establish()
            ?: throw EngineException(
                "PERMISSION_DENIED",
                "VpnService.Builder.establish() returned null",
            )
        tunFd = fd
        tunIn = FileInputStream(fd.fileDescriptor)
        tunOut = FileOutputStream(fd.fileDescriptor)
        startForegroundCompat()
        // TODO(engine-wiring): start the packet loop / hand fd to core.
    }

    /** Idempotent: safe when never started, safe twice. */
    @Synchronized
    fun stopTun() {
        try { tunIn?.close() } catch (_: Exception) {}
        try { tunOut?.close() } catch (_: Exception) {}
        try { tunFd?.close() } catch (_: Exception) {}
        tunIn = null
        tunOut = null
        tunFd = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    val isTunUp: Boolean get() = tunFd != null

    // ------------------------------------------------------------------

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
        private const val TUN_ADDRESS = "10.10.10.2"
    }
}
