package com.hamad.tvhome.system

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.util.concurrent.Executors

/**
 * Real frosted glass for system overlays on Android 11+.
 *
 * An accessibility overlay can't blur the app beneath it (window blur-behind is API 31, and the
 * box runs Android 11), so we take one screenshot of what is on screen *before* the overlay is
 * added (AccessibilityService.takeScreenshot, API 30), shrink it to a tiny thumbnail and blur
 * that in software. Drawn back at full size with bilinear filtering, a ~1/12 thumbnail blurred
 * three times reads exactly like a heavy Gaussian frost, and costs a few milliseconds once per
 * open, zero per frame.
 *
 * On older builds, or when the platform refuses (rate limit, secure window), [capture] reports
 * null and the overlay falls back to its dark scrim.
 */
object FrostedBackdrop {
    private const val TAG = "SystemUi"
    /** Thumbnail width in px. 1920 → 160 means each thumbnail pixel spans ~12 screen pixels. */
    private const val THUMB_WIDTH = 160
    private const val BLUR_RADIUS = 4
    private const val BLUR_PASSES = 3
    /**
     * Give up and open unfrosted after this. The panel opens as soon as the frost is ready; the
     * limit is generous because a capture over a playing app is much slower than over Home.
     */
    private const val TIMEOUT_MS = 1_500L
    /** A capture with no channel above this is blank: the video or window could not be read. */
    private const val BLANK_LEVEL = 8

    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "frost").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    /** Calls [onReady] exactly once on the main thread, with the frosted image or null. */
    fun capture(service: AccessibilityService, onReady: (ImageBitmap?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return onReady(null)
        var done = false
        val finish: (ImageBitmap?) -> Unit = { image ->
            main.post {
                if (!done) {
                    done = true
                    onReady(image)
                }
            }
        }
        main.postDelayed({
            if (!done) Log.w(TAG, "Frost screenshot timed out")
            finish(null)
        }, TIMEOUT_MS)
        runCatching { takeScreenshot(service, finish) }.onFailure {
            Log.w(TAG, "Frost screenshot failed", it)
            finish(null)
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun takeScreenshot(service: AccessibilityService, finish: (ImageBitmap?) -> Unit) {
        service.takeScreenshot(
            Display.DEFAULT_DISPLAY,
            worker,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    val image = runCatching {
                        try {
                            Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)?.let(::frost)
                        } finally {
                            result.hardwareBuffer.close()
                        }
                    }.onFailure { Log.w(TAG, "Frost failed", it) }.getOrNull()
                    finish(image)
                }

                override fun onFailure(errorCode: Int) {
                    Log.w(TAG, "Frost screenshot refused: $errorCode")
                    finish(null)
                }
            },
        )
    }

    private fun frost(source: Bitmap): ImageBitmap? {
        val software = source.copy(Bitmap.Config.ARGB_8888, false)
        source.recycle()
        val w = THUMB_WIDTH
        val h = (THUMB_WIDTH * software.height / software.width.coerceAtLeast(1)).coerceAtLeast(1)
        val thumb = Bitmap.createScaledBitmap(software, w, h, true)
        if (thumb !== software) software.recycle()
        val pixels = IntArray(w * h)
        thumb.getPixels(pixels, 0, w, 0, 0, w, h)
        val blank = pixels.all {
            (it shr 16 and 0xFF) <= BLANK_LEVEL && (it shr 8 and 0xFF) <= BLANK_LEVEL && (it and 0xFF) <= BLANK_LEVEL
        }
        if (blank) {
            Log.w(TAG, "Frost screenshot is blank (protected or hardware video)")
            thumb.recycle()
            return null
        }
        repeat(BLUR_PASSES) { BoxBlur.blur(pixels, w, h, BLUR_RADIUS) }
        val out = thumb.copy(Bitmap.Config.ARGB_8888, true)
        thumb.recycle()
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out.asImageBitmap()
    }
}
