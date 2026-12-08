package ir.nino.phonecompanion

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Core of the companion (DESIGN.md): observes window events and logs them,
 * and carries INTERNAL helper methods to read the active window as text and
 * to tap / swipe / type. In v0.1 nothing outside the app can call these
 * helpers — there is deliberately no network and no external trigger yet;
 * they exist so the on-device test round can exercise them from a debugger
 * or a future, separately-approved command channel.
 *
 * Hard blocks (DESIGN.md), checked before any read or action:
 *  - control disabled via the STOP flag,
 *  - active package on [Blocklist] (banking / payment apps),
 *  - secure content: password fields in the tree (see [looksSecure]).
 */
class NinoAccessibilityService : AccessibilityService() {

    private var lastContentLogMs: Long = 0

    override fun onServiceConnected() {
        super.onServiceConnected()
        CompanionLog.append(this, "A11Y", "Accessibility service connected")
    }

    override fun onInterrupt() {
        CompanionLog.append(this, "A11Y", "Accessibility service interrupted")
    }

    override fun onDestroy() {
        CompanionLog.append(this, "A11Y", "Accessibility service destroyed")
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (!ControlState.isControlEnabled(this)) return

        val pkg = event.packageName?.toString() ?: return
        if (Blocklist.isBlocked(pkg)) {
            // Never log content from a blocked app; note the refusal only
            // on window changes, not on every content tick.
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                CompanionLog.append(this, "A11Y", "Skipped blocked package: " + pkg)
            }
            return
        }

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val title = event.text?.joinToString(separator = " ") ?: ""
                CompanionLog.append(
                    this, "A11Y",
                    "Window: " + pkg + if (title.isNotEmpty()) " — " + title else ""
                )
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                // Content changes fire constantly; throttle the log.
                val now = System.currentTimeMillis()
                if (now - lastContentLogMs >= CONTENT_LOG_INTERVAL_MS) {
                    lastContentLogMs = now
                    CompanionLog.append(this, "A11Y", "Content changed: " + pkg)
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Internal helpers — no external caller in v0.1.
    // ------------------------------------------------------------------

    /**
     * Returns the active window's visible text (node text + content
     * descriptions), or an empty string when control is disabled, the
     * window is blocked/secure, or there is no active window.
     */
    internal fun readActiveWindowText(): String {
        if (!guardActiveWindow("read")) return ""
        val root = rootInActiveWindow ?: return ""
        val out = StringBuilder()
        collectText(root, out, 0)
        return out.toString().trim()
    }

    /** Taps at absolute screen coordinates. Internal only. */
    internal fun tap(x: Float, y: Float): Boolean {
        if (!guardActiveWindow("tap")) return false
        val path = Path()
        path.moveTo(x, y)
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, TAP_DURATION_MS))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    /** Swipes between two points over [durationMs]. Internal only. */
    internal fun swipe(
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        durationMs: Long = SWIPE_DURATION_MS
    ): Boolean {
        if (!guardActiveWindow("swipe")) return false
        val path = Path()
        path.moveTo(fromX, fromY)
        path.lineTo(toX, toY)
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    /**
     * Types [text] into the currently input-focused editable node using
     * ACTION_SET_TEXT. Internal only. Returns false when no editable node
     * is focused.
     */
    internal fun typeIntoFocusedField(text: String): Boolean {
        if (!guardActiveWindow("type")) return false
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val target = if (focused != null && focused.isEditable) {
            focused
        } else {
            findFirstEditable(root)
        } ?: return false
        // Never type into a password field.
        if (target.isPassword) {
            CompanionLog.append(this, "A11Y", "Refused type: password field")
            return false
        }
        val args = Bundle()
        args.putCharSequence(
            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
            text
        )
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    // ------------------------------------------------------------------
    // Guards and tree walking
    // ------------------------------------------------------------------

    /**
     * Shared refusal check for every helper. Logs the refusal reason and
     * returns false when the action must not happen.
     */
    private fun guardActiveWindow(action: String): Boolean {
        if (!ControlState.isControlEnabled(this)) {
            CompanionLog.append(this, "A11Y", "Refused " + action + ": control disabled (STOP)")
            return false
        }
        val root = rootInActiveWindow
        val pkg = root?.packageName?.toString()
        if (pkg != null && Blocklist.isBlocked(pkg)) {
            CompanionLog.append(this, "A11Y", "Refused " + action + ": blocked package " + pkg)
            return false
        }
        if (root != null && looksSecure(root)) {
            CompanionLog.append(this, "A11Y", "Refused " + action + ": secure window (FLAG_SECURE / password field)")
            return false
        }
        return true
    }

    /**
     * Best-effort secure-window detection. The Accessibility API does not
     * expose WindowManager's FLAG_SECURE directly; windows protected by it
     * expose password fields and refuse content capture, so a password node
     * in the active tree is treated as a secure window. A screenshot-based
     * check (takeScreenshot fails on FLAG_SECURE windows) is a planned
     * strengthening and is still a stub in v0.1.
     */
    private fun looksSecure(root: AccessibilityNodeInfo): Boolean {
        if (root.isPassword) return true
        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            if (looksSecure(child)) return true
        }
        return false
    }

    private fun collectText(node: AccessibilityNodeInfo, out: StringBuilder, depth: Int) {
        if (out.length >= MAX_TEXT_CHARS || depth > MAX_DEPTH) return
        val text = node.text?.toString()
        val desc = node.contentDescription?.toString()
        val piece = when {
            !text.isNullOrBlank() -> text
            !desc.isNullOrBlank() -> desc
            else -> null
        }
        if (piece != null) {
            if (out.isNotEmpty()) out.append(" | ")
            out.append(piece)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectText(child, out, depth + 1)
        }
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable && node.isFocusable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findFirstEditable(child)
            if (found != null) return found
        }
        return null
    }

    companion object {
        private const val CONTENT_LOG_INTERVAL_MS = 2_000L
        private const val TAP_DURATION_MS = 60L
        private const val SWIPE_DURATION_MS = 300L
        private const val MAX_TEXT_CHARS = 4_000
        private const val MAX_DEPTH = 40
    }
}
