package com.hamad.tvhome.system

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.view.Choreographer
import android.graphics.Rect
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo

/**
 * D-pad driven pointer that behaves like a finger. OK puts a real touch down where the arrow is
 * and lifts it when OK is released, so a tap, a long press, and holding a game button all work
 * the way they do on a phone. Arrows held while OK is down drag the finger (sliders, joysticks,
 * swipes). Channel / rewind keys scroll; Back exits.
 */
class MouseCursor(private val service: AccessibilityService) {
    private val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var view: View? = null
    private var x = 0f
    private var y = 0f
    private lateinit var lp: WindowManager.LayoutParams
    val active get() = view != null

    fun toggle(large: Boolean) { if (active) hide() else show(large) }

    private fun show(large: Boolean) {
        val m = service.resources.displayMetrics
        val size = ((if (large) 48 else 32) * m.density).toInt()
        x = m.widthPixels / 2f
        y = m.heightPixels / 2f
        lp = WindowManager.LayoutParams(
            size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).also { it.gravity = Gravity.TOP or Gravity.LEFT; it.x = x.toInt() - size / 24; it.y = y.toInt() - size / 24 }
        val v = Arrow(service)
        if (runCatching { wm.addView(v, lp) }.isSuccess) view = v
    }

    /** Held arrows; frames are requested only while this is non-empty (zero idle frames). */
    private val held = HashSet<Int>()
    private var startedNs = 0L
    private var lastNs = 0L
    private var lastScrollNs = 0L

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            if (held.isEmpty() || !active) return
            if (startedNs == 0L) { startedNs = now; lastNs = now }
            val t = (now - startedNs) / 1e9f
            val d = service.resources.displayMetrics.density
            // A short pause keeps a tap precise, then 160 dp/s ramping to 900 dp/s.
            val speed = if (t < 0.12f) 0f else (160 + 700 * (t - 0.12f)).coerceAtMost(900f)
            val dist = speed * d * ((now - lastNs) / 1e9f)
            lastNs = now
            fun axis(minus: Int, plus: Int) = (if (plus in held) dist else 0f) - (if (minus in held) dist else 0f)
            move(axis(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT), axis(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN))
            // Pushing against the top or bottom edge scrolls the page.
            val h = service.resources.displayMetrics.heightPixels
            val edge = when {
                y <= 0f && KeyEvent.KEYCODE_DPAD_UP in held -> 200 * d
                y >= h - 1f && KeyEvent.KEYCODE_DPAD_DOWN in held -> -200 * d
                else -> 0f
            }
            if (edge != 0f && !touching && now - lastScrollNs > 400_000_000L) {
                lastScrollNs = now
                gesture(x, h / 2f, 200L, edge)
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun startMoving(code: Int) {
        val idle = held.isEmpty()
        held.add(code)
        val step = 6 * service.resources.displayMetrics.density
        move(
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) -step else if (code == KeyEvent.KEYCODE_DPAD_RIGHT) step else 0f,
            if (code == KeyEvent.KEYCODE_DPAD_UP) -step else if (code == KeyEvent.KEYCODE_DPAD_DOWN) step else 0f,
        )
        if (idle) {
            startedNs = 0L
            Choreographer.getInstance().postFrameCallback(frame)
        }
    }

    fun hide() {
        if (touching) touchUp()
        held.clear()
        Choreographer.getInstance().removeFrameCallback(frame)
        view?.let { runCatching { wm.removeView(it) } }
        view = null
    }

    /** True if the key belongs to the cursor. */
    fun onKey(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        val d = service.resources.displayMetrics.density
        when (e.keyCode) {
            in ARROWS -> if (!down) held.remove(e.keyCode) else if (e.repeatCount == 0) startMoving(e.keyCode)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A ->
                if (down && e.repeatCount == 0) {
                    view?.run {
                        pivotX = 0f; pivotY = 0f
                        animate().scaleX(0.72f).scaleY(0.72f).setDuration(70)
                    }
                    touchDown()
                } else if (!down) {
                    view?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(90)
                    touchUp()
                }
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_MEDIA_REWIND ->
                if (down && !touching) gesture(x, y, 200L, 200 * d)
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ->
                if (down && !touching) gesture(x, y, 200L, -200 * d)
            KeyEvent.KEYCODE_BACK -> if (!down) { if (touching) touchUp(); hide() }
            else -> return false
        }
        return true
    }

    private fun move(dx: Float, dy: Float) {
        val m = service.resources.displayMetrics
        x = (x + dx).coerceIn(0f, m.widthPixels - 1f)
        y = (y + dy).coerceIn(0f, m.heightPixels - 1f)
        lp.x = x.toInt() - lp.width / 24
        lp.y = y.toInt() - lp.height / 24
        view?.let { wm.updateViewLayout(it, lp) }
        if (touching) flushDrag()
    }


