package com.hamad.tvhome.system

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo

/**
 * After the viewer picks a movie: opens the target app's Search UI and types the title.
 * Reads only that app's window, for at most ~30 s, and never touches password fields.
 */
class AutoSearch(private val service: AccessibilityService) {
    private val handler = Handler(Looper.getMainLooper())
    private var task: Runnable? = null

    fun stop() {
        task?.let(handler::removeCallbacks)
        task = null
    }

    fun start(pkg: String, query: String) {
        stop()
        if (pkg.isBlank() || query.isBlank()) return

        var tries = 35
        var searchPressed = false
        var fieldTapAttempted = false
        val step = object : Runnable {
            override fun run() {
                val root = service.rootInActiveWindow?.takeIf { it.packageName?.toString() == pkg }
                if (root != null) {
                    val field = find(root) { it.isEditable && !it.isPassword }
                    if (field != null) {
                        if (!field.isFocused) {
                            val focusRequested = field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                            if (!focusRequested && !field.isFocused && !fieldTapAttempted && field.isClickable) {
                                fieldTapAttempted = true
                                field.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                            }
                            // Give the app a poll to move input focus before changing its text.
                            if (!field.isFocused) {
                                retry()
                                return
                            }
                        }

                        val text = Bundle().apply {
                            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, query)
                        }
                        if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, text)) {
                            if (android.os.Build.VERSION.SDK_INT >= 30) {
                                field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                            }
                            openExactResult(pkg, query)
                            return
                        }
                    } else if (!searchPressed) {
                        val button = find(root) { node ->
                            listOf(node.text, node.contentDescription, node.hintText,
                                node.viewIdResourceName?.substringAfter('/'))
                                .any { it?.toString()?.let(::isSearchControlLabel) == true }
                        }?.let { node ->
                            var target: AccessibilityNodeInfo? = node
                            var up = 0
                            while (target != null && !target.isClickable && up++ < 6) target = target.parent
                            target
                        }
                        if (button?.isClickable == true && button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                            // Do not repeatedly press a possibly toggle-like Search control while
                            // waiting for the app to expose its input field.
                            searchPressed = true
                        }
                    }
                }
                retry()
            }

            private fun retry() {
                if (--tries > 0) handler.postDelayed(this, POLL_MS) else task = null
            }
        }
        task = step
        // Let the launched package become the active window before querying the accessibility tree.
        handler.postDelayed(step, INITIAL_DELAY_MS)
    }

    /** Opens a result only when one visible card has an exact normalized title match. */
    private fun openExactResult(pkg: String, query: String) {
        var tries = RESULT_TRIES
        val step = object : Runnable {
            override fun run() {
                val root = service.rootInActiveWindow?.takeIf { it.packageName?.toString() == pkg }
                val targets = root?.let { exactResultTargets(it, query) }.orEmpty()
                if (targets.size == 1) {
                    if (targets.single().performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        task = null
                        return
                    }
                }
                // Ambiguous or fuzzy results are intentionally left on screen for the viewer.
                if (--tries > 0) handler.postDelayed(this, POLL_MS) else task = null
            }
        }
        task = step
        handler.postDelayed(step, RESULT_DELAY_MS)
    }

    private fun exactResultTargets(root: AccessibilityNodeInfo, query: String): List<AccessibilityNodeInfo> {
        val byBounds = LinkedHashMap<Rect, AccessibilityNodeInfo>()
        visit(root) { node ->
            if (!node.isEditable && !node.isPassword) {
                val matches = listOf(node.text, node.contentDescription).any { value ->
                    value?.toString()?.let { isExactSearchTitle(query, it) } == true
                }
                if (matches) {
                    var target: AccessibilityNodeInfo? = node
                    var up = 0
                    while (target != null && !target.isClickable && up++ < 6) target = target.parent
                    val clickable = target?.takeIf { it.isClickable }
                    if (clickable != null) {
                        val bounds = Rect().also(clickable::getBoundsInScreen)
                        if (!bounds.isEmpty) byBounds.putIfAbsent(bounds, clickable)
                    }
                }
            }
        }
        return byBounds.values.toList()
    }

    private fun visit(node: AccessibilityNodeInfo, action: (AccessibilityNodeInfo) -> Unit) {
        if (!node.isVisibleToUser) return
        action(node)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            visit(child, action)
        }
    }

    private fun find(node: AccessibilityNodeInfo, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (node.isVisibleToUser && match(node)) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            find(child, match)?.let { return it }
        }
        return null
    }

    private companion object {
        const val INITIAL_DELAY_MS = 700L
        const val POLL_MS = 800L
        const val RESULT_DELAY_MS = 2_000L
        const val RESULT_TRIES = 14
    }
}

/** Limits accessibility navigation clicks to recognizable Search controls, not headings or results. */
internal fun isSearchControlLabel(label: String): Boolean =
    label.trim().lowercase().filter(Char::isLetterOrDigit) in SEARCH_CONTROL_LABELS

/** Compares complete normalized titles; prefixes and near-matches must never trigger a click. */
internal fun isExactSearchTitle(query: String, candidate: String): Boolean {
    val wanted = normalizeSearchTitle(query)
    return wanted.isNotEmpty() && normalizeSearchTitle(candidate) == wanted
}

private fun normalizeSearchTitle(value: String): String = value.lowercase().filter(Char::isLetterOrDigit)

private val SEARCH_CONTROL_LABELS = setOf(
    "search", "searchbutton", "searchicon", "searchmovies", "searchtitles", "searchcontent", "searchformovies",
)
