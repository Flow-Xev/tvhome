package com.hamad.tvhome.lock

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.WindowManager

/**
 * Shared between the App Lock guard (in [com.hamad.tvhome.system.SystemUiService]) and the
 * passcode screen. Both run in the `:system` process, so this is plain memory.
 */
object LockGuard {
    /** The app whose passcode screen is in front right now, or null. */
    @Volatile var showingFor: String? = null

    /** The app a passcode screen was just asked for, and when; stops double launches while it opens. */
    @Volatile var pendingFor: String? = null
    @Volatile var pendingAt = 0L

    fun isPending(pkg: String): Boolean =
        pendingFor == pkg && SystemClock.uptimeMillis() - pendingAt < PENDING_MS

    fun markPending(pkg: String) {
        pendingFor = pkg
        pendingAt = SystemClock.uptimeMillis()
    }

    private const val PENDING_MS = 1_500L
}

/**
 * A black accessibility overlay that covers a locked app the instant it reaches the front, before
 * the passcode screen has drawn its first frame, so not one frame of the app is seen. The passcode
 * screen removes it once it is visible; it also removes itself after a few seconds as a safety net.
 */
object LockShield {
    private var wm: WindowManager? = null
    private var appContext: Context? = null
    private var view: View? = null
    private val main = Handler(Looper.getMainLooper())
    private val timeout = Runnable { hide() }

    val visible: Boolean get() = view != null

    /** Called by the accessibility service: only its window token may add accessibility overlays. */
    fun attach(service: Context) {
        appContext = service
        wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    fun detach() {
        hide()
        coverPip(null)
        wm = null
        appContext = null
    }

    fun show() {
        main.removeCallbacks(timeout)
        main.postDelayed(timeout, SAFETY_MS)
        if (view != null) return
        val ctx = appContext ?: return
        val manager = wm ?: return
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.OPAQUE,
        )
        val v = View(ctx).apply { setBackgroundColor(android.graphics.Color.BLACK) }
        if (runCatching { manager.addView(v, lp) }.isSuccess) view = v
    }

    fun hide() {
        main.removeCallbacks(timeout)
        val v = view ?: return
        view = null
        runCatching { wm?.removeView(v) }
    }

    private var pip: View? = null
    private var pipBounds: android.graphics.Rect? = null

    /**
     * Picture-in-picture floats above every activity, the passcode screen included, so a locked
     * app's PiP window is blacked out in place by its own overlay until it is unlocked or closed.
     * [bounds] null removes the cover.
     */
    fun coverPip(bounds: android.graphics.Rect?) {
        if (bounds == null) {
            pipBounds = null
            pip?.let { v -> pip = null; runCatching { wm?.removeView(v) } }
            return
        }
        if (bounds == pipBounds && pip != null) return
        val ctx = appContext ?: return
        val manager = wm ?: return
        val lp = WindowManager.LayoutParams(
            bounds.width(), bounds.height(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.OPAQUE,
        ).apply {
            gravity = android.view.Gravity.TOP or android.view.Gravity.LEFT
            x = bounds.left
            y = bounds.top
        }
        pipBounds = android.graphics.Rect(bounds)
        val existing = pip
        if (existing != null) {
            runCatching { manager.updateViewLayout(existing, lp) }
            return
        }
        val v = View(ctx).apply { setBackgroundColor(android.graphics.Color.BLACK) }
        if (runCatching { manager.addView(v, lp) }.isSuccess) pip = v
    }

    private const val SAFETY_MS = 4_000L
}
