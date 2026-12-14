package com.hamad.tvhome.tmdb

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * One movie or show. The class keeps its historical name, but the data now comes from Cinemeta
 * (Stremio's public metadata catalogue), which is free and needs no API key or account.
 *
 * [id] is the numeric part of the IMDb id (tt0111161 -> 111161). [backdropPath], [posterPath] and
 * [logoUrl] are full https URLs on images.metahub.space.
 */
data class TmdbItem(
    val id: Long,
    /** "movie" or "tv". */
    val mediaType: String,
    val title: String,
    val overview: String,
    val backdropPath: String?,
    val posterPath: String?,
    val year: String?,
    val genres: List<String>,
    val rating: Double,
    val logoUrl: String? = null,
)

/**
 * Key-free content client backed by Cinemeta (v3-cinemeta.strem.io). All calls are suspend, run
 * on IO, and return empty results instead of throwing when the network is down.
 *
 * Public signatures match the old TMDB client so the rest of the app is unchanged. Cinemeta has
 * no per-streaming-service catalogues, so [onProvider] and [watchProviders] return nothing and
 * those rows simply don't appear; Play falls back to the trailer.
 */
class TmdbClient private constructor(context: Context) {
    private val http = OkHttpClient.Builder()
        .cache(Cache(File(context.cacheDir, "cinemeta"), CACHE_BYTES))
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /** Always true: no key needed. */
    val isConfigured: Boolean get() = true

    /** Cinemeta's "top" catalogue is its popularity chart; used for trending. */
    suspend fun trending(mediaType: String = "all", window: String = "week"): List<TmdbItem> =
        if (mediaType == "all") mixed("top") else catalog(mediaType, "top")

    /**
     * Any Cinemeta catalogue page: [catalogId] is top, imdbRating or year; [extra] like
     * "genre=Action&skip=50" (year catalogue: "genre=2025").
     */
    suspend fun browse(mediaType: String, catalogId: String, extra: String? = null): List<TmdbItem> =
        catalog(mediaType, catalogId, extra)

    /** Not available without a key-based provider; rows that use it are dropped. */
    @Suppress("UNUSED_PARAMETER")
    suspend fun onProvider(providerId: Int, mediaType: String, region: String): List<TmdbItem> = emptyList()

    suspend fun popular(mediaType: String): List<TmdbItem> = catalog(mediaType, "top")

    suspend fun topRated(mediaType: String): List<TmdbItem> = catalog(mediaType, "imdbRating")

    /** Popular titles in one genre. Accepts the old TMDB genre ids and maps them to Cinemeta names. */
    suspend fun byGenre(mediaType: String, genreId: Int): List<TmdbItem> {
        val name = GENRES[genreId] ?: return emptyList()
        return catalog(mediaType, "top", "genre=" + enc(name))
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun watchProviders(id: Long, mediaType: String, region: String): List<Int> = emptyList()

    suspend fun search(query: String): List<TmdbItem> {
        if (query.isBlank()) return emptyList()
        val extra = "search=" + enc(query.trim())
        return coroutineScope {
            val movies = async { catalog("movie", "top", extra, base = API) }
            val shows = async { catalog("tv", "top", extra, base = API) }
            interleave(movies.await(), shows.await())
        }
    }

    /** One title by id, used when another surface hands over an id. */
    suspend fun details(id: Long, mediaType: String): TmdbItem? {
        val json = get("$API/meta/${stremioType(mediaType)}/${imdb(id)}.json") ?: return null
        return json.optJSONObject("meta")?.let { parse(it, mediaType) }
    }

    /** The title-logo URL (already absolute). */
    suspend fun logoPath(item: TmdbItem): String? = item.logoUrl ?: "$IMG/logo/medium/${imdb(item.id)}/img"

    // ── Internals ────────────────────────────────────────────────────────────────────────────

    private suspend fun mixed(catalogId: String): List<TmdbItem> = coroutineScope {
        val m = async { catalog("movie", catalogId) }
        val t = async { catalog("tv", catalogId) }
        interleave(m.await(), t.await())
    }

    private suspend fun catalog(
        mediaType: String,
        catalogId: String,
        extra: String? = null,
        base: String = CATALOGS,
    ): List<TmdbItem> {
        val type = stremioType(mediaType)
        val path = if (extra == null) "$catalogId.json" else "$catalogId/$extra.json"
        val url = if (base == CATALOGS) "$CATALOGS/$catalogId/catalog/$type/$path" else "$base/catalog/$type/$path"
        val json = get(url) ?: return emptyList()
        val metas = json.optJSONArray("metas") ?: return emptyList()
        return (0 until metas.length()).mapNotNull { parse(metas.getJSONObject(it), mediaType) }
    }

    private fun parse(o: JSONObject, forcedType: String?): TmdbItem? {
        val imdbId = o.optString("imdb_id").ifEmpty { o.optString("id") }
        if (!imdbId.startsWith("tt")) return null
        val num = imdbId.removePrefix("tt").toLongOrNull() ?: return null
        val type = forcedType?.let { if (it == "series") "tv" else it }
            ?: when (o.optString("type")) { "series" -> "tv"; "movie" -> "movie"; else -> return null }
        val title = o.optString("name").ifEmpty { return null }
        val year = (o.optString("year").ifEmpty { o.optString("releaseInfo") }).take(4).takeIf { it.length == 4 && it.all(Char::isDigit) }
        val genresArr = o.optJSONArray("genres") ?: o.optJSONArray("genre") ?: JSONArray()
        return TmdbItem(
            id = num,
            mediaType = type,
            title = title,
            overview = o.optString("description").takeIf { it != "null" }.orEmpty(),
            backdropPath = o.optString("background").takeIf { it.startsWith("http") }
                ?.replace("/background/medium/", "/background/large/"),
            posterPath = o.optString("poster").takeIf { it.startsWith("http") }
                ?.replace("/poster/small/", "/poster/medium/"),
            year = year,
            genres = (0 until genresArr.length()).map { genresArr.optString(it) }.filter { it.isNotBlank() },
            rating = o.optString("imdbRating").toDoubleOrNull() ?: 0.0,
            logoUrl = o.optString("logo").takeIf { it.startsWith("http") },
        )
    }

    private suspend fun get(url: String): JSONObject? = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).header("Accept", "application/json").build()
        try {
            http.newCall(req).execute().use { res ->
                if (!res.isSuccessful) {
                    Log.w(TAG, "Cinemeta ${res.code} for $url")
                    null
                } else {
                    res.body?.string()?.let(::JSONObject)
                }
            }
        } catch (e: IOException) {
            Log.w(TAG, "Cinemeta request failed: $url", e)
            null
        } catch (e: org.json.JSONException) {
            Log.w(TAG, "Cinemeta bad JSON: $url", e)
            null
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Bad URL: $url", e)
            null
        }
    }

    private fun <T> interleave(a: List<T>, b: List<T>): List<T> {
        val out = ArrayList<T>(a.size + b.size)
        for (i in 0 until maxOf(a.size, b.size)) {
            a.getOrNull(i)?.let(out::add)
            b.getOrNull(i)?.let(out::add)
        }
        return out
    }

    private fun stremioType(mediaType: String) = if (mediaType == "tv" || mediaType == "series") "series" else "movie"

    private fun imdb(id: Long) = "tt" + id.toString().padStart(7, '0')

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    companion object {
        private const val TAG = "Cinemeta"
        private const val API = "https://v3-cinemeta.strem.io"
        private const val CATALOGS = "https://cinemeta-catalogs.strem.io"
        private const val IMG = "https://images.metahub.space"
        private const val CACHE_BYTES = 16L * 1024 * 1024

        // Kept so existing provider definitions compile; Cinemeta has no provider catalogues.
        const val PROVIDER_NETFLIX = 8
        const val PROVIDER_PRIME = 9
        const val PROVIDER_DISNEY = 337
        const val PROVIDER_APPLE_TV = 350

        /** Old TMDB genre ids used by the rows, mapped to Cinemeta genre names. */
        private val GENRES = mapOf(
            28 to "Action",
            12 to "Adventure",
            16 to "Animation",
            35 to "Comedy",
            80 to "Crime",
            99 to "Documentary",
            18 to "Drama",
            10751 to "Family",
            14 to "Fantasy",
            36 to "History",
            27 to "Horror",
            9648 to "Mystery",
            10749 to "Romance",
            878 to "Sci-Fi",
            10765 to "Sci-Fi",
            53 to "Thriller",
            10752 to "War",
            37 to "Western",
        )

        /** Images are already absolute URLs; the size argument is ignored. */
        @Suppress("UNUSED_PARAMETER")
        fun image(path: String?, size: String = "w1280"): String? = path?.takeIf { it.startsWith("http") }

        @Volatile private var instance: TmdbClient? = null

        fun get(context: Context): TmdbClient =
            instance ?: synchronized(this) {
                instance ?: TmdbClient(context.applicationContext).also { instance = it }
            }
    }
}
