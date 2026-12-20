package com.hamad.tvhome.system

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.graphics.Rect
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo

/**
 * D-pad driven pointer that behaves like a finger, so on-screen game buttons and any view without
 * an accessibility node work too.
 *
 *  - Tap: OK pressed and released quickly → one real 60 ms tap at the arrow (dispatchGesture).
 *    Only when the system refuses or cancels that tap is the view under the arrow clicked instead.
 *  - Hold: OK held past [HOLD_MS] → the finger goes down and stays down until OK is released, so
 *    long presses and held game buttons (accelerate, fire) work the way they do on a phone.
 *  - Drag: arrows while OK is held move the finger (one continued stroke, willContinue).
 *  - Scroll: pushing against a screen edge, or Channel/Page/Rewind/Fast-forward, swipes the page.
 *  - Back exits cursor mode.
 *
 * The arrow is a not-touchable accessibility overlay placed just beside the touch point, so it
 * never takes the touch nor marks it as obscured for apps that filter obscured touches.
 */
class MouseCursor(private val service: AccessibilityService) {
    private val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private var view: View? = null
    private var x = 0f
    private var y = 0f
    private var screenW = 1920
    private var screenH = 1080
    private lateinit var lp: WindowManager.LayoutParams
    val active get() = view != null

    fun toggle(large: Boolean) { if (active) hide() else show(large) }

