package it.fexed.newsfeed

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SavedItemsRepositoryTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun roundTripsCompleteArticleSnapshots() {
        val saved = listOf(
            item("one").copy(description = "<p>Publisher excerpt</p>"),
            item("two"),
        )

        assertEquals(saved, decodeSavedItems(json, json.encodeToString(saved)))
    }

    @Test
    fun mergeKeepsExistingOrderAndDoesNotDuplicateStories() {
        val original = item("one")
        val updated = original.copy(title = "Updated headline")
        val another = item("two")

        assertEquals(
            listOf(original, another),
            mergeSavedItems(listOf(original), listOf(updated, another, another)),
        )
    }

    @Test
    fun removesOnlySelectedSavedStories() {
        val saved = listOf(item("one"), item("two"), item("three"))

        assertEquals(
            listOf(item("one"), item("three")),
            removeSavedItems(saved, setOf("two", "missing")),
        )
    }

    @Test
    fun selectionTogglesItemsWithoutDroppingOtherSelections() {
        val first = item("one")
        val second = item("two")
        val selected = toggleSelectedItem(toggleSelectedItem(emptyMap(), first), second)

        assertEquals(setOf("one", "two"), selected.keys)
        assertEquals(setOf("two"), toggleSelectedItem(selected, first).keys)
    }

    @Test
    fun slowRightSwipeOnFeedStoryAddsItToReadList() {
        assertEquals(
            HorizontalSwipeAction.ADD_TO_READ,
            horizontalSwipeAction(
                distancePx = 100f,
                elapsedMillis = 500L,
                itemUnderFinger = true,
                showingToRead = false,
                topicThresholdPx = 64f,
                itemActionThresholdPx = 88f,
                quickFlickMaxDurationMillis = 250L,
            ),
        )
    }

    @Test
    fun quickRightFlickOnFeedStoryStillChangesTopic() {
        assertEquals(
            HorizontalSwipeAction.PREVIOUS_TOPIC,
            horizontalSwipeAction(
                distancePx = 100f,
                elapsedMillis = 150L,
                itemUnderFinger = true,
                showingToRead = false,
                topicThresholdPx = 64f,
                itemActionThresholdPx = 88f,
                quickFlickMaxDurationMillis = 250L,
            ),
        )
    }

    @Test
    fun rightSwipeOnToReadStoryRemovesIt() {
        assertEquals(
            HorizontalSwipeAction.REMOVE_FROM_READ,
            horizontalSwipeAction(
                distancePx = 100f,
                elapsedMillis = 150L,
                itemUnderFinger = true,
                showingToRead = true,
                topicThresholdPx = 64f,
                itemActionThresholdPx = 88f,
                quickFlickMaxDurationMillis = 250L,
            ),
        )
    }

    @Test
    fun rejectsInvalidSavedListJson() {
        assertThrows(SerializationException::class.java) {
            decodeSavedItems(json, "{")
        }
    }

    private fun item(id: String) = Item(
        id = id,
        title = "Headline $id",
        url = "https://example.com/$id",
        source = "Example",
        topic = "tech",
        tag = "Technology",
        published = "2026-01-01T00:00:00Z",
        origin = "rss",
    )
}
