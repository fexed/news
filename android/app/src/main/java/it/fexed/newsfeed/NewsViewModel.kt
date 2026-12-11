package it.fexed.newsfeed

import android.app.Application
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.Locale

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
    val readTimeMinutes: Map<String, Int> = emptyMap(),
    val savedItems: List<Item> = emptyList(),
    val showingToRead: Boolean = false,
    val selectedItems: Map<String, Item> = emptyMap(),
    val savedItemsLoading: Boolean = true,
    val savedItemsSaving: Boolean = false,
    val savedItemsError: String? = null,
    val watchedKeywords: Set<String> = emptySet(),
    val keywordsSaving: Boolean = false,
    val keywordsError: String? = null,
    val offlineStatuses: Map<String, OfflineStatus> = emptyMap(),
    val offlineError: String? = null,
    val offlineReader: OfflineReaderState? = null,
    val summary: SummaryUiState = SummaryUiState(),
)

enum class OfflinePhase { QUEUED, DOWNLOADING, READY, FAILED }

data class OfflineStatus(val phase: OfflinePhase, val hasCopy: Boolean, val error: String? = null)
data class OfflineReaderState(val item: Item, val text: String)

enum class SummaryPhase {
    CLOSED,
    CHECKING_PROVIDERS,
    FETCHING_ARTICLE,
    CHOOSING_PROVIDER,
    DOWNLOAD_REQUIRED,
    DOWNLOADING_MODEL,
    INITIALIZING_MODEL,
    SUMMARIZING,
    COMPLETE,
    FAILED,
}

data class SummaryMetrics(
    val articleFetchMs: Long? = null,
    val modelDownloadMs: Long? = null,
    val modelInitializationMs: Long? = null,
    val inferenceMs: Long? = null,
)

data class SummaryUiState(
    val item: Item? = null,
    val providers: List<SummaryProviderOption> = emptyList(),
    val providersLoading: Boolean = true,
    val phase: SummaryPhase = SummaryPhase.CLOSED,
    val selectedProvider: SummaryProvider? = null,
    val text: String = "",
    val error: String? = null,
    val providerError: String? = null,
    val downloadProgress: Float? = null,
    val downloadedBytes: Long = 0,
    val totalBytes: Long = 0,
    val metrics: SummaryMetrics = SummaryMetrics(),
    val usesFeedExcerpt: Boolean = false,
)

class NewsViewModel(app: Application) : AndroidViewModel(app) {
    private companion object {
        const val TAG = "NewsViewModel"
        const val OPENED_IDS_KEY = "opened_story_ids"
        const val WATCHED_KEYWORDS_KEY = "watched_keywords"
        const val SUMMARY_PROVIDER_KEY = "summary_provider"
    }

    private val repo = NewsRepository(app)
    private val articleTextRepo = ArticleTextRepository(app)
    private val savedItemsRepo = SavedItemsRepository(app)
    private val offlineDownloads = OfflineDownloads(app, savedItemsRepo)
    private val summaryRepo = SummaryRepository(app)
    private val preferences = app.getSharedPreferences("news", Application.MODE_PRIVATE)
    private val _state = MutableStateFlow(
        UiState(
            openedIds = preferences.getStringSet(OPENED_IDS_KEY, emptySet()).orEmpty().toSet(),
            watchedKeywords = preferences.getStringSet(WATCHED_KEYWORDS_KEY, emptySet()).orEmpty().toSet(),
        )
    )
    val state: StateFlow<UiState> = _state.asStateFlow()
    private var job: Job? = null
    private var savedItemsJob: Job? = null
    private var summaryJob: Job? = null
    private val readTimeSemaphore = Semaphore(3)
    private val requestedReadTimeIds = mutableSetOf<String>()
    private var articleText: ArticleText? = null
    private var articleFetchMs: Long? = null
    private var offlineWorkInfos: List<WorkInfo> = emptyList()

    init {
        refresh()
        loadSavedItems()
        viewModelScope.launch {
            offlineDownloads.workInfos.collect { infos ->
                offlineWorkInfos = infos
                refreshOfflineStatuses()
            }
        }
    }

    fun setScope(scope: Scope) {
        _state.update {
            it.copy(
                scope = scope,
                showingToRead = false,
                selectedItems = emptyMap(),
            )
        }
        refresh()
    }

