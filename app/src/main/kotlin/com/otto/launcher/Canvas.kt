@file:OptIn(ExperimentalHazeApi::class, ExperimentalFoundationApi::class)

package com.otto.launcher

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Outline
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.zIndex
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeState
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.Job
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Home canvas (P5, D23/D45/D46/D52 canvas half/D61/D65/D66/D68/D69/D72,
 * PLAN.md §5/§9): the middle area of the home screen — below the clock,
 * above the dock, left of the rail — is the user's own space. Nothing
 * is placed by default. Two pages (home + one extra page right of home,
 * D46); the feed page (left) lands in P5.1 and is NOT built here.
 *
 * Placement: free or snap-to-grid (D23), toggled in the long-press home
 * menu, snap-to-grid default. Snap drops land on the nearest free cell;
 * free drops store fractions of the canvas size. A removed app's slot
 * does not linger — the item is deleted from the store.
 *
 * Pages swipe with a depth effect (D68, hybrid P5.10, tuned P5.11):
 * the outgoing page turns away (rotationY up to ~35°), scales to
 * ~0.93 and fades to ~0.7 at the extremes, with proper perspective
 * (cameraDistance = 10× density); the incoming turns in from the
 * other side. Pages stop at the ends (D69) — HorizontalPager never
 * loops. No depth on the feed page.
 *
 * The page indicator (D72, SIXTH refinement P5.11): a LINE again
 * (20dp wide × 3dp tall, fully rounded, glyph colour at 0.8 alpha),
 * NO track/rail underneath it, a faint shadow behind it (a slightly
 * larger dark rounded rect, offset 1dp down). The line slides ±6dp
 * from centre, settling with a ~150 ms ease as the page settles (not
 * chasing the finger mid-swipe). It auto-hides 1.5 s after the page
 * settles, fading out in ~200 ms; the Settings toggle (ON by default)
 * stays — OFF never shows. It shows ONLY on the home pages — never
 * in the drawer, never over open cards/sheets. The feed page gets no
 * indicator.
 */

/** Grid rows for a canvas grid size: the row count is the second number (4x6 and 5x6 are compact). */
fun canvasRows(grid: DrawerGridSize): Int = if (grid.compact) 6 else grid.columns

/**
 * P5.13 (D119): the label colour for text that sits on the WALLPAPER
 * (canvas + drawer app/folder labels), driven by the system's
 * WallpaperColors hint — NOT by the light/dark mode. The hint is the
 * same source the status-bar icons already use
 * (isStatusBarBackgroundDark, MainActivity.kt): HINT_SUPPORTS_DARK_TEXT
 * means the wallpaper is light enough for dark text, so the wallpaper
 * is light; HINT_SUPPORTS_DARK_THEME means it is dark. Text on frosted
 * surfaces (clock, sheets, menus, Done) stays mode-driven — only
 * wallpaper-sitting labels take this colour.
 * - wallpaperDark true (dark wallpaper) -> light labels (0xFFDDDDDD).
 * - wallpaperDark false (light wallpaper) -> dark labels (0xFF333333).
 * - wallpaperDark null (unknown — live wallpaper, or the read failed)
 *   -> the mode colour, exactly as before (dark mode light labels,
 *   light mode dark labels).
 * This is NOT the P2.3 failure: P2.3 read a bitmap's luminance (which
 * failed three times with the same signature, dark when the screen
 * showed light). This reads the system's own colour analysis, no
 * bitmap, no permission — the source that already drives the status
 * bar correctly. The name is deliberately not `wallpaperLabelColor`
 * (the P2.3 function, gate 11's history) and not `isBackgroundDark`
 * (the removed P2.3 selector, gate 13).
 */
fun labelColorForWallpaperHint(wallpaperDark: Boolean?, isDark: Boolean): Color =
    when (wallpaperDark) {
        true -> Color(0xFFDDDDDD)
        false -> Color(0xFF333333)
        null -> if (isDark) Color(0xFFDDDDDD) else Color(0xFF333333)
    }

/** Is the cell (col, row) on [page] free for a [spanCols]x[spanRows] item (ignoring [excludeId])? */
fun canvasCellFree(
    items: List<CanvasItemData>,
    page: Int,
    col: Int,
    row: Int,
    cols: Int,
    rows: Int,
    spanCols: Int = 1,
    spanRows: Int = 1,
    excludeId: String? = null,
): Boolean {
    if (col < 0 || row < 0 || col + spanCols > cols || row + spanRows > rows) return false
    for (item in items) {
        if (item.page != page || item.id == excludeId) continue
        // P5.11 (item 14): free-placed items DO occupy cells — the
        // rect their fraction-centred drawing covers (in cell units:
        // centre item.x * cols / item.y * rows, size spanCols x
        // spanRows). P5.10 skipped them, so a snap drop could land
        // under a free-placed widget and be covered by its host view
        // (the item-10 video: Metrolist dropped onto the full widget
        // page and overlapped the calendar widget). Snap-placed items
        // take the same test with whole-number centres.
        val iCol = if (item.col >= 0) item.col.toFloat()
            else item.x * cols - item.spanCols / 2f
        val iRow = if (item.row >= 0) item.row.toFloat()
            else item.y * rows - item.spanRows / 2f
        val overlap = col < iCol + item.spanCols && col + spanCols > iCol &&
            row < iRow + item.spanRows && row + spanRows > iRow
        if (overlap) return false
    }
    return true
}

/** The first free cell on [page] that fits a [spanCols]x[spanRows] item, row-major order, or null. */
fun firstFreeCell(
    items: List<CanvasItemData>,
    page: Int,
    cols: Int,
    rows: Int,
    spanCols: Int = 1,
    spanRows: Int = 1,
): Pair<Int, Int>? {
    for (row in 0 until rows) {
        for (col in 0 until cols) {
            if (canvasCellFree(items, page, col, row, cols, rows, spanCols, spanRows)) {
                return col to row
            }
        }
    }
    return null
}

/** The free cell nearest (col, row) on [page] that fits the span, or null when the page is full. */
fun nearestFreeCell(
    items: List<CanvasItemData>,
    page: Int,
    col: Int,
    row: Int,
    cols: Int,
    rows: Int,
    spanCols: Int = 1,
    spanRows: Int = 1,
    excludeId: String? = null,
): Pair<Int, Int>? {
    var best: Pair<Int, Int>? = null
    var bestDist = Int.MAX_VALUE
    for (r in 0 until rows) {
        for (c in 0 until cols) {
            if (!canvasCellFree(items, page, c, r, cols, rows, spanCols, spanRows, excludeId)) continue
            val dist = abs(c - col) + abs(r - row)
            if (dist < bestDist) {
                bestDist = dist
                best = c to r
            }
        }
    }
    return best
}

/**
 * The home canvas: the pager, its items, the move drag, and the page
 * indicator. Sheets (item menu, folder, resize, overview) live in
 * HomeScreen; this composable only renders the canvas itself and
 * reports drops.
 */
