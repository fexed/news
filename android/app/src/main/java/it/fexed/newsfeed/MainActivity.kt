package it.fexed.newsfeed

import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.net.toUri
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.time.Duration
import java.time.Instant
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val accent = Color(BuildConfig.ACCENT_COLOR)
            val accentContainer = Color(BuildConfig.ACCENT_CONTAINER_COLOR)
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = accent,
                    onPrimary = Color(0xFF102027),
                    primaryContainer = accentContainer,
                    onPrimaryContainer = accent,
                    inversePrimary = accent,
                    secondary = accent,
                    onSecondary = Color(0xFF102027),
                    secondaryContainer = accentContainer,
                    onSecondaryContainer = accent,
                    tertiary = accent,
                    onTertiary = Color(0xFF102027),
                    tertiaryContainer = accentContainer,
                    onTertiaryContainer = accent,
                )
            ) {
                Surface(Modifier.fillMaxSize()) { NewsScreen() }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun NewsScreen(vm: NewsViewModel = viewModel()) {
    val state by vm.state.collectAsState()
    val context = LocalContext.current
    var query by rememberSaveable { mutableStateOf(state.query) }
    var showSearch by rememberSaveable { mutableStateOf(state.query.isNotBlank()) }
    var showKeywordWatches by remember { mutableStateOf(false) }
    var swipeFeedback by remember { mutableStateOf<SwipeFeedback?>(null) }
    val updateSwipeFeedback: (SwipeFeedback?) -> Unit = remember {
        { feedback -> swipeFeedback = feedback }
    }
    val listState = rememberLazyListState()
    val searchFocusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val isRefreshing = state.loading && !state.showingToRead
    val isLoadingToRead = state.showingToRead && state.savedItemsLoading
    val shimmerBrush = if (isRefreshing || isLoadingToRead) rememberShimmerBrush() else null
    val topicScopes = topicOptions(state.feed?.topics.orEmpty()).map { it.second }
    val swipeThreshold = 64.dp
    val visibleItems = if (state.showingToRead) {
        state.savedItems.filter { item ->
            state.query.isBlank() ||
                item.title.contains(state.query, ignoreCase = true) ||
                item.source.contains(state.query, ignoreCase = true)
        }
    } else {
        state.feed?.items.orEmpty()
    }
    val listModifier = Modifier.fillMaxSize().topicSwipeGesture(
        listState = listState,
        scope = state.scope,
        topicScopes = topicScopes,
        threshold = swipeThreshold,
        visibleItems = visibleItems,
        showingToRead = state.showingToRead,
        onSelect = vm::setScope,
        onAddToRead = vm::addToReadList,
        onRemoveFromRead = vm::removeFromReadList,
        onSwipeFeedbackChange = updateSwipeFeedback,
    )

    LaunchedEffect(swipeFeedback?.itemId, swipeFeedback?.settled) {
        if (swipeFeedback?.settled == true) {
            delay(350)
            swipeFeedback = null
        }
    }

    LaunchedEffect(state.showingToRead, state.requestId) {
        swipeFeedback = null
        listState.animateScrollToItem(0)
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 4.dp),
        ) {
            FlavorIcon(Modifier.size(20.dp))
            Text(BuildConfig.APP_NAME, color = Color.Gray, fontSize = 12.sp, maxLines = 1)
            Stats(state, shimmerBrush, Modifier.weight(1f))
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
        ) {
            Text(
                text = rememberTodayDate(),
                color = Color.Gray,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TooltipBox(
                positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
                tooltip = { PlainTooltip { Text("Watches") } },
                state = rememberTooltipState(),
            ) {
                IconButton(onClick = { showKeywordWatches = true }) {
                    Icon(
                        painterResource(R.drawable.ic_watches),
                        contentDescription = "Watches",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(
                onClick = {
                    showSearch = !showSearch
                    if (!showSearch) {
                        focusManager.clearFocus()
                        keyboard?.hide()
                    }
                },
                modifier = Modifier.semantics {
                    contentDescription = if (showSearch) "Hide search" else if (state.query.isNotBlank()) {
                        "Show search, filter active"
                    } else {
                        "Show search"
                    }
                },
            ) {
                Box {
                    Icon(
                        painterResource(R.drawable.ic_search),
                        contentDescription = null,
                        tint = if (state.query.isNotBlank()) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (state.query.isNotBlank()) {
                        Box(
                            Modifier.align(Alignment.TopEnd).size(7.dp)
                                .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(50)),
                        )
                    }
                }
            }
            if (!state.showingToRead) SinceMenu(state.since, vm::setSince)
        }
        TopicChips(
            scope = state.scope,
            topics = state.feed?.topics.orEmpty(),
            showingToRead = state.showingToRead,
            savedItemCount = state.savedItems.size,
            onSelect = vm::setScope,
            onSelectToRead = vm::showToReadList,
        )
        if (showSearch) {
            LaunchedEffect(Unit) {
                searchFocusRequester.requestFocus()
                keyboard?.show()
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                placeholder = { Text("Search headlines") },
                trailingIcon = {
                    if (query.isNotEmpty() || state.query.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                query = ""
                                if (state.query.isNotEmpty()) vm.setQuery("")
                            },
                            modifier = Modifier.semantics { contentDescription = "Clear search" },
                        ) { Text("×") }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    vm.setQuery(query)
                    keyboard?.hide()
                    focusManager.clearFocus()
                }),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).focusRequester(searchFocusRequester),
            )
        }
        if (state.selectedItems.isNotEmpty()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                Text(
                    "${state.selectedItems.size} selected",
                    color = Color.Gray,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    enabled = !state.savedItemsSaving,
                    onClick = if (state.showingToRead) vm::removeSelectedFromReadList else vm::addSelectedToReadList,
                ) {
                    Text(if (state.showingToRead) "Remove from list" else "Add to list")
                }
                TextButton(
                    enabled = !state.savedItemsSaving,
                    onClick = vm::clearItemSelection,
                ) {
                    Text("Cancel")
                }
            }
        }
        state.savedItemsError?.let { error ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                Text(error, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                if (state.showingToRead && !state.savedItemsLoading) {
                    TextButton(onClick = vm::retryLoadSavedItems) { Text("Retry") }
                }
                state.offlineError?.let { error ->
                    Text(
                        error,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    )
                }
            }
        }
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = { vm.refresh(force = true) },
            modifier = Modifier.weight(1f),
        ) {
            LazyColumn(
                state = listState,
                modifier = listModifier,
            ) {
                if (shimmerBrush != null) {
                    items(2, key = { "loading-$it" }) {
                        LoadingHeadline(shimmerBrush)
                    }
                } else if (state.showingToRead && state.savedItemsError != null && state.savedItems.isEmpty()) {
                    item(key = "saved-list-error") {
                        Box(
                            Modifier.fillMaxWidth().fillParentMaxHeight(0.75f),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "The To read list could not be loaded.",
                                color = MaterialTheme.colorScheme.error,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(24.dp),
                            )
                        }
                    }
                } else if (visibleItems.isEmpty() && (state.showingToRead || state.feed?.items?.isEmpty() == true)) {
                    item(key = "empty-state") {
                        Box(
                            Modifier.fillMaxWidth().fillParentMaxHeight(0.75f),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = when {
                                    state.showingToRead && state.query.isNotBlank() -> "No saved stories match your search"
                                    state.showingToRead -> "Your To read list is empty"
                                    state.query.isBlank() -> "No posts in the selected timeframe"
                                    else -> "No posts match your search in the selected timeframe"
                                },
                                color = Color.Gray,
                                fontSize = 14.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(24.dp),
                            )
                        }
                    }
                } else {
                    items(visibleItems, key = { it.id }) { item ->
                        HeadlineRow(
                            item = item,
                            opened = item.id in state.openedIds,
                            readTimeMinutes = state.readTimeMinutes[item.id],
                            selected = item.id in state.selectedItems,
                            selectionMode = state.selectedItems.isNotEmpty(),
                            watched = hasWatchedKeyword(item.title, state.watchedKeywords),
                            showingToRead = state.showingToRead,
                            offlineStatus = if (state.showingToRead) state.offlineStatuses[item.id] else null,
                            swipeFeedback = swipeFeedback?.takeIf { it.itemId == item.id },
                            onClick = {
                                if (state.selectedItems.isNotEmpty()) {
                                    vm.toggleItemSelection(item)
                                } else {
                                    vm.openStory(item) {
                                        CustomTabsIntent.Builder().build().launchUrl(context, item.url.toUri())
                                    }
                                }
                            },
                            onLongClick = { vm.toggleItemSelection(item) },
                            onSummarize = { vm.summarize(item) },
                            onReadTimeRequested = { vm.loadReadingTime(item) },
                            onRetryOffline = { vm.retryOfflineDownload(item) },
                        )
                    }
                }
            }
        }
    }
    if (showKeywordWatches) {
        KeywordWatchesDialog(
            keywords = state.watchedKeywords,
            saving = state.keywordsSaving,
            error = state.keywordsError,
            onAdd = vm::addWatchedKeyword,
            onRemove = vm::removeWatchedKeyword,
            onDismiss = { showKeywordWatches = false },
        )
    }
    state.offlineReader?.let { reader ->
        OfflineReader(
            reader = reader,
            onDismiss = vm::closeOfflineReader,
            onOpenOriginal = {
                CustomTabsIntent.Builder().build().launchUrl(context, reader.item.url.toUri())
            },
        )
    }
    if (state.summary.item != null) {
        SummarySheet(
            summary = state.summary,
            onDismiss = vm::dismissSummary,
            onOpenArticle = {
                state.summary.item?.let { item ->
                    vm.markOpened(item.id)
                    CustomTabsIntent.Builder().build().launchUrl(context, item.url.toUri())
                }
            },
            onSelectProvider = vm::selectSummaryProvider,
            onChangeProvider = vm::changeSummaryProvider,
            onDownload = vm::downloadSummaryModel,
            onRemoveModel = vm::removeLiteRtModel,
            onRetry = { state.summary.item?.let(vm::summarize) },
        )
    }
}