    fun setQuery(query: String) {
        _state.update { it.copy(query = query, selectedItems = emptyMap()) }
        if (!_state.value.showingToRead) refresh()
    }

    fun setSince(since: String) {
        _state.update { it.copy(since = since, selectedItems = emptyMap()) }
        refresh()
    }

    fun showToReadList() {
        _state.update {
            it.copy(
                showingToRead = true,
                selectedItems = emptyMap(),
            )
        }
    }

    fun retryLoadSavedItems() {
        if (_state.value.savedItemsLoading || _state.value.savedItemsSaving) return
        loadSavedItems()
    }

    fun toggleItemSelection(item: Item) {
        if (_state.value.savedItemsSaving) return
        _state.update {
            it.copy(
                selectedItems = toggleSelectedItem(it.selectedItems, item),
            )
        }
    }

    fun clearItemSelection() {
        _state.update { it.copy(selectedItems = emptyMap()) }
    }

    fun addWatchedKeyword(keyword: String) {
        val trimmed = keyword.trim()
        if (trimmed.isEmpty() || keywordAlreadyWatched(trimmed, _state.value.watchedKeywords)) {
            _state.update { it.copy(keywordsError = "Enter a new keyword.") }
            return
        }
        saveWatchedKeywords(_state.value.watchedKeywords + trimmed)
    }

    fun removeWatchedKeyword(keyword: String) {
        saveWatchedKeywords(_state.value.watchedKeywords - keyword)
    }