@Composable
fun HomeCanvas(
    pagerState: PagerState,
    items: List<CanvasItemData>,
    appsById: Map<String, DrawerApp>,
    grid: DrawerGridSize,
    iconSizeDp: Int,
    snapToGrid: Boolean,
    showLabels: Boolean,
    layoutLocked: Boolean,
    showIndicator: Boolean,
    // P5.11 (D72 sixth refinement): the indicator shows only on the
    // home pages — never in the drawer, never over open cards/sheets.
    // HomeScreen computes this from the drawer/sheet state; the
    // Popup is a separate window, so gating it in composition is the
    // only thing that keeps it off those surfaces (the chrome alpha
    // alone cannot — a sheet opens with home chrome at full alpha).
    indicatorAllowed: Boolean,
    feedOffset: Int,
    fontFamily: FontFamily,
    isDark: Boolean,
    widgetHost: AppWidgetHost,
    widgetManager: AppWidgetManager,
    // P5.12 (D118): the live widget host views, keyed by canvas item
    // id — the overview snapshots them for the real miniatures. A
    // plain map (not Compose state): it is only read when the
    // overview opens, and the factory writes it outside composition
    // state. HomeScreen owns it and passes it down.
    widgetHostViews: MutableMap<String, View>,
    moveItemId: String?,
    homeMenuEnabled: Boolean,
    // P5.3 (item 10): the folder tile is frosted like the drawer's
    // (FolderTile) — it needs the haze state passed through.
    hazeState: HazeState,
    // P5.3 (item 7): the D72 indicator renders in a Popup (a separate
    // window, above any AndroidView) — it needs the home-chrome alpha
    // passed in, since the canvas's own graphicsLayer alpha does not
    // reach it.
    chromeAlpha: Float,
    onSizeChanged: (IntSize) -> Unit,
    onCoordsChanged: (LayoutCoordinates?) -> Unit = {},
    onLaunchApp: (DrawerApp) -> Unit,
    onItemMenu: (CanvasItemData) -> Unit,
    onOpenFolder: (CanvasItemData) -> Unit,
    // P121 (D48): tap a restored-but-unbound widget placeholder to bind it.
    onWidgetPlaceholderTap: ((CanvasItemData) -> Unit)? = null,
    onMoveDrop: (item: CanvasItemData, page: Int, col: Int, row: Int, x: Float, y: Float) -> Unit,
    // P5.3 (item 8): drag-to-add — a drop onto an existing folder adds
    // the dragged app to that folder instead of moving it beside it.
    onAddToFolder: (dragged: CanvasItemData, folder: CanvasItemData) -> Unit,
    onMoveModeExit: () -> Unit,
    // P5.16 (D126, Robert 2026-12-04 18:14 EST): when a drop is
    // refused, the pager returns to the page where editing started.
    // P101 (D123/D126 REVISION, Robert 2026-12-06): a refused drop
    // does NOT close edit mode any more — the editor stays open (the
    // Done pill stays) on the edit-start page, and only a manual Done
    // tap (or Back) uses onMoveModeExit above, which does NOT move
    // the page. The callback name is historical (P5.16, when the
    // refused drop did exit); it now means "return to the edit-start
    // page after a refusal". The caller (HomeScreen) captures the
    // edit-start page when move mode opens and scrolls back to it
    // here; the scroll is a no-op when the refusal happened on the
    // start page itself.
    onMoveModeExitRefused: () -> Unit,
    // P5.10 (item 3 / item 5): the move mode was stuck on the one app
    // the menu chose — a down on a DIFFERENT item grabs that item
    // instead, so the mode is never stuck; the detector always reads
    // the current id through a ref, never a stale capture.
    onMoveGrab: (CanvasItemData) -> Unit,
    // P5.10 (item 7): live in-place widget resize — the handles on the
    // moved widget call this on every span change (col/row shift for
    // snap widgets with a left/top handle; -1/-1 for free widgets,
    // which recentre on their fractions). The caller clamps and saves
    // only when the span actually changes.
    onWidgetResize: (item: CanvasItemData, spanCols: Int, spanRows: Int, col: Int, row: Int) -> Unit,
    // P5.10 (D114): while a drag carries an item to the other page,
    // the item's page updates mid-drag so it renders under the finger
    // on the new page (the drop itself still reports its own page).
    onMovePageChange: (item: CanvasItemData, page: Int) -> Unit,
    // P5.11 (item 10): swap — when the dragged app is carried out of
    // an occupied cell, the two apps switch places (one atomic store
    // write in the caller). P5.12 (D117): the swap fires on ENTRY
    // now, and folders are out of the drag path entirely — a drop
    // onto an app only ever swaps, never folds.
    onMoveSwap: (dragged: CanvasItemData, target: CanvasItemData) -> Unit,
    // P5.11 (item 14): a refused drop — the target page has no free
    // cell for the item. The caller restores the whole canvas list
    // at drag start, so the item returns to its origin (and any swap
    // in this drag is undone); nothing overlaps, nothing is lost.
    onMoveDropRefused: (originItems: List<CanvasItemData>) -> Unit,
    // P5.10 (item 9): the pinch overview — the detector now also
    // installs on this outer Box (a pinch starting on the canvas
    // never reached the wallpaper layer's detector).
    onPinchOverview: () -> Unit,
    // P5.15 (D121): the global widget-rounded-corners setting is
    // GONE — each widget carries its own "Rounded corners" flag on
    // the canvas item (CanvasItemData.roundedCorners, OFF by
    // default), toggled from the widget's long-press menu. The
    // three-level clip is gated per widget on that flag, not on a
    // global setting any more.
    // P5.13 (D119): is the wallpaper dark, from the system's
    // WallpaperColors hint (null when unknown) — drives the canvas
    // labels, which sit on the wallpaper, not on the mode.
    wallpaperDark: Boolean? = null,
    // P5.19 (D44): notification badges — the counts per package and
    // the Settings toggle. The canvas app cells and folders read
    // them through the shared resolver (Badges.kt).
    badgeCounts: Map<String, Int> = emptyMap(),
    badgesOn: Boolean = true,
    // P106 (F27): the press offset, canvas-local — the caller
    // converts it to root coordinates for the popup anchor.
    onEmptyCanvasLongPress: (Offset) -> Unit,
    feedContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val cols = grid.columns
    val rows = canvasRows(grid)
    val labelColor = if (isDark) Color(0xFFDDDDDD) else Color(0xFF333333)
    // P5.13 (D119): the canvas labels sit on the wallpaper, so they
    // follow the wallpaper hint — frost text (Done, clock, sheets,
    // menus) stays on the mode-driven labelColor above.
    val hintLabelColor = labelColorForWallpaperHint(wallpaperDark, isDark)
    val glyphColor = if (isDark) Frost.DarkGlyph else Frost.LightGlyph
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    // P5 (D65/D23): the move drag — the dragged item's translation from
    // its cell (the finger's delta from the grab point, so the item
    // never jumps to the finger), and the finger's canvas-local position.
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var dragFinger by remember { mutableStateOf<Offset?>(null) }
    val moveItem = items.firstOrNull { it.id == moveItemId }
    // P5.10 (item 3 / item 5 / D114): the detector is keyed on
    // moveItemId != null (a boolean, so a mid-gesture grab-switch
    // never restarts it) and reads the CURRENT item, list and id
    // through refs — the block's captures would go stale after a
    // drop re-saves the list.
    val moveItemRef = rememberUpdatedState(moveItem)
    val moveItemIdRef = rememberUpdatedState(moveItemId)
    val itemsRef = rememberUpdatedState(items)
    // P5.10 (D114): a real drag in flight (slop passed), the canvas
    // page the dragged item currently belongs to, the pending turn
    // request, the edge-dwell start, and the last turn's time (the
    // 600 ms cooldown).
    var dragActive by remember { mutableStateOf(false) }
    // P5.12 (item 16): a resize drag in flight (a handle is held) —
    // the resized widget stops wiggling while it is being resized
    // (wiggle belongs to move mode, not to resizing). Set in the
    // handle branch of the detector, cleared when the drag ends.
    var resizeActive by remember { mutableStateOf(false) }
    // P5.15 (item 16): the live rect of the widget being resized —
    // the rect that follows the finger CONTINUOUSLY while a handle
    // is held, so the widget tracks 1:1 instead of jumping a whole
    // cell at a time (the P5.14 video showed only discrete jumps:
    // the rendered rect was the span rect, and the span only changes
    // on a cell boundary). Render-only: the stored span still
    // commits on change and on release, so the widget settles onto
    // the span when the handle is let go. Null when no resize is
    // running.
    var resizeLiveRect by remember { mutableStateOf<Rect?>(null) }
    // P5.17 (item 2, content-bounds outline): the live rect of the
    // OUTLINE while a handle is held — the same finger-driven rect
    // as resizeLiveRect, but based on the widget's VISIBLE CONTENT
    // bounds instead of its span. Two rects, because the two have
    // different resting rects: the widget renders at the span rect,
    // the outline hugs the content — so one rect cannot serve both
    // without the widget jumping to the content bounds on grab (a
    // visible shrink) or the outline trailing the finger by the
    // content insets. Null when no resize is running.
    var resizeLiveOutlineRect by remember { mutableStateOf<Rect?>(null) }
    // P5.17 (item 4, snap jumps): the release settle. When a handle
    // is let go, the outline and the widget GLIDE from their last
    // live rects to their resting rects (content rect for the
    // outline, span rect for the widget) over ~200 ms instead of
    // switching instantly — the P5.16 video's 196 px top-edge jump
    // was the live rect switching to the grid-quantized span on
    // release. resizeSettling is true while the glide runs; the
    // progress is resizeSettleProgress (0 = the last live rects, 1 =
    // the resting rects). A new grab (move or resize) clears the
    // settle, so a drag never renders at a stale settle rect.
    // P5.17 fix 1: the progress is a plain Float state, not an
    // Animatable — the detector block is a restricted-suspension
    // scope and cannot call Animatable.snapTo (CI: "Restricted
    // suspending functions can invoke ... only on their restricted
    // coroutine scope"). The detector writes 0f synchronously (no
    // suspend, no flash) and the LaunchedEffect below animates it.
    var resizeSettling by remember { mutableStateOf(false) }
    var resizeSettleFromOutline by remember { mutableStateOf<Rect?>(null) }
    var resizeSettleFromWidget by remember { mutableStateOf<Rect?>(null) }
    var resizeSettleProgress by remember { mutableStateOf(0f) }
    // P104 (F18): the drag glide — the displaced tile glides from
    // its old cell to its new cell, and the dropped item settles
    // into its cell, instead of both snapping. dragGlideFromById
    // maps an item id to the offset (px, relative to the item's
    // CURRENT stored cell) it starts gliding from; the render
    // scales it by (1 - dragGlideProgress). A new glide rescales
    // any in-flight offsets to their current visual value first,
    // so a rapid second swap never jumps a tile back to its
    // from-offset. Separate from the resize settle above (its
    // resizeSettleProgress is the widget-resize glide, not this).
    // Like the resize progress, this is a plain Float state, not
    // an Animatable — the detector cannot call suspend animation
    // functions (P5.17 fix 1); it only writes state, and the
    // LaunchedEffect below animates it.
    var dragGlideFromById by remember { mutableStateOf<Map<String, Offset>>(emptyMap()) }
    var dragGlideProgress by remember { mutableStateOf(1f) }
    var dragGlideSeq by remember { mutableStateOf(0) }
    // P104 (F18): the glide driver — started by bumping
    // dragGlideSeq (startDragGlide below). 200 ms, linear, the
    // same class as the resize settle: long enough to read as a
    // glide, short enough not to feel sluggish. The map clears
    // when the glide lands, so no stale offset survives.
    LaunchedEffect(dragGlideSeq) {
        if (dragGlideSeq > 0) {
            animate(0f, 1f, animationSpec = tween(200)) { value, _ -> dragGlideProgress = value }
            dragGlideFromById = emptyMap()
        }
    }
    // P104 (F18): start (or restart) a drag glide. Called from
    // the detector below — it only writes state, never suspends,
    // so the restricted-suspension scope can call it. Additions
    // are new from-offsets; in-flight ones are rescaled to their
    // current visual value so a second swap mid-glide does not
    // jump the first tile back. Declared before the detector
    // (local functions must be declared before use).
    fun startDragGlide(additions: Map<String, Offset>) {
        val current = dragGlideFromById.mapValues { (_, from) -> from * (1f - dragGlideProgress) }
        dragGlideFromById = current + additions
        dragGlideProgress = 0f
        dragGlideSeq += 1
    }
    // P5.17 (item 4): the settle glide itself — started when a
    // handle is released (resizeSettling set true with the two
    // settle-from rects captured and the progress at 0f). 200 ms,
    // linear — the glide is short enough not to feel sluggish and
    // long enough to read as a glide, not a jump.
    LaunchedEffect(resizeSettling) {
        if (resizeSettling) {
            // P5.17 fix 2: animationSpec must be NAMED. The bare
            // positional form animate(0f, 1f, tween(200)) does not
            // match the top-level Float animate (its 3rd positional
            // is initialVelocity: Float), so the compiler resolves
            // the call to the internal AnimationState.animate
            // overload and fails CI ("it is internal in file").
            animate(0f, 1f, animationSpec = tween(200)) { value, _ -> resizeSettleProgress = value }
            resizeSettling = false
        }
    }
    // P5.17 fix 1: the remembered scope for suspend calls the
    // detector cannot make directly (the fling's animateScrollToPage
    // below) — the detector block is a restricted-suspension scope.
    val scope = rememberCoroutineScope()
    // P5.17 fix 1: the fling sequence — bumped on every new down
    // (see the awaitFirstDown below), so an in-flight fling scroll's
    // cleanup cannot unfreeze the pager during a newer gesture that
    // started while the turn was in flight.
    var flingSeq by remember { mutableStateOf(0) }
    // P5.15 (D124): whether the drop would be refused RIGHT NOW —
    // the dragged item is hovering a full page (snap: no free cell
    // for it on the drag's current page; free: its drop rect
    // overlaps another item). Recomputed on every drag event; the
    // dragged icon dims while it is true, so the refusal reads
    // during the drag instead of only on drop.
    var dropRefusedNow by remember { mutableStateOf(false) }
    // P5.15 (resize outline): whether the moved widget rounds its
    // own corners — sampled from the rendered host view's corner
    // pixels when the moved widget changes (see
    // detectWidgetSelfRounded). False when the moved item is not a
    // widget, the view is absent, or the draw fails — the fallback
    // is D121-only.
    var selfRounded by remember { mutableStateOf(false) }
    // P5.17 (item 2, content-bounds outline): the moved widget's
    // content insets (left, top, right, bottom gaps in host-view
    // px — see detectWidgetContentInsets). Null when the content
    // fills the host view (the outline is the span rect then), when
    // the moved item is not a widget, or when the draw fails. The
    // outline rect is the CURRENT span rect inset by (4 dp + these
    // insets), computed at composition time, so it follows the span
    // through a resize without re-measuring per frame.
    var widgetContentInsets by remember { mutableStateOf<Rect?>(null) }
    // P5.15 (resize outline): sample the moved widget's corners
    // when the moved item changes or a resize starts, so the
    // outline follows the widget's own rounding. Re-run on a
    // resize start (the view is definitely laid out by then); a
    // one-off bitmap draw, not per frame.
    LaunchedEffect(moveItemId, resizeActive) {
        val item = moveItemRef.value
        val view = if (item?.kind == "widget") widgetHostViews[item.id] else null
        selfRounded = if (view != null) detectWidgetSelfRounded(view) else false
        // P5.17 (item 2): measure the moved widget's content insets
        // (see detectWidgetContentInsets) — the outline hugs the
        // visible content, not the span. Measured now (the view is
        // laid out at the current span) and again after a beat, so a
        // span change that is still laying out is picked up. Not
        // keyed on the span — that would bitmap-draw on every span
        // commit mid-drag; the delayed re-measure covers the settle.
        widgetContentInsets = if (view != null) detectWidgetContentInsets(view) else null
        delay(150)
        val itemNow = moveItemRef.value
        val viewNow = if (itemNow?.kind == "widget") widgetHostViews[itemNow.id] else null
        if (viewNow != null) {
            widgetContentInsets = detectWidgetContentInsets(viewNow)
        }
        // P5.16 (item 16, square-outline puzzle): log the rounding
        // inputs — the P5.15 video showed a SQUARE outline with the
        // D121 toggle measured ON, and the flag path reads correct
        // in code, so the cause is unproven. If the re-test still
        // shows square, a logcat answers whether the flag was true
        // and whether the self-rounding was detected.
        Log.d("Otto", "resize outline: item=${item?.id} roundedCorners=${item?.roundedCorners} selfRounded=$selfRounded")
    }
    var dragCurrentPage by remember { mutableStateOf<Int?>(null) }
    var dragTargetPage by remember { mutableStateOf<Int?>(null) }
    var edgeEnterMs by remember { mutableStateOf<Long?>(null) }
    var lastTurnMs by remember { mutableStateOf(0L) }

    // P5.10 (D114): the edge dwell — while a drag is actually running,
    // a finger held >= 500 ms inside a 36dp edge band requests a page
    // turn. The effect restarts on every finger move, so leaving the
    // band cancels the dwell; a 600 ms cooldown after each turn stops
    // runaway paging. The turn never targets the feed page (canvas
    // pages 0..1 only).
    LaunchedEffect(dragFinger, dragActive) {
        val finger = dragFinger
        if (!dragActive || finger == null || canvasSize == IntSize.Zero) {
            edgeEnterMs = null
            return@LaunchedEffect
        }
        val here = dragCurrentPage ?: (pagerState.currentPage - feedOffset)
        val bandPx = with(density) { 36.dp.toPx() }
        val dir = when {
            finger.x < bandPx && here > 0 -> -1
            finger.x > canvasSize.width - bandPx && here < 1 -> +1
            else -> 0
        }
        if (dir == 0) {
            edgeEnterMs = null
            return@LaunchedEffect
        }
        if (edgeEnterMs == null) edgeEnterMs = System.currentTimeMillis()
        val waited = System.currentTimeMillis() - (edgeEnterMs ?: 0L)
        if (waited < 500) delay(500 - waited)
        if (System.currentTimeMillis() - lastTurnMs < 600) return@LaunchedEffect
        dragTargetPage = here + dir
    }
    LaunchedEffect(dragTargetPage) {
        val target = dragTargetPage ?: return@LaunchedEffect
        dragTargetPage = null
        lastTurnMs = System.currentTimeMillis()
        edgeEnterMs = null
        pagerState.scrollToPage(target + feedOffset)
        val item = moveItemRef.value ?: return@LaunchedEffect
        dragCurrentPage = target
        onMovePageChange(item, target)
    }

    // P5.11 (D72 SIXTH refinement): the indicator is a LINE again
    // (not the square), NO track/rail underneath it, with a faint
    // shadow behind it. The line still slides — it glides ±6dp as
    // the page settles (~150 ms ease, settling with the page, not
    // chasing the finger mid-swipe).
    //
    // Auto-hide, REWRITTEN: the P5.10 LaunchedEffect keyed on
    // (settledPage, isScrollInProgress) did not hide on device — it
    // restarted on every key change and the 1.5 s timer never
    // completed. This one is keyed on Unit and watches the pager
    // through snapshotFlow, with a single hide job it cancels and
    // restarts explicitly: show while scrolling, hide 1.5 s after
    // the page settles, fading out in ~200 ms.
    //
    // Home-pages-only: the Popup is gated on indicatorAllowed (the
    // drawer/sheet state, from HomeScreen) as well as the Settings
    // toggle — a Popup is a separate window, so composition gating
    // is the only thing that keeps it off the drawer and the sheets
    // (the chrome alpha alone cannot: a sheet opens with home
    // chrome at full alpha).
    var indicatorVisible by remember { mutableStateOf(true) }
    val settledPage = pagerState.currentPage
    LaunchedEffect(Unit) {
        var hideJob: Job? = null
        snapshotFlow { pagerState.currentPage to pagerState.isScrollInProgress }
            .collect { (_, scrolling) ->
                hideJob?.cancel()
                if (scrolling) {
                    indicatorVisible = true
                } else {
                    hideJob = launch {
                        delay(1500)
                        indicatorVisible = false
                    }
                }
            }
    }
    val indicatorAlpha by animateFloatAsState(
        targetValue = if (indicatorVisible) 1f else 0f,
        animationSpec = tween(200),
        label = "d72AutoHide",
    )
    // P5.11 (D72 sixth refinement): the LINE settles with a ~150 ms
    // ease toward the SETTLED page (±6dp from centre) — it never
    // chases the finger mid-swipe.
    val indicatorLineOffsetPx by animateFloatAsState(
        targetValue = with(density) {
            if (settledPage - feedOffset == 0) (-6.dp).toPx() else 6.dp.toPx()
        },
        animationSpec = tween(150),
        label = "d72LineSlide",
    )

    Box(
        modifier = modifier
            // P5.2 (D110): in move/edit mode a very faint outline of
            // the EXACT canvas bounds — the kit's own border treatment
            // (Frost.LightBorder / DarkBorder) at half its normal
            // alpha (light 0.10, dark 0.08), 1dp, 12dp corners to
            // match the kit's panels. Move/edit mode only; never in
            // normal use.
            .then(
                if (moveItemId != null) {
                    Modifier.border(
                        1.dp,
                        if (isDark) Frost.DarkBorder.copy(alpha = 0.08f)
                        else Frost.LightBorder.copy(alpha = 0.10f),
                        RoundedCornerShape(12.dp),
                    )
                } else Modifier
            )
            // P5.2 (D22): the empty-spot long-press lives at the
            // CANVAS layer, not the wallpaper layer — the P5.1
            // detector sat at the bottom and needed an unconsumed
            // down through the whole pager stack, which never
            // arrived (video 2: the menu took an extra tap). A press
            // on an item is consumed by the cell first, so this
            // fires only for empty canvas; the wallpaper detector
            // stays as the fallback outside the canvas.
            .pointerInput(homeMenuEnabled, moveItemId, feedOffset) {
                if (!homeMenuEnabled || moveItemId != null) return@pointerInput
                detectTapGestures(
                    onLongPress = { offset ->
                        if (pagerState.currentPage >= feedOffset) {
                            onEmptyCanvasLongPress(offset)
                        }
                    },
                )
            }
            // P5.10 (item 9): the pinch overview installs on the canvas
            // layer too — a pinch starting on the canvas never reached
            // the wallpaper layer's detector (the P5.3 item-9 finding:
            // the detector sat on the wallpaper, so a pinch starting
            // on the canvas never arrived). Same shape as the
            // wallpaper detector (second finger, 0.75 pinch-in); the
            // wallpaper detector stays as the fallback outside the
            // canvas. Both set the same flag, so a double fire is a
            // single open.
            .pointerInput(homeMenuEnabled) {
                if (!homeMenuEnabled) return@pointerInput
                awaitPointerEventScope {
                    while (true) {
                        awaitFirstDown(requireUnconsumed = false)
                        var secondDown: Boolean = false
                        var startDistance: Float? = null
                        var opened = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.size < 2) {
                                if (pressed.isEmpty()) break
                                if (!secondDown) continue
                                break
                            }
                            secondDown = true
                            val distance = (pressed[0].position - pressed[1].position).getDistance()
                            if (startDistance == null) startDistance = distance
                            val zoom = if (startDistance != null && startDistance > 0f) {
                                distance / startDistance
                            } else {
                                1f
                            }
                            if (!opened && zoom < 0.75f) {
                                onPinchOverview()
                                opened = true
                            }
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
            }
            .onGloballyPositioned { coords ->
                onCoordsChanged(coords)
                if (coords.size != canvasSize) {
                    canvasSize = coords.size
                    onSizeChanged(coords.size)
                }
            },
    ) {

        HorizontalPager(
            state = pagerState,
            // P5.13 (D118, item 6): keep the adjacent page composed —
            // its widgets' host views must exist (and be registered)
            // while the user is on home, or the overview can never
            // snapshot page 2 (the pager otherwise composes only the
            // current page, so page 2's host views did not exist until
            // the user swiped there — and the overview showed slabs).
            // One extra page is cheap: the widgets are live either
            // way, and the D68 turn already renders both pages
            // mid-swipe.
            beyondViewportPageCount = 1,
            // P5: no swiping while a move drag is running — the
            // finger owns the item then, not the page.
            // P5.9 (F6): frozen only while a finger is actually down
            // in move mode (dragFinger is set on down, cleared on
            // lift). The old gate — moveItemId == null — froze the
            // pager for as long as move mode sat open (it stays open
            // until Done), so a stuck-open move mode trapped the user
            // on the feed page with no swipe out. Between gestures
            // the pager scrolls, so the mode can never trap it.
            userScrollEnabled = dragFinger == null,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            // P134: pager page 0 is Otto's own feed when the feed is
            // on (feedOffset 1). The feed page holds no canvas items,
            // no move drag and no depth effect — it fits inside the
            // canvas bounds with rounded corners (OttoFeed.kt).
            if (page < feedOffset) {
                Box(modifier = Modifier.fillMaxSize()) { feedContent() }
                return@HorizontalPager
            }
            val canvasPage = page - feedOffset
            val pageOffset =
                (pagerState.currentPage - page) + pagerState.currentPageOffsetFraction
            val absOffset = abs(pageOffset)
            // P134 (F77): only the settled, current page accepts
            // touches. The adjacent page stays composed
            // (beyondViewportPageCount = 1, for the overview widget
            // snapshots) and its D68-turned, alpha-0 layer still
            // hit-tests — its near-edge cells can overlap this
            // page's edge and steal a tap meant for the visible
            // cell (YouTube opening Edge). With no cell gestures
            // installed and widget input blocked, the invisible
            // page consumes nothing and the tap lands where it
            // looks. Rendering is untouched.
            val pageTouchEnabled = page == pagerState.currentPage &&
                !pagerState.isScrollInProgress
            // P5.13 (D68 EIGHTH refinement — arc): the page dips 8dp
            // at mid-turn, like it travels on an orbit (0 at the
            // ends, peak where absOffset is 0.5).
            // P5.15 (D68 ninth refinement): dip doubled to 16 dp —
            // the eighth-refinement 8 dp was too subtle for Robert to
            // see on device (2026-12-04 16:35 EST).
            val dipPx = with(density) { 16.dp.toPx() }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    // P5 (D68), hybrid P5.10, tuned P5.11: the outgoing
                    // page turns away (rotationY up to 30° after the
                    // P5.16 cap, its leading edge receding), scales to
                    // ~0.93 and fades to ~0.7 at the extremes, with
                    // proper perspective (cameraDistance = 10× density
                    // — the P5.10 12× read too flat on device, the lean
                    // did not feel perfect). The incoming turns in from
                    // the other side (opposite sign) and settles flat
                    // with the page. No depth on the feed page (it
                    // returns early above). The rotation's sign is a
                    // device judgment (Robert judges whether the turn
                    // reads as away, not toward).
                    // P5.12 (D68 SEVENTH refinement — hinge at the
                    // edge): the page pivots around its NEAR edge
                    // like a revolving door (the ICS/TouchWiz carousel
                    // feel), the far edge receding deep — not around
                    // its centre. The pivot is the edge facing the
                    // other page: the right edge for a page turning
                    // away to the left (pageOffset < 0), the left edge
                    // for a page turning in from the right
                    // (pageOffset > 0). P5.16 (D68 smoothness):
                    // the mid-turn quiet beat is softened — the eased
                    // curve + the 30° cap keep both pages flatter
                    // through the middle, so some content stays
                    // visible even with a drag held at the midpoint
                    // (the P5.15 video: the page sat exactly edge-on
                    // for 0.87 s and 0.47 s while the drag paused).
                    // P5.13 (D68 EIGHTH refinement — arc + light
                    // sweep): the page also dips a few dp along a
                    // curve as it turns (translationY, a sine over
                    // the turn — 0 at the ends, 8dp at mid-turn),
                    // and a very faint soft highlight travels across
                    // it (the overlay below, drawn above the page
                    // content). Both peak at mid-turn and vanish at
                    // the ends, so a settled page is exactly as
                    // before. The hinge itself is untouched.
                    .graphicsLayer {
                        // P5.16 (D68 smoothness, item-7 analysis):
                        // (b) the rotation is eased (absOffset^1.5),
                        // so the turn halves overlap — at mid-turn
                        // each page is only ~12° off flat instead of
                        // 17.5°, so some page content is always
                        // visible even with a drag held at the
                        // midpoint; (c) the angle is capped at 30°,
                        // so a held drag never parks the page fully
                        // edge-on. The ends are unchanged (35° at a
                        // full turn, capped to 30° — the settled-away
                        // page is off-screen, so the 5° is invisible
                        // at rest, and the cap is a pure function of
                        // absOffset, so there is no pop). The dip,
                        // the hinge (transformOrigin below), the
                        // scale, the fade and the camera distance are
                        // all untouched.
                        rotationY = (-35f * pageOffset * sqrt(absOffset)).coerceIn(-30f, 30f)
                        transformOrigin = TransformOrigin(
                            if (pageOffset < 0f) 1f else 0f,
                            0.5f,
                        )
                        translationY = dipPx * sin(absOffset * PI).toFloat()
                        scaleX = 1f - 0.07f * absOffset
                        scaleY = 1f - 0.07f * absOffset
                        // P107 (F34): the settled-away page fades out over the last 5% of its
                        // travel — at rest (absOffset = 1) it paints nothing, so its rotated
                        // near edge can no longer bleed a sliver across the canvas boundary
                        // (the P106 re-test stills, both directions). The turn itself is
                        // untouched: the fade only starts at 0.95, where the page is 95%
                        // off-screen, and the overview still snapshots the host views
                        // directly (snapshotWidgetViews draws the View, not the layer).
                        val restFade = 1f - ((absOffset - 0.95f) / 0.05f).coerceIn(0f, 1f)
                        alpha = (1f - 0.3f * absOffset) * restFade
                        cameraDistance = 10f * density.density
                    }
                    // P5 (D23): the move drag — when an item is in move
                    // mode, a down ON AN ITEM picks it up (the menu
                    // already chose it, so no second long-press is
                    // needed); the item follows the finger 1:1 from
                    // its cell and drops on lift. P5.15 (D125): a
                    // down on EMPTY canvas does NOT pick anything up
                    // — the pager stays scrollable, so swiping between
                    // pages works in edit mode when not dragging an
                    // item. The cell rects are computed from the
                    // grid, never from visual bounds (the P4.12
                    // lesson: visual bounds chase the finger and the
                    // drag collapses).
                    // P5.10 (item 3 / item 5): keyed on moveItemId !=
                    // null (a boolean — a mid-gesture grab-switch
                    // never restarts the detector) and reading the
                    // current id/list through refs. A down on a
                    // DIFFERENT item grabs that item (onMoveGrab) —
                    // the mode is never stuck on the one app the menu
                    // chose. A down on a resize handle starts a
                    // resize drag, never a move drag. A gesture that
                    // never passes the slop (a tap, a rest, a
                    // cancellation) drops NOTHING — the old fall-through
                    // dropped the stuck item onto the cell pressed,
                    // which is how a tap on another app folded it into
                    // a folder and popped the "New folder" sheet
                    // (the accidental-folder finding).
                    .pointerInput(moveItemId != null, canvasSize) {
                        if (moveItemId == null || canvasSize == IntSize.Zero) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            // P134 (F77): a move drag can only start
                            // on the current page — the invisible
                            // adjacent page's detector never claims
                            // a gesture. Checked at the down only,
                            // so an edge-dwell page turn mid-drag
                            // (which scrolls the pager) never kills
                            // a drag already running.
                            if (page != pagerState.currentPage) {
                                return@awaitEachGesture
                            }
                            // P5.17 fix 1: a new gesture supersedes
                            // any in-flight fling scroll — bump the
                            // sequence so the old scroll's cleanup
                            // (dragFinger = null) cannot unfreeze the
                            // pager during this gesture.
                            flingSeq++
                            // P5.10 (item 7): a down on one of the moved
                            // widget's handles resizes it in place —
                            // the handles own the gesture, the move
                            // drag never starts.
                            val handle = widgetResizeHandleAt(
                                position = down.position,
                                item = moveItemRef.value,
                                page = canvasPage,
                                cols = cols,
                                rows = rows,
                                canvasSize = canvasSize,
                                density = density,
                                // P5.17 (item 2): the hit-test uses
                                // the outline rect (the visible
                                // content bounds), so the targets sit
                                // on the handles the user sees.
                                contentInsets = widgetContentInsets,
                            )
                            if (handle != null) {
                                val widget = moveItemRef.value ?: return@awaitEachGesture
                                // Freeze the pager while resizing (the
                                // move drag freezes it the same way).
                                dragFinger = down.position
                                // P5.12 (item 16): the widget stops
                                // wiggling while a handle is held —
                                // wiggle belongs to move mode, not to
                                // resizing. Cleared when the drag ends
                                // below, so the wiggle resumes after.
                                resizeActive = true
                                // P5.17 (item 4): a new resize
                                // supersedes any running release
                                // settle — the settle rects are stale
                                // once a handle is held again.
                                resizeSettling = false
                                // P5.16 (item 16, audit §2a): await
                                // touch slop before claiming the drag
                                // — the handle branch called drag()
                                // with no slop claim, so the pager
                                // consumed the first moves and the
                                // live rect never started (the outline
                                // sat frozen for 14 s in the P5.15
                                // video). The move branch awaits slop
                                // the same way below.
                                val resizeSlop = awaitTouchSlopOrCancellation(down.id) { change, _ ->
                                    change.consume()
                                }
                                if (resizeSlop == null) {
                                    // Cancelled or never moved: no
                                    // resize, no drop.
                                    resizeActive = false
                                    dragFinger = null
                                    return@awaitEachGesture
                                }
                                var lastCols = widget.spanCols
                                var lastRows = widget.spanRows
                                var lastCol = widget.col
                                var lastRow = widget.row
                                drag(down.id) { change ->
                                    change.consume()
                                    dragFinger = change.position
                                    // P5.15 (item 16): the live rect
                                    // follows the finger on EVERY
                                    // drag event, not only on a span
                                    // change — that is the 1:1 tracking
                                    // (the span still commits only on
                                    // a cell boundary, below).
                                    // P5.16 (item 16, audit §2c):
                                    // re-read the moved item per drag
                                    // event instead of the drag-start
                                    // capture — onWidgetResize re-saves
                                    // the whole list with copy(), so
                                    // the capture goes stale after the
                                    // first span commit and the
                                    // live-rect base jumps.
                                    val current = moveItemRef.value ?: widget
                                    resizeLiveRect = resizeLiveRectForHandle(
                                        item = current,
                                        handle = handle,
                                        finger = change.position,
                                        cols = cols,
                                        rows = rows,
                                        canvasSize = canvasSize,
                                    )
                                    // P5.17 (item 2): the outline's
                                    // live rect — the same finger-driven
                                    // rect, based on the visible
                                    // content bounds (the content rect
                                    // of the CURRENT item — re-read per
                                    // event, like the span base above,
                                    // so it stays fresh after a span
                                    // commit). Null insets mean the
                                    // content fills the span and the
                                    // outline rect IS the span rect.
                                    resizeLiveOutlineRect = resizeLiveRectForHandle(
                                        item = current,
                                        handle = handle,
                                        finger = change.position,
                                        cols = cols,
                                        rows = rows,
                                        canvasSize = canvasSize,
                                        baseRect = widgetOutlineRect(current, widgetContentInsets, cols, rows, canvasSize, density),
                                    )
                                    val target = resizeSpanForHandle(
                                        handle = handle,
                                        finger = change.position,
                                        col = lastCol,
                                        row = lastRow,
                                        spanCols = lastCols,
                                        spanRows = lastRows,
                                        xFrac = current.x,
                                        yFrac = current.y,
                                        cols = cols,
                                        rows = rows,
                                        canvasSize = canvasSize,
                                    )
                                    if (target.spanCols != lastCols || target.spanRows != lastRows ||
                                        target.col != lastCol || target.row != lastRow
                                    ) {
                                        lastCols = target.spanCols
                                        lastRows = target.spanRows
                                        lastCol = target.col
                                        lastRow = target.row
                                        onWidgetResize(current, lastCols, lastRows, lastCol, lastRow)
                                    }
                                }
                                // P5.17 (item 4): the release settle
                                // — capture the last live rects and
                                // glide to the resting rects (content
                                // rect for the outline, span rect for
                                // the widget) instead of switching
                                // instantly. If the drag never moved,
                                // there is nothing to settle from.
                                resizeSettleFromOutline = resizeLiveOutlineRect
                                resizeSettleFromWidget = resizeLiveRect
                                resizeLiveRect = null
                                resizeLiveOutlineRect = null
                                resizeActive = false
                                dragFinger = null
                                if (resizeSettleFromOutline != null || resizeSettleFromWidget != null) {
                                    // P5.17 fix 1: a plain state write,
                                    // not Animatable.snapTo — the
                                    // detector cannot call suspend
                                    // functions (see the state comment
                                    // above). The progress is 0f here,
                                    // so the glide starts at the last
                                    // live rects with no flash.
                                    resizeSettleProgress = 0f
                                    resizeSettling = true
                                }
                                return@awaitEachGesture
                            }
                            // P5.15 (D125): a down on EMPTY canvas in
                            // move mode does NOT claim the gesture —
                            // the pager stays scrollable, so swiping
                            // between pages works in edit mode when
                            // NOT dragging an item. The old code set
                            // dragFinger on any down, which froze the
                            // pager (userScrollEnabled = dragFinger ==
                            // null), so a swipe dragged the moved item
                            // instead of turning the page — and the
                            // P5.9 (F6) comment claiming "between
                            // gestures the pager scrolls" did not hold
                            // in practice. A down on any item still
                            // drags that item (grab-switch below); a
                            // down on a resize handle still resizes
                            // (handled above). Edge-drag remains the
                            // way to carry a dragged item between
                            // pages. Nothing is consumed here, so the
                            // pager's own drag takes the swipe.
                            val downOnEmpty = canvasOccupantAt(
                                position = down.position,
                                items = itemsRef.value,
                                page = canvasPage,
                                cols = cols,
                                rows = rows,
                                canvasSize = canvasSize,
                            ) == null
                            if (downOnEmpty) {
                                return@awaitEachGesture
                            }
                            // P5.10 (item 3): a down on a different item
                            // grabs that item instead of the stuck one.
                            // P5.16 (D125 refined): the switch happens
                            // only once the gesture is confirmed a grab
                            // (below) — a fling starting on another item
                            // turns the page without switching the
                            // moved item.
                            val downItem = canvasOccupantAt(
                                position = down.position,
                                items = itemsRef.value,
                                page = canvasPage,
                                cols = cols,
                                rows = rows,
                                canvasSize = canvasSize,
                            )
                            var prevPos = down.position
                            // P5.17 (item 1, drag — audit §1): the
                            // pager is frozen on down (dragFinger is
                            // set BEFORE the slop wait, like the
                            // handle branch above and the P5.15 move
                            // branch). P5.16 left the pager
                            // scroll-enabled during the decision
                            // window, and the pager's own slop
                            // detector — a Main-pass ancestor (both
                            // detectors use Main pass, where
                            // descendants run before parents) —
                            // consumed the slop-crossing change after
                            // the canvas's empty callback failed to,
                            // so the canvas slop wait returned null
                            // and the code bailed before the velocity
                            // check ever ran: the grab never confirmed
                            // and the fling branch was dead code (the
                            // item-3 video: 0 px in 14 s). P5.18: the
                            // callback consumes (below), so the canvas
                            // wins deterministically.
                            // The freeze is dragFinger != null; the
                            // empty-canvas early return above still
                            // leaves the pager scrollable on empty
                            // canvas. A fling is driven through
                            // pagerState.animateScrollToPage below —
                            // the pager cannot take over a mid-flight
                            // gesture once it is disabled.
                            dragFinger = down.position
                            // P5.16 (D125 refined, Robert 2026-12-04
                            // 18:18 EST — his own proposal): a fast
                            // fling turns the page even when it starts
                            // on a widget; a slow deliberate drag moves
                            // the widget. P5.18: the slop callback
                            // consumes the change (below) — the wait
                            // only returns what the callback consumed,
                            // so the consume IS the claim; the velocity
                            // of the slop crossing is then read off the
                            // returned change to decide fling vs grab.
                            // A fling is fast AND mostly horizontal. A
                            // grab claims the drag below.
                            // Honest trade-off (told to Robert 18:18
                            // EST): the detector needs this brief
                            // moment to tell them apart, so widget
                            // pickup may feel a touch less instant.
                            val slop = awaitTouchSlopOrCancellation(down.id) { change, _ ->
                                change.consume()
                            }
                            if (slop == null) {
                                // Cancelled or never moved: NO drop.
                                dragOffset = Offset.Zero
                                dragFinger = null
                                return@awaitEachGesture
                            }
                            val slopDtMs = (slop.uptimeMillis - down.uptimeMillis).coerceAtLeast(1L)
                            val slopDx = slop.position.x - down.position.x
                            val slopDy = slop.position.y - down.position.y
                            val slopSpeedPxPerSec = sqrt(slopDx * slopDx + slopDy * slopDy) / slopDtMs * 1000f
                            if (slopSpeedPxPerSec > 800f && abs(slopDx) > abs(slopDy)) {
                                // A fling, not a grab — drive the page
                                // turn directly (P5.17, item 1). The
                                // pager is frozen (dragFinger is set),
                                // so it cannot take over a mid-flight
                                // gesture the way P5.15's unconsumed
                                // fling did — animateScrollToPage is
                                // programmatic and works while
                                // userScrollEnabled is false.
                                // dragFinger stays set until the turn
                                // lands, then it is released. A
                                // leftward fling goes to the next page,
                                // a rightward one to the previous; the
                                // ends clamp to the current page (a
                                // no-op turn).
                                dragOffset = Offset.Zero
                                val target = (pagerState.currentPage + if (slopDx < 0f) 1 else -1)
                                    .coerceIn(0, pagerState.pageCount - 1)
                                // P5.17 fix 1: animateScrollToPage is a
                                // suspend function and this detector
                                // block is a restricted-suspension
                                // scope — it cannot be called here
                                // directly (CI: "Restricted suspending
                                // functions can invoke ... only on
                                // their restricted coroutine scope").
                                // Launch it on the remembered scope;
                                // dragFinger stays set until the turn
                                // lands, then releases — the pager
                                // cannot take over a mid-flight
                                // gesture. The sequence guard (flingSeq,
                                // bumped on every new down above)
                                // stops an old scroll's cleanup from
                                // unfreezing the pager during a newer
                                // gesture that started while the turn
                                // was in flight.
                                val seq = flingSeq
                                scope.launch {
                                    pagerState.animateScrollToPage(target)
                                    if (flingSeq == seq) dragFinger = null
                                }
                                return@awaitEachGesture
                            }
                            // A grab: claim it — consume the slop
                            // change (so the pager's detector aborts)
                            // and freeze the pager.
                            slop.consume()
                            if (downItem != null && downItem.id != moveItemIdRef.value) {
                                onMoveGrab(downItem)
                            }
                            dragActive = true
                            // P5.17 (item 4): a move drag never
                            // renders at a stale release-settle rect
                            // — a grab clears any running settle.
                            resizeSettling = false
                            dragOffset = slop.position - prevPos
                            prevPos = slop.position
                            dragFinger = slop.position
                            // P5.11 (item 10/14): the swap + refusal
                            // bookkeeping for this drag. dragOriginItems
                            // is the whole canvas list at drag start —
                            // a refused drop restores it wholesale (it
                            // undoes the swaps and a mid-drag page
                            // change, so nothing overlaps and nothing
                            // is lost). cellOccupants is the drag
                            // page's app-cell map, kept exact by hand
                            // (itemsRef lags a recomposition behind a
                            // swap's save; a stale occupant would swap
                            // the pair back — a spurious undo).
                            // draggedCell is the dragged app's stored
                            // cell, updated on every swap; lastHoverCell
                            // is the cell the finger was last over.
                            val dragOriginItems = itemsRef.value
                            var swapPage = dragCurrentPage ?: canvasPage
                            val cellOccupants = mutableMapOf<Pair<Int, Int>, CanvasItemData>()
                            fun rebuildCellMap(page: Int) {
                                cellOccupants.clear()
                                for (it in itemsRef.value) {
                                    if (it.page == page && it.kind == "app" && it.col >= 0) {
                                        cellOccupants[it.col to it.row] = it
                                    }
                                }
                                swapPage = page
                            }
                            rebuildCellMap(swapPage)
                            // P102 (F9/F10): the drop list — the drag's
                            // own bookkeeping overlaid on itemsRef.
                            // itemsRef lags a recomposition behind a
                            // swap's save (the P5.11 comment says so),
                            // so a lift in the same input batch as the
                            // entry swap reads the PRE-swap list: the
                            // target cell still shows the occupant and
                            // the dragged item's own stale cell counts
                            // as the nearest free one. The drop then
                            // lands the item back at its drag-start
                            // cell (F9: "won't go back to its previous
                            // location") or at the nearest free cell
                            // in the stale view — the dragged item's
                            // old cell, col 0, the left side (F10:
                            // screen 2 to screen 1). cellOccupants is
                            // kept exact by hand on every swap, so the
                            // drop (and the refusal dim, which must
                            // agree with it) reads this overlay, not
                            // the lagging ref. The finger translation
                            // and dragCurrentPage were verified, not
                            // the defect: dragCurrentPage is set
                            // synchronously in the turn effect, and
                            // onMovePageChange's stale col/row only
                            // reach the drop through this same list.
                            // When the drag never rebuilt the map for
                            // the drop page (a turn with no move event
                            // after it), this falls back to itemsRef —
                            // the pre-existing behaviour for that edge.
                            fun dropItemsFor(page: Int): List<CanvasItemData> {
                                if (page != swapPage) return itemsRef.value
                                val cellById = cellOccupants.entries.associate { (cell, item) -> item.id to cell }
                                return itemsRef.value.map { it ->
                                    val cell = cellById[it.id]
                                    if (cell != null) it.copy(page = page, col = cell.first, row = cell.second) else it
                                }
                            }
                            var draggedCell: Pair<Int, Int>? = null
                            var lastHoverCell: Pair<Int, Int>? = null
                            run {
                                val startItem = itemsRef.value.firstOrNull { it.id == moveItemIdRef.value }
                                if (snapToGrid && startItem?.kind == "app" && startItem.col >= 0) {
                                    draggedCell = startItem.col to startItem.row
                                    lastHoverCell = draggedCell
                                }
                            }
                            drag(down.id) { change ->
                                change.consume()
                                dragOffset += change.position - prevPos
                                prevPos = change.position
                                dragFinger = change.position
                                // P5.12 (D117): swap — when the
                                // dragged app ENTERS an occupied cell,
                                // the two switch places at once. The
                                // P5.11 swap-on-leaving design is the
                                // cause of the lag: the dragged icon
                                // could rest on the target for seconds
                                // with nothing moving (the pile-up and
                                // jumbled labels at f011/f029), because
                                // the swap could only fire when the
                                // icon left the cell. Swap-on-entry is
                                // safe now that folders are out of the
                                // drag path (D117) — dropping on an app
                                // only ever swaps, never folds.
                                if (snapToGrid && draggedCell != null) {
                                    val dragPage = dragCurrentPage ?: canvasPage
                                    if (dragPage != swapPage) rebuildCellMap(dragPage)
                                    val hoverFinger = Offset(
                                        change.position.x - (dragPage - canvasPage) * canvasSize.width,
                                        change.position.y,
                                    )
                                    val hoverCell = hoverCellFor(hoverFinger, cols, rows, canvasSize)
                                    if (hoverCell != lastHoverCell) {
                                        lastHoverCell = hoverCell
                                        val occupant = cellOccupants[hoverCell]
                                        val dragged = itemsRef.value.firstOrNull { it.id == moveItemIdRef.value }
                                        if (occupant != null && dragged != null && occupant.id != dragged.id) {
                                            // The dragged app takes
                                            // the cell just entered;
                                            // the occupant takes the
                                            // dragged app's stored
                                            // cell. The drag offset
                                            // shifts by the same delta,
                                            // so the dragged icon does
                                            // not jump.
                                            val oldCell = draggedCell!!
                                            onMoveSwap(dragged, occupant)
                                            cellOccupants[hoverCell] = dragged
                                            cellOccupants[oldCell] = occupant
                                            draggedCell = hoverCell
                                            dragOffset += Offset(
                                                (oldCell.first - hoverCell.first) * (canvasSize.width.toFloat() / cols),
                                                (oldCell.second - hoverCell.second) * (canvasSize.height.toFloat() / rows),
                                            )
                                            // P104 (F18): the displaced tile glides
                                            // from the cell just entered to the
                                            // dragged app's old cell, instead of
                                            // snapping there — the from-offset is
                                            // the cell delta in px; the render
                                            // scales it by (1 - progress).
                                            startDragGlide(
                                                mapOf(
                                                    occupant.id to Offset(
                                                        (hoverCell.first - oldCell.first) * (canvasSize.width.toFloat() / cols),
                                                        (hoverCell.second - oldCell.second) * (canvasSize.height.toFloat() / rows),
                                                    )
                                                )
                                            )
                                        }
                                    }
                                }
                                // P5.15 (D124): the refusal feedback —
                                // on every drag event, ask whether the
                                // drop would be refused on the drag's
                                // current page, and dim the dragged
                                // icon while it would. The finger is
                                // translated into the drag page's space
                                // (the drop page may differ from the
                                // detector page after a mid-drag turn).
                                // The dragged item's own cell never
                                // counts as full (wouldDropBeRefused
                                // excludes it by id), so the dim only
                                // shows over a page that is full for
                                // this item.
                                val draggedNow = itemsRef.value.firstOrNull { it.id == moveItemIdRef.value }
                                val dragPageNow = dragCurrentPage ?: canvasPage
                                val fingerNow = Offset(
                                    change.position.x - (dragPageNow - canvasPage) * canvasSize.width,
                                    change.position.y,
                                )
                                dropRefusedNow = if (draggedNow != null) {
                                    wouldDropBeRefused(
                                        item = draggedNow,
                                        finger = fingerNow,
                                        page = dragPageNow,
                                        items = dropItemsFor(dragPageNow),
                                        cols = cols,
                                        rows = rows,
                                        canvasSize = canvasSize,
                                        snapToGrid = snapToGrid,
                                    )
                                } else {
                                    false
                                }
                            }
                            val finger = dragFinger ?: down.position
                            // P104 (F18): capture the release visual
                            // offset before it is zeroed — the drop
                            // settle glides from it into the saved
                            // cell. The clamped offset is what the
                            // item actually renders at (see the
                            // itemOffset clamp at the call site below);
                            // releaseCell is the stored cell the item
                            // renders from (the last hover cell for
                            // an app, its own cell for a widget,
                            // which never swaps).
                            val releaseItem = itemsRef.value.firstOrNull { it.id == moveItemIdRef.value }
                            val releaseOffset = if (releaseItem != null) {
                                clampDragOffset(releaseItem, dragOffset, cols, rows, canvasSize, density)
                            } else Offset.Zero
                            val releaseCell = draggedCell
                                ?: releaseItem?.let { it.col to it.row }
                            dragOffset = Offset.Zero
                            dragFinger = null
                            dragActive = false
                            // P5.15 (D124): the dim clears when the
                            // drag ends, whether the drop landed or
                            // was refused.
                            dropRefusedNow = false
                            val item = itemsRef.value.firstOrNull { it.id == moveItemIdRef.value }
                                ?: return@awaitEachGesture
                            val dropPage = dragCurrentPage ?: canvasPage
                            // P5.11 (item 10/14): the finger is in the
                            // DETECTOR page's coordinates (canvasPage,
                            // the page the gesture started on); the
                            // drop page may differ after a mid-drag
                            // turn, so translate the finger into the
                            // drop page's space before the drop reads
                            // a cell or fractions from it. Without this
                            // the drop lands a whole page-width off
                            // (the item-10 "st" fragment: the drop used
                            // detector-page coordinates as drop-page
                            // coordinates).
                            val dropFinger = Offset(
                                finger.x - (dropPage - canvasPage) * canvasSize.width,
                                finger.y,
                            )
                            // P104 (F18): the drop target cell, so
                            // the release settle below can glide into
                            // exactly the cell the drop saved (a
                            // folder drop never calls onMoveDrop, so
                            // it settles nothing).
                            var dropTargetCell: Pair<Int, Int>? = null
                            val dropped = dropCanvasItem(
                                item = item,
                                finger = dropFinger,
                                // P5.10 (D114): the drop page is the page
                                // the drag carried the item to (mid-drag
                                // turns update it), not the page the
                                // gesture started on.
                                page = dropPage,
                                // P102 (F9/F10): the drop reads the
                                // drag's own bookkeeping (dropItemsFor
                                // above), not the lagging itemsRef —
                                // a lift in the same input batch as
                                // the entry swap would otherwise read
                                // the pre-swap list and land the item
                                // back at its drag-start cell.
                                items = dropItemsFor(dropPage),
                                cols = cols,
                                rows = rows,
                                canvasSize = canvasSize,
                                snapToGrid = snapToGrid,
                                onMoveDrop = { droppedItem, dropPageArg, dropCol, dropRow, dropX, dropY ->
                                    dropTargetCell = dropCol to dropRow
                                    onMoveDrop(droppedItem, dropPageArg, dropCol, dropRow, dropX, dropY)
                                },
                                onAddToFolder = onAddToFolder,
                            )
                            if (!dropped) {
                                // P5.11 (item 14): the drop page has
                                // no free cell — refused. The item
                                // returns to its origin: the whole
                                // canvas list at drag start (it undoes
                                // the swaps and a mid-drag page
                                // change), so nothing overlaps and
                                // nothing is lost.
                                onMoveDropRefused(dragOriginItems)
                                // P101 (D123 REVISION): a refused
                                // drop does NOT close edit mode any
                                // more — the editor stays open (the
                                // Done pill stays) and the user can
                                // try another drop. The item is
                                // already restored above; the pager
                                // return below is the only other
                                // effect.
                                // P101 (D126 REVISION): the pager
                                // returns to the page where editing
                                // started, WITH the editor still open
                                // there (the refused variant, not the
                                // plain exit — a manual Done tap never
                                // moves the page, and a successful
                                // drop never moves it either).
                                onMoveModeExitRefused()
                            }
                            // P104 (F18): the drop settle — the
                            // dragged item glides from where the
                            // finger released it into the saved cell,
                            // instead of snapping. The from-offset is
                            // the release position minus the saved
                            // cell's position; a folder drop (no
                            // onMoveDrop call) and a refused drop
                            // settle nothing — the refusal path
                            // (D123/D126) is untouched.
                            if (dropped && dropTargetCell != null && releaseCell != null && releaseItem != null) {
                                val target = dropTargetCell!!
                                val from = Offset(
                                    (releaseCell.first - target.first) * (canvasSize.width.toFloat() / cols) + releaseOffset.x,
                                    (releaseCell.second - target.second) * (canvasSize.height.toFloat() / rows) + releaseOffset.y,
                                )
                                if (from != Offset.Zero) {
                                    startDragGlide(mapOf(releaseItem.id to from))
                                }
                            }
                            dragCurrentPage = null
                        }
                    },
            ) {
                val pageItems = items.filter { it.page == canvasPage }
                // P5.17 (item 4): the widget's release-settle rect —
                // the glide from the last live rect to the moved
                // widget's span rect, computed once per composition
                // (the moved widget's span is the same for every
                // item in the loop). Null unless a settle is
                // running; the outline's settle rect is computed
                // at the handles call site below, from the same
                // progress.
                val settleWidgetRect = run {
                    val fromWidget = resizeSettleFromWidget
                    val spanTarget = if (resizeSettling && fromWidget != null) {
                        moveItem?.let { widgetRect(it, cols, rows, canvasSize) }
                    } else null
                    // P5.17 fix 1: both must be non-null for the lerp
                    // — spanTarget non-null alone does not prove
                    // fromWidget non-null (the compiler rejects the
                    // Rect? argument), even though spanTarget is only
                    // computed when fromWidget is non-null above.
                    if (fromWidget != null && spanTarget != null) lerp(fromWidget, spanTarget, resizeSettleProgress) else null
                }
                for ((index, item) in pageItems.withIndex()) {
                    val isMoving = item.id == moveItemId
                    // P5.11 (item 10 extra (i)): clamp the dragged
                    // item's live render offset so its rect stays
                    // inside the canvas — the label can never hang
                    // half off the edge mid-turn (the "st" fragment).
                    // Render-only: the drop still reads the finger.
                    // P104 (F18): the drag glide offset for this
                    // item, if it is gliding — the from-offset
                    // scaled by (1 - progress). The dragged item's
                    // live 1:1 follow is untouched while the finger
                    // is down; the glide only adds to it (a settle
                    // runs after release, when dragOffset is Zero).
                    val glideOffset = dragGlideFromById[item.id]?.let { it * (1f - dragGlideProgress) } ?: Offset.Zero
                    val itemOffset = if (isMoving) {
                        clampDragOffset(item, dragOffset, cols, rows, canvasSize, density) + glideOffset
                    } else glideOffset
                    // P5.16 (item 4, label shift): key the item view
                    // by its id — after a drag swap, Compose must not
                    // reuse one item's composition node (and its
                    // measured label Text) for another item at the
                    // same position. That reuse is the audit's
                    // staleness vector for the displaced labels.
                    key(item.id) {
                    CanvasItemView(
                        item = item,
                        appsById = appsById,
                        cols = cols,
                        rows = rows,
                        canvasSize = canvasSize,
                        iconSizeDp = iconSizeDp,
                        showLabels = showLabels,
                        // P5.13 (D119): the item labels sit on the
                        // wallpaper, so they take the hint-driven
                        // colour — the mode-driven labelColor stays
                        // with the frost text (Done above).
                        labelColor = hintLabelColor,
                        fontFamily = fontFamily,
                        isDark = isDark,
                        widgetHost = widgetHost,
                        widgetManager = widgetManager,
                        widgetHostViews = widgetHostViews,
                        hazeState = hazeState,
                        extraOffset = itemOffset,
                        // P5.15 (D117, items 10+11): the item lifts
                        // only while it is actually being dragged —
                        // and "being dragged" is the drag STATE
                        // (dragActive, set when the slop passes and
                        // cleared on drop), NOT the offset value.
                        // The old test (dragOffset != Offset.Zero)
                        // flipped false mid-drag whenever a swap
                        // drove the offset to exactly zero, so the
                        // wiggle applied to the dragged item and it
                        // tilted (the P5.14 f009 frame). On mode
                        // entry it still wiggles like every other
                        // item (P5.3 item 3).
                        lifted = isMoving && dragActive,
                        moveMode = moveItemId != null,
                        wiggleIndex = index,
                        resizing = isMoving && resizeActive,
                        // P5.15 (item 16): while a handle is held,
                        // the widget renders at the LIVE rect (the
                        // finger's position, continuous) instead of
                        // its span rect — that is the 1:1 tracking.
                        // P5.17 (item 4): after the handle is let
                        // go, the widget glides from its last live
                        // rect to its span rect (settleWidgetRect,
                        // above) instead of switching instantly.
                        // The settle only runs for the moved widget
                        // and never during a move drag (a grab
                        // clears it).
                        liveRect = if (isMoving && resizeActive) resizeLiveRect
                            else if (isMoving && resizeSettling) settleWidgetRect else null,
                        // P5.15 (D124): dim the dragged item while
                        // it hovers over a full page (the drop would
                        // be refused right now).
                        dimmed = isMoving && dropRefusedNow,
                        // P5.19 (D44): notification badges on the
                        // canvas icons.
                        badgeCounts = badgeCounts,
                        badgesOn = badgesOn,
                        touchEnabled = pageTouchEnabled,
                        onLaunchApp = onLaunchApp,
                        onItemMenu = onItemMenu,
                        onOpenFolder = onOpenFolder,
                        onWidgetPlaceholderTap = onWidgetPlaceholderTap,
                    )
                    }
                }
                // P5.10 (item 7): the resize handles on the moved
                // widget — a regular 1dp outline with 8 short line
                // segments (D122 corrected, P5.16), drawn above the
                // widget's host view (zIndex 2f beats the lifted
                // item's 1f). Draw-only: the page detector hit-tests
                // the down against these rects, so the overlay itself
                // takes no pointer input and never steals a touch.
                // P5.15: the outline follows the LIVE rect while a
                // handle is held (so it tracks the finger 1:1 with
                // the widget) and the widget's rounding — rounded
                // when the widget's D121 toggle is ON or it is
                // auto-detected as self-rounded.
                // P5.17 (item 2): the outline hugs the VISIBLE
                // CONTENT bounds (widgetOutlineRect), not the span
                // rect — the radar's content does not fill its span
                // (top-aligned, ~60 px short), so the span rect
                // sat ~35 px low on the widget. P5.17 (item 4):
                // after the handle is let go, the outline glides
                // from its last live rect to the content rect
                // (the same 200 ms progress as the widget's settle)
                // instead of switching instantly.
                if (moveItem?.kind == "widget" && moveItem?.page == canvasPage) {
                    val outlineTarget = widgetOutlineRect(moveItem!!, widgetContentInsets, cols, rows, canvasSize, density)
                    val settleOutlineRect = run {
                        val fromOutline = resizeSettleFromOutline
                        if (resizeSettling && fromOutline != null && outlineTarget != null) {
                            lerp(fromOutline, outlineTarget, resizeSettleProgress)
                        } else null
                    }
                    val handleRect = resizeLiveOutlineRect ?: settleOutlineRect ?: outlineTarget
                    if (handleRect != null) {
                        WidgetResizeHandles(
                            rect = handleRect,
                            rounded = moveItem!!.roundedCorners || selfRounded,
                            isDark = isDark,
                        )
                    }
                }
                // P5.18 (D68 eleventh refinement — item-7 finding): the
                // sweep band is NO LONGER drawn here. It was a child of
                // this per-page Box, so it turned WITH the page and read
                // as a stationary bright stripe (centre stuck at x
                // 566–628 in every turn). It now lives in screen space
                // above the pager, after the HorizontalPager below — one
                // band, centre tied to the pager's scroll position.
            }
        }

        // P5 (D65): the Done pill while an item is being moved.
        // P5.3 (item 4): top-RIGHT in canvas edit mode, like the
        // drawer (D26) — one convention for Done everywhere, and out
        // of the centre-top where the dragged apps travel. Slightly
        // smaller (14sp, 16x8dp padding) — the drawer Done shrinks
        // by the same step. The trade: it overlaps the top-right
        // cell while editing, transiently, the same trade the
        // drawer makes.
        // P5.10 (item 5): just ever so slightly smaller still and
        // just ever so slightly further inward (13sp, 14x7dp
        // padding, 12dp from the top/right) — Robert: "just a little
        // too close to the top/right edge". The overlap with the icon
        // while editing is FINE — do not "fix" that.
        // P5.11 (item 10 extra (ii)): the pill sat on the Inbox
        // widget's pencil button (the widget's own edit control at
        // its top-right corner) — it is now 44dp down from the canvas
        // top, below a widget's top control row, and 16dp in from the
        // right. Still top-right, still the same size; the overlap
        // with an icon while editing stays FINE (P5.3 item 5).
        // P5.13 (D120): the pill is back at its ORIGINAL pre-P5.11
        // position — 12dp from the top/right, the P5.10 form (13sp,
        // 14x7dp padding). Robert: "put the pill back where it was.
        // Doesn't matter if it covers the pencil." The pencil
        // overlap is accepted and closed — no further pill moves,
        // ever, on this point. The P5.11 44dp and P5.12 72dp moves
        // are gone.
        if (moveItemId != null) {
            // P5.25 (D98): the Done pill fill comes from the
            // resolved kit (seed-tinted in Material You, today's
            // constants in Neutral).
            val fill = LocalOttoKit.current.fill
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 12.dp, end = 12.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(fill)
                    .clickable { onMoveModeExit() }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Done",
                    color = labelColor,
                    fontSize = 13.sp,
                    fontFamily = fontFamily,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        // P5 (D72) / P5.11 (sixth refinement): the page indicator is a
        // LINE again — 20dp wide × 3dp tall, fully rounded, the glyph
        // colour at 0.8 alpha (the pill/thumb treatment) — NO
        // track/rail underneath it, a faint shadow behind it (a
        // slightly larger dark rounded rect, offset 1dp down, drawn
        // not a Modifier.shadow — no drop shadow under frost). The
        // whole line (shadow + line) slides ±6dp as the page settles
        // (~150 ms ease, settling with the page, not chasing the
        // finger mid-swipe). It auto-hides 1.5 s after the page
        // settles, fading out in ~200 ms; the Settings toggle (ON by
        // default) stays — OFF never shows. It shows ONLY on the home
        // pages (indicatorAllowed) — never in the drawer, never over
        // open cards/sheets.
        // P5.1 (D32): the indicator hides on the feed page — the feed
        // is not a canvas page and gets no stop.
        // P5.3 (item 7): it renders in a non-focusable Popup — a
        // separate window, so it draws ABOVE any widget host view.
        // The Compose Box it replaced drew under the widget's
        // AndroidView whenever the widget spanned to the canvas
        // bottom (the 08:21 screenshots: the indicator is gone
        // exactly where the widget covers it). Same 5dp-above-bottom
        // placement (P106 F31, was 8dp); the home-chrome alpha is
        // applied explicitly (the canvas's graphicsLayer alpha
        // does not reach a Popup).
        // P106 (F31): the indicator sat slightly too high
        // (Robert, 2026-12-07 01:02 EST, 1:01 AM screenshot) —
        // nudged down 3dp, 8dp -> 5dp above the canvas bottom.
        // Only the offset moves: same line, same shadow, same
        // slide, same auto-hide. D163: the canvas bottom padding
        // is maxHeight * 0.195f (a fixed fraction, rail-independent)
        // — only the END padding animates with the rail — so the
        // nudge holds identically with the rail on and off, and
        // the indicator keeps its distance to the dock top in both.
        if (showIndicator && indicatorAllowed && pagerState.currentPage >= feedOffset) {
            Popup(
                alignment = Alignment.BottomCenter,
                offset = IntOffset(0, -with(density) { 5.dp.roundToPx() }),
                properties = PopupProperties(focusable = false),
            ) {
                Box(
                    modifier = Modifier
                        .offset { IntOffset(indicatorLineOffsetPx.roundToInt(), 0) }
                        .graphicsLayer { alpha = chromeAlpha * indicatorAlpha },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .offset(y = 1.dp)
                            .size(width = 22.dp, height = 5.dp)
                            .clip(RoundedCornerShape(2.5.dp))
                            .background(Color.Black.copy(alpha = 0.20f)),
                    )
                    Box(
                        modifier = Modifier
                            .size(width = 20.dp, height = 3.dp)
                            .clip(RoundedCornerShape(1.5.dp))
                            .background(glyphColor.copy(alpha = 0.8f)),
                    )
                }
            }
        }
    }
}

