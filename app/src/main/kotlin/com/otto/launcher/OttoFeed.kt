@file:OptIn(ExperimentalHazeApi::class, ExperimentalFoundationApi::class)

package com.otto.launcher

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * P134 (Otto Feed): the swipe-left page, Otto's own feed. It fits
 * inside the canvas bounds with rounded corners in the frost
 * language, like every other Otto surface. Headline cards from the
 * sources the user picked, favourite-team score cards on top, tap
 * opens the story in the default browser. Refresh happens on open
 * when the cache is older than thirty minutes, and on pull-down —
 * never in the background.
 */
@Composable
fun OttoFeedPage(
    isDark: Boolean,
    hazeState: HazeState,
    isCurrent: Boolean,
) {
    val context = LocalContext.current
    val store = remember { OttoFeedStore(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf(store.cachedItems()) }
    var scores by remember { mutableStateOf(ottoFeedScoresFromJson(store.cachedScoresJson())) }
    var refreshing by remember { mutableStateOf(false) }
    var loadFailed by remember { mutableStateOf(false) }
    var pickerOpen by remember { mutableStateOf(false) }
    var savedOpen by remember { mutableStateOf(false) }
    var menuItem by remember { mutableStateOf<OttoFeedItem?>(null) }
    var weatherCard by remember { mutableStateOf<OttoMiniCard?>(null) }
    var calendarCard by remember { mutableStateOf<OttoMiniCard?>(null) }
    var hiddenTick by remember { mutableStateOf(0) }
    var pullPx by remember { mutableStateOf(0f) }
    val listState = rememberLazyListState()
    val density = LocalDensity.current

    val textColor = if (isDark) Color(0xFFF5F5F5) else Color(0xFF1A1A1A)
    val mutedColor = if (isDark) Color(0xFFAAAAAA) else Color(0xFF333333)
    val fill = LocalOttoKit.current.fill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val shape = RoundedCornerShape(20.dp)

    // Declared before every use below (local functions do not
    // forward-reference in Kotlin).
    suspend fun refresh() {
        if (refreshing) return
        refreshing = true
        val sources = store.activeSources() + store.topicSources()
        val favourites = store.favourites()
        val freshItems = withContext(Dispatchers.IO) { ottoFeedFetchItems(sources) }
        val freshScores = withContext(Dispatchers.IO) { ottoFeedFetchScores(favourites) }
        weatherCard = if (store.weatherEnabled()) {
            withContext(Dispatchers.IO) { ottoFeedFetchWeather(store.weatherPlace()) }
                ?: weatherCard
        } else {
            null
        }
        calendarCard = if (store.calendarEnabled()) {
            withContext(Dispatchers.IO) { ottoFeedNextEvent(context.applicationContext) }
        } else {
            null
        }
        if (freshItems.isNotEmpty() || sources.isEmpty()) {
            items = freshItems
            loadFailed = false
        } else {
            // Keep the cached cards; say plainly that this try failed.
            loadFailed = true
        }
        if (freshScores.isNotEmpty() || favourites.isEmpty()) {
            scores = freshScores
        }
        // A failed refresh does not stamp the cache — the next
        // feed open tries again instead of waiting thirty minutes.
        if (!loadFailed) {
            store.saveCache(items, ottoFeedScoresToJson(scores))
        }
        refreshing = false
    }

    // Fetch on feed open only: when the page becomes current and
    // the cache is stale (older than thirty minutes, or the picks
    // changed since it was saved).
    LaunchedEffect(isCurrent) {
        if (!isCurrent) return@LaunchedEffect
        // P137: returning to the feed page starts at the top.
        listState.scrollToItem(0, 0)
        val stale = System.currentTimeMillis() - store.cacheFetchedAtMs() > 30 * 60 * 1000L
        val picksChanged = store.cacheFingerprint() != store.fingerprint()
        if (stale || picksChanged) {
            refresh()
        } else {
            if (store.weatherEnabled() && weatherCard == null) {
                weatherCard = withContext(Dispatchers.IO) {
                    ottoFeedFetchWeather(store.weatherPlace())
                }
            }
            if (store.calendarEnabled() && calendarCard == null) {
                calendarCard = withContext(Dispatchers.IO) {
                    ottoFeedNextEvent(context.applicationContext)
                }
            }
        }
    }

    // Pull-down to refresh, by hand: the nested-scroll connection
    // takes the overscroll at the top of the list, shows it, and
    // refreshes when the finger lifts past the threshold.
    val pullConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val atTop = listState.firstVisibleItemIndex == 0 &&
                    listState.firstVisibleItemScrollOffset == 0
                if (atTop && available.y > 0f) {
                    pullPx = (pullPx + available.y).coerceAtMost(220f)
                    return Offset(0f, available.y)
                }
                if (pullPx > 0f && available.y < 0f) {
                    val taken = maxOf(available.y, -pullPx)
                    pullPx += taken
                    return Offset(0f, taken)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (pullPx > 140f) {
                    pullPx = 0f
                    scope.launch { refresh() }
                } else {
                    pullPx = 0f
                }
                return Velocity.Zero
            }
        }
    }

    BackHandler(enabled = pickerOpen) { pickerOpen = false }
    BackHandler(enabled = savedOpen) { savedOpen = false }
    BackHandler(enabled = menuItem != null) { menuItem = null }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(4.dp)
            .clip(shape)
            .frost(hazeState, fill)
            .border(1.dp, border, shape),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Otto Feed",
                    color = textColor,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                // P137: glyph buttons, not text labels.
                TextButton(onClick = { scope.launch { refresh() } }, enabled = !refreshing) {
                    Text(text = "\u21bb", color = textColor, fontSize = 20.sp)
                }
                TextButton(onClick = { savedOpen = true }) {
                    Text(text = "\u2606", color = textColor, fontSize = 20.sp)
                }
                TextButton(onClick = { pickerOpen = true }) {
                    Text(text = "\u2630", color = textColor, fontSize = 20.sp)
                }
            }
            if (pullPx > 0f || refreshing) {
                Text(
                    text = when {
                        refreshing -> "Refreshing…"
                        pullPx > 140f -> "Release to refresh"
                        else -> "Pull to refresh"
                    },
                    color = mutedColor,
                    fontSize = 13.sp,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(vertical = 4.dp)
                        .height(with(density) { (pullPx / 3f).coerceAtMost(36f).toDp() }),
                )
            }
            val hidden = remember(hiddenTick) { store.hiddenLinks() }
            val muted = remember(hiddenTick) { store.mutedOrigins() }
            OttoFeedList(
                items = items.filter {
                    it.link !in hidden && it.origin !in muted && it.source !in muted
                },
                scores = scores,
                weatherCard = weatherCard,
                calendarCard = calendarCard,
                hasPicks = store.activeSources().isNotEmpty() ||
                    store.topicSources().isNotEmpty() ||
                    store.favourites().isNotEmpty() ||
                    store.weatherEnabled() || store.calendarEnabled(),
                loadFailed = loadFailed,
                refreshing = refreshing,
                isDark = isDark,
                textColor = textColor,
                mutedColor = mutedColor,
                listState = listState,
                modifier = Modifier.nestedScroll(pullConnection),
                onChooseSources = { pickerOpen = true },
                onOpenStory = { item ->
                    runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(item.link)),
                        )
                    }
                },
                onLongPressStory = { item -> menuItem = item },
                onOpenWeather = {
                    val pkg = ottoFeedWeatherApp(context, store)
                    if (pkg != null) ottoFeedOpenApp(context, pkg)
                },
                miniOrder = store.miniOrder(),
                onMiniReorder = { keys -> store.setMiniOrder(keys) },
                onOpenCalendar = {
                    runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, android.provider.CalendarContract.CONTENT_URI),
                        )
                    }
                },
            )
        }
        if (savedOpen) {
            OttoFeedSavedSheet(
                store = store,
                isDark = isDark,
                hazeState = hazeState,
                textColor = textColor,
                mutedColor = mutedColor,
                onClose = { savedOpen = false },
                onOpenStory = { item ->
                    runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(item.link)),
                        )
                    }
                },
            )
        }
        val menuFor = menuItem
        if (menuFor != null) {
            OttoFeedStoryMenu(
                item = menuFor,
                isSaved = store.savedItems().any { it.link == menuFor.link },
                isDark = isDark,
                hazeState = hazeState,
                textColor = textColor,
                mutedColor = mutedColor,
                onSaveToggle = {
                    if (store.savedItems().any { it.link == menuFor.link }) {
                        store.unsaveItem(menuFor.link)
                    } else {
                        store.saveItem(menuFor)
                    }
                    menuItem = null
                },
                onHide = {
                    store.hideItem(menuFor.link)
                    hiddenTick++
                    menuItem = null
                },
                onMute = {
                    store.muteOrigin(menuFor.origin.ifEmpty { menuFor.source })
                    hiddenTick++
                    menuItem = null
                },
                onClose = { menuItem = null },
            )
        }
        if (pickerOpen) {
            OttoFeedPickerSheet(
                isDark = isDark,
                hazeState = hazeState,
                textColor = textColor,
                mutedColor = mutedColor,
                onDone = {
                    pickerOpen = false
                    scope.launch { refresh() }
                },
            )
        }
    }
}

