@file:OptIn(ExperimentalHazeApi::class, ExperimentalFoundationApi::class)

package com.otto.launcher

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.chrisbanes.haze.ExperimentalHazeApi
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Right rail (D3/D15/D16): flush with the right edge, rounded corners ONLY
 * on its left side (22dp), vertically centred. Five tiles top→bottom —
 * Mail, Phone, Music, Settings, Clock — each showing its real app icon,
 * all five visible without scrolling (5 × 52dp tiles + 6dp gaps = 284dp).
 * Tile size 52×52dp, 14dp corners. Tapping a tile launches its app.
 *
 * A + indicator below the Clock tile opens the add-apps picker (P3.2,
 * D15/D36; D102: the down-arrow is a + now, and it disappears
 * completely at 15 apps, reappearing when one is removed): pick an
 * app and it is
 * appended to the rail as a new tile (slots rail5..rail14, at most 15
 * apps on the rail — the picker refuses past 15). The list itself
 * scrolls by dragging (LazyColumn) once it holds more than the five
 * visible tiles; the five defaults stay visible without scrolling.
 * When the rail scrolls, a slim scrollbar in a small frosted pill
 * sits left of the + (D103; refined P4.13, D104: 14×24dp pill, fixed
 * 3×6dp thumb inset 3dp from the inside edges, pair shifted right so
 * the gap is centred on the icons' centre), and the list's edges fade
 * (bottom while there is more below, top once scrolled down).
 *
 * P3 (D11): long-press a tile to change what it opens (the picker);
 * a tile with an assignment opens what was picked and shows its icon
 * (or the lock glyph for the Lock screen action). Unassigned tiles
 * keep their D3 defaults. Long-pressing an ADDED tile and choosing
 * "Reset to default" clears its slot, which removes the tile.
 *
 * P5 (D57): the long-press opens the tile menu first (Set app /
 * Change icon / Move) instead of the picker directly, and Move is a
 * drag-to-reorder mode — the list stops scrolling, a tile follows
 * the finger vertically, crossing a neighbour's midpoint swaps the
 * two, and the new order live-saves on every swap (the drawer
 * pattern). The 15-app cap stands.
 *
 * Autohide (D16): the mechanism is implemented (rail slides away; a 14dp
 * frosted edge tab at the right edge, mid-height, returns it on swipe-in
 * or tap; 5s idle re-hide, only while untouched — D100, revised P4.13
 * from 6s: Robert tested 6s on device and said 5s) with
 * [autoHideEnabled] defaulting OFF, so the rail is always visible in P1.
 * P4 only adds the Settings toggle.
 */
/**
 * The rail strip's measured bounds (P5.23, D138): the status
 * bubbles anchor to the strip, so the strip reports its position
 * in root coordinates (px) — [topY] its top edge, [rightX] its
 * right edge, [widthPx] its width. The bubbles sit directly above
 * the strip, exactly the strip's width, centred on it (which, for
 * a flush-right strip, is right-aligned to it) with an 8 dp gap.
 * P5.25 (D138 REFINED 4): [stripCornerRadius] is the strip's own
 * corner radius (s.mock(22)) — the bubbles' outer pill matches
 * the RAIL's radius, so it is threaded through here, never
 * hardcoded in StatusBubbles.
 * P101 (D159): [heightPx] is the strip's height — the
 * notification pill sits 8 dp below its bottom edge.
 */
data class RailStripBounds(
    val topY: Float,
    val rightX: Float,
    val widthPx: Float,
    val stripCornerRadius: Dp,
    val heightPx: Float,
)

@Composable
fun Rail(
    hazeState: HazeState,
    apps: List<RailApp>,
    autoHideEnabled: Boolean,
    isDark: Boolean,
    assignments: Map<String, String> = emptyMap(),
    onLaunchTarget: (String) -> Unit = {},
    onAddRequest: () -> Unit = {},
    modifier: Modifier = Modifier,
    // P5 (D57): long-press a tile opens the tile menu (Set app /
    // Change icon / Move) instead of the picker directly. P101
    // (D157): the menu is the shared floating popup now — the
    // long-press also reports the tile's root-space bounds, so the
    // popup anchors to the tile (null when the tile is not laid
    // out, and the popup centres then).
    onTileMenu: (RailApp, IntRect?) -> Unit = { _, _ -> },
    // P5 (D57): rail reorder mode — the list stops scrolling and a
    // drag on a tile moves it; the new order live-saves through
    // onReorder on every swap. Tiles with no target and no launch
    // intent are fixed anchors — they cannot be dragged (nothing to
    // save for them). The caller commits the order to the assignment
    // store (rail0..rail14), so [apps] re-derives in the new order.
    reorderMode: Boolean = false,
    onReorder: (List<RailApp>) -> Unit = {},
    onReorderModeExit: () -> Unit = {},
    // P5.19 (D44): notification badges — counts per package + the
    // Settings toggle; a tile's count comes from its app target
    // (or its launch intent's component when unassigned).
    badgeCounts: Map<String, Int> = emptyMap(),
    badgesOn: Boolean = true,
    // P5.23 (D138): the strip reports its measured bounds so the
    // status bubbles can anchor directly above it (see
    // RailStripBounds). Null by default — only HomeScreen wires it.
    onStripBounds: ((RailStripBounds) -> Unit)? = null,
    // P5.27 (D150): the rail reports its autohide visibility so the
    // signal/Wi-Fi group can hide and return with it (same timing,
    // same trigger). Null by default — only HomeScreen wires it.
    onVisibilityChange: ((Boolean) -> Unit)? = null,
    // P134: bumped by HomeScreen on every return home (Home
    // press) — the rail scrolls back to its first tile.
    resetSignal: Int = 0,
) {
    // P2.4: the frost kit follows the SYSTEM THEME, not the wallpaper —
    // in dark mode on a light wallpaper the strip and tiles are dark
    // frosted glass (with the more see-through P2.4 dark fills, so they
    // read as glass, not slabs), in light mode they are light. The P2.3
    // wallpaper-driven selection is removed: it read a remembered state
    // defaulting to dark, so the rail stayed dark in every mode and the
    // app looked stuck in dark mode. The whole kit (strip/tile fills,
    // border, glyph, tab fill) follows the fill — a light fill with a
    // light glyph would be unreadable. Same blur, same border language,
    // same tonal step between strip and tiles: only which kit is selected
    // changes. Capture the colours OUTSIDE any Haze block (draw-time
    // lambda).
    // P5.25 (D98): the strip/tile fills come from the resolved
    // kit (seed-tinted in Material You, today's constants in
    // Neutral); the border and glyph stay the neutral kit
    // constants, in every family.
    val kit = LocalOttoKit.current
    val stripFill = kit.stripFill
    val tileFill = kit.tileFill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val glyph = if (isDark) Frost.DarkGlyph else Frost.LightGlyph

    var visible by remember { mutableStateOf(true) }
    // P5.27 (D150): report every visibility flip (the 5s timer,
    // the edge tab) so the signal/Wi-Fi group follows the rail.
    LaunchedEffect(visible) { onVisibilityChange?.invoke(visible) }
    val offsetX by animateDpAsState(
        targetValue = if (visible) 0.dp else 90.dp,
        animationSpec = tween(durationMillis = 300),
        label = "railOffset",
    )
    val listState = rememberLazyListState()
    // P5 (D57): the reorder drag — the dragged tile's INDEX in the
    // list, the finger's Y in list-local coordinates, and the edge
    // auto-scroll job. The dragged tile's centre comes from the list's
    // layout info (the PLACEMENT offset — the P4.12 lesson: visual
    // bounds chase the finger and the drag collapses). The list the
    // detector reads is a rememberUpdatedState ref, so the gesture
    // block (keyed on reorderMode) always reads the current order.
    // P5.3 (item 12): the dragged tile is tracked by INDEX, not by
    // slot — the slot is positional and saveRailOrder reassigns it
    // on every swap, so a slot-tracked drag moved the WRONG tile
    // after the first swap. The index is updated to `to` on every
    // swap, so it cannot go stale; it also stays correct for two
    // identical tiles (two Lock tiles share a target, so no
    // target-based identity could tell them apart).
    val scope = rememberCoroutineScope()
    // P5.10 (rail drag audit, 12-step): the reorder drag tracks the
    // dragged tile by APP IDENTITY (railAppIdentity — the stable
    // "package/class"), never by index (the P5.3 root cause: the
    // index went stale across swaps) and never by slot (positional —
    // the P5.3 crash fix). The finger's Y in list-local coordinates
    // targets and auto-scrolls; the rendered translation is a delta
    // from the tile's live centre. The list is PINNED for the drag's
    // duration (a local dragOrder copy, seeded at pickup) so a store
    // write mid-drag can never re-seed the list under the finger;
    // the order commits ONCE, at drop. The list the detector reads is
    // a rememberUpdatedState ref, so the gesture block (keyed on
    // reorderMode) always reads the current order.
    var dragAppId by remember { mutableStateOf<String?>(null) }
    var dragFingerY by remember { mutableStateOf<Float?>(null) }
    var dragOrder by remember { mutableStateOf<List<RailApp>?>(null) }
    var autoScrollJob by remember { mutableStateOf<Job?>(null) }
    val dragAppsRef = rememberUpdatedState(dragOrder ?: apps)
    // P5.10 (rail drag audit step 5): the nearest-item fallback band
    // (48dp, Y only) — in px, captured at composition (the detector
    // runs outside composition and cannot read LocalDensity).
    val nearestBandPx = with(LocalDensity.current) { 48.dp.toPx() }

    fun endRailDrag() {
        autoScrollJob?.cancel()
        autoScrollJob = null
        val order = dragOrder
        // Commit once, at drop — and only when the order actually
        // changed (a tap that never moved commits nothing).
        val changed = order != null && order.map { it.slot } != apps.map { it.slot }
        dragAppId = null
        dragFingerY = null
        dragOrder = null
        if (changed) onReorder(order!!)
    }

    /** The tile at list-local Y, or null (a gap or outside the list). */
    fun railItemAt(y: Float): RailApp? {
        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { item ->
            y >= item.offset.toFloat() && y < (item.offset + item.size).toFloat()
        } ?: return null
        return dragAppsRef.value.getOrNull(info.index)
    }

    /** The tile whose centre is nearest [y] (Y only), within 48dp — the
     * fallback when the finger sits in a gap between tiles (the audit
     * step 5: a gap must not end the drag's targeting). */
    fun nearestRailItemAt(y: Float): RailApp? {
        val info = listState.layoutInfo.visibleItemsInfo.minByOrNull { item ->
            abs((item.offset + item.size / 2f) - y)
        } ?: return null
        if (abs((info.offset + info.size / 2f) - y) > nearestBandPx) return null
        return dragAppsRef.value.getOrNull(info.index)
    }

    /** A tile is draggable when it has something to save (a target or a launch intent). */
    fun railDraggable(app: RailApp): Boolean =
        app.target != null || app.launchIntent?.component != null

    /** Move the dragged tile across [y]: crossing a neighbour swaps
     * the two — on the PINNED local copy only (the store is not
     * touched until the drop commits). Both ends are re-derived by
     * app identity on every call, so the drag can never go stale
     * across swaps (the P5.3 root cause). P102 (F11): each swap
     * moves ONE position only — the target under the finger sets
     * the DIRECTION, but the swap goes to the ADJACENT neighbour
     * (from ± 1), so a fast drag across several tiles walks one
     * step at a time instead of jumping straight to the finger.
     * The draggability check is on the neighbour actually being
     * displaced, not the finger's tile. */
    fun moveRailDraggedTo(y: Float) {
        val id = dragAppId ?: return
        val current = dragAppsRef.value
        val from = current.indexOfFirst { railAppIdentity(it) == id }
        if (from < 0) return
        val target = railItemAt(y) ?: nearestRailItemAt(y) ?: return
        val targetIndex = current.indexOfFirst { railAppIdentity(it) == railAppIdentity(target) }
        if (targetIndex < 0 || targetIndex == from) return
        val to = if (targetIndex > from) from + 1 else from - 1
        if (!railDraggable(current[to])) return
        dragOrder = current.toMutableList().apply { add(to, removeAt(from)) }
    }

    /** Edge auto-scroll while a reorder drag is held near the top or
     * bottom (the drawer pattern). Starts on the latch (with the
     * drag, not after it); after every scroll step the targeting
     * re-runs, so a tile scrolled under the finger swaps at once.
     * The band is 120px (was 60px — the old band was too narrow to
     * reach on a long list). */
    fun startRailAutoScroll() {
        autoScrollJob?.cancel()
        autoScrollJob = scope.launch {
            while (true) {
                val y = dragFingerY ?: break
                val viewport = listState.layoutInfo.viewportSize.height
                when {
                    y < 120f -> {
                        val target = (listState.firstVisibleItemIndex - 1).coerceAtLeast(0)
                        if (target != listState.firstVisibleItemIndex) {
                            listState.scrollToItem(target)
                            moveRailDraggedTo(y)
                        }
                    }
                    y > viewport - 120f -> {
                        listState.scrollToItem(listState.firstVisibleItemIndex + 1)
                        moveRailDraggedTo(y)
                    }
                    else -> Unit
                }
                delay(120)
            }
        }
    }

    // P5 (D57): leaving reorder mode ends any drag in flight.
    // P5.10 (rail drag audit step 6): the audit's report claimed
    // this effect was missing — it was already here (P5.9 tree,
    // "P5 (D57)"). It stays: Done / tap-outside / Back all exit
    // through reorderMode, and the effect commits any pending order
    // via endRailDrag.
    LaunchedEffect(reorderMode) {
        if (!reorderMode) endRailDrag()
    }

    // P5.10 (rail drag audit steps 1–3): the dragged tile's rendered
    // centre (layout info, found by app identity in the pinned list)
    // and its translation from the finger — read during composition,
    // so the tile follows the finger 1:1 through a swap.
    val dragCentreY = if (dragAppId != null) {
        val order = dragOrder ?: apps
        val index = order.indexOfFirst { railAppIdentity(it) == dragAppId }
        listState.layoutInfo.visibleItemsInfo
            .firstOrNull { info -> info.index == index }
            ?.let { it.offset + it.size / 2f }
    } else {
        null
    }
    val dragOffsetY = if (dragAppId != null && dragFingerY != null && dragCentreY != null) {
        dragFingerY!! - dragCentreY
    } else {
        0f
    }
    // P4.11 (D100): set by the pointer observer on the strip (below)
    // — true while any finger is down on the rail.
    var railInteracting by remember { mutableStateOf(false) }
    // P4.11 (D100), revised P4.13: 5s idle re-hide, only while
    // untouched (was 6s — Robert tested 6s on device and said 5s).
    // The countdown restarts on any touch or scroll activity (the effect
    // keys on the scroll state and the interaction flag), so the rail
    // never vanishes under a finger that is using it — the P4.10
    // timer fired 4s after the rail returned no matter what the
    // finger was doing. In P1 the flag is off, so this never fires
    // and the rail stays visible.
    LaunchedEffect(visible, autoHideEnabled, listState.isScrollInProgress, railInteracting) {
        if (autoHideEnabled && visible && !listState.isScrollInProgress && !railInteracting) {
            delay(5000L)
            visible = false
        }
    }

    // P134: the rail resets to its first tile on return home —
    // a Home press (resetSignal from HomeScreen) and every resume
    // (returning from an app). Never while a finger is on the
    // rail, a reorder drag is running, or reorder mode is open:
    // the reset must not fight the user's hand.
    val railBusyRef = rememberUpdatedState(
        railInteracting || reorderMode || dragAppId != null,
    )
    LaunchedEffect(resetSignal) {
        if (resetSignal > 0 && !railBusyRef.value) {
            listState.scrollToItem(0)
        }
    }
    val railContext = LocalContext.current
    DisposableEffect(railContext) {
        val activity = railContext as? ComponentActivity
        if (activity == null) {
            onDispose { }
        } else {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME && !railBusyRef.value) {
                    scope.launch { listState.scrollToItem(0) }
                }
            }
            activity.lifecycle.addObserver(observer)
            onDispose { activity.lifecycle.removeObserver(observer) }
        }
    }

    // P1.1 fix 3: the rail slab spanned 99% of the screen (P1 device
    // checklist). Cause: this Column had no width of its own, and the
    // LazyColumn inside it fills the max width the parent offers, so the
    // whole strip stretched full-width. The strip is now an explicit
    // mockup-proportioned width (tile 52 + padding 6 + 8 = 66px on the
    // mockup's 340px screen), flush right, rounded corners only on the
    // left — the anchor was already correct and is unchanged. All sizes
    // scale from the real screen width (Mockup.kt), as in the dock.
    BoxWithConstraints(modifier = modifier) {
        val s = mockScale(maxWidth)
        val stripWidth = s.mock(66)
        val tileSize = s.mock(52)
        val tileGap = s.mock(6)
        val listHeight = s.mock(284) // 5 × 52 + 4 × 6: all five visible
        val stripShapeScaled = RoundedCornerShape(
            topStart = s.mock(22),
            bottomStart = s.mock(22),
        )
        val tileShape = RoundedCornerShape(s.mock(14))
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(stripWidth)
                .offset { IntOffset(offsetX.roundToPx(), 0) }
                // P5.23 (D138): report the strip's measured bounds
                // for the status bubbles. P5.27 (D150): the group
                // NO LONGER stays put while the strip slides — it
                // follows the rail's slide (see StatusBubbles).
                .onGloballyPositioned { coords ->
                    val origin = coords.positionInRoot()
                    onStripBounds?.invoke(
                        RailStripBounds(
                            topY = origin.y,
                            rightX = origin.x + coords.size.width,
                            widthPx = coords.size.width.toFloat(),
                            // P5.25 (D138 REFINED 4): the strip's
                            // own corner radius (the same s.mock(22)
                            // that builds stripShapeScaled) — the
                            // bubbles' outer pill matches the rail.
                            stripCornerRadius = s.mock(22),
                            // P101 (D159): the strip's height — the
                            // notification pill sits 8 dp below its
                            // bottom edge.
                            heightPx = coords.size.height.toFloat(),
                        ),
                    )
                }
                // P2.7: NO shadow here — the strip shadow darkened
                // the backdrop under the translucent frost to a flat
                // 242-grey rectangle on a light wallpaper (Robert's
                // P2.6 shot); the shadowless dock/clock interiors
                // measure 255. Depth comes from border + tinted fill.
                .clip(stripShapeScaled)
                .frost(hazeState, stripFill)
                .border(1.dp, border, stripShapeScaled)
                // Mockup: padding 8px 8px 8px 6px (top right bottom left).
                .padding(
                    start = s.mock(6),
                    top = s.mock(8),
                    end = s.mock(8),
                    bottom = s.mock(8),
                )
                // P4.11 (D100): watch for any finger on the strip —
                // the observer never consumes, so it cannot disturb
                // the tiles' clicks, the long-press or the scroll;
                // it only reports whether a pointer is down.
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            railInteracting = event.changes.any { it.pressed }
                        }
                    }
                },
        ) {
            // P5.10 (rail drag audit step 6): the Done pill at the top
            // of the rail, above the first tile — reorder mode exits
            // here, on tap-outside (HomeScreen), or on Back (already
            // wired). Exiting commits any pending order (endRailDrag).
            if (reorderMode) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = tileGap)
                        .clip(RoundedCornerShape(16.dp))
                        .background(tileFill)
                        .border(1.dp, border, RoundedCornerShape(16.dp))
                        .clickable { onReorderModeExit() }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Done",
                        color = glyph,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            // P4.12 (D103): the list's edges fade — the bottom edge
            // fades while there is more below, the top edge fades
            // once scrolled down. The fades are overlays of the strip
            // fill (opaque at the edge, transparent inward); they
            // draw no pointer input, so scrolling and taps pass
            // through to the list beneath.
            Box(
                modifier = Modifier
                    .height(listHeight)
                    // P115 (F61): the scrolling content is clipped to a ROUNDED
                    // viewport whose start (left) corners use the TILE's own
                    // corner radius (s.mock(14) = 16.9dp), square on the end
                    // (right), matching the strip (rounded left, flush
                    // right). The F59 3dp clip was applied but invisible:
                    // 3dp is ~8px on device against the strip's 26.6dp
                    // (~70px) curve, so a tile cut square at the viewport's
                    // corner still read as a dark tab poking past the
                    // rounded corner, top and bottom (Robert's 1.2.8
                    // re-test: "still not rounded"). The 14-mock arc is
                    // nearly concentric with the strip's arc (centres
                    // 2.45dp apart) and coincides exactly with the at-rest
                    // tile's own corner arcs, so it is a no-op at rest and
                    // rounds every scrolled cut. A fixed 26.6dp radius is
                    // NOT used here — it would shear ~9.7dp off the
                    // at-rest tile's corner (P113 §F57.3). The Box clip
                    // also rounds the edge fades' corners (same colour as
                    // the strip — invisible).
                    .clip(RoundedCornerShape(topStart = s.mock(14), bottomStart = s.mock(14))),
            ) {
                LazyColumn(
                    state = listState,
                    // Exact fit for the five default tiles: 5 × 52dp + 4 × 6dp
                    // gaps = 284dp, so all five are visible without scrolling.
                    // (P3 raises this to a scrolling max-height when apps are
                    // added beyond the five.)
                    modifier = Modifier
                        .height(listHeight)
                        // P5 (D57): the reorder drag — the list stops
                        // scrolling in reorder mode and the detector
                        // owns the touch. It reads the down unconsumed
                        // (the tile's combinedClickable consumes it in
                        // the Main pass — the P4.9 lesson). A press on
                        // a fixed anchor is ignored; a press that never
                        // moves ends on release (and commits nothing).
                        // P5.10 (rail drag audit, 12-step): the drag
                        // is tracked by app identity on a pinned local
                        // copy (dragOrder), the latch tick fires at
                        // pickup before the slop, the auto-scroll
                        // starts with it, and the order commits once
                        // at drop (endRailDrag).
                        .pointerInput(reorderMode) {
                            if (!reorderMode) return@pointerInput
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val item = railItemAt(down.position.y)
                                    ?: return@awaitEachGesture
                                if (!railDraggable(item)) return@awaitEachGesture
                                val id = railAppIdentity(item) ?: return@awaitEachGesture
                                dragAppId = id
                                dragOrder = dragAppsRef.value
                                dragFingerY = down.position.y
                                // P5.10 (D90 latch): the latch tick
                                // fires at pickup, BEFORE the slop —
                                // the tile is the finger's the moment
                                // it is pressed — and the auto-scroll
                                // starts with it.
                                Haptics.playDragLatch()
                                startRailAutoScroll()
                                val slop = awaitTouchSlopOrCancellation(down.id) { change, _ ->
                                    change.consume()
                                }
                                if (slop != null) {
                                    dragFingerY = slop.position.y
                                    moveRailDraggedTo(slop.position.y)
                                    drag(down.id) { change ->
                                        change.consume()
                                        dragFingerY = change.position.y
                                        moveRailDraggedTo(change.position.y)
                                    }
                                }
                                endRailDrag()
                            }
                        },
                    // P5 (D57): the list does not scroll under the
                    // finger in reorder mode — the drag moves the
                    // tile instead (edge auto-scroll above handles
                    // reaching off-screen tiles).
                    userScrollEnabled = !reorderMode,
                    verticalArrangement = Arrangement.spacedBy(tileGap),
                ) {
                    // P5.10 (rail drag audit step 3): the list renders
                    // from the pinned local copy while a drag is in
                    // flight — never re-seeded mid-drag. The key
                    // stays app.slot (step 9: slot keys are the P5.3
                    // crash fix — during a local drag the keys travel
                    // with the apps, and the store reassigns slots by
                    // position at drop).
                    itemsIndexed(dragOrder ?: apps, key = { _, app -> app.slot }) { index, app ->
                        RailTile(
                            app = app,
                            hazeState = hazeState,
                            fill = tileFill,
                            border = border,
                            glyph = glyph,
                            tileSize = tileSize,
                            tileShape = tileShape,
                            // P5.24: the badge's top-end corner
                            // matches the tile — the same s.mock(14)
                            // that builds tileShape above.
                            tileCornerRadius = s.mock(14),
                            onLaunchTarget = onLaunchTarget,
                            // P5 (D57): the menu, the reorder drag, and
                            // the per-tile animation on a swap.
                            modifier = Modifier.animateItem(placementSpec = tween(250)),
                            reorderMode = reorderMode,
                            isDragging = dragAppId != null &&
                                railAppIdentity(app) == dragAppId,
                            dragTranslationY = if (dragAppId != null &&
                                railAppIdentity(app) == dragAppId
                            ) {
                                dragOffsetY
                            } else {
                                0f
                            },
                            wiggleIndex = index,
                            onTileMenu = onTileMenu,
                            isDark = isDark,
                            badgeCounts = badgeCounts,
                            badgesOn = badgesOn,
                        )
                    }
                }
                if (listState.canScrollBackward) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .height(24.dp)
                            .background(
                                Brush.verticalGradient(
                                    listOf(stripFill, Color.Transparent),
                                ),
                            ),
                    )
                }
                if (listState.canScrollForward) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(24.dp)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, stripFill),
                                ),
                            ),
                    )
                }
            }
            // P4.12 (D102 + D103), refined P4.13 (D104): the add
            // indicator and the scroll pill. The down-arrow is a +
            // now (same spot, same picker); it disappears completely
            // at 15 apps (the D36 cap) and comes back on its own when
            // one is removed — derived from the count, no manual
            // state. The scroll pill sits left of the + and only when
            // the rail scrolls (more than 5 apps); at 15 apps the +
            // is gone and the pill sits centred where the + was. When
            // both show (6–14 apps) the pair shifts right by 3.dp, so the visible space between
            // the pill and the + glyph is centred on the rail's
            // vertical centreline (the icons' centre) —
            // the pair is sized as a set with the + (16sp), so the
            // pill, the thumb and the + read as one control. The row
            // is centred, so with one child that child is centred.
            // Scrolling is by dragging the list itself (LazyColumn) —
            // with more than five tiles the list overflows the 284dp
            // window and scrolls; with five or fewer there is nothing
            // to scroll to.
            // P4.14 (D104): the pair shift is 3.dp to the right.
            // The P4.13 formula ((14.dp + gap) / 2) centred the
            // INVISIBLE layout gap between the two Boxes — and got
            // even that wrong by ignoring the + Box's own width.
            // On device the visible space sat ~7dp right of the
            // icons' centreline (Robert's screenshot: gap centre
            // x=919 vs tile centre x=900; pill centre 8dp left,
            // + centre 21dp right — the model below predicts the
            // measured overshoot exactly). What Robert judges is
            // the VISIBLE space between the pill and the + glyph:
            // the pair is pill (14dp) + gap + PlusBox (glyph ~10dp
            // at 16sp + 10dp padding each side), so the visible
            // gap's centre sits (glyphWidth/2 - 2)dp left of the
            // pair's centre — the gap size cancels out — and a
            // 3.dp shift puts it on the centreline. Only when both
            // children show; with one child the row stays centred
            // as it was (the lone pill at 15 apps stays exactly on
            // the centreline, D107).
            val pairShift = if (apps.size > 5 && apps.size < MAX_RAIL_APPS) 3.dp else 0.dp
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = tileGap)
                    .offset(x = pairShift),
                horizontalArrangement = Arrangement.spacedBy(
                    s.mock(6),
                    Alignment.CenterHorizontally,
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (apps.size > 5) {
                    RailScrollPill(
                        listState = listState,
                        hazeState = hazeState,
                        fill = tileFill,
                        border = border,
                        glyph = glyph,
                        tileShape = tileShape,
                    )
                }
                if (apps.size < MAX_RAIL_APPS) {
                    Box(
                        modifier = Modifier
                            // P5.10 (rail drag audit step 7): the + is
                            // dead in reorder mode — an add mid-drag
                            // would re-seed the list under the finger.
                            .clickable(enabled = !reorderMode) { onAddRequest() }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(text = "+", color = glyph, fontSize = 16.sp)
                    }
                }
            }
        }

        // Edge tab: returns the rail when it is hidden (D16). Only exists
        // while autohide is on and the rail is away — invisible in P1.
        if (autoHideEnabled && !visible) {
            val tabShape = RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp)
            val tabFill = LocalOttoKit.current.fill
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(14.dp)
                    .fillMaxHeight(0.36f)
                    .clip(tabShape)
                    .frost(hazeState, tabFill)
                    .border(1.dp, border, tabShape)
                    .clickable { visible = true }
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures { _, dragAmount ->
                            if (dragAmount < -12f) visible = true
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(text = "‹", color = glyph, fontSize = 10.sp)
            }
        }
    }
}