/**
 * P101 (D23): the nearest fitting centre for a free-placed WIDGET
 * drop at [finger] on [page], or null when no placement fits. The
 * D23 device case: Robert dragged the radar widget down ~180 px in
 * free placement (snap-to-grid OFF) and the drop was refused, even
 * though the row below looked empty — the free branch centred the
 * widget's full span rect on the finger and refused on ANY overlap
 * with the row-3 apps' span rects, with no nearest-fit fallback
 * (unlike the snap branch, which has nearestFreeCell). The
 * rejected step was the all-or-nothing refusal, not the search or
 * the guard — the guard and the search use the same rect math and
 * agree. So the free branch now tries, in order: the finger centre
 * (clamped, as before), then for each other item on the page the
 * placements just above / below / left / right of that item (the
 * other axis kept at the finger centre, clamped into the canvas),
 * then the item's current centre. Each candidate is tested with
 * dropRectOverlaps (the same positioning math as the guard); the
 * nearest to the finger centre wins, with an exact tie broken
 * toward the current centre. The caller drops at the winner only
 * when it is displaced from the current centre by more than 0.5 px
 * — a winner at the current centre means the item already sits at
 * the only fit, so the drop is a refusal exactly as before (the
 * refusal path, the D123/D126 pager return, and the full-page
 * behaviour are unchanged). Widget-only: free-mode APP drops keep
 * the old all-or-nothing refusal exactly as in 1.0.0.
 */
