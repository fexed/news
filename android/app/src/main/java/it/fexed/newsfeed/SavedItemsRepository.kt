package it.fexed.newsfeed

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal class SavedItemsRepository(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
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
            persist(updated)
            updated
        }
    }

    suspend fun remove(ids: Set<String>): List<Item> = withContext(Dispatchers.IO) {
        synchronized(preferences) {
            val saved = decodeSavedItems(json, preferences.getString(SAVED_ITEMS_KEY, null))
            val updated = removeSavedItems(saved, ids)
            persist(updated)
            updated
        }
    }

    private fun persist(items: List<Item>) {
        val encoded = json.encodeToString(items)
        if (!preferences.edit().putString(SAVED_ITEMS_KEY, encoded).commit()) {
            throw IllegalStateException("Could not save the To read list.")
        }
    }

    private companion object {
        const val PREFERENCES_NAME = "news"
        const val SAVED_ITEMS_KEY = "to_read_items"
    }
}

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