/**
 * Rail scroll pill (P4.12, D103; refined P4.13, D104): a small frosted
 * capsule holding a slim vertical track + thumb — the same frosted
 * glass as the rail (same fills, same hairline border) and the same
 * corner treatment as the rail tiles ([tileShape]), so it reads as a
 * UI button, not a bare scrollbar. The pill is 14×24dp; the thumb is
 * a fixed 3×6dp and its travel is inset 3dp from the inside top and
 * bottom edges, so it never touches them and never moves outside the
 * pill. Its position follows the scroll fraction from [listState] —
 * continuous (the first visible item's partial offset) and driven
 * directly, so it sits exactly where the slide is — no easing,
 * no lag (P4.15: the P4.14 150ms ease lagged the finger).
 * Shown only when the rail scrolls (more than 5 apps — the caller
 * gates it).
 */
@Composable
private fun RailScrollPill(
    listState: LazyListState,
    hazeState: HazeState,
    fill: Color,
    border: Color,
    glyph: Color,
    tileShape: RoundedCornerShape,
) {
    val trackHeight = 24.dp
    val info = listState.layoutInfo
    val total = info.totalItemsCount
    val visible = info.visibleItemsInfo.size
    // P4.13 (D104): the thumb is a fixed 3×6dp — it no longer scales
    // with the visible fraction (the P4.12 fraction-based height, min
    // 8dp, ran the full track and touched the inside edges at the
    // extremes, which is what Robert saw on device).
    val thumbHeight = 6.dp
    val maxIndex = (total - visible).coerceAtLeast(1)
    // P4.15 (D104): direct drive — NO easing. The P4.14 150ms
    // FastOutSlowIn ease was the residual jumpiness: every
    // recomposition restarted a fresh 150ms animation toward the new
    // target, so the thumb perpetually lagged the finger and then
    // caught up in steps; and a big target jump (a fling, or one
    // item-scroll at 6 apps = the whole travel) was covered in a
    // fixed 150ms no matter the distance, so the thumb zipped
    // top-to-bottom. Robert's direction: the thumb must be
    // accurately synced with the slide. So the fraction is read
    // straight off the scroll state every recomposition — the
    // thumb sits exactly where the slide is, by construction. The
    // thumbOffset formula below is unchanged.
    val firstItem = info.visibleItemsInfo.firstOrNull()
    val offsetFraction = if (firstItem != null && firstItem.size > 0) {
        (listState.firstVisibleItemScrollOffset.toFloat() / firstItem.size.toFloat())
            .coerceIn(0f, 1f)
    } else {
        0f
    }
    val rawFraction = ((listState.firstVisibleItemIndex.toFloat() + offsetFraction) /
        maxIndex.toFloat()).coerceIn(0f, 1f)
    val scrollFraction = rawFraction
    // P4.13 (D104): the travel is inset 3dp from the inside top and
    // bottom edges — at scrollFraction 0 the thumb sits 3dp down from
    // the top, at 1 it ends 3dp up from the bottom (3 + 12 + 6 = 21 of
    // 24dp), so it never touches either edge and never leaves the pill.
    val thumbOffset = 3.dp + (trackHeight - thumbHeight - 6.dp) * scrollFraction
    val pillShape = tileShape
    Box(
        modifier = Modifier
            .width(14.dp)
            .height(trackHeight)
            .clip(pillShape)
            .frost(hazeState, fill)
            .border(1.dp, border, pillShape),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(
            modifier = Modifier
                .padding(top = thumbOffset)
                .width(3.dp)
                .height(thumbHeight)
                .clip(RoundedCornerShape(1.5.dp))
                .background(glyph.copy(alpha = 0.8f)),
        )
    }
}

