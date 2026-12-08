package ir.nino.phonecompanion

import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * The v0.2 decisive test flow (DESIGN.md): open WhatsApp, find a named
 * contact through Search, open the conversation, type a message — and
 * STOP before sending. Sending only ever happens through the approval
 * notification (see [ApprovalNotifier] and [CommandActionReceiver]).
 *
 * The flow runs on its own background thread because every step polls the
 * active window with timeouts. One flow at a time: [start] refuses while
 * another run is in progress or awaiting approval.
 *
 * Every step starts with the service's full logged guard (STOP flag ->
 * blocklist -> secure window, in that order). Inside the polling waits a
 * quiet version of the same guard runs each cycle; any trip aborts the
 * flow with the reason logged, and nothing already typed is cleared.
 */
object WhatsAppFlow {

    const val WHATSAPP_PACKAGE = "com.whatsapp"

    enum class State {
        IDLE,
        LAUNCHING,
        SEARCHING,
        OPENING_CHAT,
        TYPING,
        AWAITING_APPROVAL,
        DONE_SENT,
        DONE_DISCARDED,
        FAILED
    }

    /** Progress reports for whoever started the flow (the Telegram relay). */
    interface Listener {
        /** The message text is about to be typed into the chat field. */
        fun onTyping()

        /** Text is typed; the flow is parked until the on-phone approval. */
        fun onAwaitingApproval(contact: String, message: String)

        /** Terminal report: sent, discarded, or failed with a reason. */
        fun onFinished(result: String)
    }

    @Volatile
    var state: State = State.IDLE
        private set

    @Volatile
    private var listener: Listener? = null

    private class FlowAbort(reason: String) : Exception(reason)

    /**
     * Starts the flow. Returns false (and logs) when the accessibility
     * service is not connected or another flow is already active.
     */
    fun start(
        service: NinoAccessibilityService?,
        contact: String,
        message: String,
        flowListener: Listener?
    ): Boolean {
        if (service == null) {
            // No context to log through reliably here; callers log too.
            return false
        }
        if (state == State.LAUNCHING || state == State.SEARCHING ||
            state == State.OPENING_CHAT || state == State.TYPING ||
            state == State.AWAITING_APPROVAL
        ) {
            CompanionLog.append(
                service, "WA",
                "Flow start refused: another flow is active (state=" + state + ")"
            )
            return false
        }
        listener = flowListener
        val thread = Thread {
            runFlow(service, contact, message)
        }
        thread.name = "WhatsAppFlow"
        thread.isDaemon = true
        thread.start()
        return true
    }

    /**
     * Called by the accessibility service after an approval-notification
     * action has been carried out. [sent] is true only when the message
     * was actually sent; a discard and a failed send both end the flow
     * without sending.
     */
    fun onApprovalOutcome(sent: Boolean, discarded: Boolean, detail: String) {
        if (state != State.AWAITING_APPROVAL) {
            return
        }
        val result: String
        if (sent) {
            state = State.DONE_SENT
            result = "sent ✅"
        } else if (discarded) {
            state = State.DONE_DISCARDED
            result = "discarded"
        } else {
            state = State.FAILED
            result = "failed: " + detail
        }
        val active = listener
        listener = null
        active?.onFinished(result)
    }