@Composable
private fun SinceMenu(since: String, onSelect: (String) -> Unit) {
    val options = listOf("2h", "8h", "1d", "7d")
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(
            onClick = { expanded = true },
            modifier = Modifier.semantics { contentDescription = "Since: $since" },
        ) { Text("Since $since ▾") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(if (option == since) "$option ✓" else option) },
                    onClick = {
                        expanded = false
                        onSelect(option)
                    },
                )
            }
        }
    }
}

@Composable
private fun rememberTodayDate(): String {
    val configuration = LocalConfiguration.current
    val locale = configuration.locales[0]
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(30_000)
        }
    }
    return remember(now, locale) { formatHeaderDate(now, locale, TimeZone.getDefault()) }
}

internal fun formatHeaderDate(timestamp: Long, locale: Locale, timeZone: TimeZone): String {
    val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEMMMd")
    return SimpleDateFormat(pattern, locale).apply { this.timeZone = timeZone }.format(Date(timestamp))
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun TopicChips(
    scope: Scope,
    topics: List<Topic>,
    showingToRead: Boolean,
    savedItemCount: Int,
    onSelect: (Scope) -> Unit,
    onSelectToRead: () -> Unit,
) {
    val chips = topicOptions(topics)
    val listState = rememberLazyListState()
    LaunchedEffect(scope, showingToRead, chips) {
        val index = selectedTopicIndex(chips.map { it.second }, scope, showingToRead)
        if (index != null) {
            val layout = listState.layoutInfo
            val item = layout.visibleItemsInfo.firstOrNull { it.index == index }
            when {
                item == null -> listState.animateScrollToItem(index)
                item.offset < layout.viewportStartOffset ->
                    listState.animateScrollBy((item.offset - layout.viewportStartOffset).toFloat())
                item.offset + item.size > layout.viewportEndOffset ->
                    listState.animateScrollBy((item.offset + item.size - layout.viewportEndOffset).toFloat())
            }
        }
    }
    val surface = MaterialTheme.colorScheme.surface
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TooltipBox(
            positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
            tooltip = { PlainTooltip { Text("To read") } },
            state = rememberTooltipState(),
        ) {
            BadgedBox(
                badge = {
                    Badge(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ) { Text(savedItemBadgeText(savedItemCount)) }
                },
            ) {
                FilledIconToggleButton(
                    checked = showingToRead,
                    onCheckedChange = { onSelectToRead() },
                    modifier = Modifier.semantics {
                        contentDescription = "To read, $savedItemCount saved stories"
                    },
                ) {
                    Icon(painterResource(R.drawable.ic_bookmark), contentDescription = null)
                }
            }
        }
        Box(Modifier.weight(1f)) {
            LazyRow(
                state = listState,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(chips) { (label, value) ->
                    val appearance = topicChipAppearance(scope, value, showingToRead, topics)
                    val isSelected = appearance == TopicChipAppearance.SELECTED
                    val isDefaultMember = appearance == TopicChipAppearance.DEFAULT_MEMBER
                    FilterChip(
                        selected = isSelected,
                        onClick = { onSelect(value) },
                        label = { Text(label) },
                        border = if (isDefaultMember) {
                            BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                        } else {
                            FilterChipDefaults.filterChipBorder(enabled = true, selected = isSelected)
                        },
                        modifier = if (isDefaultMember) {
                            Modifier.semantics { stateDescription = "Included in Default" }
                        } else {
                            Modifier
                        },
                    )
                }
            }
            Box(Modifier.matchParentSize()) {
                if (listState.canScrollBackward) {
                    Box(
                        Modifier.align(Alignment.CenterStart).fillMaxHeight().width(24.dp).background(
                            Brush.horizontalGradient(
                                if (isRtl) listOf(Color.Transparent, surface) else listOf(surface, Color.Transparent),
                            )
                        )
                    )
                }
                if (listState.canScrollForward) {
                    Box(
                        Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(24.dp).background(
                            Brush.horizontalGradient(
                                if (isRtl) listOf(surface, Color.Transparent) else listOf(Color.Transparent, surface),
                            )
                        )
                    )
                }
            }
        }
    }
}

