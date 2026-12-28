@file:OptIn(ExperimentalHazeApi::class)

package com.otto.launcher

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Velocity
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
        val sources = store.activeSources()
        val favourites = store.favourites()
        val freshItems = withContext(Dispatchers.IO) { ottoFeedFetchItems(sources) }
        val freshScores = withContext(Dispatchers.IO) { ottoFeedFetchScores(favourites) }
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
        val stale = System.currentTimeMillis() - store.cacheFetchedAtMs() > 30 * 60 * 1000L
        val picksChanged = store.cacheFingerprint() != store.fingerprint()
        if (stale || picksChanged) refresh()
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
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { scope.launch { refresh() } }, enabled = !refreshing) {
                    Text(text = if (refreshing) "Refreshing…" else "Refresh", color = textColor)
                }
                TextButton(onClick = { pickerOpen = true }) {
                    Text(text = "Sources", color = textColor)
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
            OttoFeedList(
                items = items,
                scores = scores,
                hasPicks = store.activeSources().isNotEmpty() || store.favourites().isNotEmpty(),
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
        if (scores.isNotEmpty()) {
            item(key = "score-row") {
                // P135: mini score cards in one row pinned to the
                // top-left, scrolling sideways as teams are added.
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                ) {
                    items(scores, key = { "score:" + it.leagueLabel + ":" + it.teamName }) { card ->
                        OttoFeedMiniScoreCardView(card, isDark, textColor, mutedColor)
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
            OttoFeedCardView(item, isDark, textColor, mutedColor) { onOpenStory(item) }
            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}

@Composable
private fun OttoFeedMiniScoreCardView(
    card: OttoScoreCard,
    isDark: Boolean,
    textColor: Color,
    mutedColor: Color,
) {
    val tileFill = LocalOttoKit.current.tileFill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .width(168.dp)
            .clip(shape)
            .background(tileFill)
            .border(1.dp, border, shape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            text = card.leagueLabel + " · " + card.teamName,
            color = mutedColor,
            fontSize = 11.sp,
            maxLines = 1,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = card.headline,
            color = textColor,
            fontSize = 14.sp,
            maxLines = 3,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            text = card.detail,
            color = mutedColor,
            fontSize = 12.sp,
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
            .clickable(onClick = onClick),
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
                text = item.source + ottoFeedTimeSuffix(item.timeMs),
                color = mutedColor,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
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
