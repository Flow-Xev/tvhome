package com.hamad.tvhome.system

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast

/**
 * Copy, paste and select text in any app from one remote button (the "Clipboard" assignment):
 *  - press        → Copy: the selected text, or the whole focused field when nothing is selected
 *  - double press → Paste at the cursor (replacing a selection)
 *  - hold         → Select mode: everything in the focused field is selected, then
 *                   Left/Right move the end of the selection one character, Up/Down one word,
 *                   OK copies the selection, Back (or the button again) leaves.
 *
 * Works through the accessibility tree, so the app below only sees standard text actions.
 * When an app refuses the system copy/paste actions, the text is copied or inserted directly,
 * and the last copied text is kept here so paste still works even if Android hides the
 * clipboard from background services.
 */
class TextClipboard(private val service: AccessibilityService) {

    private val clipboard = service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private var lastCopied: CharSequence? = null

    /** Select mode: the field being selected in and the fixed start / moving end of the selection. */
    private var selecting: AccessibilityNodeInfo? = null
    private var anchor = 0
    private var caret = 0

    val isSelecting: Boolean get() = selecting != null

    fun copy() {
        val node = focusedText() ?: return say("No text here to copy")
        val text = node.text?.takeUnless { node.isShowingHintText } ?: return say("No text here to copy")
        val (start, end) = selection(node, text)
        val piece = if (start != end) text.subSequence(start, end) else text
        if (piece.isEmpty()) return say("No text here to copy")
        // Prefer the app's own copy (keeps rich text); always store our own copy as well.
        if (start != end) node.performAction(AccessibilityNodeInfo.ACTION_COPY)
        put(piece)
        say(if (start != end) "Copied" else "Copied all text")
    }

    fun paste() {
        val node = focusedText(editableOnly = true) ?: return say("Select a text box to paste into")
        if (node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) return say("Pasted")
        val clip = lastCopied ?: readClipboard() ?: return say("Nothing copied yet")
        val text: CharSequence = node.text?.takeUnless { node.isShowingHintText } ?: ""
        // No cursor reported: append at the end. Otherwise replace the selection (or insert at the cursor).
        val (start, end) = if (node.textSelectionStart < 0) text.length to text.length else selection(node, text)
        val merged = TextEdit.insert(text, clip, start, end)
        if (setText(node, merged.text)) {
            setSelection(node, merged.caret, merged.caret)
            say("Pasted")
        } else {
            say("This box doesn't allow pasting")
        }
    }

    /** Hold: enter select mode with the whole text selected (hold again to leave). */
    fun toggleSelect() {
        if (selecting != null) return endSelect("Selection off")
        val node = focusedText() ?: return say("No text here to select")
        val len = node.text?.takeUnless { node.isShowingHintText }?.length ?: 0
        if (len == 0) return say("No text here to select")
        selecting = node
        anchor = 0
        caret = len
        setSelection(node, anchor, caret)
        say("Select mode: ◀ ▶ character, ▲ ▼ word, OK copies")
    }

    /** Keys while in select mode. Returns true when the key was used. */
    fun onKey(event: KeyEvent): Boolean {
        val node = selecting ?: return false
        val code = event.keyCode
        if (code !in SELECT_KEYS) return false
        if (event.action != KeyEvent.ACTION_DOWN) return true
        node.refresh()
        val text = node.text ?: return true.also { endSelect(null) }
        when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> caret = (caret - 1).coerceAtLeast(0)
            KeyEvent.KEYCODE_DPAD_RIGHT -> caret = (caret + 1).coerceAtMost(text.length)
            KeyEvent.KEYCODE_DPAD_UP -> caret = TextEdit.previousWord(text, caret)
            KeyEvent.KEYCODE_DPAD_DOWN -> caret = TextEdit.nextWord(text, caret)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (event.repeatCount == 0) {
                    val s = minOf(anchor, caret)
                    val e = maxOf(anchor, caret)
                    if (s != e) {
                        node.performAction(AccessibilityNodeInfo.ACTION_COPY)
                        put(text.subSequence(s, e))
                        endSelect("Copied")
                    } else {
                        endSelect("Nothing selected")
                    }
                }
                return true
            }
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                if (event.repeatCount == 0) endSelect("Selection off")
                return true
            }
        }
        setSelection(node, anchor, caret)
        return true
    }

    fun reset() {
        selecting = null
    }

    private fun endSelect(message: String?) {
        selecting = null
        message?.let(::say)
    }

    // ── Accessibility plumbing ──────────────────────────────────────────────────────────────

    private fun focusedText(editableOnly: Boolean = false): AccessibilityNodeInfo? {
        val root = service.rootInActiveWindow ?: return null
        val candidates = listOfNotNull(
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT),
            root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY),
        )
        for (node in candidates) {
            textNodeIn(node, editableOnly)?.let { return it }
        }
        return null
    }

    /** The focused node itself, or the first text-bearing child (a focused row around a label). */
    private fun textNodeIn(node: AccessibilityNodeInfo, editableOnly: Boolean, depth: Int = 0): AccessibilityNodeInfo? {
        val ok = if (editableOnly) node.isEditable else !node.text.isNullOrEmpty()
        if (ok) return node
        if (depth >= 3) return null
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            textNodeIn(child, editableOnly, depth + 1)?.let { return it }
        }
        return null
    }

    private fun selection(node: AccessibilityNodeInfo, text: CharSequence): Pair<Int, Int> {
        val a = node.textSelectionStart
        val b = node.textSelectionEnd
        if (a < 0 || b < 0) return 0 to 0
        return minOf(a, b).coerceIn(0, text.length) to maxOf(a, b).coerceIn(0, text.length)
    }

    private fun setSelection(node: AccessibilityNodeInfo, start: Int, end: Int) {
        val args = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
    }

    private fun setText(node: AccessibilityNodeInfo, text: CharSequence): Boolean {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun put(text: CharSequence) {
        lastCopied = text
        runCatching { clipboard.setPrimaryClip(ClipData.newPlainText("tvhome", text)) }
    }

    private fun readClipboard(): CharSequence? =
        runCatching { clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(service) }
            .getOrNull()?.takeIf { it.isNotEmpty() }

    private fun say(text: String) = Toast.makeText(service, text, Toast.LENGTH_SHORT).show()

    private companion object {
        val SELECT_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE,
        )
    }
}

/** Pure text helpers, kept free of Android so they unit-test. */
object TextEdit {
    data class Result(val text: CharSequence, val caret: Int)

    /** Replaces [start, end) of [text] with [insert]; the caret lands after the inserted text. */
    fun insert(text: CharSequence, insert: CharSequence, start: Int, end: Int): Result {
        val s = minOf(start, end).coerceIn(0, text.length)
        val e = maxOf(start, end).coerceIn(0, text.length)
        val out = StringBuilder(text.length - (e - s) + insert.length)
            .append(text, 0, s).append(insert).append(text, e, text.length)
        return Result(out, s + insert.length)
    }

    /** Start of the word before [pos] (skipping the spaces right before it). */
    fun previousWord(text: CharSequence, pos: Int): Int {
        var i = pos.coerceIn(0, text.length)
        while (i > 0 && text[i - 1].isWhitespace()) i--
        while (i > 0 && !text[i - 1].isWhitespace()) i--
        return i
    }

    /** End of the word after [pos] (skipping the spaces right after it). */
    fun nextWord(text: CharSequence, pos: Int): Int {
        var i = pos.coerceIn(0, text.length)
        while (i < text.length && text[i].isWhitespace()) i++
        while (i < text.length && !text[i].isWhitespace()) i++
        return i
    }
}
