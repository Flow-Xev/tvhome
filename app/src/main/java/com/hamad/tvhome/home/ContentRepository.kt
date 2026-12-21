package com.hamad.tvhome.home

import android.util.Log
import com.hamad.tvhome.tmdb.TmdbClient
import com.hamad.tvhome.tmdb.TmdbItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.Calendar
import kotlin.random.Random

/** A streaming service we can both query on TMDB and open on the box. */
data class Provider(val tmdbId: Int, val name: String, val packageName: String)

object Providers {
    val all = listOf(
        Provider(TmdbClient.PROVIDER_NETFLIX, "Netflix", "com.netflix.ninja"),
        Provider(TmdbClient.PROVIDER_PRIME, "Prime Video", "com.amazon.amazonvideo.livingroom"),
        Provider(TmdbClient.PROVIDER_DISNEY, "Disney+", "com.disney.disneyplus"),
        Provider(TmdbClient.PROVIDER_APPLE_TV, "Apple TV+", "com.apple.atve.androidtv.appletv"),
    )

    /** TMDB provider id → package, including ids that share an app (Prime's 119). */
    private val packages = all.associate { it.tmdbId to it.packageName } + mapOf(
        PRIME_ALT to "com.amazon.amazonvideo.livingroom",
        YOUTUBE to YOUTUBE_PACKAGE,
    )

    fun packageFor(tmdbProviderId: Int): String? = packages[tmdbProviderId]

    const val YOUTUBE_PACKAGE = "com.google.android.youtube.tv"
    private const val PRIME_ALT = 119
    private const val YOUTUBE = 192
}

/**
 * Builds each tab's hero carousel and rows from TMDB. Never throws: a dead network or a missing
 * token yields empty lists, which the UI turns into its apps-first layout.
 */
class ContentRepository(private val tmdb: TmdbClient) {

    suspend fun hero(tab: Tab, region: String, installed: Set<String>): List<HeroItem> = safe {
        val picks = when (tab) {
            Tab.Home -> freshHero(listOf("movie", "tv"))
            Tab.Movies -> freshHero(listOf("movie"))
            Tab.Shows -> freshHero(listOf("tv"))
            Tab.Apps -> emptyList()
        }
        coroutineScope {
            picks.map { (item, provider) -> async { heroItem(item, provider) } }.awaitAll()
        }
    }

    // A failed logo lookup only costs that page its logo (the title text shows), never the hero.
    private suspend fun safeLogo(item: TmdbItem): String? = try {
        TmdbClient.image(tmdb.logoPath(item), LOGO_SIZE)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Hero logo failed", e)
        null
    }

    suspend fun rows(tab: Tab, region: String, installed: Set<String>): List<ContentRow> = safe {
        coroutineScope {
            specs(tab, installed).map { spec -> async { spec.load(region) } }.awaitAll().filterNotNull()
        }
    }

    /** How many rows [rows] asks for on [tab]; a set much shorter than this came over a poor link. */
    fun expectedRows(tab: Tab, installed: Set<String>): Int = specs(tab, installed).size

    // ── Hero ─────────────────────────────────────────────────────────────────────────────────

    /**
     * A different hero every time: a random mix of chart pages, genres, recent years and
     * top-rated titles, shuffled, so opening the TV never shows the same lineup twice.
     */
    private suspend fun freshHero(types: List<String>): List<Pair<TmdbItem, Provider?>> = coroutineScope {
        val rnd = Random(System.nanoTime())
        val year = Calendar.getInstance().get(Calendar.YEAR)
        val sources = types.flatMap { type ->
            val genres = if (type == "movie") HERO_MOVIE_GENRES else HERO_TV_GENRES
            listOf(
                async { tmdb.browse(type, "top", "skip=" + listOf(0, 0, 50, 100).random(rnd)) },
                async { tmdb.browse(type, "top", "genre=" + genres.random(rnd)) },
                async { tmdb.browse(type, "top", "genre=" + genres.random(rnd) + "&skip=" + listOf(0, 50).random(rnd)) },
                async { tmdb.browse(type, "year", "genre=" + (year - rnd.nextInt(0, 3))) },
                async { tmdb.browse(type, "imdbRating", "skip=" + listOf(0, 50, 100, 150).random(rnd)) },
            )
        }
        val fetched = sources.awaitAll().flatten().ifEmpty {
            // Every randomised page failed or was empty: fall back to the plain popularity chart.
            types.map { type -> async { tmdb.browse(type, "top") } }.awaitAll().flatten()
        }
        val pool = fetched
            .filter { it.backdropPath != null && it.overview.isNotBlank() }
            .distinctBy(::key)
            .shuffled(rnd)
        // Lead with something popular, then mix in the rest.
        pool.sortedByDescending { if (it.rating >= 7.0) rnd.nextFloat() + 0.5f else rnd.nextFloat() }
            .take(HERO_COUNT)
            .map { it to null }
    }

