package com.hamad.tvhome.home

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
