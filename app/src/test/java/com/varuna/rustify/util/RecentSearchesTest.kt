package com.varuna.rustify.util

import com.varuna.rustify.bridge.FullTrack
import org.junit.Assert.assertEquals
import org.junit.Test

class RecentSearchesTest {
    private fun words(vararg text: String) = text.map { Recent(it) }

    @Test
    fun newestFirst() {
        assertEquals(words("b", "a"), RecentSearches.push(words("a"), Recent("b")))
    }

    @Test
    fun repeatedQueryMovesToTopOnce() {
        assertEquals(words("Rosalia", "stromae"), RecentSearches.push(words("stromae", "rosalia"), Recent("Rosalia")))
    }

    @Test
    fun blankIsIgnoredAndSpacesCollapse() {
        assertEquals(words("a"), RecentSearches.push(words("a"), Recent("   ")))
        assertEquals("daft punk", RecentSearches.push(emptyList(), Recent("  daft   punk ")).first().name)
    }

    @Test
    fun keepsAtMostMax() {
        val full = (1..RecentSearches.MAX).map { Recent("q$it") }
        val next = RecentSearches.push(full, Recent("new"))
        assertEquals(RecentSearches.MAX, next.size)
        assertEquals("new", next.first().name)
        assertEquals("q${RecentSearches.MAX - 1}", next.last().name)
    }

    @Test
    fun aSongAndItsNameTypedAreTwoThings() {
        val song = Recent("Hello", Recent.Kind.TRACK, id = "t1", track = FullTrack(id = "t1", name = "Hello"))
        val both = RecentSearches.push(words("hello"), song)
        assertEquals(2, both.size)
        assertEquals(both, RecentSearches.push(both, song))
    }

    @Test
    fun whatIsStoredComesBackAndSoDoTheWordsOfOlderVersions() {
        val items = listOf(Recent("Hello", Recent.Kind.TRACK, "t1", "Adele", "http://x/y.jpg", FullTrack(id = "t1", name = "Hello")), Recent("adele"))
        assertEquals(items, RecentSearches.parse(RecentSearches.store(items)))
        assertEquals(words("a", "b"), RecentSearches.parse("""["a","b"]"""))
    }
}
