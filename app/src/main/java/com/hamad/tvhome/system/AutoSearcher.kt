package com.hamad.tvhome.system

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast

/**
 * Drives another app's UI to search for a title: waits for the app to come up, opens its search
 * (a button or menu item that looks like "Search"), types the title into the search box and,
 * if asked, presses the keyboard's search key. Works with most apps built from standard views,
 * including Castle-style streaming apps. Gives up after [TIMEOUT_MS] and says so.
 */
class AutoSearcher(private val service: AccessibilityService, private val main: Handler) {

    private var pkg: String? = null
    private var query: String = ""
    private var submit = true
    private var deadline = 0L
    private var searchClicks = 0
    private var lastClickAt = 0L
    private var typedAt = 0L
    private var verifyTries = 0

    private val tick = Runnable { step() }

    val active: Boolean get() = pkg != null

    fun arm(packageName: String, text: String, pressSearch: Boolean) {
        pkg = packageName
        query = text
        submit = pressSearch
        deadline = SystemClock.uptimeMillis() + TIMEOUT_MS
        searchClicks = 0
        lastClickAt = 0L
        typedAt = 0L
        verifyTries = 0
        schedule(FIRST_DELAY_MS)
    }

    fun cancel() {
        pkg = null
        main.removeCallbacks(tick)
    }

    fun onEvent(event: AccessibilityEvent) {
        val p = pkg ?: return
        if (event.packageName?.toString() == p && typedAt == 0L) schedule(EVENT_DELAY_MS)
    }

    private fun schedule(delayMs: Long) {
        main.removeCallbacks(tick)
        main.postDelayed(tick, delayMs)
    }

    private fun step() {
        val p = pkg ?: return
        val now = SystemClock.uptimeMillis()
        if (now > deadline) return giveUp()
        val root = rootFor(p) ?: return schedule(POLL_MS)

        // After typing: make sure the text stuck (some apps clear the box when it gains focus).
        if (typedAt != 0L) {
            val edit = findEditable(root)
            val text = edit?.text?.toString().orEmpty()
            if (edit != null && !text.contains(query, ignoreCase = true) && verifyTries < MAX_VERIFY) {
                verifyTries++
                type(edit)
                return schedule(VERIFY_MS)
            }
            if (submit && edit != null) pressEnter(edit)
            return done()
        }

        val edit = findEditable(root)
        if (edit != null) {
            type(edit)
            typedAt = now
            return schedule(VERIFY_MS)
        }

        // No box yet: open search. Leave time for the screen to change between clicks.
        if (searchClicks < MAX_SEARCH_CLICKS && now - lastClickAt > CLICK_GAP_MS) {
            val target = findSearchTrigger(root)
            if (target != null && click(target)) {
                searchClicks++
                lastClickAt = now
                return schedule(AFTER_CLICK_MS)
            }
        }
        schedule(POLL_MS)
    }

    // ---- Finding things ----------------------------------------------------------------------

    private fun rootFor(p: String): AccessibilityNodeInfo? {
        val fromWindows = runCatching {
            service.windows.mapNotNull { it.root }.firstOrNull { it.packageName?.toString() == p }
        }.getOrNull()
        return fromWindows ?: service.rootInActiveWindow?.takeIf { it.packageName?.toString() == p }
    }

    private fun walk(root: AccessibilityNodeInfo, visit: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var seen = 0
        while (queue.isNotEmpty() && seen < MAX_NODES) {
            val n = queue.removeFirst()
            seen++
            if (n.isVisibleToUser && visit(n)) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let(queue::add)
        }
        return null
    }

    private fun findEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? =
        walk(root) { n ->
            n.isEditable || n.className?.toString()?.let { it.endsWith("EditText") || it.endsWith("AutoCompleteTextView") } == true
        }

    private fun looksLikeSearch(n: AccessibilityNodeInfo): Boolean {
        val id = n.viewIdResourceName?.substringAfter(":id/")?.lowercase().orEmpty()
        val desc = n.contentDescription?.toString()?.lowercase().orEmpty()
        val text = n.text?.toString()?.lowercase()?.trim().orEmpty()
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) n.hintText?.toString()?.lowercase().orEmpty() else ""
        val words = SEARCH_WORDS
        return words.any { w ->
            id.contains(w) || desc.contains(w) || hint.contains(w) || (text.length <= 24 && text.contains(w))
        } && !id.contains("history") && !id.contains("clear")
    }

    private fun findSearchTrigger(root: AccessibilityNodeInfo): AccessibilityNodeInfo? =
        walk(root) { n -> !n.isEditable && looksLikeSearch(n) }

    // ---- Acting ------------------------------------------------------------------------------

    private fun click(node: AccessibilityNodeInfo): Boolean {
        var n: AccessibilityNodeInfo? = node
        var depth = 0
        while (n != null && depth < 6) {
            if (n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            n = n.parent
            depth++
        }
        if (node.isFocusable) node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        return tap(node)
    }

    /** Last resort for custom views that ignore ACTION_CLICK: a real tap at the node's centre. */
    private fun tap(node: AccessibilityNodeInfo): Boolean {
        val r = Rect()
        node.getBoundsInScreen(r)
        if (r.isEmpty) return false
        val path = Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, TAP_MS))
            .build()
        return runCatching { service.dispatchGesture(gesture, null, null) }.getOrDefault(false)
    }

    private fun type(edit: AccessibilityNodeInfo) {
        edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (!edit.isFocused) edit.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, query)
        }
        val ok = edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!ok) {
            // Paste fallback for boxes that refuse SET_TEXT.
            copy(query)
            edit.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }
    }

    private fun pressEnter(edit: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val ime = AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER
            if (edit.actionList.any { it.id == ime.id } && edit.performAction(ime.id)) return
        }
        // Many apps search as you type; otherwise try a visible "search" button next to the box.
        val root = rootFor(pkg ?: return) ?: return
        walk(root) { n -> n != edit && !n.isEditable && n.isClickable && looksLikeSearch(n) && n.className?.toString()?.contains("Button") == true }
            ?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun done() {
        Log.i(TAG, "Searched \"$query\" in $pkg")
        cancel()
    }

    private fun giveUp() {
        val p = pkg
        cancel()
        copy(query)
        Log.w(TAG, "No search box found in $p")
        Toast.makeText(service, "Couldn't find search in this app. \"$query\" is copied — paste it in.", Toast.LENGTH_LONG).show()
    }

    private fun copy(text: String) {
        runCatching {
            val cm = service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("title", text))
        }
    }

    private companion object {
        const val TAG = "AutoSearch"
        const val TIMEOUT_MS = 25_000L
        const val FIRST_DELAY_MS = 1_200L
        const val EVENT_DELAY_MS = 350L
        const val POLL_MS = 600L
        const val AFTER_CLICK_MS = 900L
        const val CLICK_GAP_MS = 1_200L
        const val VERIFY_MS = 700L
        const val TAP_MS = 60L
        const val MAX_SEARCH_CLICKS = 4
        const val MAX_VERIFY = 2
        const val MAX_NODES = 1_500
        val SEARCH_WORDS = listOf("search", "بحث", "खोज", "buscar", "recherche", "suche")
    }
}
