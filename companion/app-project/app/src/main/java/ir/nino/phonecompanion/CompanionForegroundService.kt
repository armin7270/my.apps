package ir.nino.phonecompanion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Keeps the companion alive while it is in use (DESIGN.md) and always
 * shows a persistent notification with a Stop action. Pressing Stop sets
 * the shared "control disabled" flag — which every other component checks
 * before acting — and stops this service.
 */
class CompanionForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    /** Telegram relay (v0.2); runs only while token + chat id are saved. */
    private var relayClient: RelayClient? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        acquireWakeLock()
        ControlState.setServiceRunning(this, true)
        CompanionLog.append(this, "FG", "Foreground service started")
        relayClient = RelayClient(this)
        reconcileRelay()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            ControlState.setControlDisabled(this, true)
            CompanionLog.append(this, "FG", "Stop pressed in notification: control disabled")
            stopSelf()
            return START_NOT_STICKY
        }
        // Settings may have changed while the service was already running
        // (MainActivity re-starts the service after saving relay settings).
        reconcileRelay()
        return START_STICKY
    }

    override fun onDestroy() {
        relayClient?.stop()
        relayClient = null
        ControlState.setServiceRunning(this, false)
        releaseWakeLock()
        CompanionLog.append(this, "FG", "Foreground service stopped")
        super.onDestroy()
    }

    /** Keeps the relay's run state matched to the saved settings. */
    private fun reconcileRelay() {
        val client = relayClient ?: return
        if (ControlState.isRelayConfigured(this)) {
            client.start()
        } else {
            client.stop()
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, CompanionForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.fg_notification_title))
            .setContentText(getString(R.string.fg_notification_text))
            .setSmallIcon(R.drawable.ic_companion)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    null,
                    getString(R.string.action_stop),
                    stopIntent
                ).build()
            )
            .build()
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.fg_channel_name),
            NotificationManager.IMPORTANCE_LOW
        )
        manager.createNotificationChannel(channel)
    }

    private fun acquireWakeLock() {
        try {
            val power = getSystemService(PowerManager::class.java) ?: return
            wakeLock = power.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "NinoCompanion::ControlWakeLock"
            )
            wakeLock?.acquire(WAKELOCK_TIMEOUT_MS)
        } catch (e: Exception) {
            CompanionLog.append(this, "FG", "WakeLock failed: " + e.message)
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (e: Exception) {
            // Nothing useful to do while shutting down.
        }
        wakeLock = null
    }

    companion object {
        const val ACTION_STOP = "ir.nino.phonecompanion.action.STOP"
        private const val CHANNEL_ID = "companion_running"
        private const val NOTIFICATION_ID = 1001
        private const val WAKELOCK_TIMEOUT_MS = 60L * 60L * 1000L
    }
}
