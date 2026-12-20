package com.hamad.tvhome.home

import android.content.Context
import android.net.Uri
import android.util.Log
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * The last hero stack that loaded, kept per tab in `filesDir/hero` (not the cache dir, so neither
 * the system nor Coil's LRU can evict it): one JSON file of real TMDB metadata per tab plus a
 * private copy of each backdrop and title logo. Home shows it the instant it starts, and keeps
 * showing it while the network is slow or down, so the hero is never empty once it has loaded once.
 */
object HeroStore {
    private const val TAG = "HeroStore"
    private const val MAX_ITEMS = 12

    private fun root(ctx: Context) = File(ctx.applicationContext.filesDir, "hero").apply { mkdirs() }
    private fun images(ctx: Context) = File(root(ctx), "img").apply { mkdirs() }
    private fun stackFile(ctx: Context, tab: Tab) = File(root(ctx), "${tab.name.lowercase()}.json")
    private fun imageFile(ctx: Context, url: String) = File(images(ctx), sha1(url) + ".img")

    /** The saved stack for [tab], its art pointing at the local copies. Items whose art is gone are dropped. */
    suspend fun load(ctx: Context, tab: Tab): List<HeroItem> = withContext(Dispatchers.IO) {
        val f = stackFile(ctx, tab)
        if (!f.exists()) return@withContext emptyList()
        runCatching {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).mapNotNull { i ->
                val item = decode(arr.getJSONObject(i)) ?: return@mapNotNull null
                val hero = item.title.heroUrl?.let { imageFile(ctx, it) }?.takeIf { it.length() > 0 } ?: return@mapNotNull null
                val logo = item.logoUrl?.let { url -> imageFile(ctx, url).takeIf { it.length() > 0 }?.let(::local) ?: url }
                item.copy(title = item.title.copy(heroUrl = local(hero)), logoUrl = logo)
            }
        }.onFailure { Log.w(TAG, "Saved hero unreadable", it) }.getOrDefault(emptyList())
    }

    /**
     * Makes sure [item]'s backdrop (and logo, if any) has a local copy, downloading it if Coil's
     * disk cache does not have it yet. True when the backdrop is safely kept, so the item can be
     * shown without waiting on the network.
     */
    suspend fun keep(ctx: Context, item: HeroItem): Boolean = withContext(Dispatchers.IO) {
        val url = item.title.heroUrl ?: return@withContext false
        if (!persist(ctx, url)) return@withContext false
        item.logoUrl?.let { persist(ctx, it) }
        true
    }

    /** Saves [items] (already kept) as [tab]'s stack, then deletes art no tab refers to any more. */
    suspend fun save(ctx: Context, tab: Tab, items: List<HeroItem>) = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext
        runCatching {
            val arr = JSONArray()
            items.take(MAX_ITEMS).forEach { arr.put(encode(it)) }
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
        images(ctx).listFiles()?.forEach { if (it.name !in keep) it.delete() }
    }

    private suspend fun persist(ctx: Context, url: String): Boolean {
        val dst = imageFile(ctx, url)
        if (dst.length() > 0) return true
        if (copyFromCoil(ctx, url, dst)) return true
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
        return ok && copyFromCoil(ctx, url, dst)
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

    private fun encode(h: HeroItem): JSONObject = JSONObject()
        .put("id", h.title.id)
        .put("tmdbId", h.title.tmdbId)
        .put("mediaType", h.title.mediaType)
        .put("name", h.title.name)
        .put("meta", h.title.meta)
        .put("overview", h.title.overview)
        .put("heroUrl", h.title.heroUrl ?: JSONObject.NULL)
        .put("cardUrl", h.title.cardUrl ?: JSONObject.NULL)
        .put("posterUrl", h.title.posterUrl ?: JSONObject.NULL)
        .put("attribution", h.attribution)
        .put("logoUrl", h.logoUrl ?: JSONObject.NULL)
        .put("providerPackage", h.providerPackage ?: JSONObject.NULL)

    private fun decode(o: JSONObject): HeroItem? {
        val id = o.optString("id").takeIf { it.isNotEmpty() } ?: return null
        fun str(k: String): String? = if (o.isNull(k)) null else o.optString(k).takeIf { it.isNotEmpty() }
        return HeroItem(
            title = Title(
                id = id,
                tmdbId = o.optLong("tmdbId"),
                mediaType = o.optString("mediaType"),
                name = o.optString("name"),
                meta = o.optString("meta"),
                overview = o.optString("overview"),
                heroUrl = str("heroUrl"),
                cardUrl = str("cardUrl"),
                posterUrl = str("posterUrl"),
            ),
            attribution = o.optString("attribution"),
            logoUrl = str("logoUrl"),
            providerPackage = str("providerPackage"),
        )
    }

    private fun sha1(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
