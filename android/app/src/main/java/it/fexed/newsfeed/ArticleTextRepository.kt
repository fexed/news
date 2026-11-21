package it.fexed.newsfeed

import android.content.Context
import android.webkit.WebSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.net.UnknownHostException
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

internal data class ArticleText(
    val text: String,
    val language: String?,
    val wordCount: Int,
    val isFeedExcerpt: Boolean = false,
)

internal class ArticleTextRepository(context: Context) {
    private val userAgent = WebSettings.getDefaultUserAgent(context)

    suspend fun load(item: Item, allowFeedExcerptFallback: Boolean = false): ArticleText = withContext(Dispatchers.IO) {
        try {
            fetch(item)
        } catch (e: ArticleFetchException) {
            if (allowFeedExcerptFallback && e.httpStatus == HttpsURLConnection.HTTP_FORBIDDEN) {
                extractFrance24FeedExcerpt(item) ?: throw e
            } else {
                throw e
            }
        }
    }

    private fun fetch(item: Item): ArticleText {
        var uri = URI(item.url)
        repeat(MAX_REDIRECTS + 1) { redirect ->
            requirePublicHttps(uri)
            val connection = (URL(uri.toString()).openConnection() as HttpsURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", userAgent)
                setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                setRequestProperty("Accept-Language", Locale.getDefault().toLanguageTag())
            }

            try {
                val status = connection.responseCode
                if (status in REDIRECT_CODES) {
                    if (redirect == MAX_REDIRECTS) throw ArticleFetchException("The article page redirected too many times.")
                    val location = connection.getHeaderField("Location")
                        ?: throw ArticleFetchException("The article page returned an invalid redirect.")
                    uri = uri.resolve(location)
                    return@repeat
                }
                if (status != HttpsURLConnection.HTTP_OK) {
                    throw ArticleFetchException("Could not load the article page (HTTP $status).", status)
                }

                val mediaType = connection.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
                if (mediaType !in HTML_MEDIA_TYPES) {
                    throw ArticleFetchException("This link does not provide a readable article page.")
                }
                if (connection.contentLengthLong > MAX_HTML_BYTES) {
                    throw ArticleFetchException("The article page is too large to process.")
                }

                val html = connection.inputStream.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MAX_HTML_BYTES) {
                            throw ArticleFetchException("The article page is too large to process.")
                        }
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
                return extractArticleText(html, connection.contentType, uri.toString(), item)
            } finally {
                connection.disconnect()
            }
        }
        throw ArticleFetchException("Could not follow the article page redirect.")
    }

    private fun requirePublicHttps(uri: URI) {
        val host = uri.host?.lowercase(Locale.ROOT)
            ?: throw ArticleFetchException("The article link is invalid.")
        if (!uri.scheme.equals("https", ignoreCase = true) ||
            host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")
        ) {
            throw ArticleFetchException("Only public HTTPS article pages are supported.")
        }

        val addresses = try {
            InetAddress.getAllByName(host)
        } catch (_: UnknownHostException) {
            throw ArticleFetchException("The article host could not be reached.")
        }
        if (addresses.isEmpty() || addresses.any {
                it.isAnyLocalAddress || it.isLoopbackAddress || it.isLinkLocalAddress ||
                    it.isSiteLocalAddress || it.isMulticastAddress
            }
        ) {
            throw ArticleFetchException("The article link must use a public host.")
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 15_000
        const val MAX_REDIRECTS = 5
        const val MAX_HTML_BYTES = 4 * 1024 * 1024
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        val HTML_MEDIA_TYPES = setOf("text/html", "application/xhtml+xml")
    }
}

internal class ArticleFetchException(message: String, val httpStatus: Int? = null) : Exception(message)

internal fun extractFrance24FeedExcerpt(item: Item): ArticleText? {
    if (!item.source.equals("France 24", ignoreCase = true) || item.origin != "rss") return null
    val description = item.description?.takeIf(String::isNotBlank) ?: return null
    val excerpt = Jsoup.parse(description).text().replace(Regex("\\s+"), " ").trim()
    if (excerpt.length < MIN_FEED_EXCERPT_CHARS) return null

    val boundedExcerpt = excerpt.take(MAX_ARTICLE_CHARS).substringBeforeLast(' ')
        .ifBlank { excerpt.take(MAX_ARTICLE_CHARS) }
    val text = "Title: ${item.title}\nSource: ${item.source}\n\nPublisher-provided RSS excerpt (full article unavailable):\n$boundedExcerpt"
    if (text.length < MIN_ARTICLE_CHARS) return null

    return ArticleText(
        text = text,
        language = null,
        wordCount = WORD_PATTERN.findAll(excerpt).count(),
        isFeedExcerpt = true,
    )
}

internal fun extractArticleText(
    html: ByteArray,
    contentType: String?,
    baseUri: String,
    item: Item,
): ArticleText {
    val charset = Regex("(?i)charset\\s*=\\s*[\"']?([^;\"']+)")
        .find(contentType.orEmpty())
        ?.groupValues
        ?.get(1)
        ?.trim()
        ?.takeIf(String::isNotEmpty)
    val document = Jsoup.parse(html.inputStream(), charset, baseUri)
    val language = document.selectFirst("html")?.attr("lang")?.trim()?.takeIf(String::isNotEmpty)
    val text = extractMainText(document)
    if (text.length < MIN_ARTICLE_CHARS) {
        throw ArticleFetchException("Not enough readable article text was found on this page.")
    }
    val wordCount = WORD_PATTERN.findAll(text).count()
    val boundedText = text.take(MAX_ARTICLE_CHARS).substringBeforeLast(' ').ifBlank { text.take(MAX_ARTICLE_CHARS) }
    return ArticleText("Title: ${item.title}\nSource: ${item.source}\n\n$boundedText", language, wordCount)
}

internal fun estimateReadingTimeMinutes(wordCount: Int): Int {
    require(wordCount > 0) { "An article must contain words to estimate reading time." }
    return ((wordCount + WORDS_PER_MINUTE - 1) / WORDS_PER_MINUTE).coerceAtLeast(1)
}

private fun extractMainText(document: Document): String {
    val selectors = listOf(
        "article",
        "main",
        "[role=main]",
        "[itemprop=articleBody]",
        ".article-body",
        ".article-content",
        ".post-content",
        ".story-body",
    )
    val candidates = document.select(selectors.joinToString(","))
        .mapNotNull { cleanText(it.clone()) }
        .filter { it.length >= MIN_ARTICLE_CHARS }
    val articleText = candidates.maxByOrNull(String::length)
    if (articleText != null) return articleText

    val body = document.body().clone()
    return cleanText(body).orEmpty()
}

private fun cleanText(element: org.jsoup.nodes.Element): String? {
    element.select(
        "script,style,noscript,svg,iframe,nav,header,footer,aside,form,button," +
            "[aria-hidden=true],[role=navigation],[role=banner],[role=contentinfo]," +
            ".advertisement,.advert,.social-share,.related-articles",
    ).remove()
    return element.text()
        .replace(Regex("\\s+"), " ")
        .trim()
        .takeIf(String::isNotEmpty)
}

private const val MIN_ARTICLE_CHARS = 400
private const val MIN_FEED_EXCERPT_CHARS = 250
private const val MAX_ARTICLE_CHARS = 12_000
private const val WORDS_PER_MINUTE = 200
private val WORD_PATTERN = Regex("\\S+")
