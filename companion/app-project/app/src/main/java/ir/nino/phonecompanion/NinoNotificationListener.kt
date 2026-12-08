package ir.nino.phonecompanion

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Mirrors notifications into the on-device activity log (DESIGN.md) so a
 * future messaging flow can start from a notification. Notifications from
 * blocked (banking/payment) packages are skipped entirely — their content
 * is never logged.
 */
class NinoNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        CompanionLog.append(this, "NOTIF", "Notification listener connected")
    }

    override fun onListenerDisconnected() {
        CompanionLog.append(this, "NOTIF", "Notification listener disconnected")
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (!ControlState.isControlEnabled(this)) return

        val pkg = sbn.packageName ?: return
        if (Blocklist.isBlocked(pkg)) return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            ?: ""
        if (title.isEmpty() && text.isEmpty()) return

        CompanionLog.append(
            this, "NOTIF",
            pkg + " — " + title + if (text.isNotEmpty()) ": " + text else ""
        )
    }
}
