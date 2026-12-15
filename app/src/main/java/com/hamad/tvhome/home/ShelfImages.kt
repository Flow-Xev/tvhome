package com.hamad.tvhome.home

import android.content.Context
import android.os.Process
import android.util.Log
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.size.Scale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import okio.Path.Companion.toOkioPath
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Every home image request is built here so a prefetch and the later on-screen load share one
 * memory-cache key (Coil keys on size). Decodes are capped to what is drawn: hero backdrops at
 * 1280×720, cards at their exact on-screen pixel size, logos at 600×240. Hardware bitmaps keep
 * decoded pixels out of the 2 GB box's Java heap, and the memory cache is held to ~40 MB.
 */
object ShelfImages {
    private const val BACKDROP_W = 1280
    private const val BACKDROP_H = 720
    private const val LOGO_W = 600
    private const val LOGO_H = 240
    private const val MEMORY_BYTES = 40L * 1024 * 1024
    private const val DISK_BYTES = 96L * 1024 * 1024
    private const val DECODE_THREADS = 2
    private const val CACHE_INDEX_PREFS = "home_image_cache_index"
    private const val CACHE_ENTRY_PREFIX = "entry:"
    private const val LAST_PRUNE_KEY = "last_prune_at"
    private const val PRUNE_INTERVAL_MS = 24L * 60 * 60 * 1000
    private const val ACCESS_TOUCH_INTERVAL_MS = 6L * 60 * 60 * 1000
    private const val TAG = "ShelfImages"

    private val maintenanceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val maintenanceScheduled = AtomicBoolean(false)

    @Volatile
    private var activeDiskCache: DiskCache? = null

    /**
     * Two background-priority threads for decoding and baking art, so image work never competes
     * with the UI and render threads on the box's four A53 cores.
     */
    val background: CoroutineDispatcher = Executors.newFixedThreadPool(DECODE_THREADS) { r ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            r.run()
        }, "home-images")
    }.asCoroutineDispatcher()

    fun install() {
        SingletonImageLoader.setSafe { ctx ->
            ImageLoader.Builder(ctx)
                .memoryCache { MemoryCache.Builder().maxSizeBytes(MEMORY_BYTES).build() }
                .diskCache {
                    DiskCache.Builder()
                        .directory(ctx.cacheDir.resolve("home_images").toOkioPath())
                        .maxSizeBytes(DISK_BYTES)
                        .build()
                        .also { cache ->
                            activeDiskCache = cache
                            schedulePrune(ctx, cache)
                        }
                }
                .allowHardware(true)
                .decoderCoroutineContext(background)
                .build()
        }
    }

    /**
     * Hero source pixels: a cached software bitmap the hero bakes its scrims into (then uploads as
     * a hardware bitmap). The baked result is also held in a small in-memory cache.
     */
    fun backdrop(context: Context, url: String): ImageRequest =
        ImageRequest.Builder(context)
            .data(url)
            .trackDiskCacheAccess(context)
            .size(BACKDROP_W, BACKDROP_H)
            .precision(Precision.INEXACT)
            .allowHardware(false)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .build()

    /** A card decoded to exactly [widthPx]×[heightPx], cropped to fill. */
    fun card(context: Context, url: String, widthPx: Int, heightPx: Int): ImageRequest =
        ImageRequest.Builder(context)
            .data(url)
            .trackDiskCacheAccess(context)
            .size(widthPx, heightPx)
            .scale(Scale.FILL)
            .precision(Precision.EXACT)
            .allowHardware(true)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .build()

    fun logo(context: Context, url: String): ImageRequest =
        ImageRequest.Builder(context)
            .data(url)
            .trackDiskCacheAccess(context)
            .size(LOGO_W, LOGO_H)
            .precision(Precision.INEXACT)
            .allowHardware(true)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .build()

    /** Warms the next hero page's title logo (its artwork is warmed by the hero itself). */
    fun prefetchLogo(context: Context, item: HeroItem?) {
        val url = item?.logoUrl ?: return
        SingletonImageLoader.get(context).enqueue(logo(context, url))
    }

    /** Records Coil's actual key only after a successful load, without changing existing cache keys. */
    private fun ImageRequest.Builder.trackDiskCacheAccess(context: Context): ImageRequest.Builder =
        listener(onSuccess = { _, result ->
            result.diskCacheKey?.let { key -> recordDiskCacheAccess(context, key) }
        })

    private fun recordDiskCacheAccess(context: Context, key: String) {
        val now = System.currentTimeMillis()
        val prefs = context.applicationContext.getSharedPreferences(CACHE_INDEX_PREFS, Context.MODE_PRIVATE)
        val preferenceKey = CACHE_ENTRY_PREFIX + key
        if (now - prefs.getLong(preferenceKey, 0L) >= ACCESS_TOUCH_INTERVAL_MS) {
            prefs.edit().putLong(preferenceKey, now).apply()
        }
        activeDiskCache?.let { schedulePrune(context, it, now) }
    }

    /** Run a small daily maintenance sweep on IO; Coil removes entries through its own LRU API. */
    private fun schedulePrune(context: Context, cache: DiskCache, now: Long = System.currentTimeMillis()) {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(CACHE_INDEX_PREFS, Context.MODE_PRIVATE)
        if (now - prefs.getLong(LAST_PRUNE_KEY, 0L) < PRUNE_INTERVAL_MS) return
        if (!maintenanceScheduled.compareAndSet(false, true)) return

        maintenanceScope.launch {
            try {
                val accesses = prefs.all.mapNotNull { (preferenceKey, value) ->
                    if (!preferenceKey.startsWith(CACHE_ENTRY_PREFIX)) return@mapNotNull null
                    val lastAccess = value as? Long ?: return@mapNotNull null
                    CachedImageAccess(preferenceKey.removePrefix(CACHE_ENTRY_PREFIX), lastAccess)
                }
                val evicted = HomeImageCachePolicy.oldestKeysToEvict(accesses, System.currentTimeMillis())
                if (evicted.isNotEmpty()) {
                    val edit = prefs.edit()
                    evicted.forEach { key ->
                        val removalCompleted = runCatching { cache.remove(key) }
                            .onFailure { Log.w(TAG, "Could not prune an expired image cache entry", it) }
                            .isSuccess
                        if (removalCompleted) edit.remove(CACHE_ENTRY_PREFIX + key)
                    }
                    edit.apply()
                }
                prefs.edit().putLong(LAST_PRUNE_KEY, System.currentTimeMillis()).apply()
            } catch (e: Exception) {
                Log.w(TAG, "Image cache maintenance failed", e)
            } finally {
                maintenanceScheduled.set(false)
            }
        }
    }
}
