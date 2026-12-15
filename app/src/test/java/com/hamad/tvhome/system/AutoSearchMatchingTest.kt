package com.hamad.tvhome.system

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoSearchMatchingTest {
    @Test
    fun `title comparison ignores case and punctuation but requires the whole title`() {
        assertTrue(isExactSearchTitle("Spider-Man: Across the Spider-Verse", "spider man across the spider verse"))
        assertTrue(isExactSearchTitle("Dune", "DUNE"))
        assertFalse(isExactSearchTitle("Dune", "Dune: Part Two"))
        assertFalse(isExactSearchTitle("Dune", "Duneland"))
        assertFalse(isExactSearchTitle("", ""))
    }

    @Test
    fun `search controls exclude headings and results that merely start with search`() {
        assertTrue(isSearchControlLabel("Search"))
        assertTrue(isSearchControlLabel("Search Movies"))
        assertTrue(isSearchControlLabel("search_button"))
        assertFalse(isSearchControlLabel("Search results"))
        assertFalse(isSearchControlLabel("The Searchers"))
        assertFalse(isSearchControlLabel("Dune search result"))
    }
}
