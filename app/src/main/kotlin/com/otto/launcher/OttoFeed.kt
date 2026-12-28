@file:OptIn(ExperimentalHazeApi::class, ExperimentalFoundationApi::class)

package com.otto.launcher

import android.content.Intent
import androidx.activity.ComponentActivity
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
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
    var lastUpdatedMs by remember { mutableStateOf(store.cacheFetchedAtMs()) }
    var loadFailed by remember { mutableStateOf(false) }
    var pickerOpen by remember { mutableStateOf(false) }
    var savedOpen by remember { mutableStateOf(false) }
    var menuItem by remember { mutableStateOf<OttoFeedItem?>(null) }
    var weatherCard by remember { mutableStateOf<OttoMiniCard?>(null) }
    var calendarCard by remember { mutableStateOf<OttoMiniCard?>(null) }
    var extraCards by remember {
        mutableStateOf<List<Pair<String, OttoMiniCard>>>(emptyList())
    }
    var hiddenTick by remember { mutableStateOf(0) }
    var pullPx by remember { mutableStateOf(0f) }
    val listState = rememberLazyListState()

    val textColor = if (isDark) Color(0xFFF5F5F5) else Color(0xFF1A1A1A)
    val mutedColor = if (isDark) Color(0xFFAAAAAA) else Color(0xFF333333)
    val fill = LocalOttoKit.current.fill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val shape = RoundedCornerShape(20.dp)

    // Declared before every use below (local functions do not
    // forward-reference in Kotlin).
    // P138 F80: mini cards and scores refresh on every feed
    // entry and resume, so first composition is never the
    // stale cached row Robert saw on 1.9.1.
    suspend fun refreshMinis() {
        val favourites = store.favourites()
        val freshScores = withContext(Dispatchers.IO) {
            ottoFeedFetchScores(favourites)
        }
        if (freshScores.isNotEmpty() || favourites.isEmpty()) {
            scores = freshScores
        }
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
        extraCards = withContext(Dispatchers.IO) { ottoFeedFetchExtraMinis(store) }
    }

    suspend fun refresh() {
        if (refreshing) return
        refreshing = true
        val fingerprintAtStart = store.fingerprint()
        val sources = store.activeSources() + store.topicSources()
        val freshItems = withContext(Dispatchers.IO) { ottoFeedFetchItems(sources) }
        refreshMinis()
        if (freshItems.isNotEmpty() || sources.isEmpty()) {
            items = freshItems
            loadFailed = false
        } else {
            // Keep the cached cards; say plainly that this try failed.
            loadFailed = true
        }
        // A failed refresh does not stamp the cache — the next
        // feed open tries again instead of waiting thirty minutes.
        if (!loadFailed) {
            store.saveCache(items, ottoFeedScoresToJson(scores), fingerprintAtStart)
            lastUpdatedMs = System.currentTimeMillis()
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
            // P138 F80: even with a fresh headline cache, the
            // mini row re-reads live state on entry — cached
            // scores may predate the current picks.
            refreshMinis()
        }
    }

    // P138 F80: returning to the launcher refreshes the mini
    // row too, without needing a leave-and-return cycle.
    val feedActivity = context as? ComponentActivity
    DisposableEffect(feedActivity, isCurrent) {
        if (feedActivity == null || !isCurrent) {
            onDispose { }
        } else {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    scope.launch { refreshMinis() }
                }
            }
            feedActivity.lifecycle.addObserver(observer)
            onDispose { feedActivity.lifecycle.removeObserver(observer) }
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
            // P138 F80: no start padding — the feed panel's
            // outer edge sits at the canvas 18dp anchor, flush
            // with the clock box edge (was 18 + 4 = 22dp).
            .padding(start = 0.dp, top = 4.dp, end = 4.dp, bottom = 4.dp)
            .clip(shape)
            .frost(hazeState, fill)
            .border(1.dp, border, shape),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Otto Feed",
                        color = textColor,
                        fontSize = 14.sp,
                        lineHeight = 17.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                    if (lastUpdatedMs > 0L) {
                        Text(
                            text = "Updated " + SimpleDateFormat(
                                "h:mm a",
                                Locale.getDefault(),
                            ).format(Date(lastUpdatedMs)),
                            color = mutedColor,
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            maxLines = 1,
                        )
                    }
                }
                // P137 glyph buttons; P138 F80: compact Otto
                // frost tiles close together, not stock
                // Material TextButtons with minimum width.
                OttoFeedGlyphButton("\u21bb", isDark, textColor, spinning = refreshing) {
                    if (!refreshing) scope.launch { refresh() }
                }
                Spacer(modifier = Modifier.width(6.dp))
                OttoFeedGlyphButton("\u2606", isDark, textColor) { savedOpen = true }
                Spacer(modifier = Modifier.width(6.dp))
                OttoFeedGlyphButton("\u2630", isDark, textColor) { pickerOpen = true }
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
                    lineHeight = 16.sp,
                    maxLines = 1,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(vertical = 4.dp)
                        .height(24.dp),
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
                extraCards = extraCards,
                hasPicks = store.activeSources().isNotEmpty() ||
                    store.topicSources().isNotEmpty() ||
                    store.favourites().isNotEmpty() ||
                    store.weatherEnabled() || store.calendarEnabled() ||
                    store.alertsEnabled() || store.wweEnabled() ||
                    store.stockTickers().isNotEmpty() ||
                    store.kalshiPicks().isNotEmpty(),
                loadFailed = loadFailed,
                refreshing = refreshing,
                isDark = isDark,
                textColor = textColor,
                mutedColor = mutedColor,
                listState = listState,
                isCurrent = isCurrent,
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
                onOpenExtra = { key ->
                    val url = when {
                        key == "alerts" -> "https://www.weather.gov/"
                        key == "wwe" -> "https://www.wwe.com/"
                        key.startsWith("stock:") ->
                            "https://finance.yahoo.com/quote/" + key.removePrefix("stock:")
                        else -> "https://kalshi.com/"
                    }
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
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
private fun OttoFeedGlyphButton(
    glyph: String,
    isDark: Boolean,
    textColor: Color,
    spinning: Boolean = false,
    onClick: () -> Unit,
) {
    // P138 F81: the refresh glyph spins while refreshing.
    var spinDegrees by remember { mutableStateOf(0f) }
    LaunchedEffect(spinning) {
        if (!spinning) {
            spinDegrees = 0f
            return@LaunchedEffect
        }
        while (true) {
            delay(16L)
            spinDegrees = (spinDegrees + 6f) % 360f
        }
    }
    val tileFill = LocalOttoKit.current.tileFill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val shape = RoundedCornerShape(50)
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(shape)
            .background(tileFill)
            .border(1.dp, border, shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = glyph,
            color = textColor,
            fontSize = 16.sp,
            maxLines = 1,
            modifier = Modifier.graphicsLayer { rotationZ = spinDegrees },
        )
    }
}

