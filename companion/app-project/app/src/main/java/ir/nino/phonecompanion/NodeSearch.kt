package ir.nino.phonecompanion

import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Small tree-search helpers shared by the WhatsApp flow and the approval
 * actions in [NinoAccessibilityService]. Pure node operations only — the
 * callers are responsible for running the guard checks (STOP flag,
 * blocklist, secure window) before touching a tree.
 *
 * Node matching is best-effort by nature: WhatsApp's view hierarchy and
 * content descriptions change between versions, so every lookup here uses
 * forgiving comparisons (case-insensitive, exact-then-contains) and the
 * callers log and abort when a lookup misses.
 */
object NodeSearch {

    /** Depth-first collection of every node in [root]'s tree matching [predicate]. */
    fun findAll(
        root: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        collect(root, predicate, out, 0)
        return out
    }

    private fun collect(
        node: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean,
        out: ArrayList<AccessibilityNodeInfo>,
        depth: Int
    ) {
        if (depth > MAX_DEPTH) return
        if (predicate(node)) out.add(node)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collect(child, predicate, out, depth + 1)
        }
    }

    fun findFirst(
        root: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        return findAll(root, predicate).firstOrNull()
    }

    /**
     * First node whose content description equals [description] ignoring
     * case; falls back to the first node whose description merely contains
     * it. Returns null when nothing matches.
     */
    fun findByContentDescription(
        root: AccessibilityNodeInfo,
        description: String
    ): AccessibilityNodeInfo? {
        val exact = findFirst(root) {
            it.contentDescription?.toString()?.equals(description, ignoreCase = true) == true
        }
        if (exact != null) return exact
        return findFirst(root) {
            it.contentDescription?.toString()?.contains(description, ignoreCase = true) == true
        }
    }

    /** First editable node, preferring the one holding input focus. */
    fun findEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.isEditable) return focused
        return findFirst(root) { it.isEditable }
    }

    /**
     * Clicks [node], walking up its parent chain to the first clickable
     * ancestor (list rows and icon buttons often put the text/image in a
     * non-clickable child of a clickable container).
     */
    fun click(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var hops = 0
        while (current != null && hops < MAX_CLICK_HOPS) {
            if (current.isClickable && current.isEnabled) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
            hops++
        }
        return false
    }

    /** Sets [text] on [node] via ACTION_SET_TEXT. Refuses password fields. */
    fun setText(node: AccessibilityNodeInfo, text: String): Boolean {
        if (node.isPassword) return false
        val args = Bundle()
        args.putCharSequence(
            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
            text
        )
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private const val MAX_DEPTH = 60
    private const val MAX_CLICK_HOPS = 8
}