private fun nearestFittingCentre(
    item: CanvasItemData,
    finger: Offset,
    page: Int,
    items: List<CanvasItemData>,
    cols: Int,
    rows: Int,
    canvasSize: IntSize,
): Offset? {
    if (canvasSize == IntSize.Zero) return null
    val cellW = canvasSize.width.toFloat() / cols
    val cellH = canvasSize.height.toFloat() / rows
    val spanW = cellW * item.spanCols
    val spanH = cellH * item.spanRows
    val minCx = spanW / 2f
    val maxCx = canvasSize.width - spanW / 2f
    val minCy = spanH / 2f
    val maxCy = canvasSize.height - spanH / 2f
    fun clampCentre(c: Offset) = Offset(
        c.x.coerceIn(minCx, maxCx),
        c.y.coerceIn(minCy, maxCy),
    )
    val fingerCentre = clampCentre(finger)
    val currentCentre = widgetRect(item, cols, rows, canvasSize)?.center
    val candidates = ArrayList<Offset>()
    candidates.add(fingerCentre)
    for (other in items) {
        if (other.page != page || other.id == item.id) continue
        val oRect = widgetRect(other, cols, rows, canvasSize) ?: continue
        candidates.add(clampCentre(Offset(fingerCentre.x, oRect.top - spanH / 2f)))
        candidates.add(clampCentre(Offset(fingerCentre.x, oRect.bottom + spanH / 2f)))
        candidates.add(clampCentre(Offset(oRect.left - spanW / 2f, fingerCentre.y)))
        candidates.add(clampCentre(Offset(oRect.right + spanW / 2f, fingerCentre.y)))
    }
    if (currentCentre != null) candidates.add(currentCentre)
    var best: Offset? = null
    var bestDist = Float.MAX_VALUE
    for (candidate in candidates) {
        val left = candidate.x - spanW / 2f
        val top = candidate.y - spanH / 2f
        if (dropRectOverlaps(
                items, page, left, top, spanW, spanH,
                cols, rows, canvasSize, item.id,
            )
        ) continue
        val dist = (candidate - fingerCentre).getDistance()
        val isCurrent = currentCentre != null &&
            (candidate - currentCentre).getDistance() <= 0.5f
        if (dist < bestDist - 0.001f || (isCurrent && dist <= bestDist + 0.001f)) {
            best = candidate
            bestDist = dist
        }
    }
    return best
}

/**
 * P5.15 (D124): would a drop of [item] at [finger] on [page] be
 * refused RIGHT NOW? The same conditions [dropCanvasItem] refuses
 * on, without the side effects — snap: no free cell for the
 * item's span on the page (or the chosen cell's rect overlaps);
 * free: the drop rect centred on the finger overlaps another
 * item. A drop onto a folder is NOT a refusal (it adds to the
 * folder), so folders are excluded here exactly as
 * dropCanvasItem excludes them. Keep this in sync with
 * dropCanvasItem: the dim must read the same verdict the drop
 * will give, or it lies. Used for the dim feedback during the
 * drag; the drop itself still goes through dropCanvasItem.
 * P101 (D23): in free placement a WIDGET is refused only when
 * nearestFittingCentre finds no displaced fit — the same
 * fallback dropCanvasItem uses — so the dim stays truthful.
 */
private fun wouldDropBeRefused(
    item: CanvasItemData,
    finger: Offset,
    page: Int,
    items: List<CanvasItemData>,
    cols: Int,
    rows: Int,
    canvasSize: IntSize,
    snapToGrid: Boolean,
): Boolean {
    if (canvasSize == IntSize.Zero) return true
    val cellW = canvasSize.width.toFloat() / cols
    val cellH = canvasSize.height.toFloat() / rows
    val col = (finger.x / cellW).toInt().coerceIn(0, cols - 1)
    val row = (finger.y / cellH).toInt().coerceIn(0, rows - 1)
    if (item.kind == "app") {
        val folder = items.firstOrNull { occupant ->
            if (occupant.page != page || occupant.id == item.id || occupant.kind != "folder") {
                return@firstOrNull false
            }
            val oCol = if (occupant.col >= 0) occupant.col
                else (occupant.x * cols).toInt().coerceIn(0, cols - 1)
            val oRow = if (occupant.row >= 0) occupant.row
                else (occupant.y * rows).toInt().coerceIn(0, rows - 1)
            oCol == col && oRow == row
        }
        if (folder != null) return false
    }
    if (snapToGrid) {
        val freeHere = nearestFreeCell(
            items, page, col, row, cols, rows, item.spanCols, item.spanRows, item.id,
        )
        if (freeHere == null) return true
        val left = freeHere.first * cellW
        val top = freeHere.second * cellH
        return dropRectOverlaps(
            items, page, left, top,
            cellW * item.spanCols, cellH * item.spanRows,
            cols, rows, canvasSize, item.id,
        )
    } else {
        // P101 (D23): a free-placed widget is refused only when the
        // nearest-fit fallback finds no displaced fit — the same
        // verdict dropCanvasItem will give (see nearestFittingCentre).
        if (item.kind == "widget") {
            val fit = nearestFittingCentre(
                item, finger, page, items, cols, rows, canvasSize,
            ) ?: return true
            val currentCentre = widgetRect(item, cols, rows, canvasSize)?.center
                ?: return true
            return (fit - currentCentre).getDistance() <= 0.5f
        }
        val spanW = cellW * item.spanCols
        val spanH = cellH * item.spanRows
        val x = (finger.x / canvasSize.width.toFloat()).coerceIn(
            spanW / 2f / canvasSize.width,
            1f - spanW / 2f / canvasSize.width,
        )
        val y = (finger.y / canvasSize.height.toFloat()).coerceIn(
            spanH / 2f / canvasSize.height,
            1f - spanH / 2f / canvasSize.height,
        )
        val dropLeft = x * canvasSize.width - spanW / 2
        val dropTop = y * canvasSize.height - spanH / 2
        for (other in items) {
            if (other.page != page || other.id == item.id) continue
            val oW = cellW * other.spanCols
            val oH = cellH * other.spanRows
            val oLeft = if (other.col >= 0) other.col * cellW
                else other.x * canvasSize.width - oW / 2
            val oTop = if (other.row >= 0) other.row * cellH
                else other.y * canvasSize.height - oH / 2
            if (dropLeft < oLeft + oW && dropLeft + spanW > oLeft &&
                dropTop < oTop + oH && dropTop + spanH > oTop
            ) {
                return true
            }
        }
        return false
    }
}

/**
 * Drop [item] at [finger] (canvas-local px): snap-to-grid lands on the
 * nearest free cell (a drop onto another app item folds both into a
 * folder instead — D45); free placement stores fractions. Returns
 * true when a drop callback fired, false when the drop is refused —
 * a snap drop onto a page with no free cell for the item (P5.11 item
 * 14: the other-page fallback is gone). The caller returns the item
 * to its origin then; nothing overlaps, nothing is lost.
 *
 * P5.3 (item 8): a drop onto an existing FOLDER adds the dragged app
 * to that folder (D45) — in snap mode and in free placement alike.
 * Only apps fold in (never widgets, never folders onto folders), and
 * only when the finger's cell is the folder's cell.
 *
 * P101 (D23): in free placement a WIDGET that would overlap at the
 * finger falls back to the nearest fitting centre (see
 * nearestFittingCentre) instead of refusing outright; a free-placed
 * app still refuses on any overlap, as in 1.0.0.
 */
