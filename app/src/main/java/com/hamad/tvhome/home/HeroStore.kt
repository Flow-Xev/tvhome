package com.hamad.tvhome.home

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import kotlin.math.roundToInt

/**
 * The last hero stack that loaded, kept per tab in `filesDir/hero` (not the cache dir, so neither
 * the system nor Coil's LRU can evict it): one JSON file of real TMDB metadata per tab plus a
 * private copy of each backdrop and title logo. Home shows it the instant it starts, and keeps
 * showing it while the network is slow or down, so the hero is never empty once it has loaded once.
 */
object HeroStore {
    private const val TAG = "HeroStore"
    private const val MAX_ITEMS = 12
    /**
     * A lineup at least this long is a complete one. A shorter one (a poor link that returned or
     * downloaded only a few titles) never overwrites a longer saved stack.
     */
    const val MIN_FULL = 5
    /** Art written this recently may belong to a stack that is still being kept: never prune it. */
    private const val PRUNE_GRACE_MS = 30L * 60 * 1000
    private const val JPEG_QUALITY = 90
    /** Every tab saves on its own coroutine; one lock so a prune never sees half a save. */
    private val lock = Mutex()

    private fun root(ctx: Context) = File(ctx.applicationContext.filesDir, "hero").apply { mkdirs() }
    private fun images(ctx: Context) = File(root(ctx), "img").apply { mkdirs() }
    private fun stackFile(ctx: Context, tab: Tab) = File(root(ctx), "${tab.name.lowercase()}.json")
    private fun imageFile(ctx: Context, url: String) = File(images(ctx), sha1(url) + ".img")

    /** The saved stack for [tab], its art pointing at the local copies. Items whose art is gone are dropped. */
    suspend fun load(ctx: Context, tab: Tab): List<HeroItem> = withContext(Dispatchers.IO) { loadNow(ctx, tab) }

    /**
     * [load] without a thread hop, for the first frame: a few KB of JSON and some file-size
     * checks, so Home can open on the saved lineup instead of a placeholder or the wallpaper.
     */
    fun loadNow(ctx: Context, tab: Tab): List<HeroItem> =
        readStack(ctx, tab).mapNotNull { item ->
            val hero = item.title.heroUrl?.let { imageFile(ctx, it) }?.takeIf { it.length() > 0 } ?: return@mapNotNull null
            val logo = item.logoUrl?.let { url -> imageFile(ctx, url).takeIf { it.length() > 0 }?.let(::local) ?: url }
            item.copy(title = item.title.copy(heroUrl = local(hero)), logoUrl = logo)
        }

