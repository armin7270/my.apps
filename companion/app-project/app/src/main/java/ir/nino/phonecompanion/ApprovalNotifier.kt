package ir.nino.phonecompanion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * Posts the high-priority approval notification that ends every WhatsApp
 * flow run (DESIGN.md: nothing is sent without Armin's go-ahead). The
 * title is the contact name, the body is the exact message text, and the
 * two actions — Send and Discard — are broadcast PendingIntents handled by
 * [CommandActionReceiver]. The flow itself never clicks Send.
 */
object ApprovalNotifier {

    const val NOTIFICATION_ID = 1002
    private const val CHANNEL_ID = "companion_approval"
    private const val REQUEST_SEND = 10
    private const val REQUEST_DISCARD = 11

    fun show(context: Context, contact: String, message: String) {
        val manager =
            context.getSystemService(NotificationManager::class.java) ?: return
        createChannel(context, manager)

        val sendIntent = PendingIntent.getBroadcast(
            context,
            REQUEST_SEND,
            Intent(context, CommandActionReceiver::class.java)
                .setAction(CommandActionReceiver.ACTION_APPROVE_SEND),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val discardIntent = PendingIntent.getBroadcast(
            context,
            REQUEST_DISCARD,
            Intent(context, CommandActionReceiver::class.java)
                .setAction(CommandActionReceiver.ACTION_APPROVE_DISCARD),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val openIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = Notification.Builder(context, CHANNEL_ID)
            .setContentTitle(contact)
            .setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText(message))
            .setSmallIcon(R.drawable.ic_companion)
            .setContentIntent(openIntent)
            .setAutoCancel(false)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_CALL)
            .setPriority(Notification.PRIORITY_HIGH)
            .addAction(
                Notification.Action.Builder(
                    null,
                    context.getString(R.string.action_send),
                    sendIntent
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    null,
                    context.getString(R.string.action_discard),
                    discardIntent
                ).build()
            )
            .build()
        manager.notify(NOTIFICATION_ID, notification)
        CompanionLog.append(context, "WA", "Approval notification posted for: " + contact)
    }

    fun cancel(context: Context) {
        val manager =
            context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(NOTIFICATION_ID)
    }

    private fun createChannel(context: Context, manager: NotificationManager) {
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.approval_channel_name),
            NotificationManager.IMPORTANCE_HIGH
        )
        manager.createNotificationChannel(channel)
    }
}
