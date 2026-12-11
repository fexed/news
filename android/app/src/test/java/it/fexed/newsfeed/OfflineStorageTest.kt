package it.fexed.newsfeed

import android.content.Context
import android.content.ContextWrapper
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OfflineStorageTest {
    private lateinit var context: Context
    private lateinit var directory: File
    private lateinit var preferencesName: String
    private lateinit var repository: SavedItemsRepository

    private val item = Item(
        id = "article-1",
        title = "Headline",
        url = "https://example.com/article",
        source = "Example",
        topic = "tech",
        tag = "Tech",
        published = "",
        origin = "",
    )
    private val article = OfflineArticle("First paragraph.\n\nSecond paragraph.", "en", 4)

    @Before
    fun setUp() {
        val base = RuntimeEnvironment.getApplication()
        preferencesName = "offline-test-${UUID.randomUUID()}"
        directory = File(base.cacheDir, preferencesName).apply { mkdirs() }
        context = object : ContextWrapper(base) {
            override fun getSharedPreferences(name: String?, mode: Int) =
                base.getSharedPreferences(preferencesName, mode)

            override fun getFilesDir(): File = directory
        }
        repository = SavedItemsRepository(context)
    }

    @After
    fun tearDown() {
        context.deleteSharedPreferences(preferencesName)
        directory.deleteRecursively()
    }

    @Test
    fun removalAndReadditionRejectStaleWorkerAndCopy() = runBlocking {
        repository.add(listOf(item))
        val oldGeneration = requireNotNull(repository.generation(item.id))
        assertTrue(repository.storeOffline(item.id, oldGeneration, article))
        assertEquals(article, repository.readOffline(item.id))

        repository.remove(setOf(item.id))
        assertNull(repository.readOffline(item.id))
        repository.add(listOf(item))
        val newGeneration = requireNotNull(repository.generation(item.id))
        assertFalse(repository.storeOffline(item.id, oldGeneration, article))
        assertNull(repository.readOffline(item.id))
        assertTrue(repository.storeOffline(item.id, newGeneration, article))
        assertEquals(article, SavedItemsRepository(context).readOffline(item.id))
    }

    @Test
    fun retryRetainsCopyAndOldWorkerCannotOverwriteOrSetFailure() = runBlocking {
        repository.add(listOf(item))
        val oldGeneration = requireNotNull(repository.generation(item.id))
        repository.storeOffline(item.id, oldGeneration, article)
        repository.recordOfflineFailure(item.id, oldGeneration, "Network error")
        val newGeneration = requireNotNull(repository.generation(item.id, renew = true))
        assertNull(repository.offlineFailure(item.id))
        assertEquals(article, repository.readOffline(item.id))
        repository.recordOfflineFailure(item.id, oldGeneration, "Old error")
        assertFalse(repository.storeOffline(item.id, oldGeneration, article.copy(text = "Old text")))
        assertNull(repository.offlineFailure(item.id))
        try {
            assertTrue(repository.storeOffline(item.id, newGeneration, article.copy(text = "Updated text")))
            assertEquals("Updated text", repository.readOffline(item.id)?.text)
        } catch (e: IllegalStateException) {
            assertEquals("Could not commit the offline article.", e.message)
            assertEquals(article, repository.readOffline(item.id))
        }
    }

    @Test
    fun readdingAfterInterruptedRemovalDiscardsOrphanCopy() = runBlocking {
        repository.add(listOf(item))
        val generation = requireNotNull(repository.generation(item.id))
        repository.storeOffline(item.id, generation, article)
        context.getSharedPreferences("news", Context.MODE_PRIVATE).edit()
            .putString("to_read_items", "[]").commit()
        repository.add(listOf(item))
        assertNull(repository.readOffline(item.id))
        assertFalse(repository.storeOffline(item.id, generation, article))
    }
}