    /** Gesture coordinates are real display pixels: measure the whole display, not an app window. */
    private fun measure() {
        if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds
            screenW = b.width(); screenH = b.height()
        } else {
            val m = android.util.DisplayMetrics()
            @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m)
            screenW = m.widthPixels; screenH = m.heightPixels
        }
    }

    private fun show(large: Boolean) {
        measure()
        val m = service.resources.displayMetrics
        val size = ((if (large) 48 else 32) * m.density).toInt()
        x = screenW / 2f
        y = screenH / 2f
        lp = WindowManager.LayoutParams(
            size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).also { it.gravity = Gravity.TOP or Gravity.LEFT }
        place()
        val v = Arrow(service)
        if (runCatching { wm.addView(v, lp) }.isSuccess) view = v
    }

    /** The window starts one pixel right of and below the touch point: the point itself stays uncovered. */
    private fun place() {
        lp.x = x.toInt() + 1
        lp.y = y.toInt() + 1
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
            // Pushing against an edge scrolls the page that way (not while the finger is down: that is a drag).
            val amount = 200 * d
            val (sx, sy) = when {
                y <= 0f && KeyEvent.KEYCODE_DPAD_UP in held -> 0f to amount
                y >= screenH - 1f && KeyEvent.KEYCODE_DPAD_DOWN in held -> 0f to -amount
                x <= 0f && KeyEvent.KEYCODE_DPAD_LEFT in held -> amount to 0f
                x >= screenW - 1f && KeyEvent.KEYCODE_DPAD_RIGHT in held -> -amount to 0f
                else -> 0f to 0f
            }
            if ((sx != 0f || sy != 0f) && !pressed && now - lastScrollNs > 400_000_000L) {
                lastScrollNs = now
                val fromX = if (sx != 0f) screenW / 2f else x
                val fromY = if (sy != 0f) screenH / 2f else y
                swipe(fromX, fromY, sx, sy)
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun startMoving(code: Int) {
        val idle = held.isEmpty()
        held.add(code)
        // Arrows while OK is held: the finger goes down where OK was pressed and follows the arrow.
        if (pressed && !touching) touchDown(downX, downY)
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
        main.removeCallbacks(holdTask)
        if (touching) touchUp()
        pressed = false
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
                if (down && e.repeatCount == 0) okDown() else if (!down) okUp()
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_MEDIA_REWIND ->
                if (down && !pressed) swipe(x, y, 0f, 200 * d)
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ->
                if (down && !pressed) swipe(x, y, 0f, -200 * d)
            KeyEvent.KEYCODE_BACK -> if (!down) hide()
            else -> return false
        }
        return true
    }

    private fun move(dx: Float, dy: Float) {
        x = (x + dx).coerceIn(0f, screenW - 1f)
        y = (y + dy).coerceIn(0f, screenH - 1f)
        place()
        view?.let { wm.updateViewLayout(it, lp) }
        if (touching) flushDrag()
    }

    // ── OK: tap, hold, drag ───────────────────────────────────────────────────────────────────

    /** OK is down (the finger may not be on the glass yet: a quick press becomes a clean tap). */
    private var pressed = false
    private var pressedAt = 0L
    private val holdTask = Runnable { if (pressed && !touching) touchDown(downX, downY) }

    private fun okDown() {
        if (pressed) return
        pressed = true
        pressedAt = SystemClock.uptimeMillis()
        downX = x; downY = y
        view?.run {
            pivotX = 0f; pivotY = 0f
            animate().scaleX(0.72f).scaleY(0.72f).setDuration(70)
        }
        main.postDelayed(holdTask, HOLD_MS)
    }

    private fun okUp() {
        if (!pressed) return
        pressed = false
        main.removeCallbacks(holdTask)
        view?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(90)
        if (touching) touchUp() else tap(downX, downY)
    }

    /** A real tap; the accessibility click is only the fallback when the system will not inject it. */
    private fun tap(px: Float, py: Float) {
        val path = Path().apply { moveTo(px, py); lineTo(px + 0.5f, py) }
        val stroke = GestureDescription.StrokeDescription(path, 0, TAP_MS)
        val ok = runCatching {
            service.dispatchGesture(
                GestureDescription.Builder().addStroke(stroke).build(),
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        clickNodeAt(px.toInt(), py.toInt(), long = false)
                    }
                },
                main,
            )
        }.getOrDefault(false)
        if (!ok) clickNodeAt(px.toInt(), py.toInt(), long = false)
    }

    // ── A finger held on the glass ────────────────────────────────────────────────────────────
    //
    // One continued gesture per hold: the first stroke puts the pointer down and keeps it down
    // (willContinue), each cursor move extends it, and releasing OK ends it. Only one piece is in
    // flight at a time; a move or release that arrives meanwhile waits for it.

    private var touching = false
    private var stroke: GestureDescription.StrokeDescription? = null
    private var inFlight = false
    private var liftPending = false
    private var touchFailed = false
    private var downX = 0f
    private var downY = 0f
    private var endX = 0f
    private var endY = 0f

    private fun touchDown(px: Float, py: Float) {
        if (touching) return
        touching = true
        liftPending = false
        touchFailed = false
        // A 0.5 px line: some TV firmwares ignore a zero-length path.
        val path = Path().apply { moveTo(px, py); lineTo(px + 0.5f, py) }
        endX = px + 0.5f; endY = py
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
        if (touchFailed || last == null) return replayWithoutContinuation()
        val path = Path().apply { moveTo(endX, endY); lineTo(endX + 0.5f, endY) }
        runCatching { send(last.continueStroke(path, 0, PIECE_MS, false), ending = true) }
            .onFailure { replayWithoutContinuation() }
    }

    /**
     * This firmware refused a continued stroke: play the whole hold or drag again as one ordinary
     * gesture (as long as OK was held), and only if that is refused too use the accessibility action.
     */
    private fun replayWithoutContinuation() {
        val duration = (SystemClock.uptimeMillis() - pressedAt).coerceIn(LONG_MIN_MS, LONG_MAX_MS)
        val moved = kotlin.math.abs(x - downX) >= 1f || kotlin.math.abs(y - downY) >= 1f
        val path = Path().apply {
            moveTo(downX, downY)
            if (moved) lineTo(x, y) else lineTo(downX + 0.5f, downY)
        }
        val fx = downX.toInt()
        val fy = downY.toInt()
        val ok = runCatching {
            service.dispatchGesture(
                GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, duration)).build(),
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (!moved) clickNodeAt(fx, fy, long = true)
                    }
                },
                main,
            )
        }.getOrDefault(false)
        if (!ok && !moved) clickNodeAt(fx, fy, long = true)
    }

    /** Moves the finger to the arrow, when nothing is in flight. */
    private fun flushDrag() {
        val last = stroke ?: return
        if (inFlight || touchFailed) return
        if (kotlin.math.abs(x - endX) < 1f && kotlin.math.abs(y - endY) < 1f) return
        val path = Path().apply { moveTo(endX, endY); lineTo(x, y) }
        endX = x; endY = y
        runCatching { send(last.continueStroke(path, 0, PIECE_MS, true)) }
            .onFailure { touchFailed = true }
    }

    private fun send(next: GestureDescription.StrokeDescription, ending: Boolean = false) {
        if (!ending) stroke = next
        inFlight = true
        val ok = runCatching {
            service.dispatchGesture(
                GestureDescription.Builder().addStroke(next).build(),
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) = settle(false, ending)
                    override fun onCancelled(gestureDescription: GestureDescription?) = settle(true, ending)
                },
                main,
            )
        }.getOrDefault(false)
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

    /** Fallback only: clicks (or long-clicks) the topmost clickable view under the arrow. */
    private fun clickNodeAt(px: Int, py: Int, long: Boolean): Boolean {
        val root = runCatching { service.rootInActiveWindow }.getOrNull() ?: return false
        val node = hit(root, px, py, long) ?: return false
        return node.performAction(if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun hit(n: AccessibilityNodeInfo, px: Int, py: Int, long: Boolean): AccessibilityNodeInfo? {
        if (!n.isVisibleToUser) return null
        val r = Rect()
        n.getBoundsInScreen(r)
        if (!r.contains(px, py)) return null
        for (i in n.childCount - 1 downTo 0) {
            val child = n.getChild(i) ?: continue
            hit(child, px, py, long)?.let { return it }
        }
        val can = if (long) n.isLongClickable else n.isClickable
        return if (can && n.isEnabled) n else null
    }

    /** A swipe of ([dx], [dy]) from a point, clamped to the screen: scrolls whatever is under it. */
    private fun swipe(fromX: Float, fromY: Float, dx: Float, dy: Float) {
        val path = Path().apply {
            moveTo(fromX, fromY)
            lineTo((fromX + dx).coerceIn(0f, screenW - 1f), (fromY + dy).coerceIn(0f, screenH - 1f))
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, SWIPE_MS)
        runCatching { service.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null) }
    }

    private companion object {
        /** A tap as a finger makes it: long enough for games that poll touches per frame. */
        const val TAP_MS = 60L
        /** OK held this long puts the finger down and keeps it there (long press, held buttons). */
        const val HOLD_MS = 350L
        /** Length of each piece of a held finger, short so a drag follows the arrow closely. */
        const val PIECE_MS = 24L
        const val SWIPE_MS = 200L
        const val LONG_MIN_MS = 650L
        const val LONG_MAX_MS = 10_000L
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
