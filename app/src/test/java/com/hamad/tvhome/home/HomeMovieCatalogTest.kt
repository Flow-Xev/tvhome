package com.hamad.tvhome.home

import com.hamad.tvhome.tmdb.TmdbItem
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeMovieCatalogTest {
    @Test
    fun pageBatchesLoadThreeCatalogOffsetsTogether() {
        assertEquals(listOf(listOf(0, 50, 100)), HomeMovieCatalog.pageBatches())
        assertEquals(3, HomeMovieCatalog.pageBatches().single().size)
    }

    @Test
    fun posterCandidatesSkipMissingArtAndDuplicatesAndUseFallbackPages() {
        val firstPage = listOf(
            item(id = 1, poster = null),
            item(id = 2),
            item(id = 3),
        )
        val fallbackPage = listOf(
            item(id = 2), // Duplicate from an earlier page.
            item(id = 4),
            item(id = 5, mediaType = "tv"),
            item(id = 6),
        )

        val candidates = HomeMovieCatalog.posterCandidates(listOf(firstPage, fallbackPage), limit = 3)

        assertEquals(listOf(2L, 3L, 4L), candidates.map { it.id })
    }

    @Test
    fun posterCandidatesHonorNonNegativeLimit() {
        val pages = listOf(listOf(item(id = 1), item(id = 2)))

        assertEquals(emptyList<TmdbItem>(), HomeMovieCatalog.posterCandidates(pages, limit = 0))
    }

    private fun item(id: Long, poster: String? = "/poster/$id", mediaType: String = "movie") = TmdbItem(
        id = id,
        mediaType = mediaType,
        title = "Title $id",
        overview = "",
        backdropPath = null,
        posterPath = poster,
        year = null,
        genres = emptyList(),
        rating = 0.0,
    )
}
