package it.fexed.newsfeed

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the topic chips select: the default topics, one topic id, or everything including opt-in topics. */
sealed interface Scope {
    data object Default : Scope
    data object All : Scope
    data class One(val id: String) : Scope
}

data class UiState(
    val loading: Boolean = false,
    val feed: Feed? = null,
    val error: String? = null,
    val scope: Scope = Scope.Default,
    val query: String = "",
    val since: String = "2h",
    val requestId: Long = 0,
    val openedIds: Set<String> = emptySet(),
)

class NewsViewModel(app: Application) : AndroidViewModel(app) {
    private companion object {
        const val OPENED_IDS_KEY = "opened_story_ids"
    }

    private val repo = NewsRepository(app)
    private val preferences = app.getSharedPreferences("news", Application.MODE_PRIVATE)
    private val _state = MutableStateFlow(
        UiState(openedIds = preferences.getStringSet(OPENED_IDS_KEY, emptySet()).orEmpty().toSet())
    )
    val state: StateFlow<UiState> = _state.asStateFlow()
    private var job: Job? = null

    init {
        refresh()
    }

    fun setScope(scope: Scope) {
        _state.update { it.copy(scope = scope) }
        refresh()
    }

    fun setQuery(query: String) {
        _state.update { it.copy(query = query) }
        refresh()
    }

    fun setSince(since: String) {
        _state.update { it.copy(since = since) }
        refresh()
    }

    fun markOpened(id: String) {
        val opened = _state.value.openedIds + id
        preferences.edit().putStringSet(OPENED_IDS_KEY, opened).apply()
        _state.update { it.copy(openedIds = opened) }
    }

    fun refresh(force: Boolean = false) {
        val s = _state.value
        _state.update { it.copy(loading = true, error = null, requestId = it.requestId + 1) }
        job?.cancel()
        job = viewModelScope.launch {
            try {
                val topic = (s.scope as? Scope.One)?.id
                val feed = repo.load(topic, s.scope is Scope.All, s.since, s.query.trim().ifEmpty { null }, force)
                _state.update { it.copy(loading = false, feed = feed) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = e.message ?: e.toString()) }
            }

        }
    }
}