@Composable
private fun OttoFeedList(
    items: List<OttoFeedItem>,
    scores: List<OttoScoreCard>,
    weatherCard: OttoMiniCard?,
    calendarCard: OttoMiniCard?,
    hasPicks: Boolean,
    loadFailed: Boolean,
    refreshing: Boolean,
    isDark: Boolean,
    textColor: Color,
    mutedColor: Color,
    listState: androidx.compose.foundation.lazy.LazyListState,
    modifier: Modifier,
    onChooseSources: () -> Unit,
    onOpenStory: (OttoFeedItem) -> Unit,
    onLongPressStory: (OttoFeedItem) -> Unit,
    onOpenWeather: () -> Unit,
    onOpenCalendar: () -> Unit,
    miniOrder: List<String> = emptyList(),
    onMiniReorder: (List<String>) -> Unit = {},
) {
    if (!hasPicks) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(modifier = Modifier.height(48.dp))
            Text(
                text = "Your feed is empty",
                color = textColor,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Choose the news sources and favourite teams you want here. Nothing is picked for you.",
                color = mutedColor,
                fontSize = 14.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
            TextButton(onClick = onChooseSources) {
                Text(text = "Choose sources", color = textColor)
            }
        }
        return
    }
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    ) {
        if (weatherCard != null || calendarCard != null || scores.isNotEmpty()) {
            item(key = "mini-row") {
                // P137: mini cards half a normal card wide, one
                // uniform smaller size; row resets to beginning
                // once vertical scrolling starts; long-press drag
                // sideways reorders, saved on-device.
                val miniRowState = rememberLazyListState()
                LaunchedEffect(listState.isScrollInProgress) {
                    if (listState.isScrollInProgress) miniRowState.scrollToItem(0, 0)
                }
                val entryKeys = mutableListOf<String>()
                if (weatherCard != null) entryKeys += "weather"
                if (calendarCard != null) entryKeys += "calendar"
                for (card in scores) entryKeys += "score:" + card.id.ifEmpty { card.teamName }
                var orderedKeys by remember(entryKeys.joinToString(",")) {
                    mutableStateOf(
                        miniOrder.filter { it in entryKeys } +
                            entryKeys.filter { it !in miniOrder },
                    )
                }
                val density = LocalDensity.current
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val miniWidth = (maxWidth - 8.dp) / 2
                    val stepPx = with(density) { (miniWidth + 8.dp).toPx() }
                    LazyRow(
                        state = miniRowState,
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement =
                            androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                    ) {
                        items(orderedKeys, key = { it }) { key ->
                            var dragPx by remember(key) { mutableStateOf(0f) }
                            Box(
                                modifier = Modifier.pointerInput(key, orderedKeys) {
                                    detectDragGesturesAfterLongPress(
                                        onDragEnd = { dragPx = 0f },
                                        onDragCancel = { dragPx = 0f },
                                    ) { change, dragAmount ->
                                        change.consume()
                                        dragPx += dragAmount.x
                                        val index = orderedKeys.indexOf(key)
                                        if (dragPx > stepPx / 2 && index < orderedKeys.lastIndex) {
                                            val next = orderedKeys.toMutableList()
                                            next.removeAt(index)
                                            next.add(index + 1, key)
                                            orderedKeys = next
                                            onMiniReorder(next)
                                            dragPx = 0f
                                        } else if (dragPx < -stepPx / 2 && index > 0) {
                                            val next = orderedKeys.toMutableList()
                                            next.removeAt(index)
                                            next.add(index - 1, key)
                                            orderedKeys = next
                                            onMiniReorder(next)
                                            dragPx = 0f
                                        }
                                    }
                                },
                            ) {
                                when {
                                    key == "weather" && weatherCard != null ->
                                        OttoFeedMiniCardView(
                                            weatherCard, isDark, textColor, mutedColor,
                                            miniWidth, onOpenWeather,
                                        )
                                    key == "calendar" && calendarCard != null ->
                                        OttoFeedMiniCardView(
                                            calendarCard, isDark, textColor, mutedColor,
                                            miniWidth, onOpenCalendar,
                                        )
                                    else -> {
                                        val card = scores.firstOrNull {
                                            "score:" + it.id.ifEmpty { it.teamName } == key
                                        }
                                        if (card != null) {
                                            OttoFeedMiniScoreCardView(
                                                card, isDark, textColor, mutedColor, miniWidth,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }
        }
        if (loadFailed) {
            item(key = "load-failed") {
                Text(
                    text = "Could not refresh just now — showing the last headlines Otto fetched. Pull down to try again.",
                    color = mutedColor,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        }
        if (items.isEmpty() && !refreshing) {
            item(key = "no-headlines") {
                Text(
                    text = "No headlines yet. Pull down to refresh, or check the sources you picked.",
                    color = mutedColor,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            }
        }
        items(items, key = { it.link }) { item ->
            OttoFeedCardView(
                item, isDark, textColor, mutedColor,
                onClick = { onOpenStory(item) },
                onLongClick = { onLongPressStory(item) },
            )
            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}

@Composable
private fun OttoFeedMiniCardView(
    card: OttoMiniCard,
    isDark: Boolean,
    textColor: Color,
    mutedColor: Color,
    width: Dp,
    onClick: () -> Unit,
) {
    val tileFill = LocalOttoKit.current.tileFill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .width(width)
            .height(64.dp)
            .clip(shape)
            .background(tileFill)
            .border(1.dp, border, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(
            text = card.label,
            color = mutedColor,
            fontSize = 10.sp,
            maxLines = 1,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = card.headline,
            color = textColor,
            fontSize = 12.sp,
            maxLines = 2,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            text = card.detail,
            color = mutedColor,
            fontSize = 10.sp,
            maxLines = 1,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

@Composable
private fun OttoFeedMiniScoreCardView(
    card: OttoScoreCard,
    isDark: Boolean,
    textColor: Color,
    mutedColor: Color,
    width: Dp,
) {
    val tileFill = LocalOttoKit.current.tileFill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .width(width)
            .height(64.dp)
            .clip(shape)
            .background(tileFill)
            .border(1.dp, border, shape)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (card.logoUrl.isNotEmpty()) {
                val context = LocalContext.current
                var logo by remember(card.logoUrl) { mutableStateOf<ImageBitmap?>(null) }
                LaunchedEffect(card.logoUrl) {
                    logo = withContext(Dispatchers.IO) {
                        OttoFeedImages.load(context.applicationContext, card.logoUrl)
                            ?.asImageBitmap()
                    }
                }
                val shownLogo = logo
                if (shownLogo != null) {
                    Image(
                        bitmap = shownLogo,
                        contentDescription = null,
                        modifier = Modifier.width(18.dp).height(18.dp),
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                }
            }
            Text(
                text = card.leagueLabel + " \u00b7 " + card.teamName,
                color = mutedColor,
                fontSize = 10.sp,
                maxLines = 1,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Text(
            text = card.headline,
            color = textColor,
            fontSize = 12.sp,
            maxLines = 2,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            text = card.detail,
            color = mutedColor,
            fontSize = 10.sp,
            maxLines = 1,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

@Composable
private fun OttoFeedCardView(
    item: OttoFeedItem,
    isDark: Boolean,
    textColor: Color,
    mutedColor: Color,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
) {
    val context = LocalContext.current
    val tileFill = LocalOttoKit.current.tileFill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val shape = RoundedCornerShape(16.dp)
    var image by remember(item.imageUrl) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(item.imageUrl) {
        val url = item.imageUrl ?: return@LaunchedEffect
        image = withContext(Dispatchers.IO) {
            OttoFeedImages.load(context.applicationContext, url)?.asImageBitmap()
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(tileFill)
            .border(1.dp, border, shape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        val shown = image
        if (shown != null) {
            Image(
                bitmap = shown,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().height(160.dp),
            )
        }
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(
                text = item.title,
                color = textColor,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = item.source +
                    (if (item.origin.startsWith("Google News") || item.origin.startsWith("Local")) {
                        " · " + item.origin
                    } else {
                        ""
                    }) +
                    ottoFeedTimeSuffix(item.timeMs),
                color = mutedColor,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

@Composable
private fun OttoFeedSavedSheet(
    store: OttoFeedStore,
    isDark: Boolean,
    hazeState: HazeState,
    textColor: Color,
    mutedColor: Color,
    onClose: () -> Unit,
    onOpenStory: (OttoFeedItem) -> Unit,
) {
    val fill = LocalOttoKit.current.menuFill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val shape = RoundedCornerShape(20.dp)
    var saved by remember { mutableStateOf(store.savedItems()) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(shape)
            .frostStrong(hazeState, fill)
            .border(1.dp, border, shape),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Saved stories",
                    color = textColor,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onClose) {
                    Text(text = "Done", color = textColor)
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                if (saved.isEmpty()) {
                    Text(
                        text = "Nothing saved yet. Long-press a story and choose Save.",
                        color = mutedColor,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(12.dp),
                    )
                }
                for (item in saved) {
                    OttoFeedCardView(
                        item, isDark, textColor, mutedColor,
                        onClick = { onOpenStory(item) },
                        onLongClick = {
                            store.unsaveItem(item.link)
                            saved = store.savedItems()
                        },
                    )
                    Text(
                        text = "Long-press to remove from Saved",
                        color = mutedColor,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 2.dp, bottom = 10.dp),
                    )
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun OttoFeedStoryMenu(
    item: OttoFeedItem,
    isSaved: Boolean,
    isDark: Boolean,
    hazeState: HazeState,
    textColor: Color,
    mutedColor: Color,
    onSaveToggle: () -> Unit,
    onHide: () -> Unit,
    onMute: () -> Unit,
    onClose: () -> Unit,
) {
    val fill = LocalOttoKit.current.menuFill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier = Modifier.fillMaxSize().clickable(onClick = onClose),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
                .clip(shape)
                .frostStrong(hazeState, fill)
                .border(1.dp, border, shape)
                .clickable(onClick = {})
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(
                text = item.title,
                color = textColor,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
            )
            Text(
                text = item.origin.ifEmpty { item.source },
                color = mutedColor,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
            )
            TextButton(onClick = onSaveToggle) {
                Text(text = if (isSaved) "Remove from Saved" else "Save story", color = textColor)
            }
            TextButton(onClick = onHide) {
                Text(text = "Hide this story", color = textColor)
            }
            TextButton(onClick = onMute) {
                Text(
                    text = "Mute " + item.origin.ifEmpty { item.source },
                    color = textColor,
                )
            }
            TextButton(onClick = onClose) {
                Text(text = "Cancel", color = mutedColor)
            }
        }
    }
}

@Composable
private fun OttoFeedPickerSheet(
    isDark: Boolean,
    hazeState: HazeState,
    textColor: Color,
    mutedColor: Color,
    onDone: () -> Unit,
) {
    val fill = LocalOttoKit.current.menuFill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(shape)
            .frostStrong(hazeState, fill)
            .border(1.dp, border, shape),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Feed sources",
                    color = textColor,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDone) {
                    Text(text = "Done", color = textColor)
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                OttoFeedPickerContent(textColor = textColor, mutedColor = mutedColor)
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}

private fun ottoFeedTimeSuffix(timeMs: Long): String {
    if (timeMs <= 0L) return ""
    val ageMs = System.currentTimeMillis() - timeMs
    val label = when {
        ageMs < 60_000L -> "just now"
        ageMs < 60 * 60_000L -> "${ageMs / 60_000L}m ago"
        ageMs < 24 * 60 * 60_000L -> "${ageMs / (60 * 60_000L)}h ago"
        else -> SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(timeMs))
    }
    return " · $label"
}