private fun dropCanvasItem(
    item: CanvasItemData,
    finger: Offset,
    page: Int,
    items: List<CanvasItemData>,
    cols: Int,
    rows: Int,
    canvasSize: IntSize,
    snapToGrid: Boolean,
    onMoveDrop: (item: CanvasItemData, page: Int, col: Int, row: Int, x: Float, y: Float) -> Unit,
    onAddToFolder: (dragged: CanvasItemData, folder: CanvasItemData) -> Unit,
): Boolean {
    if (canvasSize == IntSize.Zero) return false
    val cellW = canvasSize.width.toFloat() / cols
    val cellH = canvasSize.height.toFloat() / rows
    val col = (finger.x / cellW).toInt().coerceIn(0, cols - 1)
    val row = (finger.y / cellH).toInt().coerceIn(0, rows - 1)
    if (item.kind == "app") {
        val folder = items.firstOrNull { occupant ->
            if (occupant.page != page || occupant.id == item.id || occupant.kind != "folder") {
                return@firstOrNull false
            }
            // The folder's cell — its grid cell when snap-placed, the
            // cell its centre sits in when free-placed (folders are
            // always 1x1, so one cell is the whole folder).
            val oCol = if (occupant.col >= 0) occupant.col
                else (occupant.x * cols).toInt().coerceIn(0, cols - 1)
            val oRow = if (occupant.row >= 0) occupant.row
                else (occupant.y * rows).toInt().coerceIn(0, rows - 1)
            oCol == col && oRow == row
        }
        if (folder != null) {
            onAddToFolder(item, folder)
            return true
        }
    }
    if (snapToGrid) {
        // P5.12 (D117): a drop onto another app only ever SWAPS —
        // the folder-on-drop path is gone from the drag entirely
        // (folders are made from the long-press menu now, D117).
        // The swap already happened live, on entry, in the drag
        // detector — so by the drop the dragged app's stored cell is
        // the cell it was carried into, and a drop here just lands
        // it at the nearest free cell (or refuses, below).
        val freeHere = nearestFreeCell(
            items, page, col, row, cols, rows, item.spanCols, item.spanRows, item.id,
        )
        if (freeHere != null) {
            // P5.13 (item 14): commit-point guard — the chosen cell's
            // rect must not overlap any other item (the search uses
            // cell math; the guard re-checks the final rect with the
            // positioning math). An overlap refuses outright.
            val left = freeHere.first * cellW
            val top = freeHere.second * cellH
            if (dropRectOverlaps(
                    items, page, left, top,
                    cellW * item.spanCols, cellH * item.spanRows,
                    cols, rows, canvasSize, item.id,
                )
            ) return false
            onMoveDrop(item, page, freeHere.first, freeHere.second, 0f, 0f)
            return true
        }
        // P5.11 (item 14): the drop page is full — REFUSED. The old
        // other-page fallback (nearestFreeCell on 1 - page) is gone:
        // it silently carried the item to a page the user did not
        // drop it on, and a snap drop onto a full page could still
        // land under a free-placed widget (canvasCellFree skipped
        // free items). A refused drop reports false; the caller
        // returns the item to its origin, so nothing overlaps and
        // nothing is lost.
        return false
    } else {
        // P5.11 (item 10 extra (i)): the fractions are the item's
        // CENTRE, so clamping them to 0..1 lets the item hang half
        // off the canvas (the item-10 "st" fragment: a free drop at
        // the left edge left Metrolist's label clipped at x≈0).
        // Clamp the centre so the whole item stays on-canvas.
        val spanW = cellW * item.spanCols
        val spanH = cellH * item.spanRows
        // P101 (D23): a free-placed WIDGET falls back to the
        // nearest fitting centre instead of refusing outright —
        // the finger-centred span rect overlapping another item
        // is not the end of the story when a fit sits just above
        // or below it (the D23 radar case: dragged down ~180 px,
        // the fit is 99 px down at snap row 2). The commit-point
        // guard below still re-validates the final rect. Apps
        // keep the old all-or-nothing refusal exactly as in 1.0.0.
        if (item.kind == "widget") {
            val fit = nearestFittingCentre(
                item, finger, page, items, cols, rows, canvasSize,
            ) ?: return false
            val currentCentre = widgetRect(item, cols, rows, canvasSize)?.center
                ?: return false
            if ((fit - currentCentre).getDistance() <= 0.5f) return false
            val fx = (fit.x / canvasSize.width).coerceIn(
                spanW / 2f / canvasSize.width,
                1f - spanW / 2f / canvasSize.width,
            )
            val fy = (fit.y / canvasSize.height).coerceIn(
                spanH / 2f / canvasSize.height,
                1f - spanH / 2f / canvasSize.height,
            )
            val fitLeft = fx * canvasSize.width - spanW / 2
            val fitTop = fy * canvasSize.height - spanH / 2
            if (dropRectOverlaps(
                    items, page, fitLeft, fitTop, spanW, spanH,
                    cols, rows, canvasSize, item.id,
                )
            ) return false
            onMoveDrop(item, page, -1, -1, fx, fy)
            return true
        }
        val x = (finger.x / canvasSize.width.toFloat()).coerceIn(
            spanW / 2f / canvasSize.width,
            1f - spanW / 2f / canvasSize.width,
        )
        val y = (finger.y / canvasSize.height.toFloat()).coerceIn(
            spanH / 2f / canvasSize.height,
            1f - spanH / 2f / canvasSize.height,
        )
        // P5.12 (item 14): a free drop is refused too when it would
        // land on top of an existing item — the free branch had no
        // refusal at all, so a drop onto a full page always landed
        // exactly where the finger was, underneath the widget already
        // there (the item-14 failure: the snap branch refuses, the
        // free branch never did). The drop rect is the item's span
        // centred on the (clamped) drop fractions; any overlap with
        // another item's rect on this page refuses, and the caller
        // returns the item to its origin.
        val dropLeft = x * canvasSize.width - spanW / 2
        val dropTop = y * canvasSize.height - spanH / 2
        for (other in items) {
            if (other.page != page || other.id == item.id) continue
            val oW = cellW * other.spanCols
            val oH = cellH * other.spanRows
            val oLeft = if (other.col >= 0) other.col * cellW
                else other.x * canvasSize.width - oW / 2
            val oTop = if (other.row >= 0) other.row * cellH
                else other.y * canvasSize.height - oH / 2
            if (dropLeft < oLeft + oW && dropLeft + spanW > oLeft &&
                dropTop < oTop + oH && dropTop + spanH > oTop
            ) {
                return false
            }
        }
        // P5.13 (item 14): commit-point guard — re-validate the final
        // rect with the positioning math (widgetRect) before saving,
        // so no placement path can store an overlap.
        if (dropRectOverlaps(
                items, page, dropLeft, dropTop, spanW, spanH,
                cols, rows, canvasSize, item.id,
            )
        ) return false
        onMoveDrop(item, page, -1, -1, x, y)
        return true
    }
}

/**
 * P5.10 (item 3): the canvas item whose rect contains [position] on
 * [page], or null (empty canvas). The rect is the item's cell rect
 * (snap) or its fraction-centred rect (free) — the same math
 * CanvasItemView positions with. Factored out of dropCanvasItem's
 * occupant logic so the drag detector can hit-test the down: a down
 * on a different item grabs that item instead of the stuck one.
 */
private fun canvasOccupantAt(
    position: Offset,
    items: List<CanvasItemData>,
    page: Int,
    cols: Int,
    rows: Int,
    canvasSize: IntSize,
): CanvasItemData? {
    if (canvasSize == IntSize.Zero) return null
    val cellW = canvasSize.width.toFloat() / cols
    val cellH = canvasSize.height.toFloat() / rows
    for (item in items) {
        if (item.page != page) continue
        val w = cellW * item.spanCols
        val h = cellH * item.spanRows
        val x = if (item.col >= 0) item.col * cellW
            else item.x * canvasSize.width - w / 2
        val y = if (item.row >= 0) item.row * cellH
            else item.y * canvasSize.height - h / 2
        if (position.x in x..(x + w) && position.y in y..(y + h)) return item
    }
    return null
}

/** P5.11 (item 10): the grid cell a finger position sits in (clamped to the grid). */
private fun hoverCellFor(finger: Offset, cols: Int, rows: Int, canvasSize: IntSize): Pair<Int, Int> {
    if (canvasSize == IntSize.Zero) return 0 to 0
    val cellW = canvasSize.width.toFloat() / cols
    val cellH = canvasSize.height.toFloat() / rows
    val col = (finger.x / cellW).toInt().coerceIn(0, cols - 1)
    val row = (finger.y / cellH).toInt().coerceIn(0, rows - 1)
    return col to row
}

/**
 * P5.11 (item 10 extra (i)): clamp a dragged item's render offset
 * so its rect stays fully inside the canvas. The item's stored rect
 * (cell or fraction-centred) plus the offset, clamped per axis.
 * Render-only — the drop reads the finger, not this offset — so the
 * label can never hang half off the edge mid-turn (the "st"
 * fragment) while the drag still feels 1:1 everywhere else.
 * P5.12 (item 14 extra (iii)): the P5.11 clamp did not fully hold —
 * the label still hung half off the canvas edge while dragging over
 * page 2. The rect is kept a 16dp margin inside the canvas now, so
 * the label (which overhangs the icon) cannot reach the edge even
 * mid-turn, when the page's rotation foreshortens the edge. (P5.13:
 * the 1.06x lift scale this also covered is gone — the icon stays
 * flat now — but the label overhang still needs the margin.)
 */
private fun clampDragOffset(
    item: CanvasItemData,
    offset: Offset,
    cols: Int,
    rows: Int,
    canvasSize: IntSize,
    density: Density,
): Offset {
    if (canvasSize == IntSize.Zero) return offset
    val cellW = canvasSize.width.toFloat() / cols
    val cellH = canvasSize.height.toFloat() / rows
    val w = cellW * item.spanCols
    val h = cellH * item.spanRows
    val x = if (item.col >= 0) item.col * cellW else item.x * canvasSize.width - w / 2
    val y = if (item.row >= 0) item.row * cellH else item.y * canvasSize.height - h / 2
    val margin = with(density) { 16.dp.toPx() }
    // P5.13 (item 16 / item 14): the margin requirement is
    // unsatisfiable for a widget as wide as the canvas — its min
    // exceeds its max (the P5.12 crash: coerceIn threw "maximum -42.0
    // is less than minimum 42.0" for the full-width radar widget, on
    // entering Resize and on dragging onto page 2). coerceIn throws
    // on an inverted range, so clamp the RANGE itself first: the
    // range can never invert, for any item, from either entry point.
    // A full-width item then clamps to its own position (offset 0
    // stays 0 — no jump on entering resize/move mode).
    // P5.18 (item 2b / item 1, drag investigation §8 fix 2): that
    // P5.13 claim was only true for the full-width case it was
    // written for. For any EDGE row/column the range excluded 0 —
    // a top-row item's loY was +16 dp, a bottom-row item's hiY was
    // −16 dp — so a Zero offset coerced to ±16 dp: the icon jumped
    // toward the canvas centre the instant it became the moved item
    // (+38 px measured for Arcadia, row 0), and it could never be
    // dragged back outward past rest. The same coercion shifted the
    // moved widget 16 dp off its span while the resize outline
    // stayed at the span — the ~41 px outline offset (item 1; the
    // resting frame proves it: the content moves 1618 → 1576, −42 px,
    // on entering resize mode). The grid's rest layout is the
    // authority and edge cells sit at the canvas edge by design, so
    // 0 is a member of both ranges: a top-row item can be dragged up
    // to — but not past — its rest position, and likewise for the
    // other three edges. The P5.13 inversion fix (minOf/maxOf) and
    // the P5.12 margin intent are preserved.
    val loX = minOf(margin - x, 0f, canvasSize.width - margin - (x + w))
    val hiX = maxOf(margin - x, 0f, canvasSize.width - margin - (x + w))
    val loY = minOf(margin - y, 0f, canvasSize.height - margin - (y + h))
    val hiY = maxOf(margin - y, 0f, canvasSize.height - margin - (y + h))
    return Offset(
        offset.x.coerceIn(loX, hiX),
        offset.y.coerceIn(loY, hiY),
    )
}

/** P5.10 (item 7): a widget's rect on the canvas, in page px — the same math CanvasItemView positions with. */
private fun widgetRect(
    item: CanvasItemData,
    cols: Int,
    rows: Int,
    canvasSize: IntSize,
): Rect? {
    if (canvasSize == IntSize.Zero) return null
    val cellW = canvasSize.width.toFloat() / cols
    val cellH = canvasSize.height.toFloat() / rows
    val w = cellW * item.spanCols
    val h = cellH * item.spanRows
    val x = if (item.col >= 0) item.col * cellW else item.x * canvasSize.width - w / 2
    val y = if (item.row >= 0) item.row * cellH else item.y * canvasSize.height - h / 2
    return Rect(x, y, x + w, y + h)
}

/**
 * P5.17 (item 2, content-bounds outline): the rect the resize
 * outline hugs — the widget's VISIBLE CONTENT bounds, not its
 * span rect. The span rect is inset by the 4 dp AndroidView
 * padding plus the measured content insets (the gaps between the
 * content and the host view's edges). Null insets (content fills
 * the host view) mean the outline is the span rect, as before.
 * The insets are measured once per resize (see the LaunchedEffect
 * in the Canvas composable) and applied to the CURRENT span here,
 * so the outline follows the span through a resize. A degenerate
 * result (insets wider than the span — a big shrink from a large
 * measured span) falls back to the span rect.
 */
private fun widgetOutlineRect(
    item: CanvasItemData,
    contentInsets: Rect?,
    cols: Int,
    rows: Int,
    canvasSize: IntSize,
    density: Density,
): Rect? {
    val span = widgetRect(item, cols, rows, canvasSize) ?: return null
    if (contentInsets == null) return span
    val pad = with(density) { 4.dp.toPx() }
    val content = Rect(
        span.left + pad + contentInsets.left,
        span.top + pad + contentInsets.top,
        span.right - pad - contentInsets.right,
        span.bottom - pad - contentInsets.bottom,
    )
    return if (content.width > 0f && content.height > 0f) content else span
}

/**
 * P5.13 (item 14): the commit-point guard — does the placed rect (in
 * page px) overlap any other item's rect on the page? The search
 * (nearestFreeCell / the free branch's loop) already refuses overlaps,
 * but the P5.12 device test still showed an app on top of a widget —
 * so the drop validates the FINAL rect at the commit point, with the
 * positioning math (widgetRect — the same math CanvasItemView
 * positions with), before anything is saved. Any overlap refuses,
 * and the caller returns the item to its drag-start origin.
 */
private fun dropRectOverlaps(
    items: List<CanvasItemData>,
    page: Int,
    left: Float,
    top: Float,
    w: Float,
    h: Float,
    cols: Int,
    rows: Int,
    canvasSize: IntSize,
    excludeId: String,
): Boolean {
    for (other in items) {
        if (other.page != page || other.id == excludeId) continue
        val oRect = widgetRect(other, cols, rows, canvasSize) ?: continue
        if (left < oRect.right && left + w > oRect.left &&
            top < oRect.bottom && top + h > oRect.top
        ) return true
    }
    return false
}

/**
 * P5.12 (item 16): the 8 resize-handle centres for a widget rect —
 * inset by half the handle length (6dp) so the 12dp line segments
 * sit fully INSIDE the widget, hugging its edges, instead of
 * straddling them (the P5.10/P5.11 centres sat on the rect edges,
 * so half of every handle hung off the widget — and, for a
 * full-bleed widget, half off the canvas). P5.18 (item 1b): the
 * P5.17 re-test finding overrides the P5.12 inset — the handles
 * measured 13–20 px inside the outline lines, and they must
 * STRADDLE the outline, not sit inset. So the centres are ON the
 * rect edges/corners (inset 0 dp): each 12 dp segment / corner
 * bracket straddles the line, half in and half out. The hit-test and
 * the drawing share these centres, so a down on a visible handle
 * always hits. P5.16 (D122 corrected): the handles are short line
 * segments, not circles — the KDoc's "circles" is gone with them.
 */
private fun widgetResizeHandleCentres(
    rect: Rect,
): List<Pair<String, Offset>> {
    // P5.18 (item 1b): the centres are ON the rect edges (inset 0)
    // — see the KDoc above.
    val left = rect.left
    val right = rect.right
    val top = rect.top
    val bottom = rect.bottom
    val midX = rect.center.x
    val midY = rect.center.y
    return listOf(
        "topLeft" to Offset(left, top),
        "topRight" to Offset(right, top),
        "bottomLeft" to Offset(left, bottom),
        "bottomRight" to Offset(right, bottom),
        "top" to Offset(midX, top),
        "bottom" to Offset(midX, bottom),
        "left" to Offset(left, midY),
        "right" to Offset(right, midY),
    )
}

/**
 * P5.10 (item 7): the resize handle whose 24dp touch target contains
 * [position], or null. Only the moved widget on this page has
 * handles; corners are checked first (a corner's target overlaps the
 * edge midpoints' on a 1-cell widget).
 * P5.17 (item 2): the hit-test uses the OUTLINE rect (the visible
 * content bounds — see widgetOutlineRect), not the span rect, so the
 * targets sit on the handles the user sees. Null [contentInsets]
 * means the content fills the host view and the outline IS the span
 * rect, as before.
 */
private fun widgetResizeHandleAt(
    position: Offset,
    item: CanvasItemData?,
    page: Int,
    cols: Int,
    rows: Int,
    canvasSize: IntSize,
    density: Density,
    contentInsets: Rect? = null,
): String? {
    if (item == null || item.kind != "widget" || item.page != page) return null
    val rect = widgetOutlineRect(item, contentInsets, cols, rows, canvasSize, density) ?: return null
    val hitR = with(density) { 12.dp.toPx() }
    val handles = widgetResizeHandleCentres(rect)
    for ((name, centre) in handles) {
        if (abs(position.x - centre.x) <= hitR && abs(position.y - centre.y) <= hitR) {
            return name
        }
    }
    return null
}

/** P5.10 (item 7): the span + origin a handle drag to [finger] asks for. */
private data class ResizeTarget(
    val spanCols: Int,
    val spanRows: Int,
    val col: Int,
    val row: Int,
)

/**
 * P5.10 (item 7): the new span (and, for a left/top handle on a snap
 * widget, the shifted origin) for a drag of [handle] to [finger].
 * The span rounds to the nearest cell (+0.5f) and clamps to the grid
 * edge from the (possibly new) origin — the same clamping the old
 * resize sheet's save used. A left/top handle on a free widget grows
 * the span only (the widget recentres on its fractions).
 */
private fun resizeSpanForHandle(
    handle: String,
    finger: Offset,
    col: Int,
    row: Int,
    spanCols: Int,
    spanRows: Int,
    xFrac: Float,
    yFrac: Float,
    cols: Int,
    rows: Int,
    canvasSize: IntSize,
): ResizeTarget {
    val cellW = canvasSize.width.toFloat() / cols
    val cellH = canvasSize.height.toFloat() / rows
    val left = if (col >= 0) col * cellW else xFrac * canvasSize.width - cellW * spanCols / 2
    val top = if (row >= 0) row * cellH else yFrac * canvasSize.height - cellH * spanRows / 2
    val right = left + cellW * spanCols
    val bottom = top + cellH * spanRows
    var newCol = col
    var newRow = row
    var newSpanCols = spanCols
    var newSpanRows = spanRows
    if ("left" in handle) {
        if (col >= 0) {
            // P5.18 (D130, DECIDED 2026-12-04 23:00 EST): snap to the
            // NEAREST span — the edge rounds to the nearest cell
            // (+0.5f), so a drag released past halfway commits to the
            // new span and one released before halfway returns to the
            // old span. The floor below only committed on a full cell
            // crossing, so a part-way drag sprang back (P5.17 video:
            // released 111 px short of the short span, glided back
            // to tall). Right/bottom already rounded; left/top now
            // match. The KDoc above already claimed nearest-cell
            // rounding — the code now does it on all four handles.
            newCol = (finger.x / cellW + 0.5f).toInt().coerceIn(0, col + spanCols - 1)
            newSpanCols = col + spanCols - newCol
        } else {
            newSpanCols = ((right - finger.x) / cellW + 0.5f).toInt().coerceIn(1, cols)
        }
    }
    if ("right" in handle) {
        val maxCols = if (col >= 0) cols - col else cols
        newSpanCols = ((finger.x - left) / cellW + 0.5f).toInt().coerceIn(1, maxCols)
    }
    if ("top" in handle) {
        if (row >= 0) {
            // P5.18 (D130): nearest-span rounding here too — see the
            // "left" branch above.
            newRow = (finger.y / cellH + 0.5f).toInt().coerceIn(0, row + spanRows - 1)
            newSpanRows = row + spanRows - newRow
        } else {
            newSpanRows = ((bottom - finger.y) / cellH + 0.5f).toInt().coerceIn(1, rows)
        }
    }
    if ("bottom" in handle) {
        val maxRows = if (row >= 0) rows - row else rows
        newSpanRows = ((finger.y - top) / cellH + 0.5f).toInt().coerceIn(1, maxRows)
    }
    return ResizeTarget(newSpanCols, newSpanRows, newCol, newRow)
}

/**
 * P5.15 (item 16): the LIVE rect of a widget while a handle is
 * held — the rect that follows the finger CONTINUOUSLY, so the
 * widget tracks 1:1 instead of jumping a whole cell at a time
 * (the P5.14 video showed only discrete jumps: the rendered rect
 * was the span rect, and the span only changes on a cell
 * boundary). The dragged edge follows the finger exactly; for a
 * SNAP widget the opposite edge stays — it is invariant while this
 * handle drags (the span only moves the dragged edge), so the rect
 * computed from the drag-start item is correct even after the span
 * commits. For a FREE widget the span change recentres the widget
 * on its fractions, so the opposite edge moves too — the caller
 * re-reads the item per drag event (P5.16), so the base stays
 * fresh. Clamped to >= 1 cell and inside the canvas, so the rect
 * can never invert. Render-only: the stored span still commits on
 * change and on release.
 * P5.17 (item 2): [baseRect] is the rect the live rect starts
 * from — the span rect for the WIDGET's live rect, the content
 * rect for the OUTLINE's live rect. The two live rects have
 * different resting rects (span vs content), so one rect cannot
 * serve both: the widget would jump to the content bounds on grab
 * or the outline would trail the finger by the content insets.
 * Null [baseRect] means the span rect, as before.
 */