    // ── A real finger ─────────────────────────────────────────────────────────────────────────
    //
    // One continued gesture per press: the first stroke puts the pointer down and keeps it down
    // (willContinue), each cursor move while OK is held extends it, and releasing OK ends it. Only
    // one piece is in flight at a time; a move or release that arrives meanwhile waits for it.

    /** OK is down: the finger is on the glass. */
    private var touching = false
    private var stroke: GestureDescription.StrokeDescription? = null
    private var inFlight = false
    private var liftPending = false
    private var touchFailed = false
    private var downX = 0f
    private var downY = 0f
    private var endX = 0f
    private var endY = 0f

    private fun touchDown() {
        if (touching) return
        touching = true
        liftPending = false
        touchFailed = false
        downX = x; downY = y
        // A 1 px line: some TV firmwares ignore a zero-length path.
        val path = Path().apply { moveTo(x, y); lineTo(x + 1f, y) }
        endX = x + 1f; endY = y
        send(GestureDescription.StrokeDescription(path, 0, PIECE_MS, true))
    }

    private fun touchUp() {
        if (!touching) return
        if (inFlight) { liftPending = true; return }
        lift()
    }

    private fun lift() {
        touching = false
        liftPending = false
        val last = stroke
        stroke = null
        if (touchFailed || last == null) {
            // This firmware refused the injected touch: fall back to clicking what is under the arrow.
            if (!clickNodeAt(downX.toInt(), downY.toInt())) gesture(downX, downY, 60L)
            return
        }
        val path = Path().apply { moveTo(endX, endY); lineTo(endX + 0.5f, endY) }
        runCatching { send(last.continueStroke(path, 0, PIECE_MS, false), ending = true) }
    }

    /** Moves the finger to the arrow, when nothing is in flight. */
    private fun flushDrag() {
        val last = stroke ?: return
        if (inFlight || touchFailed) return
        if (kotlin.math.abs(x - endX) < 1f && kotlin.math.abs(y - endY) < 1f) return
        val path = Path().apply { moveTo(endX, endY); lineTo(x, y) }
        endX = x; endY = y
        runCatching { send(last.continueStroke(path, 0, PIECE_MS, true)) }
    }

    private fun send(next: GestureDescription.StrokeDescription, ending: Boolean = false) {
        if (!ending) stroke = next
        inFlight = true
        val ok = service.dispatchGesture(
            GestureDescription.Builder().addStroke(next).build(),
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) = settle(false, ending)
                override fun onCancelled(gestureDescription: GestureDescription?) = settle(true, ending)
            },
            null,
        )
        if (!ok) settle(true, ending)
    }

    private fun settle(cancelled: Boolean, ending: Boolean) {
        inFlight = false
        if (ending) return
        if (cancelled) touchFailed = true
        when {
            liftPending -> lift()
            touching -> flushDrag()
        }
    }

    /** Clicks the topmost clickable view under the cursor: far more dependable than a touch. */
    private fun clickNodeAt(px: Int, py: Int): Boolean {
        val root = service.rootInActiveWindow ?: return false
        val node = hit(root, px, py) ?: return false
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun hit(n: AccessibilityNodeInfo, px: Int, py: Int): AccessibilityNodeInfo? {
        if (!n.isVisibleToUser) return null
        val r = Rect()
        n.getBoundsInScreen(r)
        if (!r.contains(px, py)) return null
        for (i in n.childCount - 1 downTo 0) {
            val child = n.getChild(i) ?: continue
            hit(child, px, py)?.let { return it }
        }
        return if (n.isClickable && n.isEnabled) n else null
    }

    private fun gesture(fromX: Float, fromY: Float, ms: Long, dragY: Float = 0f) {
        val h = service.resources.displayMetrics.heightPixels - 1f
        val path = Path().apply {
            moveTo(fromX, fromY)
            // A 1 px line: some TV firmwares ignore a zero-length path as a tap.
            if (dragY != 0f) lineTo(fromX, (fromY + dragY).coerceIn(0f, h)) else lineTo(fromX + 1f, fromY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, ms)
        service.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private companion object {
        /** Length of each piece of a press, short so a drag follows the arrow closely. */
        const val PIECE_MS = 16L
        val ARROWS = setOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        )
    }

    /** White arrow with a dark outline: readable on any picture. Tip at the top-left corner. */
    private class Arrow(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            val s = width / 24f
            val p = Path().apply {
                moveTo(s, s); lineTo(s, 19 * s); lineTo(6 * s, 15 * s); lineTo(9.5f * s, 22 * s)
                lineTo(13 * s, 20.3f * s); lineTo(9.7f * s, 13.7f * s); lineTo(16 * s, 13.5f * s); close()
            }
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 2 * s; paint.color = Color.BLACK
            canvas.drawPath(p, paint)
            paint.style = Paint.Style.FILL; paint.color = Color.WHITE
            canvas.drawPath(p, paint)
        }
    }
}
