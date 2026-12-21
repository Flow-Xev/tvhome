package com.hamad.tvhome.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.request.SuccessResult
import coil3.toBitmap
import com.hamad.tvhome.R
import com.hamad.tvhome.design.TvColors
import com.hamad.tvhome.home.HeroGeometry
import com.hamad.tvhome.home.HeroItem
import com.hamad.tvhome.home.HeroStore
import com.hamad.tvhome.home.ShelfImages
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val PARALLAX = 0.35f
/** Fully scrolled into the rows the art has faded to black, so rows draw over nothing at all. */
private const val MAX_DIM = 1f
private const val DIM_STEPS = 48
/** Preview → full picture of the same artwork: just long enough to hide the switch. */
private const val SHARPEN_FADE_MS = 220

@Stable
private class BackdropState {
    var current by mutableStateOf<ImageBitmap?>(null)
    var previous by mutableStateOf<ImageBitmap?>(null)
    val fade = Animatable(1f)
    private val filters = arrayOfNulls<ColorFilter>(DIM_STEPS + 1)

    /** Darkening as a lighting filter on the bitmap itself — no extra full-screen scrim layer. */
    fun filter(dim: Float): ColorFilter? {
        val step = (dim.coerceIn(0f, 1f) * DIM_STEPS).roundToInt()
        if (step == 0) return null
        return filters[step] ?: run {
            val k = 1f - MAX_DIM * step / DIM_STEPS
            ColorFilter.lighting(Color(k, k, k), Color.Black)
        }.also { filters[step] = it }
    }

    /**
     * [sharpen]: the same picture at full resolution replacing its quick preview, so a short fade.
     * [soft]: a whole new lineup arriving, so a slow eased fade.
     */
    suspend fun show(next: ImageBitmap?, sharpen: Boolean = false, soft: Boolean = false) {
        if (next == current && previous == null) return
        // Interrupted early in a fade, the incoming picture is barely visible: keep the picture
        // that is really on screen underneath instead of popping it away.
        if (previous == null || fade.value >= 0.5f) previous = current
        current = next
        fade.snapTo(0f)
        val spec = when {
            sharpen -> tween<Float>(SHARPEN_FADE_MS)
            soft -> tween(Motion.HERO_SWAP_FADE_MS, easing = Motion.HeroSwapEasing)
            else -> tween(Motion.HERO_FADE_MS)
        }
        fade.animateTo(1f, spec)
        previous = null
    }
}

/**
 * The full-bleed hero artwork behind the tab bar and rows. One opaque bitmap draw at rest (two
 * only during a short crossfade); its scrims are baked in by [HeroArt]. Scrolling into the rows
 * darkens it through a colour filter and slides it up — both read in the draw phase only, so the
 * page scroll never recomposes or relayouts anything here.
 *
 * The art leads and the words follow: [onShown] reports which item's art the crossfade is
 * bringing in, at the moment it starts, so the title block never shows one film over another
 * film's picture while art is still downloading. The order of preference for every page is
 * art already baked in memory → the kept offline copy → a quick 1280 preview that sharpens to the
 * full picture → the designed wallpaper (with the real title over it) when no art can be had.
 *
 * [owner] is the page this hero belongs to; [waiting] is true while its first lineup is loading; [scroll] is the page scroll in dp; [heroH] is the
 * scroll at which the hero is fully dimmed. [plain] draws the Apps tab's clean dark field instead.
 */