private fun resizeLiveRectForHandle(
    item: CanvasItemData,
    handle: String,
    finger: Offset,
    cols: Int,
    rows: Int,
    canvasSize: IntSize,
    baseRect: Rect? = null,
): Rect? {
    val base = baseRect ?: widgetRect(item, cols, rows, canvasSize) ?: return null
    val cellW = canvasSize.width.toFloat() / cols
    val cellH = canvasSize.height.toFloat() / rows
    val left = if ("left" in handle) finger.x.coerceIn(0f, base.right - cellW) else base.left
    val top = if ("top" in handle) finger.y.coerceIn(0f, base.bottom - cellH) else base.top
    val right = if ("right" in handle) finger.x.coerceIn(base.left + cellW, canvasSize.width.toFloat()) else base.right
    val bottom = if ("bottom" in handle) finger.y.coerceIn(base.top + cellH, canvasSize.height.toFloat()) else base.bottom
    return Rect(left, top, right, bottom)
}


/**
 * P5.10 (item 7): the resize handles on the moved widget, drawn
 * above the host view. Draw-only: the page detector hit-tests the
 * down, so this takes no pointer input.
 * P5.16 (D122 CORRECTED, Robert 2026-12-04 18:06 EST): "The
 * outlines should not have changes" — the P5.15 bold band (a 4.5dp
 * rim + a 3dp outline) plus 18dp corner brackets was wrong. The
 * outline does NOT change: the regular 1dp outline (D110, the
 * Frost border, the same weight as the canvas outline around every
 * item), following the widget's rounding — rounded (12dp, the D113
 * clip radius) when the widget's D121 toggle is ON or the widget is
 * auto-detected as self-rounded, square otherwise. Only the 8 dots
 * become short small LINE segments (~12dp long, ~3dp wide, bolder
 * than the outline) at the 8 handle centres
 * ([widgetResizeHandleCentres]) — along the edge for the edge
 * midpoints, diagonal at the corners (a corner's drag direction is
 * diagonal). Each segment is drawn over a slightly wider
 * contrasting underlay, so it reads on a widget of either
 * brightness (the P5.15 rim trick, confined to the 8 segments — a
 * dark line alone vanishes on the dark radar, a light line alone
 * vanishes on a light card). [rect] is the live rect while a handle
 * is held (so the outline tracks the finger 1:1) or the widget's
 * rect otherwise.
 * P5.17 (item 3, outline visibility): the 1dp outline is drawn in
 * the glyph colour at FULL strength, not the Frost border at 8–10%
 * alpha — the item-1 video showed the line invisible over
 * photographic content (edges sampled as the wallpaper behind,
 * brightness 0–81). The weight stays 1dp.
 * P5.17 (item 5, D122 refined — Robert 2026-12-04 20:12 EST,
 * tapped option "Rounded-corner brackets at the corners"): the 4
 * corner handles are small rounded-corner brackets following the
 * outline's corner — NOT diagonal slashes. When the outline is
 * rounded, the bracket arc shares the outline's corner centre and
 * radius; when it is square, the arc is centred on the corner
 * point with a 12dp radius, so it still reads as a rounded corner.
 * The side/top line segments stay exactly as they are.
 */
@Composable
private fun WidgetResizeHandles(
    rect: Rect,
    rounded: Boolean,
    isDark: Boolean,
) {
    val density = LocalDensity.current
    // The regular 1dp outline (D110) — P5.17 (item 3): the glyph
    // colour at full strength, so the line is visible over any
    // widget. The Frost border at 8–10% alpha was effectively
    // transparent (the item-1 video: the line was invisible).
    val glyph = if (isDark) Frost.DarkGlyph else Frost.LightGlyph
    val outlineColor = glyph
    val rim = if (isDark) Frost.LightGlyph else Frost.DarkGlyph
    val radius = with(density) { if (rounded) 12.dp.toPx() else 0f }
    val segLen = with(density) { 12.dp.toPx() }
    val segHalf = segLen / 2f
    val segStroke = Stroke(
        width = with(density) { 3.dp.toPx() },
        cap = StrokeCap.Round,
    )
    val segUnderlay = Stroke(
        width = with(density) { 5.dp.toPx() },
        cap = StrokeCap.Round,
    )
    Box(modifier = Modifier.fillMaxSize().zIndex(2f)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRoundRect(
                color = outlineColor,
                topLeft = rect.topLeft,
                size = rect.size,
                cornerRadius = CornerRadius(radius, radius),
                style = Stroke(width = with(density) { 1.dp.toPx() }),
            )
            // The 8 handles, at their centres: the edge midpoints
            // are short line segments along their edge; the corners
            // are small rounded-corner brackets following the
            // outline's corner (P5.17, D122 refined — Robert
            // 2026-12-04 20:12 EST). P5.16's diagonal corner
            // slashes are gone. When the outline is rounded, the
            // arc shares the outline's corner centre and radius;
            // when it is square, the arc is centred on the corner
            // point with a 12dp radius, so it still reads as a
            // rounded corner. Each handle is drawn over a slightly
            // wider contrasting underlay, so it reads on a widget
            // of either brightness.
            for ((name, centre) in widgetResizeHandleCentres(rect)) {
                when (name) {
                    "top", "bottom", "left", "right" -> {
                        val dir = if (name == "top" || name == "bottom") Offset(1f, 0f) else Offset(0f, 1f)
                        val start = centre - dir * segHalf
                        val end = centre + dir * segHalf
                        drawLine(
                            color = rim,
                            start = start,
                            end = end,
                            strokeWidth = segUnderlay.width,
                            cap = segUnderlay.cap,
                        )
                        drawLine(
                            color = glyph,
                            start = start,
                            end = end,
                            strokeWidth = segStroke.width,
                            cap = segStroke.cap,
                        )
                    }
                    else -> {
                        // A corner bracket: an arc around the
                        // corner — the quarter inside the rect.
                        // (centre, startAngle) per corner; the arc
                        // radius is the outline's corner radius
                        // when rounded, 12dp when square.
                        val (arcCentre, startAngle) = when (name) {
                            "topLeft" -> (if (rounded) Offset(rect.left + radius, rect.top + radius) else rect.topLeft) to if (rounded) 180f else 0f
                            "topRight" -> (if (rounded) Offset(rect.right - radius, rect.top + radius) else Offset(rect.right, rect.top)) to if (rounded) 270f else 90f
                            "bottomRight" -> (if (rounded) Offset(rect.right - radius, rect.bottom - radius) else rect.bottomRight) to if (rounded) 0f else 180f
                            else -> (if (rounded) Offset(rect.left + radius, rect.bottom - radius) else Offset(rect.left, rect.bottom)) to if (rounded) 90f else 270f
                        }
                        val arcRadius = if (rounded) radius else segLen
                        val arcTopLeft = arcCentre - Offset(arcRadius, arcRadius)
                        val arcSize = Size(arcRadius * 2f, arcRadius * 2f)
                        drawArc(
                            color = rim,
                            startAngle = startAngle,
                            sweepAngle = 90f,
                            useCenter = false,
                            topLeft = arcTopLeft,
                            size = arcSize,
                            style = segUnderlay,
                        )
                        drawArc(
                            color = glyph,
                            startAngle = startAngle,
                            sweepAngle = 90f,
                            useCenter = false,
                            topLeft = arcTopLeft,
                            size = arcSize,
                            style = segStroke,
                        )
                    }
                }
            }
        }
    }
}

/**
 * P5.21 (D136/D137): the canvas icon label is AppLabelText now
 * (LabelText.kt) — one shared label for canvas, drawer and folders.
 * D137 revises D127's two-line branch: 15+ character names no longer
 * wrap to two lines; they shrink to fit on one line (down to 0.75x)
 * and the ellipsis truncates whatever still does not fit. D136 adds
 * the faint text shadow (Black 0.30 on light labels, White 0.30 on
 * dark ones). The old per-canvas label function and its two-line
 * splitter are deleted — the gate-56/57/58 label checks moved to
 * the shared form.
 */

/**
 * One canvas item, positioned in its cell (snap) or at its fractions
 * (free). Apps show the CANVAS-surface icon (D31: the drawer pack
 * slot) with the label below unless D66 hides it; folders show a
 * preview of their member icons; widgets render their host view.
 */