    private fun saveWatchedKeywords(keywords: Set<String>) {
        if (_state.value.keywordsSaving) return
        _state.update { it.copy(keywordsSaving = true, keywordsError = null) }
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                preferences.edit().putStringSet(WATCHED_KEYWORDS_KEY, keywords).commit()
            }
            if (saved) {
                _state.update { it.copy(watchedKeywords = keywords, keywordsSaving = false) }
            } else {
                Log.e(TAG, "Could not save watched keywords")
                _state.update {
                    it.copy(keywordsSaving = false, keywordsError = "Could not save keyword watches. Please try again.")
                }
            }
        }
    }

    fun addSelectedToReadList() {
        val selected = _state.value.selectedItems.values.toList()
        if (selected.isEmpty() || _state.value.showingToRead) return
        updateSavedItems { savedItemsRepo.add(selected) }
    }

    fun addToReadList(item: Item) {
        if (_state.value.showingToRead || _state.value.savedItemsSaving) return
        updateSavedItems { savedItemsRepo.add(listOf(item)) }
    }

    fun removeSelectedFromReadList() {
        val selectedIds = _state.value.selectedItems.keys
        if (selectedIds.isEmpty() || !_state.value.showingToRead) return
        updateSavedItems { removeSavedItemsAndDownloads(selectedIds) }
    }

    fun removeFromReadList(item: Item) {
        if (!_state.value.showingToRead || _state.value.savedItemsSaving) return
        updateSavedItems { removeSavedItemsAndDownloads(setOf(item.id)) }
    }

    fun retryOfflineDownload(item: Item) {
        viewModelScope.launch {
            try {
                _state.update { it.copy(offlineError = null) }
                offlineDownloads.schedule(item.id, retry = true)
                refreshOfflineStatuses()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Could not schedule offline download", e)
                _state.update { it.copy(offlineError = "Could not schedule download: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    fun openStory(item: Item, openOnline: () -> Unit) {
        markOpened(item.id)
        if (_state.value.savedItems.none { it.id == item.id }) {
            openOnline()
            return
        }
        viewModelScope.launch {
            try {
                val article = savedItemsRepo.readOffline(item.id)
                if (article != null) {
                    _state.update { it.copy(offlineReader = OfflineReaderState(item, article.text)) }
                } else {
                    openOnline()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Could not open offline article", e)
                _state.update { it.copy(offlineError = "Could not open the offline copy: ${e.message ?: e.javaClass.simpleName}") }
                openOnline()
            }
        }
    }

    fun closeOfflineReader() {
        _state.update { it.copy(offlineReader = null) }
    }

    fun markOpened(id: String) {
        val opened = _state.value.openedIds + id
        preferences.edit().putStringSet(OPENED_IDS_KEY, opened).apply()
        _state.update { it.copy(openedIds = opened) }
    }

    fun loadReadingTime(item: Item) {
        if (_state.value.readTimeMinutes.containsKey(item.id) || !requestedReadTimeIds.add(item.id)) return
        viewModelScope.launch {
            try {
                val wordCount = readTimeSemaphore.withPermit { articleTextRepo.load(item).wordCount }
                val minutes = estimateReadingTimeMinutes(wordCount)
                _state.update { it.copy(readTimeMinutes = it.readTimeMinutes + (item.id to minutes)) }
            } catch (e: CancellationException) {
                requestedReadTimeIds.remove(item.id)
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Reading-time estimate unavailable (${e.javaClass.simpleName}).")
            }
        }
    }

    fun refresh(force: Boolean = false) {
        val s = _state.value
        if (s.showingToRead) return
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

    fun summarize(item: Item) {
        summaryJob?.cancel()
        articleText = null
        articleFetchMs = null
        _state.update { it.copy(summary = SummaryUiState(item = item, phase = SummaryPhase.CHECKING_PROVIDERS)) }
        summaryJob = viewModelScope.launch {
            try {
                val discovery = summaryRepo.discoverProviders()
                updateSummary { it.copy(providers = discovery.options, providersLoading = false, providerError = discovery.error) }
                if (discovery.options.isEmpty()) {
                    failSummary(discovery.error ?: "No on-device summarizer is available on this device.")
                    return@launch
                }

                updateSummary { it.copy(phase = SummaryPhase.FETCHING_ARTICLE, error = null) }
                val fetchStarted = SystemClock.elapsedRealtime()
                val stored = try {
                    savedItemsRepo.readOffline(item.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Could not read offline copy for summary", e)
                    _state.update { it.copy(offlineError = "Could not read the offline copy: ${e.message ?: e.javaClass.simpleName}") }
                    null
                }
                val article = stored?.let { articleForSummary(item, it) }
                    ?: articleTextRepo.load(item, allowFeedExcerptFallback = true)
                articleText = article
                articleFetchMs = SystemClock.elapsedRealtime() - fetchStarted
                updateSummary { it.copy(usesFeedExcerpt = article.isFeedExcerpt) }
                val options = optionsForLanguage(discovery.options, article.language)
                if (options.isEmpty()) {
                    failSummary(
                        if (article.language != null) {
                            "No available summarizer supports this article's language (${article.language}). Gemini Nano supports English, Japanese, and Korean."
                        } else {
                            "No compatible on-device summarizer is available for this article."
                        },
                    )
                    return@launch
                }

                updateSummary {
                    it.copy(
                        providers = options,
                        phase = SummaryPhase.CHECKING_PROVIDERS,
                        metrics = it.metrics.copy(articleFetchMs = articleFetchMs),
                    )
                }
                val savedProvider = preferences.getString(SUMMARY_PROVIDER_KEY, null)
                    ?.let { runCatching { SummaryProvider.valueOf(it) }.getOrNull() }
                when {
                    savedProvider == null && options.size == 1 -> selectProvider(options.single().provider, rememberChoice = false)
                    savedProvider == null -> updateSummary { it.copy(phase = SummaryPhase.CHOOSING_PROVIDER) }
                    options.any { it.provider == savedProvider } -> selectProvider(savedProvider, rememberChoice = false)
                    else -> updateSummary {
                        it.copy(
                            phase = SummaryPhase.CHOOSING_PROVIDER,
                            error = "Your saved provider cannot summarize this article. Choose another available provider.",
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failSummary(e.message ?: "Could not prepare this article for summarization.")
            }
        }
    }

    fun selectSummaryProvider(provider: SummaryProvider) {
        selectProvider(provider, rememberChoice = true)
    }

    fun changeSummaryProvider() {
        val summary = _state.value.summary
        if (summary.item != null && summary.providers.isNotEmpty()) {
            summaryJob?.cancel()
            _state.update {
                it.copy(summary = it.summary.copy(phase = SummaryPhase.CHOOSING_PROVIDER, error = null))
            }
        }
    }

    fun downloadSummaryModel() {
        val summary = _state.value.summary
        val provider = summary.selectedProvider ?: return
        if (summary.item == null) return
        val option = summary.providers.firstOrNull { it.provider == provider } ?: return
        if (option.state == ProviderState.READY) {
            runSummary(provider)
            return
        }

        summaryJob?.cancel()
        summaryJob = viewModelScope.launch {
            try {
                updateSummary {
                    it.copy(
                        phase = SummaryPhase.DOWNLOADING_MODEL,
                        error = null,
                        downloadProgress = 0f,
                        downloadedBytes = 0L,
                        totalBytes = 0L,
                    )
                }
                val downloadMs = when (provider) {
                    SummaryProvider.GEMINI_NANO -> summaryRepo.downloadGeminiNano(::updateDownloadProgress)
                    SummaryProvider.LITERT_GEMMA -> summaryRepo.downloadLiteRtModel(::updateDownloadProgress)
                }
                val discovery = summaryRepo.discoverProviders()
                updateSummary {
                    it.copy(
                        providers = optionsForLanguage(discovery.options, articleText?.language),
                        providerError = discovery.error,
                        metrics = it.metrics.copy(modelDownloadMs = downloadMs),
                        downloadProgress = null,
                    )
                }
                runSummary(provider)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failSummary(e.message ?: "Could not download the on-device model.")
            }
        }
    }

    fun removeLiteRtModel() {
        val previousJob = summaryJob
        previousJob?.cancel()
        summaryJob = viewModelScope.launch {
            try {
                previousJob?.join()
                summaryRepo.removeLiteRtModel()
                val discovery = summaryRepo.discoverProviders()
                updateSummary {
                    it.copy(
                        providers = optionsForLanguage(discovery.options, articleText?.language),
                        phase = SummaryPhase.CHOOSING_PROVIDER,
                        selectedProvider = null,
                        text = "",
                        error = null,
                        metrics = it.metrics.copy(modelDownloadMs = null, modelInitializationMs = null, inferenceMs = null),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failSummary(e.message ?: "Could not remove the downloaded model.")
            }
        }
    }

    fun dismissSummary() {
        summaryJob?.cancel()
        summaryJob = null
        articleText = null
        articleFetchMs = null
        _state.update { it.copy(summary = SummaryUiState(providers = it.summary.providers, providersLoading = it.summary.providersLoading, providerError = it.summary.providerError)) }
    }

    override fun onCleared() {
        savedItemsJob?.cancel()
        summaryJob?.cancel()
        summaryRepo.close()
        super.onCleared()
    }

    private fun loadSavedItems() {
        savedItemsJob?.cancel()
        _state.update { it.copy(savedItemsLoading = true, savedItemsError = null) }
        savedItemsJob = viewModelScope.launch {
            try {
                val items = savedItemsRepo.load()
                _state.update {
                    it.copy(
                        savedItems = items,
                        savedItemsLoading = false,
                        savedItemsError = null,
                    )
                }
                reconcileOfflineDownloads(items)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        savedItemsLoading = false,
                        savedItemsError = "Could not load the To read list: ${e.message ?: e.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    private fun updateSavedItems(operation: suspend () -> List<Item>) {
        val state = _state.value
        if (state.savedItemsSaving) return
        _state.update { it.copy(savedItemsSaving = true, savedItemsError = null) }
        viewModelScope.launch {
            try {
                savedItemsJob?.join()
                val items = operation()
                _state.update {
                    it.copy(
                        savedItems = items,
                        selectedItems = emptyMap(),
                        savedItemsSaving = false,
                        savedItemsError = null,
                    )
                }
                reconcileOfflineDownloads(items)
            } catch (e: CancellationException) {
                _state.update { it.copy(savedItemsSaving = false) }
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        savedItemsSaving = false,
                        savedItemsError = "Could not update the To read list: ${e.message ?: e.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    private suspend fun removeSavedItemsAndDownloads(ids: Set<String>): List<Item> {
        val generations = ids.mapNotNull { id -> savedItemsRepo.generation(id)?.let { id to it } }
        val items = savedItemsRepo.remove(ids)
        for ((id, generation) in generations) {
            try {
                offlineDownloads.cancel(id, generation)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Could not cancel offline download", e)
                _state.update { it.copy(offlineError = "Could not cancel an offline download: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
        return items
    }

    private suspend fun reconcileOfflineDownloads(items: List<Item>) {
        for (item in items) {
            try {
                offlineDownloads.schedule(item.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Could not schedule offline download", e)
                _state.update { it.copy(offlineError = "Could not schedule offline downloads: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
        refreshOfflineStatuses()
    }

    private suspend fun refreshOfflineStatuses() {
        try {
            val items = _state.value.savedItems
            val statuses = items.associate { item ->
                val generation = savedItemsRepo.generation(item.id)
                val failure = savedItemsRepo.offlineFailure(item.id)
                val copy = try {
                    savedItemsRepo.readOffline(item.id) != null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Offline copy is unreadable", e)
                    false
                }
                val info = generation?.let { value ->
                    val name = offlineWorkName(item.id, value)
                    offlineWorkInfos.firstOrNull { name in it.tags }
                }
                val phase = when (info?.state) {
                    WorkInfo.State.RUNNING -> OfflinePhase.DOWNLOADING
                    WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> OfflinePhase.QUEUED
                    WorkInfo.State.FAILED, WorkInfo.State.CANCELLED -> OfflinePhase.FAILED
                    else -> if (failure != null) OfflinePhase.FAILED else if (copy) OfflinePhase.READY else OfflinePhase.QUEUED
                }
                item.id to OfflineStatus(
                    phase = phase,
                    hasCopy = copy,
                    error = if (phase == OfflinePhase.FAILED) {
                        failure ?: info?.outputData?.getString(OFFLINE_ERROR_KEY) ?: "Download interrupted. Try again."
                    } else null,
                )
            }
            if (_state.value.savedItems == items) _state.update { it.copy(offlineStatuses = statuses) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Could not load offline status", e)
            _state.update { it.copy(offlineError = "Could not load offline status: ${e.message ?: e.javaClass.simpleName}") }
        }
    }

    private fun selectProvider(provider: SummaryProvider, rememberChoice: Boolean) {
        val summary = _state.value.summary
        if (summary.providers.none { it.provider == provider }) return
        if (rememberChoice) preferences.edit().putString(SUMMARY_PROVIDER_KEY, provider.name).apply()
        if (summary.item == null) return
        updateSummary {
            it.copy(
                selectedProvider = provider,
                phase = SummaryPhase.DOWNLOAD_REQUIRED,
                text = "",
                error = null,
                metrics = it.metrics.copy(modelInitializationMs = null, inferenceMs = null),
            )
        }

        val option = summary.providers.first { it.provider == provider }
        if (option.state == ProviderState.READY) runSummary(provider)
    }

    private fun runSummary(provider: SummaryProvider) {
        val article = articleText ?: return
        val previousJob = summaryJob
        previousJob?.cancel()
        summaryJob = viewModelScope.launch {
            try {
                previousJob?.join()
                updateSummary {
                    it.copy(
                        phase = SummaryPhase.INITIALIZING_MODEL,
                        selectedProvider = provider,
                        text = "",
                        error = null,
                        metrics = it.metrics.copy(
                            articleFetchMs = articleFetchMs,
                            modelInitializationMs = null,
                            inferenceMs = null,
                        ),
                    )
                }
                val result = summaryRepo.summarize(provider, article.text, article.language) { partial ->
                    updateSummary { it.copy(phase = SummaryPhase.SUMMARIZING, text = partial) }
                }
                updateSummary {
                    it.copy(
                        phase = SummaryPhase.COMPLETE,
                        text = result.text,
                        metrics = it.metrics.copy(
                            modelInitializationMs = result.initializationMs,
                            inferenceMs = result.inferenceMs,
                        ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failSummary(e.message ?: "Summarization failed.")
            }
        }
    }

    private fun updateDownloadProgress(downloaded: Long, total: Long) {
        updateSummary {
            it.copy(
                downloadedBytes = downloaded,
                totalBytes = total,
                downloadProgress = if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f) else null,
            )
        }
    }

    private fun updateSummary(transform: (SummaryUiState) -> SummaryUiState) {
        _state.update { it.copy(summary = transform(it.summary)) }
    }

    private fun failSummary(message: String) {
        updateSummary { it.copy(phase = SummaryPhase.FAILED, error = message, downloadProgress = null) }
    }

    private fun optionsForLanguage(
        options: List<SummaryProviderOption>,
        language: String?,
    ): List<SummaryProviderOption> {
        val languageCode = language?.substringBefore('-')?.substringBefore('_')?.lowercase(Locale.ROOT)
        return options.filterNot {
            it.provider == SummaryProvider.GEMINI_NANO &&
                languageCode != null &&
                languageCode !in setOf("en", "ja", "ko")
        }
    }
}