internal fun savedItemBadgeText(count: Int): String = if (count > 99) "99+" else count.toString()

internal fun selectedTopicIndex(scopes: List<Scope>, scope: Scope, showingToRead: Boolean): Int? =
    if (showingToRead) null else scopes.indexOf(scope).takeIf { it >= 0 }

internal enum class TopicChipAppearance { SELECTED, DEFAULT_MEMBER, NORMAL }

internal fun topicChipAppearance(
    scope: Scope,
    chipScope: Scope,
    showingToRead: Boolean,
    topics: List<Topic>,
): TopicChipAppearance = when {
    showingToRead -> TopicChipAppearance.NORMAL
    scope == chipScope -> TopicChipAppearance.SELECTED
    scope == Scope.Default && chipScope is Scope.One && topics.any { it.id == chipScope.id && it.default } ->
        TopicChipAppearance.DEFAULT_MEMBER
    else -> TopicChipAppearance.NORMAL
}

private fun topicOptions(topics: List<Topic>): List<Pair<String, Scope>> =
    if (topics.size == 1) {
        listOf(topics.single().label to Scope.Default)
    } else {
        listOf("Default" to Scope.Default) + topics.map { it.label to Scope.One(it.id) } + ("All" to Scope.All)
    }

private fun Modifier.topicSwipeGesture(
    listState: androidx.compose.foundation.lazy.LazyListState,
    scope: Scope,
    topicScopes: List<Scope>,
    threshold: androidx.compose.ui.unit.Dp,
    visibleItems: List<Item>,
    showingToRead: Boolean,
    onSelect: (Scope) -> Unit,
    onAddToRead: (Item) -> Unit,
    onRemoveFromRead: (Item) -> Unit,
    onSwipeFeedbackChange: (SwipeFeedback?) -> Unit,
): Modifier = pointerInput(listState, scope, topicScopes, threshold, visibleItems, showingToRead) {
    var dragDistance = 0f
    var dragStartedAt = 0L
    var draggedItem: Item? = null
    val quickFlickMaxDurationMillis = 250L
    val itemActionThresholdPx = 88.dp.toPx()
    val maxRevealPx = 160.dp.toPx()
    detectHorizontalDragGestures(
        onDragStart = { start ->
            dragDistance = 0f
            dragStartedAt = SystemClock.uptimeMillis()
            onSwipeFeedbackChange(null)
            val itemKey = listState.layoutInfo.visibleItemsInfo
                .firstOrNull { start.y >= it.offset && start.y < it.offset + it.size }
                ?.key
            draggedItem = visibleItems.firstOrNull { it.id == itemKey }
        },
        onHorizontalDrag = { change, dragAmount ->
            change.consume()
            dragDistance += dragAmount
            val elapsedMillis = SystemClock.uptimeMillis() - dragStartedAt
            if (
                draggedItem != null &&
                dragDistance > 0f &&
                (showingToRead || elapsedMillis > quickFlickMaxDurationMillis)
            ) {
                onSwipeFeedbackChange(
                    SwipeFeedback(
                        itemId = draggedItem!!.id,
                        offsetPx = dragDistance.coerceAtMost(maxRevealPx),
                    )
                )
            } else {
                onSwipeFeedbackChange(null)
            }
        },
        onDragCancel = {
            dragDistance = 0f
            draggedItem = null
            onSwipeFeedbackChange(null)
        },
        onDragEnd = {
            val action = horizontalSwipeAction(
                distancePx = dragDistance,
                elapsedMillis = SystemClock.uptimeMillis() - dragStartedAt,
                itemUnderFinger = draggedItem != null,
                showingToRead = showingToRead,
                topicThresholdPx = threshold.toPx(),
                itemActionThresholdPx = itemActionThresholdPx,
                quickFlickMaxDurationMillis = quickFlickMaxDurationMillis,
            )
            when (action) {
                HorizontalSwipeAction.ADD_TO_READ -> draggedItem?.let { item ->
                    onAddToRead(item)
                    onSwipeFeedbackChange(SwipeFeedback(item.id, maxRevealPx, settled = true))
                }
                HorizontalSwipeAction.REMOVE_FROM_READ -> draggedItem?.let { item ->
                    onRemoveFromRead(item)
                    onSwipeFeedbackChange(SwipeFeedback(item.id, maxRevealPx, settled = true))
                }
                HorizontalSwipeAction.NEXT_TOPIC -> {
                    onSwipeFeedbackChange(null)
                    selectAdjacentTopic(scope, topicScopes, 1, onSelect)
                }
                HorizontalSwipeAction.PREVIOUS_TOPIC -> {
                    onSwipeFeedbackChange(null)
                    selectAdjacentTopic(scope, topicScopes, -1, onSelect)
                }
                HorizontalSwipeAction.NONE -> onSwipeFeedbackChange(null)
            }
            dragDistance = 0f
            draggedItem = null
        }
    )
}