    private suspend fun heroItem(item: TmdbItem, provider: Provider?): HeroItem = HeroItem(
        title = title(item),
        attribution = provider?.let { "Featured on ${it.name}" } ?: "",
        logoUrl = safeLogo(item),
        providerPackage = provider?.packageName,
    )

    // ── Rows ─────────────────────────────────────────────────────────────────────────────────

    private inner class RowSpec(
        val id: String,
        val heading: String,
        val style: CardStyle,
        val fetch: suspend (region: String) -> List<TmdbItem>,
    ) {
        suspend fun load(region: String): ContentRow? {
            val items = fetch(region)
                .filter { if (style == CardStyle.Poster) it.posterPath != null else it.backdropPath != null }
                .distinctBy(::key)
                .take(ROW_MAX)
                .map(::title)
            return if (items.size < ROW_MIN) null else ContentRow(id, heading, style, items)
        }
    }

    private fun specs(tab: Tab, installed: Set<String>): List<RowSpec> = when (tab) {
        Tab.Home -> buildList {
            val rnd = Random(System.nanoTime())
            val year = Calendar.getInstance().get(Calendar.YEAR)
            add(RowSpec("home/trending", "Trending Now", CardStyle.Landscape) { tmdb.trending("all", "day") })
            add(RowSpec("home/movies", "Popular Movies", CardStyle.Poster) { homeMovies() })
            val mg = HERO_MOVIE_GENRES.shuffled(rnd).take(2)
            val tg = HERO_TV_GENRES.shuffled(rnd).first()
            add(RowSpec("home/new", "New in $year", CardStyle.Landscape) {
                tmdb.browse("movie", "year", "genre=$year").ifEmpty { tmdb.browse("movie", "year", "genre=${year - 1}") }.shuffled(rnd)
            })
            add(RowSpec("home/tv", "Popular TV Shows", CardStyle.Poster) { tmdb.popular("tv") })
            add(RowSpec("home/g-${mg[0]}", "${mg[0]} Movies", CardStyle.Landscape) { tmdb.browse("movie", "top", "genre=${mg[0]}").shuffled(rnd) })
            add(RowSpec("home/tg-$tg", "$tg Shows", CardStyle.Poster) { tmdb.browse("tv", "top", "genre=$tg").shuffled(rnd) })
            add(RowSpec("home/g-${mg[1]}", "${mg[1]} Movies", CardStyle.Poster) { tmdb.browse("movie", "top", "genre=${mg[1]}").shuffled(rnd) })
            add(RowSpec("home/rated", "Top Rated Movies", CardStyle.Landscape) { tmdb.topRated("movie") })
        }
        Tab.Movies -> listOf(
            RowSpec("movie/trending", "Trending Movies", CardStyle.Landscape) { tmdb.trending("movie", "day") },
            RowSpec("movie/top", "Top Rated", CardStyle.Poster) { tmdb.topRated("movie") },
        ) + genreRows("movie", MOVIE_GENRES)
        Tab.Shows -> listOf(
            RowSpec("tv/trending", "Trending Shows", CardStyle.Landscape) { tmdb.trending("tv", "day") },
            RowSpec("tv/top", "Top Rated", CardStyle.Poster) { tmdb.topRated("tv") },
        ) + genreRows("tv", TV_GENRES)
        Tab.Apps -> emptyList()
    }

    private fun genreRows(type: String, genres: List<Genre>) = genres.map { g ->
        RowSpec("$type/g${g.id}", g.name, g.style) { tmdb.byGenre(type, g.id) }
    }

