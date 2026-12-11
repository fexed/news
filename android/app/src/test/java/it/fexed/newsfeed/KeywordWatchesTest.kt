package it.fexed.newsfeed

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeywordWatchesTest {
    @Test
    fun matchesTitleTextCaseInsensitively() {
        assertTrue(hasWatchedKeyword("NASA launches Artemis mission", listOf("artemis", "other")))
        assertTrue(hasWatchedKeyword("A new Pokémon game", listOf("POKÉMON")))
        assertFalse(hasWatchedKeyword("NASA launches a mission", listOf("Artemis")))
    }

    @Test
    fun emptyKeywordsDoNotMatchEveryTitle() {
        assertFalse(hasWatchedKeyword("Any title", emptyList()))
        assertFalse(hasWatchedKeyword("Any title", listOf("", "   ")))
    }

    @Test
    fun duplicateKeywordsIgnoreCaseAndSurroundingInputWhitespace() {
        assertTrue(keywordAlreadyWatched("  ARTEMIS  ", listOf("Artemis")))
        assertFalse(keywordAlreadyWatched("Artemis II", listOf("Artemis")))
    }
}