@Composable
private fun OttoFeedList(
    items: List<OttoFeedItem>,
    scores: List<OttoScoreCard>,
    weatherCard: OttoMiniCard?,
    calendarCard: OttoMiniCard?,
    extraCards: List<Pair<String, OttoMiniCard>> = emptyList(),
    hasPicks: Boolean,
    loadFailed: Boolean,
    refreshing: Boolean,
    isDark: Boolean,
    textColor: Color,
    mutedColor: Color,
    listState: androidx.compose.foundation.lazy.LazyListState,
    isCurrent: Boolean = false,
    modifier: Modifier,
    onChooseSources: () -> Unit,
    onOpenStory: (OttoFeedItem) -> Unit,
    onLongPressStory: (OttoFeedItem) -> Unit,
    onOpenWeather: () -> Unit,
    onOpenCalendar: () -> Unit,
    onOpenExtra: (String) -> Unit = {},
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
    // P139 F83: the scroll viewport is inset to the card
    // edges and clipped to the card radius, with a clear gap
    // under the header glyphs and its bottom above the canvas
    // bottom border. Partially scrolled cards are clipped at
    // the canvas bottom (never overlapping it) and keep
    // rounded top and bottom corners while scrolling under
    // the header and at the bottom, instead of being cut
    // flat square at the panel edges.
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxSize()
            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 12.dp)
            .clip(RoundedCornerShape(16.dp)),
        contentPadding = PaddingValues(top = 4.dp, bottom = 8.dp),
    ) {
        if (weatherCard != null || calendarCard != null || scores.isNotEmpty() ||
            extraCards.isNotEmpty()
        ) {
            item(key = "mini-row") {
                // P137: mini cards half a normal card wide, one
                // uniform smaller size; row resets to beginning
                // once vertical scrolling starts; long-press drag
                // sideways reorders, saved on-device.
                val miniRowState = rememberLazyListState()
                // P139 F82: the mini row returns to its
                // beginning when the feed is left and when it
                // is returned to, not only on vertical scroll.
                LaunchedEffect(isCurrent) {
                    miniRowState.scrollToItem(0, 0)
                }
                LaunchedEffect(listState.isScrollInProgress) {
                    if (listState.isScrollInProgress) miniRowState.scrollToItem(0, 0)
                }
                val entryKeys = mutableListOf<String>()
                if (weatherCard != null) entryKeys += "weather"
                if (calendarCard != null) entryKeys += "calendar"
                for ((extraKey, _) in extraCards) entryKeys += extraKey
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
                                    extraCards.any { it.first == key } -> {
                                        val extra = extraCards.first { it.first == key }
                                        OttoFeedMiniCardView(
                                            extra.second, isDark, textColor, mutedColor,
                                            miniWidth, { onOpenExtra(key) },
                                        )
                                    }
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
            lineHeight = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = card.headline,
            color = textColor,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            text = card.detail,
            color = mutedColor,
            fontSize = 10.sp,
            lineHeight = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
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
                lineHeight = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Text(
            text = card.headline,
            color = textColor,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            text = card.detail,
            color = mutedColor,
            fontSize = 10.sp,
            lineHeight = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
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