@Composable
fun Backdrop(
    item: HeroItem?,
    owner: Any?,
    plain: Boolean,
    waiting: Boolean,
    scroll: () -> Float,
    heroH: Float,
    lifted: Boolean,
    onShown: (HeroItem?) -> Unit,
    modifier: Modifier = Modifier,
    epoch: Int = 0,
) {
    val context = LocalContext.current
    val state = remember { BackdropState() }
    val currentEpoch by rememberUpdatedState(epoch)
    // The lineup the picture on screen belongs to; a change means a whole new lineup → soft fade.
    val shownEpoch = remember(owner) { intArrayOf(epoch) }
    LaunchedEffect(owner, item, lifted, plain, waiting) {
        fun soft(): Boolean = (currentEpoch != shownEpoch[0]).also { shownEpoch[0] = currentEpoch }
        if (plain) return@LaunchedEffect state.show(null)
        // Still fetching the very first lineup (nothing saved yet): stay dark rather than flash
        // the wallpaper for a moment before the real art.
        if (item == null && waiting) {
            onShown(null)
            return@LaunchedEffect
        }
        val url = item?.title?.heroUrl
        // Never loaded anything (first start offline) or a title without art: the designed wallpaper.
        if (url == null) {
            onShown(item)
            return@LaunchedEffect state.show(HeroArt.fallback(context, lifted))
        }
        HeroArt.peek(url, lifted)?.let {
            onShown(item)
            return@LaunchedEffect state.show(it, soft = soft())
        }
        // Until the new picture is baked the old one stays fully on screen: no blank, no flash.
        val preview = safely { HeroArt.preview(context, url, lifted) }
        if (preview != null) {
            onShown(item)
            state.show(preview, soft = soft())
        }
        val full = safely { HeroArt.get(context, url, lifted) }
        when {
            full != null -> {
                if (preview == null) onShown(item)
                if (preview == null) state.show(full, soft = soft()) else state.show(full, sharpen = true)
            }
            preview == null -> {
                onShown(item)
                state.show(HeroArt.fallback(context, lifted))
            }
        }
    }
    Spacer(
        modifier
            .fillMaxSize()
            .drawBehind {
                val s = scroll()
                val dim = (s / heroH).coerceIn(0f, 1f)
                val ty = -s.dp.toPx() * PARALLAX
                val f = state.fade.value
                val cur = state.current
                val prev = state.previous
                // The baked art is opaque: at rest it is the only full-screen draw. The base is
                // painted only where the art doesn't cover (fades, Apps tab, the parallax gap).
                when {
                    plain && (cur == null || f < 1f) -> drawRect(TvColors.AppBackground)
                    cur == null || (f < 1f && prev == null) -> drawRect(Color.Black)
                    ty != 0f -> drawRect(Color.Black, topLeft = Offset(0f, size.height + ty), size = Size(size.width, -ty))
                }
                if (dim >= 0.99f) {
                    drawRect(Color.Black)
                    return@drawBehind
                }
                val filter = state.filter(dim)
                prev?.let { drawCover(it, ty, if (cur == null) 1f - f else 1f, filter) }
                cur?.let { drawCover(it, ty, f, filter) }
            },
    )
}

private suspend fun <T> safely(block: suspend () -> T?): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    null
}

private fun DrawScope.drawCover(image: ImageBitmap, ty: Float, alpha: Float, filter: ColorFilter?) {
    if (alpha <= 0f) return
    val scale = max(size.width / image.width, size.height / image.height)
    val w = (image.width * scale).roundToInt()
    val h = (image.height * scale).roundToInt()
    drawImage(
        image,
        dstOffset = IntOffset(((size.width - w) / 2).roundToInt(), ty.roundToInt()),
        dstSize = IntSize(w, h),
        alpha = alpha,
        colorFilter = filter,
    )
}

/**
 * Hero artwork with its legibility scrims baked in once, off the main thread, at the panel's own
 * resolution (1080p at most), then uploaded as an opaque hardware bitmap. Drawing it costs one
 * opaque full-screen pass per frame on low-end TV GPUs instead of a bitmap plus three blended
 * gradients, and every page is the same size whatever the source (sources run from 1280 to 4K).
 */
object HeroArt {
    private val cache = LruCache<String, ImageBitmap>(CACHE_PAGES)

    /** Art already baked for [url], without any work: lets a cached page appear on the same frame. */
    fun peek(url: String, lifted: Boolean): ImageBitmap? = cache.get("$url|$lifted")

    /** [lifted]: the short Home banner, whose text sits higher, so the bottom shade starts higher. */
    suspend fun get(context: Context, url: String, lifted: Boolean): ImageBitmap? {
        val key = "$url|$lifted"
        cache.get(key)?.let { return it }
        // The kept offline copy first: no network at all, and already shrunk to 1080p.
        val src = HeroStore.localFor(context, url)?.let { load(context, it, attempts = 1) }
            ?: load(context, url, attempts = if (url.startsWith("http")) NETWORK_ATTEMPTS else 1)
            ?: return null
        val baked = withContext(ShelfImages.background) { bake(context, src, lifted) }.asImageBitmap()
        cache.put(key, baked)
        mediumOf(url)?.let { cache.remove("$it|$lifted") }
        return baked
    }

    /**
     * A quick first picture while the full one (often a 1-2 MB 4K JPEG) downloads: the same
     * artwork's 1280 rendition, about a tenth of the bytes. Null when the full art is already on
     * disk or kept offline, since then it is about as fast to show the real thing.
     */
    suspend fun preview(context: Context, url: String, lifted: Boolean): ImageBitmap? {
        val medium = mediumOf(url) ?: return null
        if (ShelfImages.isOnDisk(context, url) || HeroStore.localFor(context, url) != null) return null
        val key = "$medium|$lifted"
        cache.get(key)?.let { return it }
        val src = load(context, medium, attempts = 1) ?: return null
        val baked = withContext(ShelfImages.background) { bake(context, src, lifted) }.asImageBitmap()
        cache.put(key, baked)
        return baked
    }