@Composable
private fun CanvasItemView(
    item: CanvasItemData,
    appsById: Map<String, DrawerApp>,
    cols: Int,
    rows: Int,
    canvasSize: IntSize,
    iconSizeDp: Int,
    showLabels: Boolean,
    labelColor: Color,
    fontFamily: FontFamily,
    isDark: Boolean,
    widgetHost: AppWidgetHost,
    widgetManager: AppWidgetManager,
    // P5.12 (D118): the live widget host views, keyed by canvas item
    // id — the overview snapshots them for the real miniatures.
    widgetHostViews: MutableMap<String, View>,
    hazeState: HazeState,
    extraOffset: Offset,
    lifted: Boolean,
    moveMode: Boolean,
    wiggleIndex: Int,
    // P5.12 (item 16): a resize drag is holding this widget — the
    // wiggle stops while it is being resized (wiggle belongs to move
    // mode, not to resizing). Only the resized widget is affected;
    // the rest keep wiggling.
    resizing: Boolean = false,
    // P5.15 (item 16): the LIVE rect while a handle is held — the
    // finger's position, continuous. When non-null it overrides
    // the span rect, so the widget renders where the finger is
    // (1:1 tracking) instead of at the last cell boundary.
    liveRect: Rect? = null,
    // P5.15 (D124): the drop would be refused right now (the
    // dragged item is hovering a full page) — the dragged item
    // renders dimmed while this is true, so the refusal reads
    // during the drag instead of only on drop.
    dimmed: Boolean = false,
    // P5.19 (D44): notification badges — counts per package + the
    // Settings toggle; app cells and folders read them through the
    // shared resolver (Badges.kt).
    badgeCounts: Map<String, Int> = emptyMap(),
    badgesOn: Boolean = true,
    // P134 (F77): false on every page but the settled current
    // one — no cell gestures, widget input blocked (see the
    // pageTouchEnabled computation in HomeCanvas).
    touchEnabled: Boolean = true,
    // P5.15 (D121): the global widget-rounded-corners parameter is
    // gone — the clip is gated per widget on item.roundedCorners
    // (the canvas item's own flag, OFF by default), so this
    // composable no longer takes a global boolean at all.
    onLaunchApp: (DrawerApp) -> Unit,
    onItemMenu: (CanvasItemData) -> Unit,
    onOpenFolder: (CanvasItemData) -> Unit,
    // P121 (D48): tap a restored-but-unbound widget placeholder to bind it.
    onWidgetPlaceholderTap: ((CanvasItemData) -> Unit)? = null,
) {
    if (canvasSize == IntSize.Zero) return
    val cellW = canvasSize.width.toFloat() / cols
    val cellH = canvasSize.height.toFloat() / rows
    // P5.15 (item 16): while a handle is held, the LIVE rect (the
    // finger's position, continuous) tracks the finger. P5.16 (item
    // 16, audit §2d) applied it PLACEMENT-ONLY — the Box stayed at
    // the SPAN rect and the live rect was rendered with an offset +
    // a graphicsLayer scale on the widget content, so no pointer
    // event remeasured the RemoteViews host. P5.18 (item 1a): that
    // scale SQUASHED the content — the radar ◎ marker went 48×48 to
    // 48×27 mid-drag, because a scaled host view stretches its
    // rendered bitmap instead of reflowing it. So the Box is now
    // sized to the LIVE rect (below) and the host view re-lays out
    // at the finger's size: the content reflows instead of
    // squashing. The provider is still only notified on span commit
    // / release (onWidgetResize), so no per-frame IPC. The live
    // rect and the span rect agree when liveRect is null.
    val (xPx, yPx, wPx, hPx) = if (item.col >= 0) {
        // Snap-placed: the cell rect (span in cells).
        val x = item.col * cellW
        val y = item.row * cellH
        val w = cellW * item.spanCols
        val h = cellH * item.spanRows
        listOf(x, y, w, h)
    } else {
        // Free-placed: the fractions point at the icon's centre, and
        // the span still sizes the item (a 2x2 widget stays 2x2).
        val w = cellW * item.spanCols
        val h = cellH * item.spanRows
        val x = item.x * canvasSize.width - w / 2
        val y = item.y * canvasSize.height - h / 2
        listOf(x, y, w, h)
    }
    // P5.18 (item 1a): the live rect as the Box's size + offset —
    // the Box sits at the live rect (offset below, size below), so
    // the host view re-lays out at the finger's size instead of
    // being scaled to it. Identity when liveRect is null.
    val liveOffsetX = if (liveRect != null) liveRect.left - xPx else 0f
    val liveOffsetY = if (liveRect != null) liveRect.top - yPx else 0f
    val liveW = if (liveRect != null) liveRect.width else wPx
    val liveH = if (liveRect != null) liveRect.height else hPx
    val density = LocalDensity.current
    // P5.2 (D109): in move mode the canvas items wiggle ±2° anti-phase
    // (the drawer reorder wiggle, D86) so the user can see they can be
    // moved. Folders wiggle too — all are movable in move
    // mode. P5.3 (item 3): the moving item stops wiggling only while
    // it is actually being dragged — on mode entry it wiggles like the
    // rest (the drawer opens reorder mode with nothing lifted).
    // P5.13 (D117, item 10): the moving item does NOT lift any more —
    // the 1.06x scale raised it above the row and read as a second
    // copy; it stays flat, the same size, in the row plane now, with
    // zIndex alone giving it the draw order.
    // P5.12 (item 16): a widget being resized stops
    // wiggling too — wiggle belongs to move mode, not to resizing.
    // P5.17 (item 9, D109 refined — Robert 2026-12-04 20:45 EST):
    // widgets do NOT wiggle at all — only the icons do. A widget
    // rocking ±2.7° in edit mode (the item-3 video's radar) reads as
    // a defect, not as "movable": a widget is a live surface, not an
    // icon, and tilting it tilts its content. Apps and folders still
    // wiggle.
    val wiggle = if (moveMode && item.kind != "widget" && !lifted && !resizing) canvasWiggleAngle(wiggleIndex) else 0f
    Box(
        modifier = Modifier
            .offset {
                IntOffset(
                    (xPx + extraOffset.x + liveOffsetX).roundToInt(),
                    (yPx + extraOffset.y + liveOffsetY).roundToInt(),
                )
            }
            .size(
                width = with(density) { liveW.toDp() },
                height = with(density) { liveH.toDp() },
            )
            // P5.2 (drawer P4.11 §6.1): the moving item draws above the
            // other items during the drag, so the two never merge into
            // one cell mid-drag (the P4.10 ghost frames).
            // P5.13 (D117, item 10): NO lift scale — the dragged icon
            // stays flat, the same size, in the row plane while it
            // follows the finger (the 1.06x scale raised it above the
            // row and read as a second copy). zIndex above still gives
            // it the draw order; the wiggle still stops while dragged.
            .zIndex(if (lifted) 1f else 0f)
            .graphicsLayer {
                rotationZ = wiggle
                // P5.15 (D124): dim the dragged icon while the drop
                // would be refused — the refusal feedback, visible
                // during the drag.
                alpha = if (dimmed) 0.4f else 1f
            },
        contentAlignment = Alignment.Center,
    ) {
        when (item.kind) {
            "app", "shortcut" -> {
                val app = appsById[item.reference]
                if (app == null) {
                    // The app is gone (uninstalled) — a dead icon never
                    // shows; the cell reads as an empty slot with a
                    // remove affordance via the long-press menu. A
                    // shortcut whose record is gone reads the same way
                    // ("Shortcut" — the record id is not a label).
                    CanvasMissingApp(
                        label = if (item.kind == "shortcut") "Shortcut"
                        else item.reference.substringAfter('/'),
                        labelColor = labelColor,
                        fontFamily = fontFamily,
                        moveMode = moveMode || !touchEnabled,
                        onItemMenu = { onItemMenu(item) },
                    )
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        // P5.2 (Option A, drawer P4.11/P4.12): in move
                        // mode the cell installs NO gestures — the old
                        // combinedClickable's non-null onLongClick
                        // consumed every pointer move after ~500 ms and
                        // starved the page drag detector (the P5 dead
                        // hold: the popup re-opened instead of a drag
                        // starting). Taps are no-ops in move mode, so
                        // removing the modifier changes no behaviour;
                        // the page detector becomes the sole detector.
                        // P106 (F32): the tap + long-press here is
                        // canvasItemGestures, not combinedClickable —
                        // its long-press cancels the moment the finger
                        // moves beyond touch slop, so a page swipe
                        // never opens the popup.
                        modifier = Modifier.then(
                            if (moveMode || !touchEnabled) Modifier
                            else Modifier.canvasItemGestures(
                                onTap = { onLaunchApp(app) },
                                onLongPress = { onItemMenu(item) },
                            ),
                        ),
                    ) {
                        if (app.icon != null) {
                            // P5.19 (D44): the badge sits on the
                            // icon's top-end corner, in Otto's
                            // frosted language — never red. P5.22
                            // (item 2): it STRADDLES the corner now,
                            // half out, half in (see the offset).
                            Box {
                                Image(
                                    bitmap = app.icon,
                                    contentDescription = app.label,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.size(iconSizeDp.dp),
                                )
                                if (badgesOn) {
                                    BadgeDot(
                                        count = badgeCountFor(badgeCounts, item.reference),
                                        isDark = isDark,
                                        // P5.22 (item 2): straddle the icon's
                                        // top-right corner — half out, half in.
                                        modifier = Modifier.align(Alignment.TopEnd)
                                            .offset(x = 9.dp, y = -9.dp),
                                    )
                                }
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(iconSizeDp.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(labelColor.copy(alpha = 0.15f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = app.label.firstOrNull()?.toString() ?: "?",
                                    color = labelColor,
                                    fontSize = 20.sp,
                                    fontFamily = fontFamily,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                        if (showLabels) {
                            AppLabelText(
                                text = app.label,
                                color = labelColor,
                                fontFamily = fontFamily,
                                fontSize = 12.sp,
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            )
                        }
                    }
                }
            }
            "folder" -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    // P5.2 (Option A — same as the app cell above):
                    // no cell gestures in move mode.
                    modifier = Modifier.then(
                        if (moveMode || !touchEnabled) Modifier
                        else Modifier.canvasItemGestures(
                            onTap = { onOpenFolder(item) },
                            onLongPress = { onItemMenu(item) },
                        ),
                    ),
                ) {
                    // P5.19 (D44): a canvas folder's badge is the sum
                    // of its members' counts, on the tile's top-end.
                    Box {
                        CanvasFolderTile(
                            item = item,
                            appsById = appsById,
                            hazeState = hazeState,
                            isDark = isDark,
                            iconSizeDp = iconSizeDp,
                            labelColor = labelColor,
                        )
                        if (badgesOn) {
                            BadgeDot(
                                count = badgeCountForFolder(badgeCounts, item.apps),
                                isDark = isDark,
                                // P5.22 (item 2): straddle the tile's
                                // top-right corner — half out, half in.
                                modifier = Modifier.align(Alignment.TopEnd)
                                    .offset(x = 9.dp, y = -9.dp),
                            )
                        }
                    }
                    if (showLabels) {
                        AppLabelText(
                            text = item.name,
                            color = labelColor,
                            fontFamily = fontFamily,
                            fontSize = 12.sp,
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
                    }
                }
            }
            "widget" -> {
                val widgetId = item.reference.toIntOrNull()
                val info = widgetId?.let { widgetManager.getAppWidgetInfo(it) }
                if (widgetId == null || info == null) {
                    // Provider gone (or never bound) — a placeholder
                    // with the menu, never a crash or a blank hole.
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(4.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(labelColor.copy(alpha = 0.12f))
                            // P5.2 (Option A — same as the app/folder
                            // cells): no cell gestures in move mode.
                            .then(
                                if (moveMode || !touchEnabled) Modifier
                                else Modifier.canvasItemGestures(
                                    onTap = { onWidgetPlaceholderTap?.invoke(item) },
                                    onLongPress = { onItemMenu(item) },
                                ),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Widget unavailable",
                            color = labelColor,
                            fontSize = 12.sp,
                            fontFamily = fontFamily,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                } else {
                    // P5.3 (item 5): the widget lives in a View-level
                    // long-press frame — the wrapper intercepts the
                    // long-press and swallows the rest of the gesture,
                    // so the widget never sees the UP and never
                    // launches. (P5.2's Compose-side detector could
                    // not do that: Compose consume() never reaches
                    // the View hierarchy, so the widget's RemoteViews
                    // still got ACTION_UP → click → the app launched
                    // with the popup already open. Audit §0.5.)
                    AndroidView(
                        factory = { ctx ->
                            WidgetLongPressFrame(ctx).apply {
                                val hostView = widgetHost.createView(ctx, widgetId, info)
                                // P5.12 (D113): the clip goes on the
                                // actual host view too, from creation
                                // — it is the View that draws the
                                // RemoteViews, and the frame-only clip
                                // never cut its corners.
                                applyWidgetClip(hostView, item.roundedCorners)
                                // P5.13 (D113, item 13): re-assert the
                                // clip on every layout — the outline is
                                // computed from the view's size, and the
                                // factory (and the update block below)
                                // can both run before the view is laid
                                // out (size 0 → an empty outline that
                                // is never recomputed until something
                                // invalidates it). On layout the size
                                // is real, so the clip lands on the
                                // host view and on its content root
                                // (the RemoteViews view that actually
                                // draws the radar image — the one level
                                // P5.11/P5.12 never clipped). The
                                // listener reads the live toggle from
                                // the frame, so a toggle change is
                                // honoured without reinstalling it.
                                val frame = this
                                val clipListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                                    applyWidgetClip(hostView, frame.roundedCorners)
                                    (hostView as? ViewGroup)?.getChildAt(0)?.let {
                                        applyWidgetClip(it, frame.roundedCorners)
                                    }
                                }
                                layoutClipListener = clipListener
                                hostView.addOnLayoutChangeListener(clipListener)
                                // P5.12 (D118): register the host view
                                // so the overview can snapshot it for
                                // the real miniature.
                                widgetHostViews[item.id] = hostView
                                addView(
                                    hostView,
                                    FrameLayout.LayoutParams(
                                        FrameLayout.LayoutParams.MATCH_PARENT,
                                        FrameLayout.LayoutParams.MATCH_PARENT,
                                    ),
                                )
                                onWidgetLongPress = { onItemMenu(item) }
                            }
                        },
                        // P5.3: the wrapper's detection is gated off in
                        // move mode — the page drag detector owns the
                        // touch then (the P5.2 Compose detector was
                        // gated the same way).
                        update = { view ->
                            (view as? WidgetLongPressFrame)?.let {
                                it.longPressEnabled = !moveMode && touchEnabled
                                // P5.19 (D121 toggle fix, audit §0):
                                // the long-press callback is refreshed
                                // here, from the LIVE item — the
                                // factory (above) runs once and its
                                // captured item goes stale, so the menu
                                // opened with the flag as of host-view
                                // creation (ON forever when the view
                                // was created with it ON). The update
                                // runs on every recomposition, so the
                                // menu always opens with the stored
                                // value now.
                                it.onWidgetLongPress = { onItemMenu(item) }
                                // P5.15 (item 16): in move mode every
                                // widget is inert — a tap on a widget
                                // body must never reach the host view
                                // and open its app while editing.
                                it.inputBlocked = moveMode || !touchEnabled
                                // P5.13 (D113, item 13): the live
                                // toggle for the layout listener.
                                it.roundedCorners = item.roundedCorners
                                // P5.11 (D113): the P5.10 Compose
                                // Modifier.clip on the AndroidView
                                // wrapper does NOT clip an embedded
                                // Android View's drawing (a known
                                // interop limitation) — that is why
                                // the toggle changed nothing. The clip
                                // has to live on the View itself:
                                // clipToOutline + a rounded 12dp
                                // ViewOutlineProvider, applied here so
                                // it follows the toggle on
                                // recomposition. The touch rect stays
                                // full-size (clipToOutline clips
                                // drawing only).
                                // P5.12 (D113): on the host view as
                                // well as the frame (the host view is
                                // the frame's only child), re-applied
                                // on every recomposition so it follows
                                // the toggle and survives the view
                                // being recreated — with
                                // invalidateOutline() so the outline
                                // is recomputed from the real size.
                                applyWidgetClip(it, item.roundedCorners)
                                (it.getChildAt(0))?.let { host ->
                                    applyWidgetClip(host, item.roundedCorners)
                                    // P5.13 (D113, item 13): the
                                    // RemoteViews root — the host
                                    // view's child, the view that
                                    // actually draws the widget's
                                    // content — gets the clip too.
                                    // The host-view clip alone never
                                    // cut this widget's corners.
                                    (host as? ViewGroup)?.getChildAt(0)?.let { root ->
                                        applyWidgetClip(root, item.roundedCorners)
                                    }
                                }
                            }
                        },
                        // P5.12 (D118): unregister the host view when
                        // the AndroidView leaves composition, so the
                        // overview never snapshots a dead view.
                        // P5.13 (D113): remove the layout listener
                        // too, so it never fires on a dead view.
                        onRelease = { view ->
                            (view as? WidgetLongPressFrame)?.let { frame ->
                                (frame.getChildAt(0) as? View)?.let { host ->
                                    frame.layoutClipListener?.let {
                                        host.removeOnLayoutChangeListener(it)
                                    }
                                }
                                frame.layoutClipListener = null
                            }
                            widgetHostViews.remove(item.id)
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(4.dp),
                    )
                }
            }
        }
    }
}

/** P5.11 (D113): a 12dp rounded-rect outline for widget clipping. */
private val roundedWidgetOutlineProvider = object : ViewOutlineProvider() {
    override fun getOutline(view: View, outline: Outline) {
        outline.setRoundRect(
            0,
            0,
            view.width,
            view.height,
            12f * view.resources.displayMetrics.density,
        )
    }
}

/**
 * P5.12 (D113): apply (or clear) the rounded 12dp clip on a widget
 * View — clipToOutline + the outline provider, then invalidateOutline
 * so the outline is recomputed from the view's CURRENT size. The
 * P5.11 fix put the clip only on the wrapper frame and never
 * invalidated the outline: the outline could be computed before the
 * view was laid out (a 0-size rect) and never recomputed, and the
 * host view — the View that actually draws the RemoteViews — was
 * never clipped at all, so the radar widget stayed square with the
 * toggle on. The clip goes on BOTH the frame and the host view now,
 * and invalidateOutline() after setting the provider makes the
 * outline follow the real size.
 */
private fun applyWidgetClip(view: View, rounded: Boolean) {
    if (rounded) {
        view.clipToOutline = true
        view.outlineProvider = roundedWidgetOutlineProvider
    } else {
        view.clipToOutline = false
        view.outlineProvider = null
    }
    view.invalidateOutline()
}

/**
 * P5.3 (item 5): a View-level long-press frame for canvas widgets.
 * The widget's host view is a real Android View, so a Compose-side
 * detector cannot stop its clicks — Compose consume() never reaches
 * the View hierarchy, and the widget's RemoteViews still get
 * ACTION_UP → click → the app launches with the popup already open
 * (audit §0.5, confirmed on device). This wrapper intercepts the
 * long-press at the View level: on the long-press timeout it fires
 * [onWidgetLongPress] and then intercepts every further event until
 * the finger lifts, so the host view never sees the UP (the framework
 * sends it ACTION_CANCEL instead) and cannot launch. A move past the
 * touch slop cancels the pending long-press, so scrolling widgets and
 * normal taps are untouched. Gated off in move mode ([longPressEnabled]
 * = false) — the page drag detector owns the touch then. The wrapper
 * is the single source of widget long-press: the host view carries no
 * OnLongClickListener of its own, so the menu can never fire twice.
 * P5.19 (D131): internal (was private) — the clock-replacement
 * widget reuses this frame for its long-press menu too.
 */
internal class WidgetLongPressFrame(context: Context) : FrameLayout(context) {
    var longPressEnabled: Boolean = true
    var onWidgetLongPress: (() -> Unit)? = null
    // P5.13 (D113, item 13): the live rounded-corners toggle, read by
    // the host view's layout listener (below) so a toggle change is
    // honoured without reinstalling the listener. And the listener
    // itself, so onRelease can remove it.
    var roundedCorners: Boolean = false
    var layoutClipListener: View.OnLayoutChangeListener? = null
    // P5.15 (item 16): while in move mode the widget is INERT — a
    // tap on the widget body must never reach the host view and open
    // its app (the P5.14 video: the Radar app opened mid-resize,
    // because a tap that never passes the drag slop is never consumed
    // by the page detector and falls through to the widget).
    // P5.16 (item 16, audit §2b): the P5.15 way of making it inert
    // — onInterceptTouchEvent returning true — STARVED the resize:
    // intercepting claims the gesture, then onTouchEvent returning
    // false drops the moves, so the Compose detector never sees
    // them (the live rect sat frozen for 14 s in the P5.15 video).
    // The inertness now lives in dispatchTouchEvent: while blocked
    // it returns false before any child is offered the touch, so
    // the widget never sees it AND the frame never becomes the
    // gesture target — the touch bubbles up to the Compose detector
    // (the P5.12 lesson). No child state is mutated, so a
    // RemoteViews update cannot undo it.
    var inputBlocked: Boolean = false
    private var downX = 0f
    private var downY = 0f
    private var longPressFired = false
    private val longPressRunnable = Runnable {
        // P5.12 (item 14 extra (ii)): re-check the gate when the
        // timeout fires — a runnable posted just before move mode
        // opened must not fire after it (the gate is only checked
        // in onInterceptTouchEvent, so a pending runnable could
        // otherwise open the menu mid-drag).
        if (!longPressEnabled) return@Runnable
        longPressFired = true
        onWidgetLongPress?.invoke()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // P5.16 (item 16, audit §2b): while the widget is inert,
        // decline the touch at dispatch — no child (the host view,
        // the RemoteViews) is ever offered it, so no tap can open
        // the app, and the frame never becomes the gesture target,
        // so the touch bubbles up to the Compose page detector.
        if (inputBlocked) return false
        return super.dispatchTouchEvent(ev)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!longPressEnabled) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                longPressFired = false
                postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong() + WIDGET_LONG_PRESS_EXTRA_MS)
            }
            MotionEvent.ACTION_MOVE -> {
                val slop = ViewConfiguration.get(context).scaledTouchSlop
                if (abs(ev.x - downX) > slop || abs(ev.y - downY) > slop) {
                    removeCallbacks(longPressRunnable)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
            }
        }
        // Once the long-press has fired, intercept everything until
        // the finger lifts, so the widget never sees the UP.
        return longPressFired
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        // P5.16 (item 16, audit §2b): belt-and-braces — dispatch
        // already returns false while blocked, so this is not
        // reached then; never consume while inert, so the touch
        // bubbles up to the Compose page detector (a resize-handle
        // down and a widget grab both live there).
        if (inputBlocked) return false
        if (ev.actionMasked == MotionEvent.ACTION_UP ||
            ev.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
            longPressFired = false
        }
        // P5.12 (item 16 — the resize root cause): in move mode the
        // long-press is gated off, so the page drag detector owns the
        // touch then — but this returned true unconditionally, which
        // SWALLOWED every touch on the widget (a resize-handle down,
        // a widget grab) before it could bubble up to the Compose
        // detector, so the handle drag never started and dragging a
        // handle did nothing. Return false in move mode so the touch
        // bubbles up; in normal mode keep returning true (the P5.3
        // swallow: the widget never sees the UP after a long-press).
        if (!longPressEnabled) return false
        return true
    }
}

/**
 * P5.2 (D109): the canvas wiggle — the same shape as the drawer
 * reorder wiggle (`Drawer.kt: wiggleAngle`, D86): ±2° anti-phase by
 * index parity, flipping every 150 ms with animateFloatAsState + a
 * LaunchedEffect loop (InfiniteTransition.animateFloat does not
 * resolve in this tree — the P4.6 lesson).
 */
@Composable
private fun canvasWiggleAngle(index: Int): Float {
    var target by remember(index) { mutableStateOf(if (index % 2 == 0) -2f else 2f) }
    val angle by animateFloatAsState(
        targetValue = target,
        animationSpec = tween(150, easing = LinearEasing),
        label = "canvasWiggleAngle",
    )
    LaunchedEffect(Unit) {
        while (true) {
            delay(150)
            target = -target
        }
    }
    return angle
}

// P107 (F41): the long-press hold is the platform standard + extra, for
// BOTH long-press paths (the Compose cells below and WidgetLongPressFrame
// above). A slow swipe dwells inside touch slop past the standard timeout,
// so the popup fired before any move breached slop (the F41 video: fast
// swipes clean, slow swipes opened the popup). The extra gives a slow swipe
// time to breach slop first; a genuine hold still opens promptly.
// P111 (F50): retuned 200 ms -> 100 ms (total ~500 ms) — the 600 ms hold
// read as a hair too long. Never back to zero: without the extra, F41
// returns outright (a slow swipe inside slop past 400 ms opens the
// popup). Fallback ladder if slow swipes re-fire: 150 ms, then 200 ms.
// Robert's direction, 2026-12-07 08:26 EST.
// P113 (F58): the widget path takes its own extra — widgets are large
// swipe-start surfaces (a page swipe commonly begins on a widget, e.g. the
// map widget spanning most of the canvas), and at the F50 100 ms the popup
// fires on a swipe that dwells >~500 ms inside slop. 200 ms restores the
// pre-F50 widget value — the last known-good, P107's F41-proven value for
// this path. The cell path stays at 100 ms (F50, Robert's "a hair too long"
// was about item popups, never widgets). Never to zero on either path.
private const val LONG_PRESS_EXTRA_MS = 100L
private const val WIDGET_LONG_PRESS_EXTRA_MS = 200L

/**
 * P106 (F32): tap + long-press for a canvas cell (app, folder,
 * widget placeholder, missing app) — the replacement for
 * combinedClickable at the cell sites. It keeps combinedClickable's
 * behaviour (tap on lift, long-press opens the menu, both
 * exposed to accessibility) with ONE
 * difference, and it is the whole point: the pending long-press
 * is cancelled the moment the finger moves beyond touch slop,
 * checked HERE, explicitly — the foundation long-press
 * (the foundation detector combinedClickable uses internally)
 * it fires at the timeout whenever no other detector has
 * consumed the move yet, so a page swipe whose drag starts late
 * still opened the popup. P107 (F36): this detector claims the
 * down now (the way combinedClickable did in 1.1.0) — the
 * canvas-root detectTapGestures (the empty-canvas long-press,
 * an ancestor of every cell) claimed it first and cancelled the
 * gesture before the timeout could elapse. P108 (F43): the
 * detector judges the gesture from first-seen events — the
 * first-down wait and the in-loop wait both run on the Initial
 * pass, before any ancestor's consumption can reach the cell —
 * and the consumption break is gone: only lift and slop breach
 * cancel a pending long-press now. It still never consumes the
 * MOVES: the pager takes the swipe and the move-drag detectors
 * take a drag exactly as before (D123/D126, F18, D90 untouched).
 * A genuine hold — finger still within slop for the full timeout
 * (standard + 200 ms, F41) — opens the popup exactly as
 * before, same slop.
 */
@Composable
private fun Modifier.canvasItemGestures(
    onTap: () -> Unit,
    onLongPress: () -> Unit,
): Modifier {
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    // P110 (F47): NO indication on the cell. The default
    // bounded ripple's pressed overlay stayed on for the whole
    // ~500 ms hold and read as a shaded box behind/on the icon.
    // The popup itself is the long-press feedback; a tap's
    // feedback is the app launching at once. Every other tap
    // surface in the app already uses indication = null.
    return this
        .semantics(mergeDescendants = false) {
            onClick { currentOnTap(); true }
            onLongClick { currentOnLongPress(); true }
        }
        .pointerInput(Unit) {
            awaitEachGesture {
                // P108 (F43): the first-down wait runs on the
                // Initial pass. awaitFirstDownOnPass does NOT exist
                // in Compose 1.7.5 (CI proved it: Unresolved
                // reference at Canvas.kt:3407), so the first down
                // is awaited explicitly on the Initial pass — the
                // cell sees the down before any ancestor's
                // consumption can reach it, exactly like the View
                // frame that judges raw MotionEvents. The down is
                // the first pressed change: changedToDown() does
                // NOT exist in 1.7.5 either (CI proved it on push
                // 2), and only `pressed` is used here — it is
                // already used at :734/:3446/:3451 in this file.
                // The block starts on the down, so the first event
                // always carries it; the loop is pure defense.
                var firstEvent = awaitPointerEvent(PointerEventPass.Initial)
                while (!firstEvent.changes.any { it.pressed }) {
                    firstEvent = awaitPointerEvent(PointerEventPass.Initial)
                }
                val down = firstEvent.changes.first { it.pressed }
                // P107 (F36): claim the down, the way combinedClickable did in 1.1.0.
                // Consuming the down does NOT break swipes: the pager tolerates
                // consumed downs (1.1.0 proved it — combinedClickable consumed the
                // down and page swipes starting on icons worked), and this detector
                // still never consumes MOVES, so the pager takes the swipe and the
                // move-drag detectors take a drag exactly as before.
                down.consume()
                val downPos = down.position
                val slop = viewConfiguration.touchSlop
                // Race the long-press timeout against lift and
                // slop breach. The outcome rides in a var:
                // withTimeout throws on timeout, so a null result
                // could not tell a timeout from a lift.
                var outcome = CellGestureOutcome.CANCELLED
                try {
                    withTimeout(viewConfiguration.longPressTimeoutMillis + LONG_PRESS_EXTRA_MS) {
                        while (true) {
                            // P108 (F43): await on the Initial pass —
                            // the cell judges the gesture from
                            // first-seen events, before any ancestor's
                            // consumption can reach it.
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: continue
                            // P107 (F36): the first Initial-pass event re-delivers the down itself —
                            // skip it, do not treat it as a cancellation. (It is consumed now by
                            // the claim above; either way a repeated DOWN is not a cancelled
                            // gesture — only lift or a slop breach is.) A stationary repeat is
                            // skipped the same way, harmlessly; an UP (pressed == false) never
                            // takes this branch.
                            // (positionChanged() does not exist in Compose 1.7.5 — compare positions directly.)
                            if (change.position == change.previousPosition && change.pressed) continue
                            if (change.changedToUp()) {
                                outcome = CellGestureOutcome.TAP
                                break
                            }
                            if (!change.pressed) {
                                outcome = CellGestureOutcome.CANCELLED
                                break
                            }
                            // F32: the swipe cancels the pending
                            // long-press here, on slop breach —
                            // not via consumption.
                            if ((change.position - downPos).getDistance() > slop) {
                                outcome = CellGestureOutcome.CANCELLED
                                break
                            }
                        }
                    }
                } catch (_: PointerEventTimeoutCancellationException) {
                    // Still down, still within slop, timeout
                    // elapsed: a genuine hold.
                    // P109 (F46): the scope's withTimeout throws
                    // PointerEventTimeoutCancellationException, NOT
                    // kotlinx TimeoutCancellationException — the
                    // old catch never matched, so the timeout
                    // escaped to awaitEachGesture's cancellation
                    // handler and the gesture died silently (no
                    // popup, no tap on lift). The foundation's own
                    // detectTapGestures catches this exact type.
                    outcome = CellGestureOutcome.LONG_PRESS
                }
                when (outcome) {
                    CellGestureOutcome.TAP -> {
                        currentOnTap()
                    }
                    CellGestureOutcome.LONG_PRESS -> {
                        currentOnLongPress()
                    }
                    CellGestureOutcome.CANCELLED -> {
                        // P110 (F47): nothing to do — no indication
                        // to cancel any more.
                    }
                }
            }
        }
}

private enum class CellGestureOutcome { TAP, LONG_PRESS, CANCELLED }

/** A canvas app whose package is gone: a letter tile, removable via the menu. */
@Composable
private fun CanvasMissingApp(
    label: String,
    labelColor: Color,
    fontFamily: FontFamily,
    moveMode: Boolean,
    onItemMenu: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        // P5.2 (Option A — same as the app/folder cells): no
        // cell gestures in move mode.
        modifier = Modifier.then(
            if (moveMode) Modifier
            else Modifier.canvasItemGestures(
                onTap = {},
                onLongPress = onItemMenu,
            ),
        ),
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(labelColor.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label.firstOrNull()?.toString() ?: "?",
                color = labelColor,
                fontSize = 20.sp,
                fontFamily = fontFamily,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/**
 * A canvas folder tile (D45/D74/D75): the drawer's FolderTile,
 * exactly — the same matte frosted-glass kit (clip, frost with the
 * tile fill, 1dp border, 12dp corners) and the same weight-based
 * preview (one member centred at 0.6x, two or more side by side,
 * empty → the Folder glyph). P5.3 (item 10): the old tile used
 * fixed-size minis in a rigid 2x2, so member bitmaps with padding
 * rendered unequal (the W ~50px, the green circle ~30px) and two
 * apps read as one big icon with a tiny badge.
 */
@Composable
private fun CanvasFolderTile(
    item: CanvasItemData,
    appsById: Map<String, DrawerApp>,
    hazeState: HazeState,
    isDark: Boolean,
    iconSizeDp: Int,
    labelColor: Color,
) {
    val memberIcons = item.apps.mapNotNull { appsById[it]?.icon }.take(4)
    Box(
        modifier = Modifier
            .size(iconSizeDp.dp)
            .clip(RoundedCornerShape(12.dp))
            .frost(hazeState, LocalOttoKit.current.tileFill)
            .border(
                width = 1.dp,
                color = if (isDark) Frost.DarkBorder else Frost.LightBorder,
                shape = RoundedCornerShape(12.dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        when {
            memberIcons.size == 1 -> {
                Image(
                    bitmap = memberIcons[0],
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(iconSizeDp.dp * 0.6f),
                )
            }
            memberIcons.isNotEmpty() -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(6.dp),
                ) {
                    Row(modifier = Modifier.weight(1f)) {
                        Image(
                            bitmap = memberIcons[0],
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                        if (memberIcons.size > 1) {
                            Spacer(modifier = Modifier.width(2.dp))
                            Image(
                                bitmap = memberIcons[1],
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                            )
                        }
                    }
                    if (memberIcons.size > 2) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Row(modifier = Modifier.weight(1f)) {
                            Image(
                                bitmap = memberIcons[2],
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                            )
                            if (memberIcons.size > 3) {
                                Spacer(modifier = Modifier.width(2.dp))
                                Image(
                                    bitmap = memberIcons[3],
                                    contentDescription = null,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                )
                            } else {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
            else -> {
                Icon(
                    imageVector = Icons.Filled.Folder,
                    contentDescription = null,
                    tint = labelColor,
                    modifier = Modifier.size(iconSizeDp.dp * 0.6f),
                )
            }
        }
    }
}

/** One row in a canvas sheet: a tappable label row, like the pickers' rows. */
@Composable
private fun CanvasSheetRow(
    label: String,
    textColor: Color,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = if (enabled) textColor else textColor.copy(alpha = 0.4f),
            fontSize = 16.sp,
        )
    }
}

/**
 * A canvas folder's contents (D45): the member apps as a grid — tap
 * launches, Remove takes the app back out onto the canvas at the
 * first free cell. Deleting the folder itself (from the item menu's
 * Remove) returns every member the same way.
 */
@Composable
fun CanvasFolderSheet(
    folder: CanvasItemData,
    appsById: Map<String, DrawerApp>,
    hazeState: HazeState,
    isDark: Boolean,
    screenHeight: Dp,
    fontFamily: FontFamily,
    onLaunchApp: (DrawerApp) -> Unit,
    onRemoveApp: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val textColor = sheetTextColor(isDark)
    val mutedColor = sheetMutedColor(isDark)
    // P5.10 (card audit #2): full-bleed, like the home menu and the
    // assignment pickers (D99).
    FrostedSheet(
        hazeState = hazeState,
        isDark = isDark,
        screenHeight = screenHeight,
        onDismiss = onDismiss,
        fullBleed = true,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
        ) {
            Text(
                text = folder.name,
                color = textColor,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                text = "Tap an app to open it.",
                fontSize = 13.sp,
                color = mutedColor,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
            val members = folder.apps.mapNotNull { appsById[it] }
            if (members.isEmpty()) {
                Text(
                    text = "This folder is empty.",
                    color = textColor,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    gridItems(members, key = { it.id }) { app ->
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .clickable { onLaunchApp(app) }
                                .padding(8.dp),
                        ) {
                            if (app.icon != null) {
                                Image(
                                    bitmap = app.icon,
                                    contentDescription = app.label,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.size(48.dp),
                                )
                            }
                            Text(
                                text = app.label,
                                color = textColor,
                                fontSize = 12.sp,
                                fontFamily = fontFamily,
                                maxLines = 1,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                            Text(
                                text = "Remove",
                                color = mutedColor,
                                fontSize = 11.sp,
                                modifier = Modifier
                                    .clickable { onRemoveApp(app.id) }
                                    .padding(top = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * P5.12 (D118): snapshot every registered widget host view into a
 * bitmap — the overview miniature's real content. A host view is a
 * real Android View, so View.draw() renders its RemoteViews (the
 * radar image, the Inbox rows, the calendar rows) exactly as they
 * look on the canvas, at full size; the thumbnail scales the bitmap
 * down. Call on the UI thread (a LaunchedEffect when the overview
 * opens); a view that is not laid out yet, or whose draw fails,
 * is skipped and the thumbnail falls back to the polished slab for
 * that widget. The map is keyed by canvas item id (the same key
 * the thumbnail looks the snapshot up by).
 */
/**
 * P5.15 (resize outline): does this widget round its own corners?
 * Draws the host view once to a bitmap and samples the four corner
 * pixels, 2dp diagonally in from each corner — just inside the
 * corner, so even a small rounding reads as transparent, and opaque
 * on a square widget. All four transparent (alpha < 128, so
 * anti-aliasing does not fool it) means self-rounded. Any failure
 * (0-size, draw throws) is false — the fallback is D121-only.
 * One-off per moved widget, not per frame.
 * P5.18 (item 4, D118): the sample inset was 6dp, which only
 * detects corner radii over ~20dp — for an arc of radius r centred
 * at (r, r), the point (d, d) is outside (transparent) only when
 * 2(r−d)² > r², i.e. r > ~3.41·d, so at d = 6dp only r > ~20.5dp
 * reads as rounded. Normally-rounded widgets (Inbox, Calendar,
 * radius ~8–16dp) read as square, so their overview miniatures
 * came out sharp. At 2dp the threshold is r > ~7dp, which covers
 * them. The 12dp case the 6dp inset was written for still reads
 * transparent.
 * P5.17 (item 8, D118 refined): internal, not private — the overview
 * capture in HomeScreen.kt uses the same detection for the
 * miniatures (see widgetRounded).
 * P5.27 (D118, part 2): a 3x3 patch per corner, minimum alpha — a
 * single anti-aliased pixel can no longer flip the result.
 */
internal fun detectWidgetSelfRounded(view: View): Boolean {
    val w = view.width
    val h = view.height
    if (w <= 0 || h <= 0) return false
    val density = view.resources.displayMetrics.density
    val inset = (2f * density).toInt().coerceAtLeast(1)
    if (w <= 2 * inset || h <= 2 * inset) return false
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    return try {
        view.draw(AndroidCanvas(bitmap))
        // P5.27 (D118, part 2): sample a 3x3 patch per corner and
        // take the MINIMUM alpha — a single anti-aliased pixel can
        // no longer flip the whole result to square.
        val corners = listOf(
            inset to inset,
            w - 1 - inset to inset,
            inset to h - 1 - inset,
            w - 1 - inset to h - 1 - inset,
        )
        corners.all { (cx, cy) ->
            var minAlpha = 255
            for (dy in -1..1) {
                for (dx in -1..1) {
                    minAlpha = minOf(minAlpha, android.graphics.Color.alpha(bitmap.getPixel(cx + dx, cy + dy)))
                }
            }
            minAlpha < 128
        }
    } catch (e: Exception) {
        Log.w("Otto", "self-rounded detect failed", e)
        false
    } finally {
        bitmap.recycle()
    }
}

/**
 * P5.17 (item 2, content-bounds outline): the visible content
 * bounds of a widget's host view, as insets from the host view's
 * edges — the returned Rect's left/top/right/bottom are the four
 * gaps (in view px), not a rectangle. Draws the host view once to
 * a bitmap (the same one-off pattern as detectWidgetSelfRounded)
 * and scans for the bounding box of pixels with alpha > 16 — the
 * RemoteViews content is opaque, the host background is
 * transparent, so the bbox is the picture the user sees. Null
 * when the content fills the host view (every inset <= 2 px — the
 * outline is the span rect then, as before), when nothing is
 * visible, or when the draw fails. The caller applies the insets
 * to the CURRENT span rect at composition time, so the outline
 * follows the span through a resize without re-measuring per
 * frame. The insets are stable across span changes only to the
 * extent the content's margins are — a re-measure after a span
 * save corrects any drift.
 */
private fun detectWidgetContentInsets(view: View): Rect? {
    val w = view.width
    val h = view.height
    if (w <= 0 || h <= 0) return null
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    try {
        view.draw(AndroidCanvas(bitmap))
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                if (android.graphics.Color.alpha(pixels[row + x]) > 16) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < 0) return null // nothing visible
        val left = minX.toFloat()
        val top = minY.toFloat()
        val right = (w - 1 - maxX).toFloat()
        val bottom = (h - 1 - maxY).toFloat()
        // Content fills the host view (within 2 px on every side) —
        // no insets to apply; the outline is the span rect.
        if (left <= 2f && top <= 2f && right <= 2f && bottom <= 2f) return null
        return Rect(left, top, right, bottom)
    } catch (e: Exception) {
        Log.w("Otto", "content-bounds detect failed", e)
        return null
    } finally {
        bitmap.recycle()
    }
}

/**
 * P5.13 (D118, item 6): the P5.12 capture silently dropped every
 * failure (runCatching swallowed the draw error, a 0-size view was
 * skipped without a word) — so the overview showed slabs and nothing
 * said why. A failure is now logged (tag OttoOverview, with the item
 * id and the cause) so the next device run can say which level failed,
 * and [onlyIds] lets the caller retry just the widgets the first pass
 * missed.
 * P5.15 (D118, item 6): the P5.13 single 120 ms retry did not
 * recover the radar or the calendar — their content draws
 * asynchronously / via hardware layers, so a draw can succeed
 * while capturing a placeholder (a solid background, or nothing
 * yet). Two changes: (a) a 0-size view is measured and laid out
 * at its parent frame's size instead of being skipped silently;
 * (b) a capture that is BLANK — every sampled pixel transparent,
 * or at most 2 distinct colours across an 8x8 grid — is treated
 * as missing (not added to the map), so the caller's retry loop
 * re-captures it instead of caching a placeholder as the real
 * miniature. A widget with real content (radar map, calendar
 * rows, inbox rows, any text) has far more than 2 distinct colours
 * in practice — anti-aliasing alone produces them — so a 2-colour
 * capture is a placeholder, not a real widget. A genuinely uniform
 * widget stays a slab (its name still shows), which is the old
 * fallback, not a regression.
 */
fun snapshotWidgetViews(
    hostViews: Map<String, View>,
    onlyIds: Set<String>? = null,
    // P5.27 (D118, part 4): the ids whose snapshots bake in the
    // live 12dp rounding — the caller passes the toggle-or-detected
    // rounded set, so a rounded widget's captured content carries
    // its radius even if the miniature clip is ever bypassed.
    roundedIds: Set<String> = emptySet(),
): Map<String, ImageBitmap> {
    val out = mutableMapOf<String, ImageBitmap>()
    for ((id, view) in hostViews) {
        if (onlyIds != null && id !in onlyIds) continue
        var w = view.width
        var h = view.height
        if (w <= 0 || h <= 0) {
            // P5.15 (D118): measure + lay out at the parent frame's
            // size instead of skipping silently — a host view can be
            // 0-size when the overview opens before the canvas laid
            // it out. If the parent has no size either, skip + log.
            val parent = view.parent as? View
            val pw = parent?.width ?: 0
            val ph = parent?.height ?: 0
            if (pw > 0 && ph > 0) {
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(pw, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(ph, View.MeasureSpec.EXACTLY),
                )
                view.layout(0, 0, pw, ph)
                w = view.width
                h = view.height
                Log.w("OttoOverview", "snapshot measured+laid out $id at ${w}x${h} (was 0-size)")
            }
            if (w <= 0 || h <= 0) {
                Log.w("OttoOverview", "snapshot skipped for $id: size ${w}x${h} (parent ${pw}x${ph})")
                continue
            }
        }
        runCatching {
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = AndroidCanvas(bitmap)
            if (id in roundedIds) {
                // P5.27 (D118, part 4): bake the live 12dp rounding
                // into the snapshot — a software-canvas clipPath
                // works, unlike the RenderNode outline clip that
                // view.draw() cannot reproduce. Square widgets
                // (D121 OFF) skip the clip entirely and stay sharp.
                val radius = 12f * view.resources.displayMetrics.density
                canvas.clipPath(
                    android.graphics.Path().apply {
                        addRoundRect(
                            android.graphics.RectF(0f, 0f, w.toFloat(), h.toFloat()),
                            radius,
                            radius,
                            android.graphics.Path.Direction.CW,
                        )
                    },
                )
            }
            view.draw(canvas)
            // P5.15 (D118): blank detection — sample an 8x8 grid
            // across the bitmap; a capture with at most 2 distinct
            // colours is a placeholder (a solid background, or
            // nothing drawn yet), not the widget's content.
            val distinct = HashSet<Int>()
            for (gy in 0 until 8) {
                for (gx in 0 until 8) {
                    distinct.add(bitmap.getPixel(gx * w / 8, gy * h / 8))
                    if (distinct.size > 2) break
                }
                if (distinct.size > 2) break
            }
            if (distinct.size <= 2) {
                Log.w("OttoOverview", "snapshot blank for $id (${distinct.size} colours) — treated as missing")
                bitmap.recycle()
            } else {
                out[id] = bitmap.asImageBitmap()
            }
        }.onFailure { e ->
            Log.w("OttoOverview", "snapshot failed for $id", e)
        }
    }
    return out
}

/**
 * The pinch overview (D61): page thumbnails, widgets, Settings.
 * A thumbnail shows the page's items as small squares at their grid
 * positions; tapping one jumps to that page and closes. Widgets opens
 * the system widget picker; Settings opens Otto Settings.
 * P5.12 (D118): the thumbnails are real miniatures — each widget
 * draws its snapshot bitmap (taken when the overview opens), so the
 * page shows its actual radar image, Inbox rows and calendar rows.
 * A widget with no snapshot falls back to the polished slab.
 */
@Composable
fun CanvasOverviewSheet(
    items: List<CanvasItemData>,
    appsById: Map<String, DrawerApp>,
    widgetLabels: Map<String, String>,
    widgetSnapshots: Map<String, ImageBitmap> = emptyMap(),
    widgetRounded: Map<String, Boolean> = emptyMap(),
    cols: Int,
    rows: Int,
    hazeState: HazeState,
    isDark: Boolean,
    screenHeight: Dp,
    onSelectPage: (Int) -> Unit,
    onAddWidget: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenWallpaper: () -> Unit,
    onDismiss: () -> Unit,
) {
    val textColor = sheetTextColor(isDark)
    val mutedColor = sheetMutedColor(isDark)
    // P5.10 (card audit #6 / item 9): full-bleed, like the home menu
    // and the assignment pickers (D99).
    FrostedSheet(
        hazeState = hazeState,
        isDark = isDark,
        screenHeight = screenHeight,
        onDismiss = onDismiss,
        fullBleed = true,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
        ) {
            Text(
                text = "Overview",
                color = textColor,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                text = "Tap a page to go to it.",
                fontSize = 13.sp,
                color = mutedColor,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
            Row(modifier = Modifier.fillMaxWidth()) {
                for (page in 0..1) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .weight(1f)
                            .clickable { onSelectPage(page) }
                            .padding(8.dp),
                    ) {
                        OverviewThumbnail(
                            pageItems = items.filter { it.page == page },
                            appsById = appsById,
                            widgetLabels = widgetLabels,
                            widgetSnapshots = widgetSnapshots,
                            widgetRounded = widgetRounded,
                            cols = cols,
                            rows = rows,
                            isDark = isDark,
                        )
                        Text(
                            text = if (page == 0) "Home" else "Page 2",
                            color = textColor,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            }
            CanvasSheetRow(label = "Widgets", textColor = textColor, onClick = onAddWidget)
            CanvasSheetRow(label = "Settings", textColor = textColor, onClick = onOpenSettings)
            CanvasSheetRow(label = "Wallpaper", textColor = textColor, onClick = onOpenWallpaper)
        }
    }
}

/** One overview thumbnail: the page's items as a miniature — apps show their real icon, widgets their snapshot. */
@Composable
private fun OverviewThumbnail(
    pageItems: List<CanvasItemData>,
    appsById: Map<String, DrawerApp>,
    widgetLabels: Map<String, String>,
    widgetSnapshots: Map<String, ImageBitmap> = emptyMap(),
    widgetRounded: Map<String, Boolean> = emptyMap(),
    cols: Int,
    rows: Int,
    isDark: Boolean,
) {
    // P5.25 (D98): the thumbnail fill comes from the resolved kit
    // (seed-tinted in Material You, today's constants in Neutral);
    // the border stays the neutral kit constant.
    val fill = LocalOttoKit.current.fill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val textColor = sheetTextColor(isDark)
    val thumbW = 120.dp
    val thumbH = 190.dp
    Box(
        modifier = Modifier
            .size(thumbW, thumbH)
            // P5.16 (D128, Robert 2026-12-04 18:39 EST): the
            // preview cards are rounded at 12dp (was 10dp).
            .clip(RoundedCornerShape(12.dp))
            // P5.11 (item 6): the fill is layered twice so the
            // thumbnail reads as a card, not as the wallpaper
            // showing through a single translucent fill (the Home
            // preview read dark, Page 2 read light — the same fill
            // over different wallpaper).
            .background(fill)
            .background(fill)
            .border(1.dp, border, RoundedCornerShape(12.dp))
            .padding(6.dp),
    ) {
        val contentW = thumbW.value - 12
        val contentH = thumbH.value - 12
        val cellW = contentW / cols
        val cellH = contentH / rows
        for (item in pageItems) {
            // P5.11 (item 6): free-placed items sit by fraction, not
            // by cell — position them from their fractions (the old
            // `continue` dropped every free-placed item from the
            // preview).
            val left = if (item.col >= 0) item.col * cellW
                else item.x * contentW - cellW * item.spanCols / 2
            val top = if (item.row >= 0) item.row * cellH
                else item.y * contentH - cellH * item.spanRows / 2
            val w = cellW * item.spanCols - 2
            val h = cellH * item.spanRows - 2
            if (item.kind == "widget") {
                // P5.12 (D118): a real miniature — the widget's
                // snapshot bitmap (its actual content, taken when the
                // overview opened), scaled into its rect. No snapshot
                // yet (or the draw failed) falls back to the polished
                // slab: a lighter fill with the provider label.
                // P5.17 (item 8, D118 refined — Robert 2026-12-04
                // 20:21 EST): the miniature reproduces the widget's
                // rounded corners — the radar's D121-toggled rounding
                // AND the Inbox/Calendar's own default rounding — not
                // sharp. The snapshot bitmap does not carry the
                // clip-based rounding (the clip lives in the view's
                // RenderNode, not in the bitmap draw), so the
                // miniature applies the clip itself: 6dp when the
                // widget is rounded on the real screen (the real 12dp
                // radius at the miniature's ~1/3 scale is ~4dp, but
                // P5.27: 4dp reads as sharp at thumbnail size, so
                // the radius is 6dp — and the snapshot now bakes in
                // the true 12dp too, see snapshotWidgetViews). 0dp
                // when it is square. The old unconditional 3dp
                // rounded every widget slightly, square ones included.
                // P5.27 (D118, parts 1 + 3): the thumbnail reads the
                // D121 toggle DIRECTLY — the item is in scope, so a
                // stale/empty map can never un-round a toggle-ON
                // widget; the map only carries the self-detection
                // half. And the radius is 6dp, not 4dp (see above).
                val rounded = item.roundedCorners || (widgetRounded[item.id] == true)
                val widgetCorner = if (rounded) 6.dp else 0.dp
                val snapshot = widgetSnapshots[item.id]
                if (snapshot != null) {
                    Image(
                        bitmap = snapshot,
                        contentDescription = widgetLabels[item.id] ?: "Widget",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .offset(x = left.dp, y = top.dp)
                            .size(width = w.dp, height = h.dp)
                            .clip(RoundedCornerShape(widgetCorner)),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .offset(x = left.dp, y = top.dp)
                            .size(width = w.dp, height = h.dp)
                            .clip(RoundedCornerShape(widgetCorner))
                            .background(fill.copy(alpha = 0.85f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = widgetLabels[item.id] ?: "Widget",
                            color = textColor,
                            fontSize = 9.sp,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                }
            } else {
                // An app shows its real icon in its cell (the Home
                // preview was four featureless light blocks).
                val app = appsById[item.reference]
                Box(
                    modifier = Modifier
                        .offset(x = left.dp, y = top.dp)
                        .size(width = w.dp, height = h.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (app?.icon != null) {
                        Image(
                            bitmap = app.icon,
                            contentDescription = app.label,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(minOf(w, h).dp),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(width = (w * 0.7f).dp, height = (h * 0.7f).dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(border.copy(alpha = 0.6f)),
                        )
                    }
                }
            }
        }
    }
}

/**
 * The "Add app" picker (P5, D23 — from the long-press home menu):
 * every drawer app, alphabetical (the list arrives already sorted
 * by the Rust core), with its icon. Picking adds the app to the
 * canvas at the first free cell of the current page. Full-bleed
 * (like the assignment pickers), so the dock hides while it is open.
 */
@Composable
fun CanvasAddAppSheet(
    apps: List<DrawerApp>?,
    hazeState: HazeState,
    isDark: Boolean,
    screenHeight: Dp,
    onPick: (DrawerApp) -> Unit,
    onDismiss: () -> Unit,
) {
    val textColor = sheetTextColor(isDark)
    val mutedColor = sheetMutedColor(isDark)
    FrostedSheet(
        hazeState = hazeState,
        isDark = isDark,
        screenHeight = screenHeight,
        onDismiss = onDismiss,
        fullBleed = true,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
        ) {
            Text(
                text = "Add app",
                color = textColor,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                text = "Pick an app — it lands on the home canvas.",
                fontSize = 13.sp,
                color = mutedColor,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
            if (apps == null) {
                Text(
                    text = "Loading apps…",
                    color = textColor,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                androidx.compose.foundation.lazy.LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    // The grid `items` is imported above, so the list
                    // `items` is fully qualified here.
                    items(apps, key = { it.id }) { app ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPick(app) }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (app.icon != null) {
                                Image(
                                    bitmap = app.icon,
                                    contentDescription = app.label,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.size(32.dp),
                                )
                            } else {
                                Spacer(modifier = Modifier.size(32.dp))
                            }
                            Spacer(modifier = Modifier.width(16.dp))
                            Text(
                                text = app.label,
                                color = textColor,
                                fontSize = 16.sp,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}
