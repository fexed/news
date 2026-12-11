package it.fexed.newsfeed

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.UUID

internal class SavedItemsRepository(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val offlineDirectory = File(context.filesDir, "offline_articles")
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun load(): List<Item> = withContext(Dispatchers.IO) {
        synchronized(preferences) {
            decodeSavedItems(json, preferences.getString(SAVED_ITEMS_KEY, null))
        }
    }

    suspend fun add(items: List<Item>): List<Item> = withContext(Dispatchers.IO) {
        synchronized(preferences) {
            val saved = decodeSavedItems(json, preferences.getString(SAVED_ITEMS_KEY, null))
            val updated = mergeSavedItems(saved, items)
            val editor = preferences.edit()
            items.filter { candidate -> saved.none { it.id == candidate.id } }.forEach {
                deleteOfflineFile(it.id)
                editor.putString(generationKey(it.id), UUID.randomUUID().toString())
                editor.remove(errorKey(it.id))
            }
            persist(updated, editor)
            updated
        }
    }

    suspend fun remove(ids: Set<String>): List<Item> = withContext(Dispatchers.IO) {
        synchronized(preferences) {
            val saved = decodeSavedItems(json, preferences.getString(SAVED_ITEMS_KEY, null))
            val updated = removeSavedItems(saved, ids)
            ids.forEach(::deleteOfflineFile)
            val editor = preferences.edit()
            ids.forEach {
                editor.remove(generationKey(it))
                editor.remove(errorKey(it))
            }
            persist(updated, editor)
            updated
        }
    }

    suspend fun generation(id: String, renew: Boolean = false): String? = withContext(Dispatchers.IO) {
        synchronized(preferences) {
            if (decodeSavedItems(json, preferences.getString(SAVED_ITEMS_KEY, null)).none { it.id == id }) {
                return@synchronized null
            }
            val key = generationKey(id)
            (if (renew) null else preferences.getString(key, null)) ?: UUID.randomUUID().toString().also {
                val editor = preferences.edit().putString(key, it)
                if (renew) editor.remove(errorKey(id))
                if (!editor.commit()) {
                    throw IllegalStateException("Could not prepare the offline article.")
                }
            }
        }
    }

    suspend fun itemForGeneration(id: String, generation: String): Item? = withContext(Dispatchers.IO) {
        synchronized(preferences) {
            if (preferences.getString(generationKey(id), null) != generation) null
            else decodeSavedItems(json, preferences.getString(SAVED_ITEMS_KEY, null)).firstOrNull { it.id == id }
        }
    }

    suspend fun readOffline(id: String): OfflineArticle? = withContext(Dispatchers.IO) {
        synchronized(preferences) {
            if (decodeSavedItems(json, preferences.getString(SAVED_ITEMS_KEY, null)).none { it.id == id }) {
                return@synchronized null
            }
            val file = offlineFile(id)
            if (!file.exists() && !File(file.path + ".bak").exists()) return@synchronized null
            AtomicFile(file).openRead().use {
                json.decodeFromString<OfflineArticle>(it.readBytes().toString(Charsets.UTF_8)).also { article ->
                    require(article.version == 1 && article.text.isNotBlank()) { "Invalid offline article." }
                }
            }
        }
    }

    suspend fun offlineFailure(id: String): String? = withContext(Dispatchers.IO) {
        synchronized(preferences) {
            preferences.getString(errorKey(id), null)
        }
    }

    suspend fun recordOfflineFailure(id: String, generation: String, error: String) = withContext(Dispatchers.IO) {
        synchronized(preferences) {
            if (preferences.getString(generationKey(id), null) == generation &&
                !preferences.edit().putString(errorKey(id), error.take(500)).commit()
            ) throw IllegalStateException("Could not save offline download failure.")
        }
    }

    suspend fun storeOffline(id: String, generation: String, article: OfflineArticle): Boolean = withContext(Dispatchers.IO) {
        synchronized(preferences) {
            if (preferences.getString(generationKey(id), null) != generation ||
                decodeSavedItems(json, preferences.getString(SAVED_ITEMS_KEY, null)).none { it.id == id }
            ) return@synchronized false
            if (!offlineDirectory.isDirectory && !offlineDirectory.mkdirs()) {
                throw IllegalStateException("Could not create offline article storage.")
            }
            val file = AtomicFile(offlineFile(id))
            val stream = file.startWrite()
            try {
                stream.write(json.encodeToString(article).toByteArray(Charsets.UTF_8))
                file.finishWrite(stream)
                if (File(offlineFile(id).path + ".new").exists()) {
                    throw IllegalStateException("Could not commit the offline article.")
                }
            } catch (e: Exception) {
                file.failWrite(stream)
                throw e
            }
            if (!preferences.edit().remove(errorKey(id)).commit()) {
                throw IllegalStateException("Could not save offline download status.")
            }
            true
        }
    }

    private fun offlineFile(id: String): File = File(offlineDirectory, "${offlineIdHash(id)}.json")
    private fun generationKey(id: String) = "offline_generation_${offlineIdHash(id)}"
    private fun errorKey(id: String) = "offline_error_${offlineIdHash(id)}"

    private fun deleteOfflineFile(id: String) {
        val file = offlineFile(id)
        AtomicFile(file).delete()
        if (file.exists() || File(file.path + ".bak").exists() || File(file.path + ".new").exists()) {
            throw IllegalStateException("Could not remove an offline article.")
        }
    }

    private fun persist(items: List<Item>, editor: android.content.SharedPreferences.Editor) {
        val encoded = json.encodeToString(items)
        if (!editor.putString(SAVED_ITEMS_KEY, encoded).commit()) {
            throw IllegalStateException("Could not save the To read list.")
        }
    }

    private companion object {
        const val PREFERENCES_NAME = "news"
        const val SAVED_ITEMS_KEY = "to_read_items"
    }
}

internal fun offlineIdHash(id: String): String =
    MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

internal fun decodeSavedItems(json: Json, serialized: String?): List<Item> =
    serialized?.let { json.decodeFromString<List<Item>>(it) }.orEmpty()

internal fun mergeSavedItems(saved: List<Item>, additions: List<Item>): List<Item> {
    val itemsById = LinkedHashMap<String, Item>()
    (saved + additions).forEach { item ->
        if (item.id !in itemsById) itemsById[item.id] = item
    }
    return itemsById.values.toList()
}

internal fun removeSavedItems(saved: List<Item>, ids: Set<String>): List<Item> =
    saved.filterNot { it.id in ids }

internal fun toggleSelectedItem(selected: Map<String, Item>, item: Item): Map<String, Item> =
    selected.toMutableMap().apply {
        if (remove(item.id) == null) put(item.id, item)
    }
