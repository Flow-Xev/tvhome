package com.hamad.tvhome.system

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo

/**
 * After the viewer picks a movie: presses the opened app's Search button and types the title.
 * Reads only that app's window, for at most ~20 s, and never touches password fields.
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
        var tries = 35
        var presses = 0
        val step = object : Runnable {
            override fun run() {
                val root = service.rootInActiveWindow?.takeIf { it.packageName?.toString() == pkg }
                if (root != null) {
                    val field = find(root) { it.isEditable && !it.isPassword }
                    if (field != null) {
                        val text = Bundle().apply {
                            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, query)
                        }
                        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                        if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, text)) {
                            if (android.os.Build.VERSION.SDK_INT >= 30) {
                                field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                            }
                            openResult(pkg, query)
                            return
                        }
                    } else if (presses < 3) {
                        var button = find(root) { n ->
                            listOf(n.text, n.contentDescription, n.hintText, n.viewIdResourceName?.substringAfter('/'))
                                .any { it?.contains("search", ignoreCase = true) == true }
                        }
                        while (button != null && !button.isClickable) button = button.parent
                        if (button?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) presses++
                    }
                }
                if (--tries > 0) handler.postDelayed(this, 800) else task = null
            }
        }
        task = step
        handler.postDelayed(step, 1500)
    }

    /** Once results show, opens the one whose name matches the title, so the right movie opens. */
    private fun openResult(pkg: String, query: String) {
        val want = normal(query)
        var tries = 14
        val step = object : Runnable {
            override fun run() {
                val root = service.rootInActiveWindow?.takeIf { it.packageName?.toString() == pkg }
                val label = root?.let { r ->
                    find(r) { n ->
                        !n.isEditable && listOf(n.text, n.contentDescription).any { t ->
                            val s = normal(t?.toString().orEmpty())
                            s.isNotEmpty() && (s == want || (s.startsWith(want) && s.length - want.length <= 8))
                        }
                    }
                }
                var target = label
                var up = 0
                while (target != null && !target.isClickable && up++ < 6) target = target.parent
                if (target != null && target.isClickable && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    task = null
                    return
                }
                if (--tries > 0) handler.postDelayed(this, 800) else task = null
            }
        }
        task = step
        handler.postDelayed(step, 2000)
    }

    private fun normal(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    private fun find(node: AccessibilityNodeInfo, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (node.isVisibleToUser && match(node)) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            find(child, match)?.let { return it }
        }
        return null
    }
}
