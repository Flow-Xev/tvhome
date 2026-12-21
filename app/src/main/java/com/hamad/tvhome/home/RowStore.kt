package com.hamad.tvhome.home

import android.content.Context
import android.util.Log
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The last rows that loaded, per tab, in `filesDir/rows`: real titles with their names, meta and
 * artwork URLs. Their pictures come from the image disk cache (kept for 60 days), so with no
 * network Home still opens on full rows under the saved hero instead of placeholders.
 */
object RowStore {
    private const val TAG = "RowStore"
    /** Cards per row warmed before new rows replace the shown ones (about a screen's width). */
    private const val PREFETCH_PER_ROW = 7
    private const val PREFETCH_PARALLEL = 4
    private const val PREFETCH_TIMEOUT_MS = 25_000L

    private fun file(ctx: Context, tab: Tab) =
        File(File(ctx.applicationContext.filesDir, "rows").apply { mkdirs() }, "${tab.name.lowercase()}.json")

    /** Synchronous on purpose: a few KB, read once before the first frame. */
    fun loadNow(ctx: Context, tab: Tab): List<ContentRow> {
        val f = file(ctx, tab)
        if (!f.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                val items = o.optJSONArray("items") ?: return@mapNotNull null
                val titles = (0 until items.length()).mapNotNull { HeroStore.decodeTitle(items.getJSONObject(it)) }
                if (titles.isEmpty()) return@mapNotNull null
                ContentRow(
                    id = o.optString("id"),
                    heading = o.optString("heading"),
                    style = runCatching { CardStyle.valueOf(o.optString("style")) }.getOrDefault(CardStyle.Landscape),
                    items = titles,
                )
            }
        }.onFailure { Log.w(TAG, "Saved rows unreadable", it) }.getOrDefault(emptyList())
    }

    /**
     * Puts the first cards of each row into the image disk cache (bytes only, nothing decoded
     * into memory), so new rows appear with their pictures and stay available offline. Gives up
     * quietly after [PREFETCH_TIMEOUT_MS]: a slow link must not hold the new rows back forever.
     */
    suspend fun prefetch(ctx: Context, rows: List<ContentRow>) = withContext(Dispatchers.IO) {
        val urls = rows.flatMap { r ->
            r.items.take(PREFETCH_PER_ROW).mapNotNull { if (r.style == CardStyle.Poster) it.posterUrl else it.cardUrl }
        }.distinct().filterNot { ShelfImages.isOnDisk(ctx, it) }
        if (urls.isEmpty()) return@withContext
        val loader = SingletonImageLoader.get(ctx)
        val gate = Semaphore(PREFETCH_PARALLEL)
        withTimeoutOrNull(PREFETCH_TIMEOUT_MS) {
            coroutineScope {
                urls.forEach { url ->
                    launch {
                        gate.withPermit {
                            val request = ImageRequest.Builder(ctx)
                                .data(url)
                                .size(64, 36)
                                .memoryCachePolicy(CachePolicy.DISABLED)
                                .diskCachePolicy(CachePolicy.ENABLED)
                                .build()
                            try {
                                loader.execute(request)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w(TAG, "Row art prefetch failed", e)
                            }
                        }
                    }
                }
            }
        }
    }

    suspend fun save(ctx: Context, tab: Tab, rows: List<ContentRow>) = withContext(Dispatchers.IO) {
        if (rows.isEmpty()) return@withContext
        runCatching {
            val arr = JSONArray()
            rows.forEach { r ->
                val items = JSONArray()
                r.items.forEach { items.put(HeroStore.encodeTitle(it)) }
                arr.put(JSONObject().put("id", r.id).put("heading", r.heading).put("style", r.style.name).put("items", items))
            }
            val f = file(ctx, tab)
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }.onFailure { Log.w(TAG, "Saving rows failed", it) }
    }
}