@Composable
private fun RailTile(
    app: RailApp,
    hazeState: HazeState,
    fill: Color,
    border: Color,
    glyph: Color,
    tileSize: Dp,
    tileShape: RoundedCornerShape,
    onLaunchTarget: (String) -> Unit,
    // P5 (D57): the tile menu, the reorder drag, and the per-tile
    // animation — [modifier] carries animateItem() from the list.
    modifier: Modifier = Modifier,
    reorderMode: Boolean = false,
    isDragging: Boolean = false,
    dragTranslationY: Float = 0f,
    wiggleIndex: Int = 0,
    // P101 (D157): the tile's root-space bounds, for the shared
    // floating menu's anchor — captured on layout, read on
    // long-press.
    onTileMenu: (RailApp, IntRect?) -> Unit = { _, _ -> },
    // P5.19 (D44): the badge inputs — counts per package, the
    // Settings toggle, and the theme (the dot is frosted, never red).
    // P5.24: [tileCornerRadius] is the tile's own corner radius
    // (the same s.mock(14) that builds [tileShape]) — the badge's
    // top-end corner matches the tile it sits on.
    isDark: Boolean = false,
    badgeCounts: Map<String, Int> = emptyMap(),
    badgesOn: Boolean = true,
    tileCornerRadius: Dp = 6.dp,
) {
    val context = LocalContext.current
    // P5.10 (rail drag audit step 8): in reorder mode the non-dragged
    // tiles wiggle ±2° anti-phase by index parity (the drawer reorder
    // wiggle, D86, and the canvas D109 wiggle); the dragged tile keeps
    // its 1.12× lift and stops wiggling.
    val wiggle = if (reorderMode && !isDragging) railWiggleAngle(wiggleIndex) else 0f
    // P3: an assigned tile shows the picked app's icon (decoded at load
    // time, like the drawer grid) ahead of the default tile's drawable.
    val tileIcon = remember(app.iconBitmap, app.icon) {
        app.iconBitmap ?: app.icon?.let { runCatching { it.toImageBitmap() }.getOrNull() }
    }
    // P101 (D157): the tile's root-space bounds for the shared
    // floating menu's anchor — captured on layout, read on
    // long-press (null until the first layout, and the menu
    // centres then).
    var tileBounds by remember { mutableStateOf<IntRect?>(null) }
    Box(
        // P5.23 (badge fix, Robert's P5.22 re-test): the badge lives
        // OUTSIDE the tile's clipped Box, on the tile's top-end
        // corner — the P5.22 straddle offset pushed it half outside
        // the tile, and the tile's own .clip(tileShape) sheared it:
        // the number, centred on the corner, was cut away, so the
        // number was not even visible. The P5.21 flush position is
        // restored (align TopEnd, no offset), and outside the clip
        // the badge's outline stays whole. The badge may stack on
        // the icon — that is allowed — and its edges line up with
        // the tile's corner. [modifier] carries animateItem() from
        // the list, so it stays on this outer (item-root) Box.
        modifier = modifier
            .size(tileSize)
            .onGloballyPositioned { coords ->
                val rect = coords.boundsInRoot()
                tileBounds = IntRect(
                    rect.left.roundToInt(), rect.top.roundToInt(),
                    rect.right.roundToInt(), rect.bottom.roundToInt(),
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(tileSize)
                // P2.7: NO shadow here — same reason as the strip (see
                // above): the tile shadow washed the tile interiors to a
                // flat grey on a light wallpaper.
                .clip(tileShape)
                .frost(hazeState, fill)
                .border(1.dp, border, tileShape)
                // P5 (D57): the dragged tile lifts (1.12x) and draws above
                // the displaced tile, following the finger 1:1.
                .zIndex(if (isDragging) 1f else 0f)
                .graphicsLayer {
                    if (isDragging) {
                        scaleX = 1.12f
                        scaleY = 1.12f
                        translationY = dragTranslationY
                    }
                    rotationZ = wiggle
                }
                .then(
                    // P5 (D57): in reorder mode the tile installs NO
                    // combinedClickable — the list-level drag detector owns
                    // the touch, and a long-press must not open the menu
                    // mid-drag (the P4.11 drag-audit lesson: a cell's
                    // long-press consumes every move after it fires).
                    if (reorderMode) Modifier
                    else Modifier.combinedClickable(
                        onClick = {
                            // P4.3 (D3): the Settings tile opens the SYSTEM
                            // Settings app — it launches its launchIntent
                            // like any other tile. (P4.1 checked a flag here
                            // and opened Otto Settings instead; the batch
                            // checklist reversed it — Otto Settings is
                            // reached from the long-press home menu only.)
                            // P3: an assigned tile opens what was picked; an
                            // unassigned tile launches its default app.
                            if (app.target != null) {
                                onLaunchTarget(app.target)
                                return@combinedClickable
                            }
                            val intent = app.launchIntent ?: return@combinedClickable
                            startAppWithOttoAnimation(context, intent)
                        },
                        // P5 (D57): long-press opens the tile menu (Set app
                        // / Change icon / Move) — the picker is one row of
                        // it, not the whole long-press. P101 (D157): the
                        // menu is the shared floating popup, anchored to
                        // this tile's bounds.
                        onLongClick = { onTileMenu(app, tileBounds) },
                    ),
                ),
            contentAlignment = Alignment.Center,
        ) {
            when {
                app.target == AssignmentTargets.LOCK -> Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = app.label,
                    tint = glyph,
                    modifier = Modifier.size(tileSize * 0.46f),
                )
                tileIcon != null -> {
                    Image(
                        bitmap = tileIcon,
                        contentDescription = app.label,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(tileSize * 0.54f),
                    )
                }
                else -> {
                    Icon(
                        imageVector = app.fallbackIcon,
                        contentDescription = app.label,
                        tint = glyph,
                        modifier = Modifier.size(tileSize * 0.46f),
                    )
                }
            }
        }
        // P5.19 (D44): the badge sits on the tile's top-end
        // corner, in Otto's frosted language — never red. An
        // assigned tile counts its target app; an unassigned one
        // counts its default app's launch component. P5.23: it
        // lives here, OUTSIDE the tile's clipped Box (see the
        // note on the outer Box above) — the P5.22 straddle
        // offset is gone, the P5.21 flush position is restored.
        if (badgesOn) {
            val railCount = when {
                app.target != null && app.target.startsWith("app:") ->
                    badgeCountFor(badgeCounts, app.target.removePrefix("app:"))
                app.launchIntent?.component != null -> {
                    val c = app.launchIntent.component!!
                    badgeCountFor(badgeCounts, "${c.packageName}/${c.className}")
                }
                else -> 0
            }
            BadgeDot(
                count = railCount,
                isDark = isDark,
                modifier = Modifier.align(Alignment.TopEnd),
                topEndRadius = tileCornerRadius,
            )
        }
    }
}

/**
 * P5.10 (rail drag audit step 8): the rail reorder wiggle — the same
 * shape as the drawer reorder wiggle (`Drawer.kt: wiggleAngle`, D86)
 * and the canvas wiggle (D109): ±2° anti-phase by index parity,
 * flipping every 150 ms with animateFloatAsState + a LaunchedEffect
 * loop (InfiniteTransition.animateFloat does not resolve in this
 * tree — the P4.6 lesson).
 */
@Composable
private fun railWiggleAngle(index: Int): Float {
    var target by remember(index) { mutableStateOf(if (index % 2 == 0) -2f else 2f) }
    val angle by animateFloatAsState(
        targetValue = target,
        animationSpec = tween(150, easing = LinearEasing),
        label = "railWiggleAngle",
    )
    LaunchedEffect(Unit) {
        while (true) {
            delay(150)
            target = -target
        }
    }
    return angle
}