private fun selectAdjacentTopic(
    scope: Scope,
    topicScopes: List<Scope>,
    direction: Int,
    onSelect: (Scope) -> Unit,
) {
    if (topicScopes.isEmpty()) return
    val currentIndex = topicScopes.indexOf(scope).coerceAtLeast(0)
    val nextIndex = (currentIndex + direction).coerceIn(0, topicScopes.lastIndex)
    if (nextIndex != currentIndex) onSelect(topicScopes[nextIndex])
}

private data class SwipeFeedback(
    val itemId: String,
    val offsetPx: Float,
    val settled: Boolean = false,
)

@Composable
private fun KeywordWatchesDialog(
    keywords: Set<String>,
    saving: Boolean,
    error: String?,
    onAdd: (String) -> Unit,
    onRemove: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    val duplicate = input.isNotBlank() && keywordAlreadyWatched(input, keywords)
    LaunchedEffect(keywords) {
        if (input.isNotBlank() && keywordAlreadyWatched(input, keywords)) input = ""
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Keyword watches") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Stories with matching title text are outlined. Matching ignores case.")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("Keyword") },
                        singleLine = true,
                        enabled = !saving,
                        isError = duplicate,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = { if (input.isNotBlank() && !duplicate && !saving) onAdd(input) }
                        ),
                    )
                    TextButton(
                        enabled = input.isNotBlank() && !duplicate && !saving,
                        onClick = { onAdd(input) },
                    ) { Text("Add") }
                }
                if (duplicate) Text("Already watching this keyword.", color = MaterialTheme.colorScheme.error)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (keywords.isEmpty()) {
                    Text("No keywords yet.", color = Color.Gray)
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 240.dp)) {
                        items(keywords.sortedWith(String.CASE_INSENSITIVE_ORDER), key = { it }) { keyword ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(keyword, modifier = Modifier.weight(1f))
                                TextButton(
                                    enabled = !saving,
                                    onClick = { onRemove(keyword) },
                                    modifier = Modifier.semantics { contentDescription = "Remove $keyword" },
                                ) { Text("Remove") }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

@Composable
private fun Stats(state: UiState, shimmerBrush: Brush?, modifier: Modifier = Modifier) {
    if (shimmerBrush != null) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = modifier,
        ) {
            ShimmerBar(shimmerBrush, Modifier.weight(0.7f))
            ShimmerBar(shimmerBrush, Modifier.weight(1f))
            ShimmerBar(shimmerBrush, Modifier.weight(1.1f))
        }
        return
    }

    val text = if (state.showingToRead) {
        "${state.savedItems.size} saved"
    } else {
        state.error ?: state.feed?.stats?.let {
            "%.1fs · %s · %d feeds".format(it.fetchSeconds, human(it.bytes), it.sourcesOk)
        } ?: ""
    }
    Text(
        text,
        color = if (!state.showingToRead && state.error != null) MaterialTheme.colorScheme.error else Color.Gray,
        fontSize = 12.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.End,
        modifier = modifier,
    )
}