    private suspend fun load(context: Context, url: String, attempts: Int): Bitmap? {
        repeat(attempts) { i ->
            val result = SingletonImageLoader.get(context).execute(ShelfImages.backdrop(context, url))
            (result as? SuccessResult)?.image?.toBitmap()?.let { return it }
            if (i < attempts - 1) delay(RETRY_BASE_MS * (i + 1))
        }
        return null
    }

    /** Metahub serves every backdrop in two renditions; only the large one has a cheaper twin. */
    private fun mediumOf(url: String): String? =
        if (url.contains(LARGE)) url.replace(LARGE, MEDIUM) else null

    /**
     * The hero when there is no title to show yet (first start without a network): the launcher's
     * own mountain wallpaper, dimmed to an ambient level and given the same scrims as real art, so
     * the page reads as designed rather than empty. Invents no content.
     */
    suspend fun fallback(context: Context, lifted: Boolean): ImageBitmap? {
        val key = "fallback|$lifted"
        cache.get(key)?.let { return it }
        val baked = withContext(ShelfImages.background) {
            runCatching {
                val opts = android.graphics.BitmapFactory.Options().apply { inScaled = false }
                val src = android.graphics.BitmapFactory.decodeResource(context.resources, R.drawable.depth_mountain, opts)
                    ?: return@runCatching null
                bake(context, src, lifted, dim = FALLBACK_DIM)
            }.getOrNull()
        }?.asImageBitmap() ?: return null
        cache.put(key, baked)
        return baked
    }

    private fun bake(context: Context, src: Bitmap, lifted: Boolean, dim: Float = 0f): Bitmap {
        val dm = context.resources.displayMetrics
        val (outW, outH) = HeroGeometry.bakeSize(dm.widthPixels, dm.heightPixels)
        val w = outW.toFloat()
        val h = outH.toFloat()
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val crop = HeroGeometry.coverCrop(src.width, src.height, outW, outH)
        canvas.drawBitmap(
            src,
            Rect(crop.left, crop.top, crop.left + crop.width, crop.top + crop.height),
            Rect(0, 0, outW, outH),
            Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG),
        )
        val paint = Paint(Paint.DITHER_FLAG)
        if (dim > 0f) canvas.drawColor(black(dim))
        fun shade(x0: Float, y0: Float, x1: Float, y1: Float, colors: IntArray, stops: FloatArray, rect: RectF) {
            paint.shader = LinearGradient(x0, y0, x1, y1, colors, stops, Shader.TileMode.CLAMP)
            canvas.drawRect(rect, paint)
        }
        // Leading edge, behind the title block.
        shade(0f, 0f, w * 0.62f, 0f, intArrayOf(black(0.62f), black(0.30f), 0), floatArrayOf(0f, 0.45f, 1f), RectF(0f, 0f, w * 0.62f, h))
        // Bottom, where the details and the first row sit.
        val top = h * if (lifted) 0.25f else 0.42f
        val colors = intArrayOf(0, black(0.55f), black(0.88f), black(0.88f))
        val stops = if (lifted) floatArrayOf(0f, 0.43f, 0.78f, 1f) else floatArrayOf(0f, 0.55f, 1f, 1f)
        shade(0f, top, 0f, h, colors, stops, RectF(0f, top, w, h))
        // A thin band under the tab bar and clock.
        shade(0f, 0f, 0f, h * 0.2f, intArrayOf(black(0.45f), 0), floatArrayOf(0f, 1f), RectF(0f, 0f, w, h * 0.2f))
        out.setHasAlpha(false)
        val hardware = out.copy(Bitmap.Config.HARDWARE, false) ?: return out
        out.recycle()
        return hardware
    }

    private fun black(alpha: Float): Int = android.graphics.Color.argb((alpha * 255).roundToInt(), 0, 0, 0)

    /** Current, next and previous pages for both banner heights, plus one quick preview. */
    private const val CACHE_PAGES = 5
    /** Ambient level for the fallback wallpaper: present, but quieter than real artwork. */
    private const val FALLBACK_DIM = 0.35f
    private const val NETWORK_ATTEMPTS = 3
    private const val RETRY_BASE_MS = 1_200L
    private const val LARGE = "/background/large/"
    private const val MEDIUM = "/background/medium/"
}
