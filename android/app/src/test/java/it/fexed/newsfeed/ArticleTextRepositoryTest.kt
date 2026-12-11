package it.fexed.newsfeed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class ArticleTextRepositoryTest {
    private val item = Item(
        id = "article",
        title = "Headline",
        url = "https://example.com/article",
        source = "Example",
        topic = "tech",
        tag = "Technology",
        published = "2026-01-01T00:00:00Z",
        origin = "feed",
    )

    @Test
    fun extractsArticleContentWithoutNavigationAndKeepsLanguage() {
        val article = "The article body contains useful reporting. ".repeat(20)
        val html = """
            <html lang="en-US">
              <body>
                <nav>${"Navigation text. ".repeat(40)}</nav>
                <article><h1>Headline</h1><p>$article</p></article>
              </body>
            </html>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val result = extractArticleText(html, "text/html; charset=\"UTF-8\"", item.url, item)

        assertEquals("en-US", result.language)
        assertTrue(result.text.startsWith("Title: Headline\nSource: Example\n\n"))
        assert(result.text.contains("The article body"))
        assertFalse(result.text.contains("Navigation text"))
    }

    @Test
    fun rejectsPagesWithoutEnoughReadableText() {
        val html = "<html><body><article>Too short.</article></body></html>".toByteArray()

        assertThrows(ArticleFetchException::class.java) {
            extractArticleText(html, "text/html", item.url, item)
        }
    }

    @Test
    fun boundsExtractedArticleText() {
        val article = "Useful reporting. ".repeat(1_000)
        val html = "<article>$article</article>".toByteArray()

        val result = extractArticleText(html, "text/html", item.url, item)

        assertTrue(result.text.length < 12_100)
    }

    @Test
    fun countsFullArticleBeforeApplyingSummaryInputLimit() {
        val article = "Useful reporting. ".repeat(1_200)
        val html = "<article>$article</article>".toByteArray()

        val result = extractArticleText(html, "text/html", item.url, item)

        assertTrue(result.text.length < 12_100)
        assertEquals(2_400, result.wordCount)
    }

    @Test
    fun offlineExtractionPreservesParagraphsAndDoesNotTruncateForSummaries() {
        val first = "First paragraph of reporting. ".repeat(600)
        val second = "Second paragraph of reporting. ".repeat(20)
        val html = "<html lang='en'><body><nav>Navigation</nav><article><p>$first</p><p>$second</p></article></body></html>".toByteArray()

        val offline = extractOfflineArticle(html, "text/html", item.url)
        val summary = articleForSummary(item, offline)

        assertTrue(offline.text.contains("\n\nSecond paragraph"))
        assertTrue(offline.text.length > 12_000)
        assertFalse(offline.text.contains("Navigation"))
        assertEquals("en", offline.language)
        assertTrue(summary.text.length < 12_100)
        assertEquals(offline.wordCount, summary.wordCount)
    }

    @Test
    fun usesSanitizedFrance24FeedExcerptAsSummaryFallback() {
        val excerpt = "Useful reporting. ".repeat(18)
        val result = extractFrance24FeedExcerpt(
            item.copy(
                source = "France 24",
                origin = "rss",
                description = "<p>$excerpt</p>",
            ),
        ) ?: throw AssertionError("Expected the publisher excerpt to be usable.")

        assertTrue(result.isFeedExcerpt)
        assertTrue(result.text.contains("Publisher-provided RSS excerpt"))
        assertFalse(result.text.contains("<p>"))
        assertEquals(36, result.wordCount)
    }

    @Test
    fun rejectsShortOrUnrelatedFeedExcerpts() {
        assertEquals(
            null,
            extractFrance24FeedExcerpt(item.copy(source = "France 24", origin = "rss", description = "Too short.")),
        )
        assertEquals(
            null,
            extractFrance24FeedExcerpt(
                item.copy(source = "Example", origin = "rss", description = "Useful reporting. ".repeat(30)),
            ),
        )
    }

    @Test
    fun roundsReadingTimeUpAtTwoHundredWordsPerMinute() {
        assertEquals(1, estimateReadingTimeMinutes(1))
        assertEquals(1, estimateReadingTimeMinutes(200))
        assertEquals(2, estimateReadingTimeMinutes(201))
    }
}
