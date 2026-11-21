package it.fexed.newsfeed

import android.content.Context
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// Mirrors the JSON schema (version 1) emitted by newscore.py
@Serializable
data class Feed(
    val version: Int,
    val stats: Stats,
    val topics: List<Topic>,
    val items: List<Item>,
)

@Serializable
data class Stats(
    @SerialName("fetch_seconds") val fetchSeconds: Double,
    val bytes: Long,
    @SerialName("sources_ok") val sourcesOk: Int,
    @SerialName("sources_failed") val sourcesFailed: Int,
)

@Serializable
data class Topic(val id: String, val label: String, val color: Int, val default: Boolean, val selected: Boolean)

@Serializable
data class Item(
    val id: String,
    val title: String,
    val url: String,
    val source: String,
    @SerialName("source_color") val sourceColor: Int? = null,
    val topic: String,
    val tag: String,
    val published: String,
    val origin: String,
    val description: String? = null,
)

class NewsRepository(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true }

    /** Runs the shared Python core on-device. topic = null means the default topics. */
    suspend fun load(topic: String?, all: Boolean, since: String, grep: String?, force: Boolean = false): Feed = withContext(Dispatchers.IO) {
        if (!Python.isStarted()) Python.start(AndroidPlatform(context))
        val cacheDir = context.cacheDir.resolve("news").absolutePath
        val raw = Python.getInstance().getModule("newscore")
            .callAttr("collect_json", topic, all, since, grep, cacheDir, force, BuildConfig.NEWS_PROFILE)
            .toString()
        json.decodeFromString<Feed>(raw)
    }
}
