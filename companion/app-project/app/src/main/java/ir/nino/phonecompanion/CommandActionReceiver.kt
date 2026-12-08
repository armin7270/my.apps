package ir.nino.phonecompanion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Handles the Send / Discard actions of the approval notification posted
 * by [ApprovalNotifier]. Registered in the manifest, not exported — only
 * this app's own PendingIntents can reach it. The actual work happens in
 * [NinoAccessibilityService.approveSend] / [NinoAccessibilityService.approveDiscard],
 * which re-run the full guard chain before touching WhatsApp.
 */
class CommandActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val service = NinoAccessibilityService.activeInstance
        when (intent?.action) {
            ACTION_APPROVE_SEND -> {
                if (service == null) {
                    CompanionLog.append(
                        context, "WA",
                        "Approval Send tapped but accessibility service is not connected"
                    )
                    ApprovalNotifier.cancel(context)
                    WhatsAppFlow.onApprovalOutcome(
                        sent = false, discarded = false,
                        detail = "accessibility service not connected"
                    )
                    return
                }
                service.approveSend()
            }
            ACTION_APPROVE_DISCARD -> {
                if (service == null) {
                    CompanionLog.append(
                        context, "WA",
                        "Approval Discard tapped but accessibility service is not connected"
                    )
                    ApprovalNotifier.cancel(context)
                    WhatsAppFlow.onApprovalOutcome(
                        sent = false, discarded = true, detail = "service not connected"
                    )
                    return
                }
                service.approveDiscard()
            }
        }
    }

    companion object {
        const val ACTION_APPROVE_SEND = "ir.nino.phonecompanion.action.APPROVE_SEND"
        const val ACTION_APPROVE_DISCARD = "ir.nino.phonecompanion.action.APPROVE_DISCARD"
    }
}
