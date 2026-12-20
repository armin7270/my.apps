package ir.tipstopnetwork.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.RemoteViews

/**
 * System surfaces for the 3.0.25 extras: Quick Settings tile,
 * home-screen widget and boot auto-connect. All three read the
 * same native truth (ConnectionState + live TUN) and act through
 * MainActivity's launch actions, because the connect orchestration
 * (engine race, proofs) lives in Dart — a tile/widget/boot path
 * must never invent a second, weaker connect.
 */
object LaunchActions {
    const val ACTION_CONNECT = "ir.tipstopnetwork.app.LAUNCH_CONNECT"
    const val ACTION_TOGGLE = "ir.tipstopnetwork.app.LAUNCH_TOGGLE"

    fun openAppIntent(context: Context, action: String? = null): Intent =
        Intent(context, MainActivity::class.java).apply {
            if (action != null) this.action = action
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
        }

    fun isConnected(context: Context): Boolean =
        ConnectionState.snapshot(context)["connected"] == true

    fun isPaused(context: Context): Boolean =
        TipsVpnService.instance?.isPaused == true

    /** Refresh tile + widget after any state change. */
    fun refreshSurfaces(context: Context) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                TileService.requestListeningState(
                    context,
                    ComponentName(context, TipFreeTileService::class.java),
                )
            }
        }
        runCatching { TipFreeWidgetProvider.updateAll(context) }
    }
}

/** Quick Settings tile: one tap toggles the VPN. */
class TipFreeTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        val connected = LaunchActions.isConnected(this)
        if (connected) {
            // Disconnect needs no UI: stop engines + TUN natively,
            // Kill Switch sealing follows the normal service path.
            Thread {
                EngineRegistry.stopAll()
                ConnectionState.markDisconnected(this)
                if (SplitKill.killSwitch(this)) {
                    TipsVpnService.instance?.engageKillSwitch()
                } else {
                    TipsVpnService.instance?.stopTun()
                }
                LaunchActions.refreshSurfaces(this)
            }.start()
            updateTile(forceOff = true)
        } else {
            // Connect runs the full Dart orchestration in the app.
            val intent = LaunchActions.openAppIntent(
                this, LaunchActions.ACTION_CONNECT,
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pending = PendingIntent.getActivity(
                    this, 7273, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        PendingIntent.FLAG_IMMUTABLE,
                )
                startActivityAndCollapse(pending)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        }
    }

    private fun updateTile(forceOff: Boolean = false) {
        val tile = qsTile ?: return
        val connected = !forceOff && LaunchActions.isConnected(this)
        val paused = LaunchActions.isPaused(this)
        tile.state = when {
            connected -> Tile.STATE_ACTIVE
            paused -> Tile.STATE_INACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.label = "TipFree"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                connected -> "متصل · Connected"
                paused -> "مکث · Paused"
                else -> "قطع · Off"
            }
        }
        tile.icon = Icon.createWithResource(
            this, android.R.drawable.stat_sys_warning,
        )
        tile.updateTile()
    }
}

/** Home-screen widget: state + one-tap toggle. */
class TipFreeWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        manager: AppWidgetManager,
        ids: IntArray,
    ) {
        for (id in ids) updateOne(context, manager, id)
    }

    companion object {
        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(
                ComponentName(context, TipFreeWidgetProvider::class.java),
            )
            for (id in ids) updateOne(context, manager, id)
        }

        private fun updateOne(
            context: Context,
            manager: AppWidgetManager,
            id: Int,
        ) {
            val views = RemoteViews(context.packageName, R.layout.widget_tipfree)
            val connected = LaunchActions.isConnected(context)
            val paused = LaunchActions.isPaused(context)
            val snapshot = ConnectionState.snapshot(context)
            views.setTextViewText(
                R.id.widget_status,
                when {
                    connected -> "متصل · ${snapshot["exitCountry"] ?: ""} " +
                        "${snapshot["exitIp"] ?: ""}".trim()
                    paused -> "مکث · Paused"
                    else -> "قطع · Disconnected"
                },
            )
            views.setTextViewText(
                R.id.widget_action,
                if (connected) "قطع · Disconnect" else "اتصال · Connect",
            )
            val intent = LaunchActions.openAppIntent(
                context, LaunchActions.ACTION_TOGGLE,
            )
            val pending = PendingIntent.getActivity(
                context, 7274, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or
                    PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_root, pending)
            manager.updateAppWidget(id, views)
        }
    }
}

/**
 * Boot auto-connect (اتصال خودکار بوت). Android 10+ forbids
 * background activity starts, so the receiver (a) tries the launch
 * — it succeeds on OEMs that allow autostart (MIUI with the
 * Autostart permission) — and (b) always posts a high-priority
 * notification whose tap runs the real connect. It never claims
 * "connected" by itself.
 */
class BootConnectReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return
        if (!ExtrasStore.bootConnect(context)) return
        CrashLog.breadcrumb(context, "boot auto-connect triggered ($action)")
        // VPN consent must already exist; without it only the
        // notification path can work (consent needs the user).
        val consentReady = VpnService.prepare(context) == null
        if (consentReady) {
            runCatching {
                context.startActivity(
                    LaunchActions.openAppIntent(
                        context, LaunchActions.ACTION_CONNECT,
                    ),
                )
            }
        }
        postConnectNotification(context)
    }

    private fun postConnectNotification(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
            ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    "tipstopnetwork_boot",
                    "TipFree auto-connect",
                    NotificationManager.IMPORTANCE_HIGH,
                ),
            )
        }
        val pending = PendingIntent.getActivity(
            context, 7275,
            LaunchActions.openAppIntent(context, LaunchActions.ACTION_CONNECT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification: Notification =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(context, "tipstopnetwork_boot")
            } else {
                @Suppress("DEPRECATION") Notification.Builder(context)
            }
                .setContentTitle("TipFree")
                .setContentText(
                    "اتصال خودکار آماده است؛ برای وصل‌شدن بزن · " +
                        "Tap to connect",
                )
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build()
        runCatching { manager.notify(7275, notification) }
    }
}