    /** A provider's catalogue in [region], falling back to the US one when the region has none. */
    private suspend fun providerTitles(providerId: Int, region: String): List<TmdbItem> {
        val local = providerMix(providerId, region)
        return if (local.isNotEmpty() || region == FALLBACK_REGION) local else providerMix(providerId, FALLBACK_REGION)
    }

    private suspend fun providerMix(id: Int, region: String): List<TmdbItem> = coroutineScope {
        val tv = async { tmdb.onProvider(id, "tv", region) }
        val movie = async { tmdb.onProvider(id, "movie", region) }
        ShelfFormat.interleave(tv.await(), movie.await())
    }

    /**
     * Read three pages of the real popular-movie catalogue together. Later pages provide fallback
     * candidates when an earlier item has no poster, without serial network waits.
     */
    private suspend fun homeMovies(): List<TmdbItem> = coroutineScope {
        val pages = HomeMovieCatalog.pageBatches().flatMap { batch ->
            batch.map { offset ->
                async { tmdb.browse("movie", "top", "skip=$offset") }
            }.awaitAll()
        }
        HomeMovieCatalog.posterCandidates(pages, ROW_MAX)
    }

    // ── Formatting ───────────────────────────────────────────────────────────────────────────

    private fun title(item: TmdbItem) = Title(
        id = key(item),
        tmdbId = item.id,
        mediaType = item.mediaType,
        name = item.title,
        meta = ShelfFormat.meta(item),
        overview = item.overview,
        heroUrl = TmdbClient.image(item.backdropPath, HERO_SIZE),
        cardUrl = TmdbClient.image(item.backdropPath, CARD_SIZE),
        posterUrl = TmdbClient.image(item.posterPath, POSTER_SIZE),
    )

    private fun key(item: TmdbItem) = "${item.mediaType}/${item.id}"

    private fun List<TmdbItem>.usable(max: Int) =
        filter { it.backdropPath != null && (it.mediaType == "movie" || it.mediaType == "tv") }
            .distinctBy(::key)
            .take(max)

    private suspend fun <T> safe(block: suspend () -> List<T>): List<T> = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Content load failed", e)
        emptyList()
    }

    private data class Genre(val id: Int, val name: String, val style: CardStyle = CardStyle.Landscape)

    private companion object {
        const val TAG = "HomeContent"
        const val FALLBACK_REGION = "US"
        const val HERO_COUNT = 10
        const val PICKS_PER_PROVIDER = 2
        const val ROW_MAX = 20
        const val ROW_MIN = 4
        const val HERO_SIZE = "w1280"
        const val CARD_SIZE = "w780"
        const val POSTER_SIZE = "w342"
        const val LOGO_SIZE = "w500"

        val HERO_MOVIE_GENRES = listOf(
            "Action", "Adventure", "Animation", "Comedy", "Crime", "Drama", "Fantasy",
            "Horror", "Mystery", "Romance", "Sci-Fi", "Thriller", "Family",
        )
        val HERO_TV_GENRES = listOf(
            "Action", "Animation", "Comedy", "Crime", "Drama", "Fantasy", "Mystery", "Sci-Fi", "Thriller",
        )

        val MOVIE_GENRES = listOf(
            Genre(28, "Action"),
            Genre(35, "Comedy"),
            Genre(878, "Science Fiction", CardStyle.Poster),
            Genre(18, "Drama"),
            Genre(16, "Animation"),
        )
        val TV_GENRES = listOf(
            Genre(18, "Drama"),
            Genre(35, "Comedy"),
            Genre(80, "Crime", CardStyle.Poster),
            Genre(10765, "Sci-Fi & Fantasy"),
            Genre(16, "Animation"),
        )
    }
}

/** Pure catalog selection so batching and missing-poster fallbacks stay deterministic and tested. */
internal object HomeMovieCatalog {
    private const val BATCH_SIZE = 3
    private val PAGE_OFFSETS = listOf(0, 50, 100)

    fun pageBatches(): List<List<Int>> = PAGE_OFFSETS.chunked(BATCH_SIZE)

    fun posterCandidates(pages: List<List<TmdbItem>>, limit: Int): List<TmdbItem> =
        pages.asSequence()
            .flatten()
            .filter { it.mediaType == "movie" && it.posterPath != null }
            .distinctBy { it.id }
            .take(limit.coerceAtLeast(0))
            .toList()
}