@Composable
private fun rememberShimmerBrush(): Brush {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val translateX by transition.animateFloat(
        initialValue = -300f,
        targetValue = 600f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmer",
    )
    return Brush.linearGradient(
        colors = listOf(
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.24f),
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        ),
        start = Offset(translateX, 0f),
        end = Offset(translateX + 300f, 0f),
    )
}

@Composable
private fun ShimmerBar(brush: Brush, modifier: Modifier = Modifier) {
    Box(
        modifier
            .height(8.dp)
            .background(brush, RoundedCornerShape(percent = 50)),
    )
}

@Composable
private fun LoadingHeadline(brush: Brush) {
    Column(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
    ) {
        ShimmerBar(brush, Modifier.width(142.dp))
        Spacer(Modifier.height(8.dp))
        ShimmerBar(brush, Modifier.fillMaxWidth(0.82f).height(14.dp))
        Spacer(Modifier.height(5.dp))
        ShimmerBar(brush, Modifier.fillMaxWidth(0.58f).height(14.dp))
        Spacer(Modifier.height(8.dp))
        HorizontalDivider()
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
private fun HeadlineRow(
    item: Item,
    opened: Boolean,
    readTimeMinutes: Int?,
    selected: Boolean,
    selectionMode: Boolean,
    watched: Boolean,
    showingToRead: Boolean,
    offlineStatus: OfflineStatus?,
    swipeFeedback: SwipeFeedback?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onSummarize: () -> Unit,
    onReadTimeRequested: () -> Unit,
    onRetryOffline: () -> Unit,
) {
    LaunchedEffect(item.id) { onReadTimeRequested() }
    val swipeOffsetPx by animateFloatAsState(
        targetValue = swipeFeedback?.offsetPx ?: 0f,
        animationSpec = if (swipeFeedback == null || swipeFeedback.settled) tween(160) else snap(),
        label = "headlineSwipeOffset",
    )
    val meta = buildAnnotatedString {
        withStyle(SpanStyle(color = Color.Gray)) { append(ago(item.published) + "  ") }
        withStyle(SpanStyle(color = xterm(item.sourceColor) ?: Color.LightGray)) { append(item.source) }
        withStyle(SpanStyle(color = Color.Gray)) { append("  ·  ") }
        withStyle(SpanStyle(color = Color.Gray)) { append(item.tag) }
        readTimeMinutes?.let { minutes ->
            withStyle(SpanStyle(color = Color.Gray)) { append("  ·  ${minutes}m read") }
        }
    }
    Box(Modifier.fillMaxWidth()) {
        if (swipeOffsetPx > 0f) {
            Row(
                modifier = Modifier.matchParentSize()
                    .background(if (showingToRead) Color(0xFFC62828) else Color(0xFF1565C0))
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (showingToRead) "−" else "+",
                    color = Color.White,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = if (showingToRead) "Remove" else "Add to read",
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        Column(
            Modifier.fillMaxWidth()
                .graphicsLayer { translationX = swipeOffsetPx }
                .background(
                    if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                    else MaterialTheme.colorScheme.surface
                )
                .then(if (watched) Modifier.border(2.dp, MaterialTheme.colorScheme.primary) else Modifier)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                if (selectionMode) {
                    Checkbox(
                        checked = selected,
                        onCheckedChange = { onClick() },
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(meta, fontSize = 12.sp)
                    Text(item.title, color = if (opened) Color(0xFF888888) else Color(0xFFD0D0D0), fontSize = 16.sp)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                offlineStatus?.let { status ->
                    Column(Modifier.weight(1f).align(Alignment.CenterVertically)) {
                        Text(
                            text = when (status.phase) {
                                OfflinePhase.QUEUED -> if (status.hasCopy) "Offline copy · Waiting to download" else "Waiting to download"
                                OfflinePhase.DOWNLOADING -> if (status.hasCopy) "Offline copy · Downloading" else "Downloading for offline"
                                OfflinePhase.READY -> "Available offline"
                                OfflinePhase.FAILED -> status.error ?: "Offline download failed"
                            },
                            color = if (status.phase == OfflinePhase.FAILED) MaterialTheme.colorScheme.error else Color.Gray,
                            fontSize = 12.sp,
                        )
                    }
                    if (status.phase == OfflinePhase.FAILED || status.phase == OfflinePhase.QUEUED) {
                        TextButton(onClick = onRetryOffline) { Text("Retry") }
                    }
                }
                TooltipBox(
                    positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
                    tooltip = { PlainTooltip { Text("Summarize") } },
                    state = rememberTooltipState(),
                ) {
                    IconButton(onClick = onSummarize) {
                        Icon(
                            painter = painterResource(R.drawable.ic_summarize),
                            contentDescription = "Summarize",
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            HorizontalDivider()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OfflineReader(reader: OfflineReaderState, onDismiss: () -> Unit, onOpenOriginal: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(0.9f).padding(horizontal = 20.dp),
        ) {
            Text(reader.item.title, style = MaterialTheme.typography.titleLarge)
            Text(reader.item.source, color = Color.Gray, style = MaterialTheme.typography.bodyMedium)
            Text(
                "Offline text extracted from the original page; some content may be missing.",
                color = Color.Gray,
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onClick = onOpenOriginal) { Text("Open original") }
            Box(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                SelectionContainer {
                    Text(reader.text, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SummarySheet(
    summary: SummaryUiState,
    onDismiss: () -> Unit,
    onOpenArticle: () -> Unit,
    onSelectProvider: (SummaryProvider) -> Unit,
    onChangeProvider: () -> Unit,
    onDownload: () -> Unit,
    onRemoveModel: () -> Unit,
    onRetry: () -> Unit,
) {
    val context = LocalContext.current
    val item = summary.item ?: return
    val selectedOption = summary.providers.firstOrNull { it.provider == summary.selectedProvider }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TextButton(onClick = onOpenArticle, modifier = Modifier.fillMaxWidth()) {
                Text(
                    item.title,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                    textAlign = TextAlign.Start,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "↗",
                    modifier = Modifier.padding(start = 8.dp),
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 20.sp,
                )
            }
            Text(item.source, color = Color.Gray, style = MaterialTheme.typography.bodyMedium)
            if (summary.usesFeedExcerpt) {
                Text(
                    "The full article could not be loaded; this summary uses France 24's RSS excerpt and may omit details.",
                    color = Color.Gray,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            if (summary.providerError != null && summary.providerError != summary.error) {
                val alternativeAvailable = summary.providers.any { it.provider != SummaryProvider.GEMINI_NANO }
                Text(
                    summary.providerError,
                    color = if (alternativeAvailable) Color.Gray else MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (summary.error != null) {
                Text(summary.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }

            if (summary.phase == SummaryPhase.CHOOSING_PROVIDER) {
                Text(
                    if (summary.selectedProvider == null) "Choose an on-device summarizer" else "Choose another summarizer",
                    style = MaterialTheme.typography.titleMedium,
                )
                summary.providers.forEach { option ->
                    OutlinedButton(
                        onClick = { onSelectProvider(option.provider) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(providerLabel(option.provider))
                            Text(option.description, color = Color.Gray, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (option.provider == SummaryProvider.GEMINI_NANO) {
                        Text(
                            "Gemini Nano supports English, Japanese, and Korean article summaries.",
                            color = Color.Gray,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    } else {
                        Text(
                            if (option.description.startsWith("Tensor G3 GPU/CPU")) {
                                "Community Gemma 3 1B model. GPU is preferred, with CPU fallback if initialization fails. Any previous Tensor G3 NPU download is replaced after this model downloads. Performance has not been verified on this device. Gemma terms apply."
                            } else {
                                "Community-built, hardware-specific model. Its runtime compatibility and 15-second performance have not been verified on this device. Gemma terms apply."
                            },
                            color = Color.Gray,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(onClick = {
                            CustomTabsIntent.Builder().build().launchUrl(
                                context,
                                "https://ai.google.dev/gemma/terms".toUri(),
                            )
                        }) {
                            Text("Review Gemma terms")
                        }
                    }
                }
            } else {
                if (summary.selectedProvider != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Using ${providerLabel(summary.selectedProvider)}",
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.weight(1f),
                        )
                        if (summary.providers.size > 1) {
                            TextButton(onClick = onChangeProvider) { Text("Change") }
                        }
                    }
                } else if (summary.providersLoading) {
                    Text("Checking supported on-device summarizers…", color = Color.Gray)
                }

                when (summary.phase) {
                    SummaryPhase.CHECKING_PROVIDERS -> Text("Checking supported on-device summarizers…", color = Color.Gray)
                    SummaryPhase.FETCHING_ARTICLE -> Text("Fetching and extracting the full article…", color = Color.Gray)
                    SummaryPhase.DOWNLOAD_REQUIRED -> {
                        if (selectedOption?.provider == SummaryProvider.LITERT_GEMMA) {
                            Text(
                                "The optional Gemma 3 1B model (${selectedOption.description}) is stored only on this device. This community model is experimental on this hardware. By downloading, you agree to the Gemma terms.",
                                color = Color.Gray,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            TextButton(onClick = {
                                CustomTabsIntent.Builder().build().launchUrl(
                                    context,
                                    "https://ai.google.dev/gemma/terms".toUri(),
                                )
                            }) {
                                Text("Review Gemma terms")
                            }
                            Button(onClick = onDownload, modifier = Modifier.fillMaxWidth()) {
                                Text("Download Gemma model")
                            }
                        } else {
                            Text(
                                "Android will download and manage the Gemini Nano model on this device.",
                                color = Color.Gray,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Button(onClick = onDownload, modifier = Modifier.fillMaxWidth()) {
                                Text("Prepare Gemini Nano")
                            }
                        }
                    }
                    SummaryPhase.DOWNLOADING_MODEL -> {
                        Text("Downloading model… ${formatBytes(summary.downloadedBytes)} / ${formatBytes(summary.totalBytes)}")
                        LinearProgressIndicator(
                            progress = { summary.downloadProgress ?: 0f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    SummaryPhase.INITIALIZING_MODEL -> Text("Preparing the on-device model…", color = Color.Gray)
                    SummaryPhase.SUMMARIZING -> {
                        Text("Summarizing on this device…", color = Color.Gray)
                        if (summary.text.isNotBlank()) {
                            Text(formatSummaryBulletMarkers(summary.text), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                    SummaryPhase.COMPLETE -> {
                        Text(formatSummaryBulletMarkers(summary.text), style = MaterialTheme.typography.bodyLarge)
                        SummaryMetricsText(summary.metrics)
                    }
                    SummaryPhase.FAILED -> {
                        TextButton(onClick = onRetry) { Text("Retry") }
                    }
                    SummaryPhase.CLOSED, SummaryPhase.CHOOSING_PROVIDER -> Unit
                }
                if (summary.selectedProvider == SummaryProvider.LITERT_GEMMA &&
                    selectedOption?.state == ProviderState.READY &&
                    summary.phase != SummaryPhase.DOWNLOADING_MODEL
                ) {
                    TextButton(onClick = onRemoveModel) { Text("Remove downloaded model") }
                }
            }
        }
    }
}

@Composable
private fun SummaryMetricsText(metrics: SummaryMetrics) {
    val values = listOfNotNull(
        metrics.articleFetchMs?.let { "article ${formatSeconds(it)}" },
        metrics.modelDownloadMs?.let { "download ${formatSeconds(it)}" },
        metrics.modelInitializationMs?.let { "model init ${formatSeconds(it)}" },
        metrics.inferenceMs?.let { "summary ${formatSeconds(it)}" },
    )
    if (values.isNotEmpty()) {
        Text(values.joinToString(" · "), color = Color.Gray, style = MaterialTheme.typography.bodySmall)
    }
}

private fun providerLabel(provider: SummaryProvider): String = when (provider) {
    SummaryProvider.GEMINI_NANO -> "Gemini Nano"
    SummaryProvider.LITERT_GEMMA -> "Gemma 3 1B (LiteRT-LM)"
}

private fun formatSeconds(milliseconds: Long): String = "%.1fs".format(milliseconds / 1000.0)

private fun formatBytes(bytes: Long): String = when {
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    bytes >= 1_000_000_000L -> "%.2f GB".format(bytes / 1_000_000_000.0)
    else -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
}

private fun ago(published: String): String {
    val m = Duration.between(Instant.parse(published), Instant.now()).toMinutes().coerceAtLeast(0)
    return when {
        m < 60 -> "${m}m"
        m < 1440 -> "${m / 60}h"
        else -> "${m / 1440}d"
    }
}

private fun human(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
    else -> "%.1f MB".format(bytes / 1048576.0)
}

/** Maps an xterm 256-color index (a hint from the Python core) to an ARGB color. */
private fun xterm(n: Int?): Color? {
    if (n == null || n !in 0..255) return null
    val base = intArrayOf(
        0x000000, 0xcd0000, 0x00cd00, 0xcdcd00, 0x0000ee, 0xcd00cd, 0x00cdcd, 0xe5e5e5,
        0x7f7f7f, 0xff0000, 0x00ff00, 0xffff00, 0x5c5cff, 0xff00ff, 0x00ffff, 0xffffff,
    )
    val rgb = when {
        n < 16 -> base[n]
        n < 232 -> {
            val i = n - 16
            val levels = intArrayOf(0, 95, 135, 175, 215, 255)
            (levels[i / 36] shl 16) or (levels[(i / 6) % 6] shl 8) or levels[i % 6]
        }
        else -> (8 + (n - 232) * 10).let { (it shl 16) or (it shl 8) or it }
    }
    return Color(0xFF000000.toInt() or rgb)
}