    /** The stack as saved (network URLs), or empty. */
    private fun readStack(ctx: Context, tab: Tab): List<HeroItem> {
        val f = stackFile(ctx, tab)
        if (!f.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).mapNotNull { i -> decode(arr.getJSONObject(i)) }
        }.onFailure { Log.w(TAG, "Saved hero unreadable", it) }.getOrDefault(emptyList())
    }

    /**
     * Makes sure [item]'s backdrop (and logo, if any) has a local copy, downloading it if Coil's
     * disk cache does not have it yet. True when the backdrop is safely kept, so the item can be
     * shown without waiting on the network.
     */
    suspend fun keep(ctx: Context, item: HeroItem): Boolean = withContext(Dispatchers.IO) {
        val url = item.title.heroUrl ?: return@withContext false
        if (!persist(ctx, url, backdrop = true)) return@withContext false
        item.logoUrl?.let { persist(ctx, it, backdrop = false) }
        true
    }

    /** The private copy of [url], when one is kept (a file:// URI), so art loads with no network. */
    suspend fun localFor(ctx: Context, url: String): String? = withContext(Dispatchers.IO) {
        if (!url.startsWith("http")) return@withContext null
        imageFile(ctx, url).takeIf { it.length() > 0 }?.let(::local)
    }

    /**
     * Saves [items] (already kept) as [tab]'s whole stack, replacing the old one, then deletes art
     * no tab refers to any more. A short set never replaces a longer saved stack (see [MIN_FULL]).
     */
    suspend fun save(ctx: Context, tab: Tab, items: List<HeroItem>) = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext
        lock.withLock { saveLocked(ctx, tab, items) }
    }

    private fun saveLocked(ctx: Context, tab: Tab, items: List<HeroItem>) {
        runCatching {
            if (items.size < MIN_FULL) {
                val saved = readStack(ctx, tab).count { old -> old.title.heroUrl?.let { imageFile(ctx, it).length() > 0 } == true }
                if (saved > items.size) return
            }
            val arr = JSONArray()
            items.distinctBy { it.title.id }.take(MAX_ITEMS).forEach { arr.put(encode(it)) }
            val f = stackFile(ctx, tab)
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
            prune(ctx)
        }.onFailure { Log.w(TAG, "Saving hero failed", it) }
    }

    private fun prune(ctx: Context) {
        val keep = HashSet<String>()
        Tab.entries.forEach { t ->
            val f = stackFile(ctx, t)
            if (!f.exists()) return@forEach
            runCatching {
                val arr = JSONArray(f.readText())
                for (i in 0 until arr.length()) {
                    val item = decode(arr.getJSONObject(i))
                    item?.title?.heroUrl?.let { keep += imageFile(ctx, it).name }
                    item?.logoUrl?.let { keep += imageFile(ctx, it).name }
                }
            }
        }
        // Another tab may be keeping new art right now (it saves its stack only when done), so
        // only art that is both unreferenced and old goes. Without the grace period one tab's
        // save deleted the art another tab had just downloaded, and that tab's saved stack came
        // back empty the next time the box started offline.
        val cutoff = System.currentTimeMillis() - PRUNE_GRACE_MS
        images(ctx).listFiles()?.forEach {
            if (it.name !in keep && it.lastModified() < cutoff) it.delete()
        }
    }

    private suspend fun persist(ctx: Context, url: String, backdrop: Boolean): Boolean {
        val dst = imageFile(ctx, url)
        // Touched on reuse too, so a concurrent prune treats it as in use (see PRUNE_GRACE_MS).
        if (dst.length() > 0) return true.also { dst.setLastModified(System.currentTimeMillis()) }
        if (copyFromCoil(ctx, url, dst)) return true.also { if (backdrop) shrink(dst) }
        // Not in Coil's disk cache yet: fetch it there (tiny decode, nothing kept in memory), then copy.
        val request = ImageRequest.Builder(ctx)
            .data(url)
            .size(64, 36)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .build()
        val ok = try {
            SingletonImageLoader.get(ctx).execute(request) is SuccessResult
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        return (ok && copyFromCoil(ctx, url, dst)).also { if (it && backdrop) shrink(dst) }
    }

    /**
     * Many sources are 4K JPEGs of 1-2 MB. The kept copy only ever fills a 1080p screen, so it is
     * re-encoded at that size: a quarter of the storage, and an offline cold start decodes a
     * quarter of the pixels before the hero appears. A copy that can't be shrunk stays as it is.
     */
    private fun shrink(file: File) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= HeroGeometry.MAX_W || h <= 0) return
            var sample = 1
            while (w / (sample * 2) >= HeroGeometry.MAX_W) sample *= 2
            val src = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return
            val outW = HeroGeometry.MAX_W
            val outH = (h.toFloat() * outW / w).roundToInt().coerceAtLeast(1)
            val scaled = if (src.width == outW) src else Bitmap.createScaledBitmap(src, outW, outH, true)
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
            if (scaled !== src) scaled.recycle()
            src.recycle()
            if (tmp.length() > 0) tmp.renameTo(file) else tmp.delete()
        }.onFailure { Log.w(TAG, "Shrinking hero art failed", it) }
    }

    private fun copyFromCoil(ctx: Context, url: String, dst: File): Boolean {
        val cache = SingletonImageLoader.get(ctx).diskCache ?: return false
        val snapshot = runCatching { cache.openSnapshot(url) }.getOrNull() ?: return false
        return try {
            val tmp = File(dst.parentFile, dst.name + ".tmp")
            File(snapshot.data.toString()).copyTo(tmp, overwrite = true)
            tmp.renameTo(dst) && dst.length() > 0
        } catch (e: Exception) {
            Log.w(TAG, "Copying hero art failed", e)
            false
        } finally {
            runCatching { snapshot.close() }
        }
    }

    private fun local(f: File): String = Uri.fromFile(f).toString()

    internal fun encodeTitle(t: Title, into: JSONObject = JSONObject()): JSONObject = into
        .put("id", t.id)
        .put("tmdbId", t.tmdbId)
        .put("mediaType", t.mediaType)
        .put("name", t.name)
        .put("meta", t.meta)
        .put("overview", t.overview)
        .put("heroUrl", t.heroUrl ?: JSONObject.NULL)
        .put("cardUrl", t.cardUrl ?: JSONObject.NULL)
        .put("posterUrl", t.posterUrl ?: JSONObject.NULL)

    internal fun decodeTitle(o: JSONObject): Title? {
        val id = o.optString("id").takeIf { it.isNotEmpty() } ?: return null
        fun str(k: String): String? = if (o.isNull(k)) null else o.optString(k).takeIf { it.isNotEmpty() }
        return Title(
            id = id,
            tmdbId = o.optLong("tmdbId"),
            mediaType = o.optString("mediaType"),
            name = o.optString("name"),
            meta = o.optString("meta"),
            overview = o.optString("overview"),
            heroUrl = str("heroUrl"),
            cardUrl = str("cardUrl"),
            posterUrl = str("posterUrl"),
        )
    }

    private fun encode(h: HeroItem): JSONObject = encodeTitle(h.title)
        .put("attribution", h.attribution)
        .put("logoUrl", h.logoUrl ?: JSONObject.NULL)
        .put("providerPackage", h.providerPackage ?: JSONObject.NULL)

    private fun decode(o: JSONObject): HeroItem? {
        val title = decodeTitle(o) ?: return null
        fun str(k: String): String? = if (o.isNull(k)) null else o.optString(k).takeIf { it.isNotEmpty() }
        return HeroItem(
            title = title,
            attribution = o.optString("attribution"),
            logoUrl = str("logoUrl"),
            providerPackage = str("providerPackage"),
        )
    }

    private fun sha1(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