    private fun runFlow(service: NinoAccessibilityService, contact: String, message: String) {
        try {
            CompanionLog.append(service, "WA", "Flow started for contact: " + contact)

            // -- Step a: launch WhatsApp --------------------------------
            setState(service, State.LAUNCHING)
            if (!service.guardAction("launch WhatsApp")) {
                throw FlowAbort("guard refused launch")
            }
            val launchIntent =
                service.packageManager.getLaunchIntentForPackage(WHATSAPP_PACKAGE)
                    ?: throw FlowAbort("WhatsApp is not installed")
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            service.startActivity(launchIntent)
            waitForNode(service, LAUNCH_TIMEOUT_MS, "WhatsApp window") { root ->
                if (root.packageName?.toString() == WHATSAPP_PACKAGE) root else null
            }

            // -- Step b: open Search and find the search field ----------
            setState(service, State.SEARCHING)
            if (!service.guardAction("open search")) {
                throw FlowAbort("guard refused search")
            }
            var searchField = waitForNodeOrNull(service, FIELD_PROBE_MS) { root ->
                NodeSearch.findEditable(root)
            }
            if (searchField == null) {
                val searchButton = waitForNode(service, SEARCH_TIMEOUT_MS, "Search control") { root ->
                    NodeSearch.findByContentDescription(root, "Search")
                }
                if (!NodeSearch.click(searchButton)) {
                    throw FlowAbort("Search control was not clickable")
                }
                CompanionLog.append(service, "WA", "Search control clicked")
                searchField = waitForNode(service, SEARCH_TIMEOUT_MS, "search field") { root ->
                    NodeSearch.findEditable(root)
                }
            }
            if (!service.guardAction("type contact name")) {
                throw FlowAbort("guard refused typing the contact name")
            }
            if (!NodeSearch.setText(searchField, contact)) {
                throw FlowAbort("could not type the contact name into Search")
            }
            CompanionLog.append(service, "WA", "Contact name typed into Search")

            // -- Step c: open the matching conversation -----------------
            setState(service, State.OPENING_CHAT)
            val row = waitForNode(service, RESULTS_TIMEOUT_MS, "conversation row") { root ->
                findConversationRow(root, contact)
            }
            if (!service.guardAction("open conversation")) {
                throw FlowAbort("guard refused opening the conversation")
            }
            if (!NodeSearch.click(row)) {
                throw FlowAbort("conversation row was not clickable")
            }
            CompanionLog.append(service, "WA", "Conversation opened for: " + contact)

            // -- Step d: type the message -------------------------------
            setState(service, State.TYPING)
            val messageField = waitForNode(service, CHAT_TIMEOUT_MS, "message field") { root ->
                NodeSearch.findEditable(root)
            }
            if (!service.guardAction("type message")) {
                throw FlowAbort("guard refused typing the message")
            }
            listener?.onTyping()
            if (!NodeSearch.setText(messageField, message)) {
                throw FlowAbort("could not type the message")
            }
            CompanionLog.append(service, "WA", "Message typed; NOT sending — approval required")

            // -- Step e: STOP and wait for the on-phone approval --------
            setState(service, State.AWAITING_APPROVAL)
            ApprovalNotifier.show(service, contact, message)
            listener?.onAwaitingApproval(contact, message)
        } catch (abort: FlowAbort) {
            CompanionLog.append(service, "WA", "Flow aborted: " + abort.message)
            state = State.FAILED
            val active = listener
            listener = null
            active?.onFinished("failed: " + abort.message)
        } catch (e: Exception) {
            CompanionLog.append(service, "WA", "Flow crashed: " + e.message)
            state = State.FAILED
            val active = listener
            listener = null
            active?.onFinished("failed: " + e.message)
        }
    }

    /**
     * Finds the search-result row for [contact]: a visible, non-editable
     * node whose text (or content description) contains the contact name.
     * The search field itself is editable, so it never matches.
     */
    private fun findConversationRow(
        root: AccessibilityNodeInfo,
        contact: String
    ): AccessibilityNodeInfo? {
        val byText = NodeSearch.findFirst(root) { node ->
            !node.isEditable && node.isVisibleToUser &&
                node.text?.toString()?.contains(contact, ignoreCase = true) == true
        }
        if (byText != null) return byText
        return NodeSearch.findFirst(root) { node ->
            !node.isEditable && node.isVisibleToUser &&
                node.contentDescription?.toString()
                    ?.contains(contact, ignoreCase = true) == true
        }
    }

    /**
     * Polls the active WhatsApp window until [finder] returns a node or
     * the timeout expires. Each cycle re-checks the quiet guards (STOP
     * flag, blocklist, secure window) and the WhatsApp package; any guard
     * trip aborts via [FlowAbort].
     */
    private fun waitForNode(
        service: NinoAccessibilityService,
        timeoutMs: Long,
        what: String,
        finder: (AccessibilityNodeInfo) -> AccessibilityNodeInfo?
    ): AccessibilityNodeInfo {
        return waitForNodeOrNull(service, timeoutMs, finder)
            ?: throw FlowAbort("timed out waiting for " + what)
    }

    private fun waitForNodeOrNull(
        service: NinoAccessibilityService,
        timeoutMs: Long,
        finder: (AccessibilityNodeInfo) -> AccessibilityNodeInfo?
    ): AccessibilityNodeInfo? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!ControlState.isControlEnabled(service)) {
                throw FlowAbort("control disabled (STOP) while waiting")
            }
            val root = service.activeRoot()
            if (root != null) {
                if (Blocklist.isBlocked(root.packageName)) {
                    throw FlowAbort("blocked package in front: " + root.packageName)
                }
                if (root.packageName?.toString() == WHATSAPP_PACKAGE) {
                    // The secure-window check applies only inside WhatsApp
                    // itself (it exists to catch WhatsApp's app-lock PIN
                    // screen). Other windows seen while waiting — the
                    // launcher, System UI, the keyboard, and our own app —
                    // are neutral and must never abort the wait (v0.2.2).
                    if (service.looksSecureQuiet(root)) {
                        throw FlowAbort("secure window (password field) in front")
                    }
                    val found = finder(root)
                    if (found != null) return found
                }
            }
            try {
                Thread.sleep(POLL_INTERVAL_MS)
            } catch (e: InterruptedException) {
                throw FlowAbort("flow thread interrupted")
            }
        }
        return null
    }

    private fun setState(service: NinoAccessibilityService, newState: State) {
        state = newState
        CompanionLog.append(service, "WA", "State: " + newState)
    }

    private const val POLL_INTERVAL_MS = 300L
    private const val LAUNCH_TIMEOUT_MS = 10_000L
    private const val SEARCH_TIMEOUT_MS = 8_000L
    private const val FIELD_PROBE_MS = 3_000L
    private const val RESULTS_TIMEOUT_MS = 6_000L
    private const val CHAT_TIMEOUT_MS = 8_000L
}
