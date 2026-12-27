package it.fexed.newsfeed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TopicChipAppearanceTest {
    private val fexedTopics = listOf(
        topic("ai", true), topic("tech", true), topic("space", true),
        topic("apod", false), topic("gaming", false), topic("world", false),
        topic("finance", false), topic("local", false),
    )
    private val chiaraTopics = listOf(
        topic("world", true), topic("nature", true), topic("botany", true),
        topic("animals", true), topic("veterinary", true), topic("chemistry", true),
    )

    @Test
    fun defaultHighlightsOnlyItsActualMembersInEachEdition() {
        for (topics in listOf(fexedTopics, chiaraTopics)) {
            assertEquals(TopicChipAppearance.SELECTED, appearance(Scope.Default, Scope.Default, topics))
            for (topic in topics) {
                val expected = if (topic.default) TopicChipAppearance.DEFAULT_MEMBER else TopicChipAppearance.NORMAL
                assertEquals(expected, appearance(Scope.Default, Scope.One(topic.id), topics))
            }
            assertEquals(TopicChipAppearance.NORMAL, appearance(Scope.Default, Scope.All, topics))
        }
    }

    @Test
    fun individualAndAllViewsSelectOnlyTheirOwnChip() {
        for (scope in listOf(Scope.One("ai"), Scope.All)) {
            assertEquals(TopicChipAppearance.SELECTED, appearance(scope, scope, fexedTopics))
            assertEquals(TopicChipAppearance.NORMAL, appearance(scope, Scope.Default, fexedTopics))
            assertEquals(TopicChipAppearance.NORMAL, appearance(scope, Scope.One("tech"), fexedTopics))
        }
    }

    @Test
    fun toReadDoesNotSelectOrOutlineTopicChips() {
        assertEquals(TopicChipAppearance.NORMAL, appearance(Scope.Default, Scope.Default, fexedTopics, true))
        assertEquals(TopicChipAppearance.NORMAL, appearance(Scope.Default, Scope.One("ai"), fexedTopics, true))
        assertEquals(TopicChipAppearance.NORMAL, appearance(Scope.All, Scope.All, fexedTopics, true))
    }

    @Test
    fun pinnedToReadDoesNotShiftTopicScrollIndexes() {
        val scopes = listOf(Scope.Default, Scope.One("ai"), Scope.One("tech"), Scope.All)
        assertEquals(0, selectedTopicIndex(scopes, Scope.Default, false))
        assertEquals(2, selectedTopicIndex(scopes, Scope.One("tech"), false))
        assertEquals(3, selectedTopicIndex(scopes, Scope.All, false))
        assertNull(selectedTopicIndex(scopes, Scope.One("unknown"), false))
        assertNull(selectedTopicIndex(scopes, Scope.Default, true))
    }

    @Test
    fun badgeShowsZeroAndCapsLargeCounts() {
        assertEquals("0", savedItemBadgeText(0))
        assertEquals("1", savedItemBadgeText(1))
        assertEquals("99", savedItemBadgeText(99))
        assertEquals("99+", savedItemBadgeText(100))
    }

    private fun appearance(scope: Scope, chip: Scope, topics: List<Topic>, toRead: Boolean = false) =
        topicChipAppearance(scope, chip, toRead, topics)

    private fun topic(id: String, default: Boolean) = Topic(id, id, 0, default, false)
}
