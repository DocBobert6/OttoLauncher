@file:OptIn(ExperimentalHazeApi::class)

package com.otto.launcher

import android.Manifest
import android.app.Activity
import android.app.WallpaperManager
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.otto.core.AppEntry
import com.otto.core.DrawerFolder
import com.otto.core.ottoLetterIndex
import com.otto.core.ottoSortApps
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import java.io.FileInputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * P2 home screen (PLAN.md §5): system wallpaper at full brightness, clock
 * box, right rail, seven-button dock, and the app drawer (P2) opened by
 * the centre grid button. No app grid on home (D2), no Settings screen
 * (P4).
 *
 * [onWallpaperChanged] reports the wallpaper bitmap state to MainActivity
 * (P1.1 fix 2/6): a null bitmap means no static wallpaper could be read
 * (live wallpaper, or on Android 14+ both wallpaper reads throw
 * SecurityException without MANAGE_EXTERNAL_STORAGE — P2.5 fix 3), so
 * the activity lets the system draw the wallpaper behind the UI instead
 * of a black screen. The status-bar icon colour follows the ACTUAL
 * background behind the status bar (P2.5, via WallpaperColors) — see
 * MainActivity.
 *
 * P2.4: the frost kit (dock, rail, clock, drawer) is driven by the system
 * theme (isSystemInDarkTheme) — light mode = light kit, dark mode = dark
 * kit. The P2.2/P2.3 wallpaper-driven selection is REMOVED entirely: it
 * read a remembered wallpaperDark state defaulting to dark, updated only
 * when a bitmap luminance read succeeded, so the panels stayed dark in
 * every mode (Robert's P2.3 device check: stuck in dark mode on theme
 * switch, panels still dark on a light wallpaper). The theme is the only
 * selector now; no luminance check feeds any colour.
 */
@Composable
fun HomeScreen(
    onWallpaperChanged: ((ImageBitmap?) -> Unit)? = null,
    // P5.9 (F7): Home-press requests from MainActivity.onNewIntent —
    // a SharedFlow with no replay (see the go-home effect below).
    goHomeRequests: SharedFlow<Unit>? = null,
    // P115 (D164): pin requests from MainActivity.onNewIntent /
    // onCreate — Chrome's "Add to Home screen" while Otto is the
    // default launcher. A SharedFlow with no replay here would lose
    // a cold-start request; MainActivity's flow replays 1.
    pinRequests: SharedFlow<LauncherApps.PinItemRequest>? = null,
    // P4.1 (D10): MainActivity re-applies the system bars whenever a
    // bar setting changes (nav hidden / status visible) — HomeScreen
    // calls this after the settings state changes, so the toggle takes
    // effect at once instead of on the next resume.
    onSystemBarsChanged: () -> Unit = {},
) {
    // P5.5: home never exits on back
    // This catch-all is registered FIRST in HomeScreen, so it is the
    // lowest-priority handler (Compose runs BackHandler callbacks
    // last-registered-first): it fires only when no later handler is
    // enabled — the feed-page handler, the move-mode handler, the
    // rail-reorder handler, and every drawer / settings / sheet handler
    // all win while open. When it fires it does nothing at all: a back
    // press on plain home is consumed, never finishes the activity.
    // Without it, an unconsumed back falls through to onBackPressed()
    // -> finish(), which is how the feed died after repeated swipes
    // (2026-12-03: wm_finish_activity app-request, then Google's overlay
    // DeadObject flood and a feed that never drew again).
    BackHandler(enabled = true) { }
    val context = LocalContext.current
    val hazeState = remember { HazeState() }
    val (wallpaper, wallpaperLoaded, wallpaperDark, wallpaperVersion) = rememberWallpaperBitmap(context)

    // P4.1: the settings store (D4/D8/D10/D16/D17/D19/D21/D22/D37/D38).
    // The store itself is owned by the Rust core (plan §8 — typed,
    // versioned, persisted JSON, same pattern as the assignment
    // store); HomeScreen holds the loaded state and passes it down,
    // so a Settings change re-composes home at once. OttoTheme (below)
    // reads settings.theme for the colour scheme.
    val settingsStore = remember { SettingsStore(context) }
    var settings by remember { mutableStateOf(settingsStore.all()) }

    // P5.19 (D112 REFINED, app-wide): the theme-level font — one
    // resolved FontFamily for ALL Otto-drawn text (OttoTheme below,
    // and every explicit fontFamilyFor call site). A custom font
    // (imported in Settings) loads from private storage and wins
    // when the choice is CUSTOM; a malformed file falls back to
    // Default. customFontVersion re-resolves after an import or
    // a removal (SettingsScreen's onCustomFontChanged).
    val customFontStore = remember { CustomFontStore(context) }
    var customFontVersion by remember { mutableIntStateOf(0) }
    val appFontFamily = remember(settings.fontChoice, customFontVersion) {
        fontFamilyFor(settings.fontChoice, customFontStore.loadTypeface())
    }

    // P3: the assignment store (D11/D1/D13). The store itself is owned
    // by the Rust core (plan §8 — typed, versioned, persisted JSON).
    val assignmentStore = remember { AssignmentStore(context) }
    // P4 (D28/D31): the icon-pack engine — one shared resolver for every
    // icon surface (drawer, rail, dock), reading the per-app override
    // store (IconOverrideStore — D30) and the per-surface pack slots
    // in the assignment store (Settings pickers). P4.2 wires the UI
    // in: the Settings pack pickers write the slots, and the drawer
    // long-press menu's Change icon writes the overrides.
    val iconOverrideStore = remember { IconOverrideStore(context) }
    val iconResolver = remember { IconPackResolver(context, assignmentStore, iconOverrideStore) }
    // P5.28 (D152): the resolver's default icon shape follows the
    // setting — the assignment runs on every composition, so the
    // resolver always resolves with the current shape; the
    // re-resolution itself is triggered by packVersion
    // (onIconShapeChanged below).
    iconResolver.iconShape = settings.iconShape
    // P5.22 (D145): the label-override store — the user's renames
    // (component id -> custom label). The drawer load re-runs on
    // labelVersion, so a rename re-resolves the list at once.
    val labelStore = remember { LabelOverrideStore(context) }
    var labelVersion by remember { mutableIntStateOf(0) }
    // P4.2 (D43): the hidden-apps store — the set of apps hidden from
    // the drawer (a Rust store, same pattern as the override store).
    // The set filters the DRAWER list only (visible lists below);
    // dock/rail assignments read the full app list, so a hidden app
    // stays assigned there.
    val hiddenAppsStore = remember { HiddenAppsStore(context) }
    var hiddenApps by remember { mutableStateOf(hiddenAppsStore.all()) }
    // P4.3 (D47): the drawer-folders store — the folders the user
    // created in the drawer (a Rust store, same pattern as the
    // hidden-apps store). An app in a folder is out of the main
    // grid (visible lists below); deleting a folder returns its
    // apps to the grid.
    val foldersStore = remember { DrawerFoldersStore(context) }
    var folders by remember { mutableStateOf(foldersStore.all()) }
    // P4.4 (D71 REVISED): the drawer-order store — the user's custom
    // drawer order (a Rust store, same pattern as the folders store).
    // Empty means alphabetical (D5); a stored list is the order the
    // drawer shows, with anything not in it alphabetical at the end.
    val drawerOrderStore = remember { DrawerOrderStore(context) }
    var drawerOrder by remember { mutableStateOf(drawerOrderStore.all()) }
    // P4.5 (D76 REVISED): the drawer pinned-items store — the order
    // ids ("app:..." / "folder:...") the user pinned via the
    // long-press popup. Empty means nothing pinned. The old global
    // "Pin folders to top" toggle is gone; per-item pinning
    // replaces it.
    val drawerPinnedStore = remember { DrawerPinnedStore(context) }
    var drawerPinned by remember { mutableStateOf(drawerPinnedStore.all().toSet()) }
    // P115 (D164): web shortcuts pinned from the browser — the
    // record lives in the Rust-owned shortcut store (WebShortcutStore,
    // same versioned-JSON pattern as the drawer-pinned store), and
    // the tile renders on canvas / drawer / rail like an app tile.
    // The record id is Otto-generated (the key); the shortcut id is
    // a field, because the already-pinned case legitimately creates
    // a second record for the same shortcut id. There is NO
    // launcher-side unpin call in the framework — removal deletes
    // Otto's record + cached icon + override only; Chrome's pinned
    // shortcut stays pinned.
    // P115 push 6 (dex guard): the D164 shortcut state lives in ONE
    // remembered holder (ShortcutUiState, below) so the HomeScreen
    // content lambdas capture one value instead of eight — the
    // OttoTheme content lambda was at 257 registers (> 255) with a
    // separate capture per shortcut value (each costs a parameter
    // slot AND an outgoing slot when forwarded to the nested
    // BoxWithConstraints content lambda). The holder's fields are
    // plain MutableState, so reads/writes behave exactly as before;
    // the pin request is an in-memory Parcelable, not persistable,
    // so if Otto dies before the user chooses, the request is gone.
    val shortcutState = remember { ShortcutUiState(context) }
    // P4.5 (D71 REVISED AGAIN): the in-drawer drag reorder mode
    // (Move from an app's long-press menu starts it) — on or off.
    // The P4.4 reorder sheet is gone; the grid itself is the
    // reorder surface now.
    var drawerReorderMode by remember { mutableStateOf(false) }
    // P5 (D23/D45/D46/D52 canvas half/D56/D57/D61/D65/D66/D72/D73):
    // the home canvas — its store (placements survive reloads), the
    // per-slot icon store, the pager (home + one extra page right
    // of home, D46), and every piece of canvas UI state. The canvas
    // state lives here so the drawer (drag-out), the home menu (Add
    // app / Add widget) and the sheets all write the same list.
    val canvasStore = remember { CanvasStore(context) }
    var canvasItems by remember { mutableStateOf(canvasStore.all()) }
    val slotIconStore = remember { SlotIconStore(context) }
    // P5 (D56): the slot-icon reload trigger — the rail/dock
    // re-resolution effect keys on this, so a slot icon set or
    // clear re-resolves that slot's icon at once.
    var slotIconVersion by remember { mutableIntStateOf(0) }
    // The pager holds the home canvas pages (D46: one extra page, to the
    // right of home) — the page line (D72) stops at the same two pages,
    // and the depth effect (D68) rides on the offset fraction. There is
    // no page loop (D69): pageCount is fixed, the pager clamps.
    //
    // P5.1 (D32): the Google feed page sits to the LEFT of home when
    // the feed is on — pager page 0 is the feed, 1 is home, 2 is the
    // extra page. With the feed off the pager is home 0 + extra 1.
    // feedOffset is that shift (1 or 0); canvasPage maps a pager page
    // to a canvas page (0/1), and every canvas helper works in canvas
    // pages — the feed page never holds canvas items.
    val feedOffset = if (settings.feedOn) 1 else 0
    val pagerState = rememberPagerState(
        pageCount = { 2 + feedOffset },
        initialPage = feedOffset,
    )
    val canvasPage = (pagerState.currentPage - feedOffset).coerceIn(0, 1)

    // P5.1 (D32/D58/D59): the Google feed client — binds Otto Feed (or
    // AIDLBridge for the staged proof) and drives the overlay. The
    // application context, not the activity, so the client outlives
    // configuration changes.
    val feedClient = remember { FeedClient(context.applicationContext) }

    // P5.1 (D32): the feed progress — 0 on home, 1 on the feed page,
    // interpolating through the swipe. The same value drives the
    // overlay (setScroll) and fades the fixed home chrome (clock,
    // rail, dock, canvas) out as the feed comes in.
    val feedProgress by remember {
        derivedStateOf {
            if (feedOffset == 0) {
                0f
            } else {
                when (pagerState.currentPage) {
                    0 -> (1f - pagerState.currentPageOffsetFraction).coerceIn(0f, 1f)
                    1 -> (-pagerState.currentPageOffsetFraction).coerceIn(0f, 1f)
                    else -> 0f
                }
            }
        }
    }

    // P5.1 (D32): the feed fade — the fixed home chrome fades out as
    // the feed slides in, but ONLY while the overlay is actually
    // connected. With no companion there is no surface to cover the
    // page, so the prompt stays fully readable and the dock stays
    // usable on it.
    // P5.9: the miniature is CLOSED (branch removed) — the fade
    // applies to the full-screen form, which is the only form left.
    val feedChromeAlpha = if (feedClient.connected) 1f - feedProgress else 1f

    // P5.1 (D32): settled on the feed page with the overlay up — the
    // clock, rail and dock are not composed at all there, so their
    // (invisible) buttons cannot eat taps meant for the feed. The
    // canvas stays composed: the pager drives the swipe home.
    val feedSettled = feedClient.connected && feedProgress >= 1f
    // P5.21 (D138): the cellular signal needs READ_PHONE_STATE —
    // asked once per process, only while the status bubbles are
    // visible. Denied leaves the cellular bubble empty; the user can
    // grant it later in system App info.
    val phoneStateLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* the bubble re-reads on the next composition */ }
    var phonePermissionAsked by remember { mutableStateOf(false) }
    // P122 (D49 §6): the contacts permission was asked once this
    // process — held here, passed into the drawer, which owns the
    // launcher. The drawer asks the first time a query is typed;
    // the flag stops any re-ask (a denial never loops).
    var contactsPermissionAsked by remember { mutableStateOf(false) }
    LaunchedEffect(settings.statusBarVisible, settings.clockVisible, feedSettled) {
        if (!settings.statusBarVisible && settings.clockVisible && !feedSettled && !phonePermissionAsked) {
            phonePermissionAsked = true
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
                phoneStateLauncher.launch(Manifest.permission.READ_PHONE_STATE)
            }
        }
    }
    var canvasSizePx by remember { mutableStateOf(IntSize.Zero) }
    var canvasCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    // P5 (D23/D65): the item in move mode (null = not moving), the
    // canvas item whose long-press menu is open, the open folder,
    // and the pinch overview. (P5.10, item 7: widgets resize in place
    // with the handles in move mode — the resize sheet and its
    // resizeItem state are gone.)
    var moveItemId by remember { mutableStateOf<String?>(null) }
    // P5.16 (D126): the canvas page where editing started — the
    // pager returns to it when edit mode closes BY ITSELF after a
    // refused drop. Captured when move mode opens (the menu's Move,
    // the only entry); a manual Done tap never moves the page.
    var editStartPage by remember { mutableStateOf(0) }
    var canvasMenuItem by remember { mutableStateOf<CanvasItemData?>(null) }
    var canvasFolderItem by remember { mutableStateOf<CanvasItemData?>(null) }
    var overviewOpen by remember { mutableStateOf(false) }
    // P117 (D60): the wallpaper picker sheet. The only
    // HomeScreen-body state the picker adds — the sheet itself
    // lives in WallpaperPicker.kt.
    var wallpaperOpen by remember { mutableStateOf(false) }
    // P5 (D57): the rail tile whose menu is open, and the rail
    // reorder mode (Move from the menu starts it).
    var railMenuApp by remember { mutableStateOf<RailApp?>(null) }
    // P101 (D157): the open rail menu's anchor — the tile's
    // root-space bounds, so the shared floating popup sits to the
    // tile's left.
    var railMenuAnchor by remember { mutableStateOf<IntRect?>(null) }
    var railReorderMode by remember { mutableStateOf(false) }
    // P101 (D157): the dock button whose long-press menu is open
    // (slot + label), and the button's root-space bounds for the
    // shared floating popup's anchor.
    var dockMenuSlot by remember { mutableStateOf<Pair<String, String>?>(null) }
    var dockMenuAnchor by remember { mutableStateOf<IntRect?>(null) }
    // P107 (F38): the clock menu's anchor — the clock's (or its
    // replacement widget's) root-space bounds, captured with
    // onGloballyPositioned, so the floating popup sits at the clock.
    var clockMenuAnchor by remember { mutableStateOf<IntRect?>(null) }
    // P5.23 (D138): the rail strip's measured bounds, sticky — the
    // status bubbles anchor directly above the strip, so the strip
    // reports its position and the bubbles read it. Updated only on
    // a real move (>0.5px), so the measurement cannot recompose home
    // in a loop. Hoisted to the HomeScreen scope (fix-2): declared
    // inside the status-bubbles if-block it was invisible to the
    // Rail onStripBounds below (P5.23 fix-1 CI failure).
    var railStripBounds by remember { mutableStateOf<RailStripBounds?>(null) }
    // P104 (F17): the open floating popup's placed rect (root
    // space), reported by the shared shell — IntRect.Zero on
    // dispose reads as null here (no popup open). The rail hides
    // only when this rect actually overlaps the strip above.
    var popupBounds by remember { mutableStateOf<IntRect?>(null) }
    // P111 (F53): the signal group + notification pill's measured
    // bounds (root space, union — battery excluded, it never
    // hides), reported by StatusBubbles via onBubblesBounds. The
    // rail-off bubbles hide only when the open popup's placed
    // rect actually covers them (the F17 cover test, as the rail
    // uses it). Last bounds persist while hidden, exactly as
    // railStripBounds does.
    var bubblesBounds by remember { mutableStateOf<IntRect?>(null) }
    // P5.27 (D150): the rail's autohide visibility, reported by Rail
    // through onVisibilityChange — the signal/Wi-Fi group follows
    // it (hides and returns with the rail, same timing).
    var railAutohideVisible by remember { mutableStateOf(true) }
    // P5 (D56): the slot whose icon is being changed (null = no
    // sheet), and the slot awaiting a photo-pick result.
    var slotIconTarget by remember { mutableStateOf<SlotIconTarget?>(null) }
    var photoTargetSlot by remember { mutableStateOf<String?>(null) }
    // P5 (D23): the "Add app" picker (from the home menu), and the
    // app being filed into a new folder (the name dialog asks for
    // the folder's name first).
    var addAppPickerOpen by remember { mutableStateOf(false) }
    // P5.12 (D117): the canvas app the long-press menu's "New
    // folder…" is filing into a new folder (null = no dialog).
    var newCanvasFolderApp by remember { mutableStateOf<CanvasItemData?>(null) }
    // P5 (D23): the widget host (id 1001) and manager — the host
    // owns the AppWidgetHostViews the canvas renders; startListening
    // / stopListening follow the activity lifecycle (below).
    val widgetManager = remember { AppWidgetManager.getInstance(context) }
    val widgetHost = remember { AppWidgetHost(context, 1001) }
    // P5.12 (D118): the live widget host views, keyed by canvas item
    // id (the canvas registers them as they are created) — the
    // overview snapshots them for the real miniatures — and the
    // snapshots themselves, taken when the overview opens.
    val widgetHostViews = remember { mutableMapOf<String, View>() }
    var widgetSnapshots by remember { mutableStateOf<Map<String, ImageBitmap>>(emptyMap()) }
    // P5.17 (item 8, D118 refined): which widgets are rounded on the
    // real screen — the D121 toggle OR self-detected rounding (the
    // same formula the resize outline uses). Computed when the
    // overview opens, alongside the snapshots; the miniature clips
    // each widget by this map (see OverviewThumbnail).
    var widgetRounded by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    // P5.19 (D131): the clock replacement — the host id rendering in
    // the clock's place (NONE = the clock shows), and the measured
    // clock slot size in px (the picker filter reads it in dp). The
    // store owns the id across restarts; a stored id whose provider
    // is gone falls back to the clock.
    val clockWidgetStore = remember { ClockWidgetStore(context) }
    // P121 (D48): the widget-provider sidecar the restore writes —
    // the tap-to-bind placeholder reads the provider here.
    val widgetProviderStore = remember { WidgetProviderStore(context) }
    var clockReplacementId by remember {
        val stored = clockWidgetStore.widgetId()
        mutableStateOf(
            if (stored != ClockWidgetStore.NONE &&
                widgetManager.getAppWidgetInfo(stored) != null
            ) {
                stored
            } else {
                ClockWidgetStore.NONE
            },
        )
    }
    var clockSlotSizePx by remember { mutableStateOf(IntSize.Zero) }
    var clockMenuOpen by remember { mutableStateOf(false) }
    // P5.19 (D44): the notification badge counts — collected from
    // the listener service's flow; the drawer, rail, dock and canvas
    // read them through the shared resolver (Badges.kt).
    val badgeCounts by NotificationBadges.counts.collectAsState()
    // P101 (D159): the notification pill's data — the two most
    // recent packages and the total count, from the same flow.
    val recentPackages by NotificationBadges.recent.collectAsState()
    val totalNotifications by NotificationBadges.total.collectAsState()
    // P5.19 (D50): the app suggestions — ranked by the Rust core
    // from usage stats (the effect below); the drawer shows them as
    // a row at the top of the main grid.
    var suggestedApps by remember { mutableStateOf<List<DrawerApp>>(emptyList()) }
    // P5.27 (D148, the audit's part 1): the suggestions query must
    // re-run when an app is opened — none of the old effect keys
    // changes on a launch, so the row showed the stale pre-open
    // computation. Bumped on every resume (below) and keyed into
    // the suggestions effect, so returning to Otto re-ranks the row.
    var suggestionsVersion by remember { mutableIntStateOf(0) }
    // P5 (D23): the widget host listens while the activity is
    // resumed — startListening on resume, stopListening on pause
    // (and on dispose). The host is started once here too, so the
    // first composition (already resumed) listens at once.
    val activity = context as? ComponentActivity

    if (activity != null) {
        DisposableEffect(activity) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> {
                        widgetHost.startListening()
                        // P5.27 (D148, part 1): returning to Otto
                        // re-ranks the suggestions row — an opened
                        // app must fall out of the new-apps boost.
                        suggestionsVersion++
                        // P5.19 (D129 auto-detect): re-ask for the
                        // system's current display mode on resume.
                        applyAutoFps(activity)
                    }
                    Lifecycle.Event.ON_PAUSE -> widgetHost.stopListening()
                    else -> Unit
                }
            }
            activity.lifecycle.addObserver(observer)
            widgetHost.startListening()
            onDispose {
                activity.lifecycle.removeObserver(observer)
                widgetHost.stopListening()
            }
        }

        // P5.19 (D129 SUPERSEDED, Robert 2026-12-05 00:30 EST): the
        // 120 fps toggle is GONE — the Settings row, the Rust key
        // and the apply path are all removed. Otto
        // auto-detects instead: on launch and on every resume it
        // asks the window for the display's CURRENT mode (whatever
        // refresh rate the system is using), so Otto holds the
        // system's rate without ever forcing higher. applyAutoFps
        // (below) reads the mode fresh each time.
        LaunchedEffect(Unit) { applyAutoFps(activity) }

        // P5.1 (D32): the feed client's lifecycle — the overlay needs
        // the activity state (started/resumed) and the window
        // attributes, and it detaches when the window goes away.
        DisposableEffect(activity) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> feedClient.onStart()
                    Lifecycle.Event.ON_STOP -> feedClient.onStop()
                    Lifecycle.Event.ON_RESUME -> feedClient.onResume()
                    Lifecycle.Event.ON_PAUSE -> feedClient.onPause()
                    else -> Unit
                }
            }
            activity.lifecycle.addObserver(observer)
            activity.window.decorView.post { feedClient.onAttachedToWindow(activity) }
            onDispose {
                activity.lifecycle.removeObserver(observer)
                feedClient.onDetachedFromWindow()
                feedClient.disconnect()
            }
        }

        // P5.1 (D32/D58/D59): connect the feed when the setting is on
        // (and a provider exists); disconnect when it is off. The page
        // numbers shift when the feed page appears or vanishes, so the
        // pager is kept on the home page across the change.
        LaunchedEffect(settings.feedOn) {
            if (settings.feedOn) feedClient.connect() else feedClient.disconnect()
            pagerState.scrollToPage(feedOffset)
        }

        // P5.9 (F7): a Home press while the pager sits on the feed page
        // scrolls home — the Compose equivalent of AOSP's
        // moveToDefaultScreen. MainActivity delivers the request (its
        // launchMode is singleTask, so a Home press arrives at
        // onNewIntent instead of stacking a new activity); the flow
        // replays nothing, so a configuration-change recomposition
        // never replays a stale request.
        LaunchedEffect(goHomeRequests) {
            goHomeRequests?.collect {
                pagerState.animateScrollToPage(feedOffset)
            }
        }

        // P115 (D164): a pin request arrives — show the placement
        // dialog (below); the user picks Canvas / Drawer / Rail, or
        // Cancel (dismiss = decline: accept() is NOT called, the
        // shortcut stays unpinned).
        LaunchedEffect(pinRequests) {
            pinRequests?.collect {
                shortcutState.pinRequest = it
            }
        }

    }
    // P4.5 (D76 REVISED): pin or unpin one item, then reload the
    // pinned set so the drawer re-composes at once.
    fun toggleDrawerPinned(orderId: String) {
        val next = if (orderId in drawerPinned) drawerPinned - orderId else drawerPinned + orderId
        drawerPinnedStore.set(next.toList())
        drawerPinned = drawerPinnedStore.all().toSet()
    }

    // P5 (D23): persist a new canvas list (the store) and re-compose
    // the canvas at once. Every canvas write goes through here.
    fun saveCanvas(items: List<CanvasItemData>) {
        canvasStore.set(items)
        canvasItems = items
    }

    // P103 (F15 + D161): re-grid migration — D161 removed the Snap
    // toggle, so snap is the only way: when the grid setting
    // changes, every still-free item (col < 0, stored fractions
    // from when snap was off) is mapped onto its nearest cell in
    // the NEW grid and stored snap-placed. Rules: only free items
    // touched; never drop an item with nowhere to go (leave it
    // free); widgets snap their origin only when the span fits
    // (nearestFreeCell/firstFreeCell check the span). The effect
    // below keys on the grid size, so this also runs once on
    // launch — Robert's existing free icons snap on upgrade
    // without him having to change the grid first. Idempotent:
    // once every item is snap-placed there is nothing to map and
    // nothing is saved.
    fun regridCanvasToGrid(grid: DrawerGridSize) {
        val cols = grid.columns
        val rows = canvasRows(grid)
        var next = canvasItems
        var changed = false
        for (item in canvasItems) {
            if (item.col >= 0) continue
            val targetCol = (item.x * cols).roundToInt().coerceIn(0, cols - 1)
            val targetRow = (item.y * rows).roundToInt().coerceIn(0, rows - 1)
            val cell = nearestFreeCell(next, item.page, targetCol, targetRow, cols, rows, item.spanCols, item.spanRows)
                ?: firstFreeCell(next, item.page, cols, rows, item.spanCols, item.spanRows)
                ?: continue
            next = next.map {
                if (it.id == item.id) it.copy(col = cell.first, row = cell.second, x = 0f, y = 0f) else it
            }
            changed = true
        }
        if (changed) saveCanvas(next)
    }

    // P103 (F15): run the migration on launch and on every grid
    // change (the effect keys on the grid size).
    LaunchedEffect(settings.canvasGridSize) {
        regridCanvasToGrid(settings.canvasGridSize)
    }

    // P5.15 (D121): flip one widget's "Rounded corners" flag and
    // persist it. Widgets only — the menu only offers the toggle
    // for widgets, and the flag is meaningless on apps and folders.
    // OFF by default for every widget; the global Settings toggle
    // is gone, so nothing else writes this flag.
    fun toggleWidgetRoundedCorners(item: CanvasItemData) {
        if (item.kind != "widget") return
        saveCanvas(
            canvasItems.map {
                if (it.id == item.id) it.copy(roundedCorners = !it.roundedCorners) else it
            },
        )
    }

    // P5 (D23): add an app to the canvas at the first free cell of
    // the current page (the other page when this one is full). A
    // full canvas (both pages) adds nothing — there is nowhere for
    // the app to go.
    fun addAppToCanvas(app: DrawerApp) {
        val cols = settings.canvasGridSize.columns
        val rows = canvasRows(settings.canvasGridSize)
        val page = canvasPage
        val cell = firstFreeCell(canvasItems, page, cols, rows)
            ?: firstFreeCell(canvasItems, 1 - page, cols, rows)
            ?: return
        val targetPage = if (firstFreeCell(canvasItems, page, cols, rows) != null) page else 1 - page
        saveCanvas(
            canvasItems + CanvasItemData.appItem(app.id, targetPage, cell.first, cell.second),
        )
    }

    // P5 (D23/D45): remove a canvas item. Removing a folder returns
    // every member to the canvas at the first free cell (current page
    // first, then the other page); a member with nowhere to go stays
    // in the folder's list and is dropped with it — a folder delete
    // never loses an app silently, it just cannot place it. (In
    // practice the canvas holds 32 cells and a folder holds few apps,
    // so the fallback never fires.)
    fun removeCanvasItem(item: CanvasItemData) {
        widgetProviderStore.clear(item.id)
        var next = canvasItems.filter { it.id != item.id }
        if (item.kind == "folder") {
            val cols = settings.canvasGridSize.columns
            val rows = canvasRows(settings.canvasGridSize)
            for (memberId in item.apps) {
                val page = canvasPage
                val cell = firstFreeCell(next, page, cols, rows)
                    ?: firstFreeCell(next, 1 - page, cols, rows)
                    ?: continue
                val targetPage = if (firstFreeCell(next, page, cols, rows) != null) page else 1 - page
                next = next + CanvasItemData.appItem(memberId, targetPage, cell.first, cell.second)
            }
        }
        if (item.kind == "widget") {
            item.reference.toIntOrNull()?.let { widgetHost.deleteAppWidgetId(it) }
        }
        saveCanvas(next)
    }

    // P5 (D23): a move drop — the item takes its new position (cell or
    // fractions) and the canvas re-composes. A drop with no free cell
    // anywhere reports nothing (Canvas.kt), so the item stays put.
    // P5.3 (item 2): the mode stays OPEN until Done — the drop no
    // longer clears moveItemId (the drawer stays in reorder mode
    // until Done the same way). Done (onMoveModeExit) and Back exit.
    fun onCanvasMoveDrop(item: CanvasItemData, page: Int, col: Int, row: Int, x: Float, y: Float) {
        saveCanvas(
            canvasItems.map {
                if (it.id == item.id) it.copy(page = page, col = col, row = row, x = x, y = y)
                else it
            },
        )
    }

    // P5.10 (item 3): grab a different item mid-gesture — the canvas
    // detector calls this when a down lands on another item, so the
    // mode is never stuck on the one app the menu chose. The mode
    // itself stays open; only which item it holds changes.
    fun onMoveGrab(item: CanvasItemData) {
        moveItemId = item.id
    }

    // P5.10 (item 7): a live in-place widget resize — the span (and,
    // for a left/top handle on a snap widget, the origin) comes from
    // the handles; the span clamps to the grid edge from the origin
    // (the old sheet's save clamped the same way). A save happens
    // only when something actually changed, so a handle drag that
    // ends where it started writes nothing.
    fun onWidgetResize(item: CanvasItemData, spanCols: Int, spanRows: Int, col: Int, row: Int) {
        val cols = settings.canvasGridSize.columns
        val rows = canvasRows(settings.canvasGridSize)
        val current = canvasItems.firstOrNull { it.id == item.id } ?: return
        val maxCols = if (col >= 0) cols - col else cols
        val maxRows = if (row >= 0) rows - row else rows
        val cCols = spanCols.coerceIn(1, maxCols)
        val cRows = spanRows.coerceIn(1, maxRows)
        if (cCols == current.spanCols && cRows == current.spanRows &&
            col == current.col && row == current.row
        ) {
            return
        }
        saveCanvas(
            canvasItems.map {
                if (it.id == item.id) {
                    it.copy(spanCols = cCols, spanRows = cRows, col = col, row = row)
                } else {
                    it
                }
            },
        )
    }

    // P5.10 (D114): carry the dragged item to the other page mid-drag
    // — only the page changes; the cell/fractions stay, so the item
    // renders under the finger on the new page (its drag offset is
    // still relative to that same cell).
    fun onMovePageChange(item: CanvasItemData, page: Int) {
        saveCanvas(
            canvasItems.map {
                if (it.id == item.id) it.copy(page = page) else it
            },
        )
    }

    // P5.11 (item 10): swap two apps — the dragged app takes the
    // cell it was carried out of, the occupant takes the dragged
    // app's stored cell. One atomic save, so the store never holds
    // two apps in one cell. Both are looked up fresh here (the
    // caller's refs lag a recomposition behind a swap's save).
    fun onCanvasMoveSwap(dragged: CanvasItemData, target: CanvasItemData) {
        val d = canvasItems.firstOrNull { it.id == dragged.id } ?: return
        val t = canvasItems.firstOrNull { it.id == target.id } ?: return
        saveCanvas(
            canvasItems.map {
                when (it.id) {
                    d.id -> it.copy(page = t.page, col = t.col, row = t.row, x = t.x, y = t.y)
                    t.id -> it.copy(page = d.page, col = d.col, row = d.row, x = d.x, y = d.y)
                    else -> it
                }
            },
        )
    }

    // P5.11 (item 14): a refused drop — the target page has no free
    // cell, so the item returns to its origin: the whole canvas list
    // at drag start (it undoes the swaps and a mid-drag page change),
    // so nothing overlaps and nothing is lost.
    fun onCanvasMoveDropRefused(originItems: List<CanvasItemData>) {
        saveCanvas(originItems)
    }

    // P5.12 (D117): make a folder from ONE app (the long-press menu's
    // "New folder…") — the name dialog asks for the folder's name
    // first; the folder lands at the app's cell with just that app
    // inside. The two-app fold (commitCanvasFolder, the drag path)
    // is gone with the drag-to-fold drop path — folders are made
    // from the menu now, never by dragging.
    fun commitCanvasFolderSingle(name: String, app: CanvasItemData) {
        val folder = CanvasItemData.folderItem(
            name = name,
            memberIds = listOf(app.reference),
            page = app.page,
            col = app.col,
            row = app.row,
            x = app.x,
            y = app.y,
        )
        saveCanvas(
            canvasItems.filter { it.id != app.id } + folder,
        )
        newCanvasFolderApp = null
    }

    // P5.3 (item 8): add an app to an existing canvas folder
    // (drag-to-add, D45) — the dragged app leaves the canvas and
    // joins the folder's member list; the folder keeps its cell.
    // The inverse of removeAppFromCanvasFolder below. A member
    // already in the folder is a no-op (it cannot be on the canvas
    // and in the folder at once, but the drop path does not assume
    // it).
    fun addAppToCanvasFolder(dragged: CanvasItemData, folder: CanvasItemData) {
        if (dragged.reference in folder.apps) return
        saveCanvas(
            canvasItems.filter { it.id != dragged.id }.map {
                if (it.id == folder.id) it.copy(apps = it.apps + dragged.reference)
                else it
            },
        )
    }

    // P5 (D45): take one app out of a canvas folder, back onto the
    // canvas at the first free cell. The folder keeps its cell; an
    // emptied folder stays (an empty folder is removed from its own
    // menu like any item).
    fun removeAppFromCanvasFolder(folder: CanvasItemData, appId: String) {
        val cols = settings.canvasGridSize.columns
        val rows = canvasRows(settings.canvasGridSize)
        val page = canvasPage
        val cell = firstFreeCell(canvasItems, page, cols, rows)
            ?: firstFreeCell(canvasItems, 1 - page, cols, rows)
        val targetPage = if (firstFreeCell(canvasItems, page, cols, rows) != null) page else 1 - page
        var next = canvasItems.map {
            if (it.id == folder.id) it.copy(apps = it.apps.filter { id -> id != appId })
            else it
        }
        if (cell != null) {
            next = next + CanvasItemData.appItem(appId, targetPage, cell.first, cell.second)
        }
        saveCanvas(next)
    }

    // P5 (D23): add a widget to the canvas — the span comes from the
    // provider's minimum size in cells (the classic +30dp cell fudge,
    // against the canvas's own cell size), at the first free cell
    // that fits. A widget with nowhere to go releases its id.
    fun addWidgetToCanvas(widgetId: Int, info: AppWidgetProviderInfo) {
        val cols = settings.canvasGridSize.columns
        val rows = canvasRows(settings.canvasGridSize)
        val densityValue = context.resources.displayMetrics.density
        val cellWdp = if (canvasSizePx.width > 0) {
            canvasSizePx.width / densityValue / cols
        } else {
            80f
        }
        val cellHdp = if (canvasSizePx.height > 0) {
            canvasSizePx.height / densityValue / rows
        } else {
            80f
        }
        val spanCols = kotlin.math.ceil((info.minWidth + 30) / cellWdp).toInt().coerceIn(1, cols)
        val spanRows = kotlin.math.ceil((info.minHeight + 30) / cellHdp).toInt().coerceIn(1, rows)
        val page = canvasPage
        val cell = firstFreeCell(canvasItems, page, cols, rows, spanCols, spanRows)
            ?: firstFreeCell(canvasItems, 1 - page, cols, rows, spanCols, spanRows)
        if (cell == null) {
            widgetHost.deleteAppWidgetId(widgetId)
            return
        }
        val targetPage = if (firstFreeCell(canvasItems, page, cols, rows, spanCols, spanRows) != null) {
            page
        } else {
            1 - page
        }
        saveCanvas(
            canvasItems + CanvasItemData.widgetItem(
                widgetId, targetPage, cell.first, cell.second, spanCols, spanRows,
            ),
        )
    }


    // P5.19 (D131): restore the clock — clears the store, deletes
    // the host id, the clock comes back.
    fun restoreClock() {
        val id = clockReplacementId
        if (id != ClockWidgetStore.NONE) widgetHost.deleteAppWidgetId(id)
        clockWidgetStore.clear()
        clockReplacementId = ClockWidgetStore.NONE
    }

    // P4.3 (D47): the folder the drawer is showing (null = the main
    // grid); the folder menu (Rename / Delete) target; the folder
    // awaiting a name (rename); the app awaiting a new folder to be
    // filed into; the folder awaiting delete confirmation.
    var openFolderId by remember { mutableStateOf<String?>(null) }
    var folderMenuTarget by remember { mutableStateOf<DrawerFolder?>(null) }
    // P4.6 (D84): the pressed folder cell's bounds — the floating
    // menu's anchor (null centres the menu).
    var folderMenuAnchor by remember { mutableStateOf<IntRect?>(null) }
    var folderRenameTarget by remember { mutableStateOf<DrawerFolder?>(null) }
    var newFolderApp by remember { mutableStateOf<DrawerApp?>(null) }
    var folderDeleteTarget by remember { mutableStateOf<DrawerFolder?>(null) }
    // P4.2 (D29/D30/D31): the pack-reload trigger. The P4 drawer load
    // is a LaunchedEffect(Unit) and the rail/dock re-resolution keys
    // on (assignments, drawerApps) — neither re-runs when a pack
    // selection or an override changes, so every pack write bumps
    // this (after iconResolver.refreshPacks()) and all three effects
    // key on it. A pack change is then visible on every surface
    // (drawer, rail, dock) without restarting the app.
    var packVersion by remember { mutableStateOf(0) }
    // P4.12 (install/uninstall refresh): a package-change receiver
    // bumps this whenever an app is installed, removed or replaced,
    // and the drawer load below keys on it — so a new install appears
    // and an uninstalled app vanishes without restarting Otto. Before
    // this there was NO package-change handling anywhere in the app:
    // the drawer loaded once (LaunchedEffect(packVersion)) and never
    // again, so installs never showed and uninstalls stayed until a
    // restart (Robert, 2026-12-02). ContextCompat.registerReceiver
    // picks the right overload per API level (the 2-arg form is the
    // only one below API 33); RECEIVER_NOT_EXPORTED is correct here —
    // the system still delivers its own package broadcasts to a
    // non-exported receiver. The reload re-runs the same resolve +
    // Rust sort, so order/pinned/folder records for a removed package
    // need no pruning: the fresh resolve excludes uninstalled apps
    // from the list itself, and a reinstalled app returns to its
    // saved position.
    var packageVersion by remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                packageVersion++
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose { context.unregisterReceiver(receiver) }
    }
    // P4.2 (D40/D41/D30/D43): the drawer long-press menu, open for one
    // app at a time; and the per-app icon change sheet it leads to.
    var drawerMenuApp by remember { mutableStateOf<DrawerApp?>(null) }
    // P115 (D164): the drawer shortcut tile's long-press menu, open
    // for one shortcut at a time (Change icon / Remove — a shortcut
    // has no app shortcuts, App info, Uninstall, Hide or Move).
    // P4.6 (D84): the pressed app cell's bounds — the floating
    // menu's anchor (null centres the menu).
    var drawerMenuAnchor by remember { mutableStateOf<IntRect?>(null) }
    var changeIconApp by remember { mutableStateOf<DrawerApp?>(null) }
    // P5.22 (D145): the app being renamed — the rename dialog (the
    // shared FolderNameDialog) opens for it from the drawer or the
    // canvas long-press menu.
    var renameApp by remember { mutableStateOf<DrawerApp?>(null) }
    // P4.2 (D30): the app awaiting a photo-pick result — the picker
    // returns an image URI, and this says which app it belongs to.
    var photoTargetApp by remember { mutableStateOf<DrawerApp?>(null) }
    val railDefaults = remember(packVersion) { resolveRailApps(context, iconResolver) }
    // P115 (D164): the shortcut tiles as DrawerApps — id
    // "shortcut:<recordId>", label + icon from the record (custom
    // override wins over Chrome's cached icon). The canvas, drawer
    // pinned section and rail all render through these; tap
    // dispatches on the id prefix, never on the stored intent alone.
    val shortcutApps = remember(shortcutState.shortcuts, packVersion, shortcutState.iconVersion) {
        shortcutState.shortcuts.map { shortcutDrawerApp(context, it, iconResolver) }
    }

    // P2.4: whether the SYSTEM THEME is dark — the ONLY selector for the
    // frost kit on every surface (dock, rail, clock, drawer) and for the
    // drawer labels. The P2.2/P2.3 wallpaper-driven selection is gone:
    // wallpaperDark was a remembered state defaulting to dark, refreshed
    // only when a bitmap luminance read succeeded, and the reading failed
    // three times with the same signature (dark when the screen showed
    // light) — so the panels stayed dark in every mode and the app looked
    // stuck in dark mode. isSystemInDarkTheme recomposes on theme change
    // (the activity recreates — no configChanges in the manifest), so the
    // kit follows the device switch. Nothing here samples the wallpaper
    // for a colour any more.
    // P4.1 (D4): the selector is the EFFECTIVE theme — the Settings
    // theme mode (Follow system / Light / Dark) over the system theme.
    // A forced Light/Dark theme drives the whole kit exactly as the
    // system theme did; Follow system keeps the P2.4 behaviour.
    val isDark = effectiveDark(settings.theme, isSystemInDarkTheme())

    // P2: the app drawer, opened by the centre grid button. The drawer
    // state lives here so the dock can close it too. The app list is
    // loaded on the IO thread at startup (resolveDrawerApps queries
    // PackageManager and converts every icon) and sorted by the Rust
    // core (ottoSortApps, plan §8); the letter index comes from Rust as
    // well (ottoLetterIndex). Until the load finishes, drawerApps is
    // null and the drawer shows its loading state.
    var drawerOpen by remember { mutableStateOf(false) }
    var drawerApps by remember { mutableStateOf<List<DrawerApp>?>(null) }
    // P106 (F23): the canvas keeps its own CANVAS-resolved copy —
    // the shared DRAWER-resolved bitmap made the canvas show the
    // drawer pack. Same keys as the drawer load, so a pack change
    // re-resolves the canvas too.
    var canvasApps by remember { mutableStateOf<List<DrawerApp>?>(null) }
    var drawerEntries by remember { mutableStateOf(emptyList<AppEntry>()) }
    var drawerLetterIndex by remember { mutableStateOf(List(26) { -1L }) }

    // P3: the assignment store (D11/D1/D13). HomeScreen holds the
    // loaded map as state and passes it to the dock and the rail, so a
    // pick re-composes both. pickerSlot is the slot the picker sheet
    // is open for (slot -> label), or null.
    var assignments by remember { mutableStateOf(assignmentStore.all()) }

    // P5 (D57): commit a reordered rail — rewrite rail0..rail14 from
    // the new order (the drawer pattern: live-save on every swap).
    // A tile with a target writes the target; a default tile writes
    // its launch intent as an explicit app assignment, so the tile
    // keeps its app at its new position; a tile with neither clears
    // its slot (it has nothing launchable to save). Slots past the
    // list are cleared.
    fun saveRailOrder(newOrder: List<RailApp>) {
        // P5.10 (rail drag audit step 12): the drop log — the slot →
        // target mapping for the order just committed, debug builds
        // only (diagnostic; the targets are the store's own values).
        if (BuildConfig.DEBUG) {
            Log.d(
                "OttoRail",
                "drop: " + newOrder.mapIndexed { index, tile ->
                    "${AssignmentSlots.rail(index)}=${railAppTarget(tile)}"
                }.joinToString(", "),
            )
        }
        for (index in 0 until MAX_RAIL_APPS) {
            val slot = AssignmentSlots.rail(index)
            val tile = newOrder.getOrNull(index)
            val value = when {
                tile == null -> null
                tile.target != null -> tile.target
                tile.launchIntent?.component != null -> {
                    val c = tile.launchIntent.component!!
                    AssignmentTargets.app("${c.packageName}/${c.className}")
                }
                else -> null
            }
            if (value == null) assignmentStore.clear(slot)
            else assignmentStore.set(slot, value)
        }
        assignments = assignmentStore.all()
    }
    var pickerSlot by remember { mutableStateOf<Pair<String, String>?>(null) }
    // P3.2 (D15/D36): the rail ▼ add-apps picker is open or not. The
    // sheet appends the picked app to the first free rail slot
    // (rail5..rail14); the rail re-composes with the new tile at once.
    var railAddOpen by remember { mutableStateOf(false) }
    // P3.3 (D20): the default-app picker is open for one kind
    // (kind -> candidates), or null. Tapping the time, the date or
    // Talk resolves the default; only when no remembered choice and
    // no system default exists does this sheet open.
    var defaultPick by remember { mutableStateOf<Pair<DefaultAppKind, List<DrawerApp>>?>(null) }
    val appById = remember(drawerApps) {
        drawerApps?.associateBy { it.id } ?: emptyMap()
    }
    // P106 (F23): the canvas reads this map, not appById — every
    // icon in it was resolved with IconSurface.CANVAS.
    val canvasAppById = remember(canvasApps, shortcutApps) {
        (canvasApps?.associateBy { it.id } ?: emptyMap()) +
            shortcutApps.associateBy { it.id }
    }
    // P4.2 (D43): the VISIBLE drawer lists — the full lists above
    // minus the hidden apps. The drawer (grid + search + letter
    // index) reads these, so a hidden app is gone from the drawer
    // entirely; the letter index is recomputed on the filtered
    // entries, so its positions match the visible list. appById
    // stays FULL — the rail/dock assignments, the pickers and the
    // Settings hidden-apps labels all read it, so a hidden app stays
    // assigned on the dock or rail.
    // P4.3 (D47): apps filed in a folder are out of the main grid
    // too (a foldered app is not hidden — it lives in its folder).
    val folderedAppIds = remember(folders) {
        folders.flatMap { it.apps }.toSet()
    }
    val visibleApps = remember(drawerApps, hiddenApps, folderedAppIds) {
        drawerApps?.filter { it.id !in hiddenApps && it.id !in folderedAppIds }
    }
    val visibleEntries = remember(drawerEntries, hiddenApps, folderedAppIds) {
        drawerEntries.filter { it.id !in hiddenApps && it.id !in folderedAppIds }
    }
    val visibleLetterIndex = remember(visibleEntries) {
        runCatching { ottoLetterIndex(visibleEntries) }.getOrNull()
            ?: List(26) { -1L }
    }
    // P4.3 (D47): inside a folder, the drawer shows that folder's
    // apps (from the full lists — a folder can hold a hidden app;
    // hiding is a drawer filter, not a membership rule) with its
    // own letter index. The folder tile itself is not in the view
    // (folders do not nest).
    val openFolder = folders.firstOrNull { it.id == openFolderId }
    val folderViewApps = remember(openFolder, drawerApps) {
        val ids = openFolder?.apps?.toSet() ?: emptySet()
        drawerApps?.filter { it.id in ids }
    }
    val folderViewEntries = remember(openFolder, drawerEntries) {
        val ids = openFolder?.apps?.toSet() ?: emptySet()
        drawerEntries.filter { it.id in ids }
    }
    val folderViewLetterIndex = remember(folderViewEntries) {
        runCatching { ottoLetterIndex(folderViewEntries) }.getOrNull()
            ?: List(26) { -1L }
    }
    // P4 (D31): the per-surface icons for the rail and the dock,
    // resolved on the IO thread whenever the assignments or the drawer
    // list changes (below) and keyed by slot. The rail defaults above
    // resolve inline; the ASSIGNED apps need their own surface — the
    // drawer icon is the DRAWER-surface icon, not the RAIL/DOCK one —
    // so each assigned app is re-resolved here for its surface and the
    // result lands in these maps. Until a slot's resolution lands, the
    // rail/dock fall back to the drawer's icon, so nothing is ever blank.
    var railIcons by remember { mutableStateOf<Map<String, ImageBitmap?>>(emptyMap()) }
    var dockIcons by remember { mutableStateOf<Map<String, ImageBitmap?>>(emptyMap()) }
    val railApps = remember(railDefaults, assignments, appById, railIcons, shortcutState.byId) {
        applyRailAssignments(railDefaults, assignments, appById, railIcons, shortcutState.byId)
    }

    // P5.3 (item 13): self-heal a stored duplicate rail order — if the
    // store holds the same app in two slots (the P5.2 "Gmail" crash:
    // the add picker did not exclude default tiles' apps), clear the
    // LATER slot so the duplicate can never reach the list again.
    // The render-time dedupe in applyRailAssignments already keeps the
    // app starting; this removes the bad slot from the store. It reads
    // the RAW store (assignments + defaults), not railApps — railApps
    // is already deduped, so a duplicate would never show up in it.
    // The identity per slot mirrors applyRailAssignments exactly,
    // including its fallback (an assignment naming an app that is no
    // longer installed falls back to the default tile's app). Guarded:
    // it writes only when a duplicate exists, so it settles after one
    // pass (the reload re-fires the effect with no duplicates left).
    // The first occurrence wins — a default tile's slot has no stored
    // assignment to clear, so an assigned duplicate is always the one
    // that goes.
    LaunchedEffect(railDefaults, assignments, appById) {
        val seen = mutableSetOf<String>()
        var healed = false
        for (index in 0 until MAX_RAIL_APPS) {
            val slot = AssignmentSlots.rail(index)
            val stored = assignments[slot]
            val id = when {
                stored != null && AssignmentTargets.isApp(stored) -> {
                    val appId = AssignmentTargets.appId(stored)
                    if (appId != null && appById.containsKey(appId)) {
                        appId
                    } else {
                        // Uninstalled — falls back to the default tile.
                        railDefaults.getOrNull(index)?.launchIntent?.component?.let {
                            "${it.packageName}/${it.className}"
                        }
                    }
                }
                stored == null -> {
                    railDefaults.getOrNull(index)?.launchIntent?.component?.let {
                        "${it.packageName}/${it.className}"
                    }
                }
                else -> null
            } ?: continue
            if (!seen.add(id)) {
                assignmentStore.clear(slot)
                healed = true
            }
        }
        if (healed) {
            assignments = assignmentStore.all()
        }
    }

    // P5.3 (item 12): every app currently on the rail, in target form
    // ("app:package/class") — assigned tiles AND default tiles' resolved
    // apps. Both pickers exclude these, so the same app can never be
    // set on two rail slots (the P5.2 hole: defaults have no stored
    // target, so Gmail was addable twice).
    val railOccupiedTargets = remember(railApps) {
        railApps.mapNotNull { railAppTarget(it) }.toSet()
    }

    // P3.1 (D6/D34/D35): the dock display mode and the centre-alone
    // no-icon flag. Both are chosen in Settings (P4.1) — the values
    // below ARE the Settings choices now, so LABEL and NO_ICON are
    // selectable for the first time and device-tested in the batch
    // checklist (Robert's word: "Remember to test then").
    val dockDisplayMode = settings.dockDisplay
    val centreNoIcon = settings.centreNoIcon

    // P4.1: the Settings screen and the long-press home menu (D22).
    // settingsOpen shows the Settings page instead of home; the home
    // menu's Settings entry sets it. P4.3: the rail's Settings tile
    // opens the SYSTEM Settings app (D3) — it no longer opens Otto
    // Settings, and Otto Settings has no rail entry at all.
    // homeMenuOpen shows the menu shell (Settings entry only — its Add
    // app / Add widget / placement entries land in P5).
    var settingsOpen by remember { mutableStateOf(false) }
    // P122 (D49 §4.3): the setting key a search result jumped to —
    // SettingsScreen opens at that row. Cleared when Settings
    // closes, so a plain open never inherits a stale target.
    var settingsSearchTarget by remember { mutableStateOf<String?>(null) }
    var homeMenuOpen by remember { mutableStateOf(false) }
    // P106 (F27): the home menu is a floating popup now — it
    // anchors to the press (root coordinates), left of it.
    var homeMenuAnchor by remember { mutableStateOf<IntRect?>(null) }
    // P4.2 (D29/D31/D30): the installed packs, re-discovered whenever
    // the Settings page or the change-icon sheet opens (a pack
    // installed while Otto runs must show up without a restart).
    // Declared here, after settingsOpen — it is a key of this remember.
    // P5 (D56): the slot icon sheet opens it too.
    val iconPacks = remember(settingsOpen, changeIconApp, slotIconTarget) {
        iconResolver.discoverPacks()
    }
    // P4.2 (D43): the hidden apps with labels, for the Settings
    // Hidden apps list — the label from the full app list, or the raw
    // id when the app is no longer installed (an orphaned hidden
    // entry can still be unhidden).
    val hiddenAppEntries = remember(hiddenApps, appById) {
        hiddenApps.map { id ->
            val app = appById[id]
            HiddenAppEntry(id, app?.label ?: id, app?.icon)
        }
            .sortedBy { it.label.lowercase() }
    }
    // P4.1 (D20): the remembered default-app labels for the Settings
    // rows — the app picked for each kind, or nothing when no choice
    // is stored (the row then reads "System default").
    val defaultAppLabels = remember(assignments, appById) {
        DefaultAppKind.entries.mapNotNull { kind ->
            val target = assignments[kind.slot] ?: return@mapNotNull null
            val id = AssignmentTargets.appId(target) ?: return@mapNotNull null
            val label = appById[id]?.label ?: return@mapNotNull null
            kind to label
        }.toMap()
    }
    // P4.1 (D10): re-apply the system bars whenever a bar setting
    // changes, so the toggle takes effect at once.
    LaunchedEffect(settings.navBarsHidden, settings.statusBarVisible) {
        onSystemBarsChanged()
    }

    /** Launch an assignment target (P3): the drawer is home-screen
     * state, everything else goes through launchAssignmentTarget. */
    fun launchTarget(target: String) {
        // P115 (D164): a rail shortcut tile — re-query the live
        // ShortcutInfo and launch through launchShortcut(), the
        // stored intent as fallback.
        if (AssignmentTargets.isShortcut(target)) {
            val record = AssignmentTargets.shortcutId(target)?.let { shortcutState.byId[it] }
            if (record == null || !launchWebShortcut(context, record)) {
                Log.w("Otto", "Shortcut target did not launch: $target")
            }
            return
        }
        if (target == AssignmentTargets.DRAWER) {
            drawerOpen = true
            return
        }
        if (!launchAssignmentTarget(context, target)) {
            Log.w("Otto", "Assigned target did not launch: $target")
        }
    }
    // P4.2 (D29/D30/D31): the drawer load re-runs on the pack
    // trigger, not just once — a pack selection or an override
    // change re-resolves every drawer icon through the shared
    // resolver with the new selection. P4.12: it also keys on
    // packageVersion, so an install, removal or replacement
    // re-runs the same load (install/uninstall refresh).
    // P5.22 (D145): it also keys on labelVersion, so a rename
    // re-resolves the list with the new label at once.
    LaunchedEffect(packVersion, packageVersion, labelVersion) {
        val resolved = withContext(Dispatchers.IO) { resolveDrawerApps(context, iconResolver, labelStore) }
        // P106 (F23): the canvas icons resolve with CANVAS in
        // the same IO block, under the same keys — a pack change
        // re-resolves the canvas too, without a restart.
        val canvasResolved = withContext(Dispatchers.IO) {
            resolveDrawerApps(context, iconResolver, labelStore, IconSurface.CANVAS)
        }
        val entries = resolved.map { AppEntry(id = it.id, label = it.label) }
        // Rust owns the alphabetical sort (plan §8). If the core ever
        // fails, fall back to the PackageManager order rather than
        // showing nothing.
        val sorted = runCatching { ottoSortApps(entries) }.getOrNull() ?: entries
        val byId = resolved.associateBy { it.id }
        drawerApps = sorted.mapNotNull { byId[it.id] }
        canvasApps = canvasResolved
        drawerEntries = sorted
        drawerLetterIndex = runCatching { ottoLetterIndex(sorted) }.getOrNull()
            ?: List(26) { -1L }
    }

    // P5.19 (D50): the app suggestions — ranked by the Rust core
    // from 7 days of usage stats whenever the toggle flips, the
    // drawer list loads, or a package changes. OFF by default
    // (suggestionsOn false → an empty list, no query at all).
    // P5.22 (D142/D143): the mode and the new-apps-first toggle are
    // keys too, so the row re-ranks when either changes.
    // P5.27 (D148, part 1): suggestionsVersion (bumped on resume)
    // and drawerOpen are keys too, so the row re-ranks when Otto
    // returns to the foreground and whenever the drawer opens.
    // P101 (D158): the drawer row is hidden with the toggle — the
    // query runs only while SUGGESTIONS_VISIBLE is true.
    LaunchedEffect(settings.suggestionsOn, settings.suggestionsMode, settings.suggestionsNewAppsFirst, drawerApps, packageVersion, suggestionsVersion, drawerOpen) {
        suggestedApps = if (SUGGESTIONS_VISIBLE && settings.suggestionsOn) {
            querySuggestedApps(
                context,
                drawerApps ?: emptyList(),
                mode = settings.suggestionsMode,
                newAppsFirst = settings.suggestionsNewAppsFirst,
            )
        } else {
            emptyList()
        }
    }

    // P4 (D31): resolve every assigned app's icon for its own surface
    // (RAIL for the rail slots, DOCK for the dock slots) whenever the
    // assignments or the drawer list changes — and, since P4.2, when
    // the pack selection changes (packVersion), so a new pack
    // re-resolves the rail and dock icons without a restart.
    // DRAWER-surface icon — it must NOT stand in for the rail or the
    // dock once a pack is chosen for those surfaces. The resolver
    // reuses the drawer-decoded bitmap as the system icon, so no second
    // decode is needed; the pack parse is cached after the first icon.
    // Each map is keyed by slot and holds the resolved bitmap (or null
    // when the system icon itself could not be loaded — the rail/dock
    // then fall back to the drawer's icon, never to a blank button).
    // P5 (D56): the per-slot override is passed first (per-slot >
    // per-app > per-surface pack > default pack > system icon), and
    // the effect keys on slotIconVersion too, so a slot icon set or
    // clear re-resolves that slot at once. Unassigned default rail
    // tiles resolve too when they carry a slot override — the tile
    // keeps its default app, but shows the slot's icon.
    LaunchedEffect(assignments, drawerApps, packVersion, slotIconVersion, shortcutState.shortcuts, shortcutState.iconVersion) {
        val rail = withContext(Dispatchers.IO) {
            val map = mutableMapOf<String, ImageBitmap?>()
            for (index in 0 until MAX_RAIL_APPS) {
                val slot = AssignmentSlots.rail(index)
                val override = slotIconStore.get(slot)
                val target = assignments[slot]
                if (target != null) {
                    // P115 (D164): a rail shortcut tile — its icon is
                    // the per-slot override (rail icons work as-is,
                    // SlotIconStore) over Chrome's cached icon, via
                    // the shortcut-aware resolve path.
                    if (AssignmentTargets.isShortcut(target)) {
                        val record = AssignmentTargets.shortcutId(target)
                            ?.let { shortcutState.byId[it] } ?: continue
                        map[slot] = iconResolver.resolveShortcutIcon(
                            target,
                            loadShortcutIconBitmap(record.iconPath),
                            slotOverride = override,
                        )
                        continue
                    }
                    val id = AssignmentTargets.appId(target) ?: continue
                    val component = componentForAppId(id) ?: continue
                    map[slot] = iconResolver.resolveIconBitmap(
                        component, appById[id]?.icon, IconSurface.RAIL,
                        slotOverride = override,
                    )
                } else if (index < FIRST_ADDED_RAIL_SLOT && override != null) {
                    val tile = railDefaults.getOrNull(index) ?: continue
                    val component = tile.launchIntent?.component ?: continue
                    map[slot] = iconResolver.resolveIconBitmap(
                        component, tile.iconBitmap, IconSurface.RAIL,
                        slotOverride = override,
                    )
                }
            }
            map
        }
        val dock = withContext(Dispatchers.IO) {
            listOf(
                AssignmentSlots.TALK, AssignmentSlots.CENTRE, AssignmentSlots.EMPTY,
                AssignmentSlots.soft(1), AssignmentSlots.soft(2),
                AssignmentSlots.soft(3), AssignmentSlots.soft(4),
            ).mapNotNull { slot ->
                val override = slotIconStore.get(slot)
                val target = assignments[slot]
                if (target == null) {
                    // P5.10 (item 8): an unassigned Talk / centre
                    // button can still carry a slot icon (Change icon
                    // is offered for it now) — the override alone
                    // resolves, with no app behind it. The other
                    // slots keep their old behaviour (no target, no
                    // icon).
                    if ((slot == AssignmentSlots.TALK || slot == AssignmentSlots.CENTRE) &&
                        override != null
                    ) {
                        iconResolver.resolveSlotOverride(override)?.let { slot to it }
                    } else {
                        null
                    }
                } else {
                    val id = AssignmentTargets.appId(target) ?: return@mapNotNull null
                    val component = componentForAppId(id) ?: return@mapNotNull null
                    slot to iconResolver.resolveIconBitmap(
                        component, appById[id]?.icon, IconSurface.DOCK,
                        slotOverride = override,
                    )
                }
            }.toMap()
        }
        railIcons = rail
        dockIcons = dock
    }

    // The drawer ends ABOVE the dock (plan §6 — the centre button must
    // stay visible and tappable to close the drawer). The dock is
    // measured live, so the drawer never overlaps it on any screen size.
    // P2.1 adds the 12px gap (mockup units) between the drawer's bottom
    // edge and the dock — in P2 it ended flush against the centre button.
    val density = LocalDensity.current
    var dockHeight by remember { mutableStateOf(0.dp) }
    val scope = rememberCoroutineScope()

    // P5.6: last time Otto itself settled on the feed page (uptime ms) —
    // the mirror echo guard below ignores Google's echoes for 200 ms
    // after it.
    var lastFeedSettleMs by remember { mutableStateOf(0L) }

    // P5.1 (D32): drive the overlay from the pager — startScroll when
    // a swipe begins, onScroll(progress) as it moves, endScroll when
    // it settles. The overlay's own scroll comes back the other way
    // (below), so the two stay in step.
    // P5.6: no onScroll after endScroll — the canonical protocol is
    // startScroll -> onScroll* -> endScroll, and P5.5 sent one more
    // onScroll after every endScroll. The final progress is delivered
    // BEFORE endScroll, never after it.
    // P5.9: the miniature is CLOSED (branch removed) — this is the
    // full-screen drive only.
    LaunchedEffect(pagerState) {
        var scrolling = false
        snapshotFlow { pagerState.isScrollInProgress to feedProgress }.collect { (inProgress, progress) ->
            if (inProgress && !scrolling) {
                scrolling = true
                feedClient.startScroll()
            }
            if (inProgress) {
                feedClient.setScroll(progress)
            }
            if (!inProgress && scrolling) {
                scrolling = false
                // P5.6: final value before endScroll (see above).
                feedClient.setScroll(progress)
                feedClient.endScroll()
                Log.d("FeedScroll", "settled progress=$progress")
                feedClient.dumpState("after endScroll")
                if (progress >= 1f) {
                    lastFeedSettleMs = SystemClock.uptimeMillis()
                    // P5.9 (F1, held step 6): the bridge may have died
                    // since the last visit — reconnect when landing on
                    // the feed with no overlay. connect() is a no-op
                    // when already bound.
                    if (!feedClient.connected) {
                        feedClient.connect()
                    }
                    // P5.9 (F3): re-read whether the overlay has
                    // content, so the failure note can appear if the
                    // overlay died after a good first exchange.
                    feedClient.refreshContent()
                    // P5.6: re-sync pulse (audit step 3) — after a short
                    // grace for Google's echo, re-assert the window if
                    // it reports not settled or not attached.
                    scope.launch {
                        delay(200)
                        if (feedClient.connected && pagerState.currentPage == 0 &&
                            !pagerState.isScrollInProgress && feedProgress >= 1f &&
                            (feedClient.overlayScroll < 1f || !feedClient.overlayAttached)
                        ) {
                            Log.d("FeedScroll", "re-sync pulse: overlayScroll=${feedClient.overlayScroll} overlayAttached=${feedClient.overlayAttached}")
                            feedClient.startScroll()
                            feedClient.setScroll(1f)
                            feedClient.endScroll()
                        }
                        // P5.9 (F5 / held step 5): if the echo still
                        // hasn't converged after a second grace,
                        // re-attach — re-run exchangeConfig() so Google
                        // re-creates its window from the stored layout
                        // params. The pulse stays the first attempt so
                        // the experiment stays discriminating.
                        delay(800)
                        if (feedClient.connected && pagerState.currentPage == 0 &&
                            !pagerState.isScrollInProgress && feedProgress >= 1f &&
                            (feedClient.overlayScroll < 1f || !feedClient.overlayAttached)
                        ) {
                            Log.d("FeedScroll", "re-attach: echo still not converged overlayScroll=${feedClient.overlayScroll} overlayAttached=${feedClient.overlayAttached}")
                            feedClient.resync()
                        }
                    }
                }
            }
        }
    }

    // P5.1 (D32): the overlay's own scroll comes back — a swipe
    // inside the feed reports a progress below 1, and the pager
    // animates home to match. Ignored while Otto is itself scrolling
    // (its own animation drives the overlay then), and only while the
    // feed page exists.
    // P5.6: mirror echo guard (audit §3) — Google echoes the progress
    // back, and a late echo can arrive after Otto already settled on
    // the feed page; ignore echoes for 200 ms after Otto's own
    // settle-to-feed so the pager is never yanked home unprompted.
    // P5.9 (F8): hardened — an echo is mirrored only when it is FRESH
    // (arrived within the last 500 ms; a value re-collected after an
    // effect restart can be minutes stale) and only after TWO
    // consecutive sub-1 echoes (a single spurious echo, like the 0.26
    // in the P5.6 bug report, cannot yank the pager). A genuine swipe
    // home inside the feed produces a stream of echoes, so the second
    // arrives within milliseconds; Back always moves the pager home
    // regardless. The miniature branch is gone (P5.9: closed).
    LaunchedEffect(feedClient) {
        // P5.9 (F8): consecutive fresh sub-1 echoes seen since the
        // last >= 1 echo (or since the mirror stopped being usable).
        var subOneEchoes = 0
        snapshotFlow { feedClient.overlayScroll }.collect { progress ->
            if (progress >= 1f) {
                subOneEchoes = 0
                return@collect
            }
            // P5.9 (F8): freshness — lastEchoMs is uptime ms of the
            // last echo; 0 means no echo has ever arrived.
            val echoAgeMs = SystemClock.uptimeMillis() - feedClient.lastEchoMs
            if (echoAgeMs > 500) {
                subOneEchoes = 0
                return@collect
            }
            if (feedOffset == 1 && pagerState.currentPage == 0 &&
                !pagerState.isScrollInProgress
            ) {
                if (SystemClock.uptimeMillis() - lastFeedSettleMs < 200) {
                    Log.d("FeedMirror", "ignoring echo $progress within guard window")
                } else if (++subOneEchoes < 2) {
                    Log.d("FeedMirror", "first sub-1 echo $progress — waiting for a second before mirroring")
                } else {
                    subOneEchoes = 0
                    pagerState.animateScrollToPage(1)
                }
            } else {
                subOneEchoes = 0
            }
        }
    }

    // P5.1 (D32): Back on the feed page goes home, not out of Otto.
    // The swipe itself closes the overlay (the scroll flow drives
    // setScroll(0)), so the handler only has to move the pager.
    BackHandler(enabled = feedOffset == 1 && pagerState.currentPage == 0) {
        scope.launch { pagerState.animateScrollToPage(1) }
    }

    // P5.10 (item 6): a per-app icon change or reset re-resolves ONLY
    // that app — the old path bumped packVersion, which re-ran the
    // whole drawer load (a PackageManager query + a per-app icon
    // decode for hundreds of apps) plus the rail/dock re-resolution,
    // so every change and reset felt slow. The targeted resolve runs
    // on IO (the override store is read live, so the new pick is
    // picked up at once) and patches the one entry in place; the
    // order never changes, so the sorted list needs no re-sort.
    // Patching drawerApps re-derives appById and re-runs the
    // rail/dock effect (it keys on drawerApps), so the canvas, rail
    // and dock all show the new icon at once. A pack SELECTION change
    // still bumps packVersion (the full reload) — only the per-app
    // override paths use this.
    fun refreshDrawerAppIcon(app: DrawerApp) {
        scope.launch {
            val component = componentForAppId(app.id) ?: return@launch
            val fresh = withContext(Dispatchers.IO) {
                val systemIcon = runCatching {
                    context.packageManager.getActivityIcon(component)
                }.getOrNull()
                iconResolver.resolveIcon(component, systemIcon, IconSurface.DRAWER, 192)
            }
            val current = drawerApps ?: return@launch
            drawerApps = current.map {
                if (it.id == app.id) it.copy(icon = fresh) else it
            }
            // P106 (F23): the canvas keeps its own CANVAS-resolved
            // copy — patch it too, or the canvas keeps the old icon.
            val freshCanvas = withContext(Dispatchers.IO) {
                val systemIcon = runCatching {
                    context.packageManager.getActivityIcon(component)
                }.getOrNull()
                iconResolver.resolveIcon(component, systemIcon, IconSurface.CANVAS, 192)
            }
            val currentCanvas = canvasApps ?: return@launch
            canvasApps = currentCanvas.map {
                if (it.id == app.id) it.copy(icon = freshCanvas) else it
            }
        }
    }

    // P5.23 (D145): apply a rename IMMEDIATELY — patch the label
    // in the loaded lists in place, synchronously, no IO. Saving
    // used to rely on labelVersion++ alone, which re-ran the drawer
    // load — a PackageManager query + per-app icon decode for
    // hundreds of apps (~3s) — before the new label could show
    // (Robert's P5.22 re-test). The load still re-runs (the
    // labelVersion bump stays as the convergence path) and
    /** The system label for one app — the rename fallback when the override is cleared. */
    // Fix-2: declared BEFORE applyRenameImmediately — Kotlin local
    // functions must be declared before use (the P5.23 push-1 build
    // called it from above and failed compile).
    fun systemLabelFor(app: DrawerApp): String? {
        val component = componentForAppId(app.id) ?: return null
        return runCatching {
            context.packageManager.getActivityInfo(component, 0)
                .loadLabel(context.packageManager).toString()
        }.getOrNull()
    }

    // re-resolves to the same state; this patch is what the user
    // sees at once. Mirrors refreshDrawerAppIcon, which patches one
    // drawerApps entry in place for the same reason ("the full
    // reload felt slow"). Patching drawerApps re-derives appById,
    // so the canvas, rail and dock all show the new label at once
    // too — and the re-sort settles its sort position at once.
    fun applyRenameImmediately(app: DrawerApp, name: String) {
        val current = drawerApps ?: return
        // A blank name clears the override (LabelOverrideStore.set
        // removes it) — the label falls back to the system name,
        // read here in one shot, not via the full reload.
        val newLabel = if (name.isBlank()) {
            systemLabelFor(app) ?: app.label
        } else {
            name
        }
        val patched = current.map { if (it.id == app.id) it.copy(label = newLabel) else it }
        val entries = patched.map { AppEntry(id = it.id, label = it.label) }
        val sorted = runCatching { ottoSortApps(entries) }.getOrNull() ?: entries
        val byId = patched.associateBy { it.id }
        drawerApps = sorted.mapNotNull { byId[it.id] }
        // P106 (F23): the canvas list carries the same labels —
        // patch it too, or the canvas keeps the old label until
        // the next full reload.
        canvasApps?.let { apps ->
            canvasApps = apps.map { if (it.id == app.id) it.copy(label = newLabel) else it }
        }
        drawerEntries = sorted
        drawerLetterIndex = runCatching { ottoLetterIndex(sorted) }.getOrNull()
            ?: List(26) { -1L }
    }

    // P115 (D164): place a pin request on the user's chosen
    // surface. accept() is called ONCE, after the choice, never
    // before the dialog — and still called when the shortcut is
    // already pinned (a new icon is created). On false the request
    // was canceled: place nothing. A full canvas / full rail
    // declines before accept() (place nothing, no record). The
    // record is persisted first, then the placement is written, so
    // a tile never points at a missing record.
    fun placeWebShortcut(request: LauncherApps.PinItemRequest, destination: String) {
        val info = request.shortcutInfo ?: run { shortcutState.pinRequest = null; return }
        if (destination == "rail") {
            val free = (FIRST_ADDED_RAIL_SLOT until MAX_RAIL_APPS).firstOrNull { index ->
                assignments[AssignmentSlots.rail(index)] == null
            } ?: run { shortcutState.pinRequest = null; return }
        }
        if (destination == "canvas") {
            val cols = settings.canvasGridSize.columns
            val rows = canvasRows(settings.canvasGridSize)
            val hasCell = firstFreeCell(canvasItems, canvasPage, cols, rows) != null ||
                firstFreeCell(canvasItems, 1 - canvasPage, cols, rows) != null
            if (!hasCell) { shortcutState.pinRequest = null; return }
        }
        if (!request.accept()) { shortcutState.pinRequest = null; return }
        shortcutState.pinRequest = null
        scope.launch {
            val recordId = UUID.randomUUID().toString()
            val iconPath = withContext(Dispatchers.IO) {
                cacheShortcutIcon(context, recordId, info)
            }
            val record = WebShortcutRecord(
                id = recordId,
                shortcutId = info.id,
                packageName = info.`package`,
                label = info.shortLabel?.toString()
                    ?: info.longLabel?.toString()
                    ?: "Shortcut",
                intentUri = info.intent?.toUri(Intent.URI_INTENT_SCHEME) ?: "",
                iconPath = iconPath ?: "",
            )
            shortcutState.store.add(record)
            shortcutState.shortcuts = shortcutState.store.all()
            shortcutState.iconVersion++
            when (destination) {
                "canvas" -> {
                    val cols = settings.canvasGridSize.columns
                    val rows = canvasRows(settings.canvasGridSize)
                    val page = canvasPage
                    val cell = firstFreeCell(canvasItems, page, cols, rows)
                        ?: firstFreeCell(canvasItems, 1 - page, cols, rows)
                    if (cell != null) {
                        val targetPage =
                            if (firstFreeCell(canvasItems, page, cols, rows) != null) page
                            else 1 - page
                        saveCanvas(
                            canvasItems + CanvasItemData.shortcutItem(
                                recordId, targetPage, cell.first, cell.second,
                            ),
                        )
                    }
                }
                "drawer" -> {
                    val key = "shortcut:$recordId"
                    if (key !in drawerPinned) {
                        drawerPinnedStore.set((drawerPinned + key).toList())
                        drawerPinned = drawerPinnedStore.all().toSet()
                    }
                }
                "rail" -> {
                    val slot = (FIRST_ADDED_RAIL_SLOT until MAX_RAIL_APPS).firstOrNull { index ->
                        assignments[AssignmentSlots.rail(index)] == null
                    } ?: return@launch
                    assignmentStore.set(
                        AssignmentSlots.rail(slot),
                        AssignmentTargets.shortcut(recordId),
                    )
                    assignments = assignmentStore.all()
                }
            }
        }
    }

    // P115 (D164): remove a web shortcut everywhere it is placed.
    // There is NO launcher-side unpin call in the framework
    // (LauncherApps exposes no unpin; ShortcutManager's pin APIs are
    // owner-side, Chrome's) — removal deletes Otto's record + the
    // cached icon file + the custom-icon override only, and clears
    // every placement (canvas item, rail slot + its slot override,
    // drawer pin). Chrome's pinned shortcut stays pinned at system
    // level and still appears in Chrome's D40 long-press menu rows.
    fun removeWebShortcut(recordId: String) {
        val key = "shortcut:$recordId"
        val record = shortcutState.byId[recordId]
        shortcutState.store.remove(recordId)
        if (record != null) deleteShortcutIconFile(record.iconPath)
        val override = iconOverrideStore.getByKey(key)
        deletePhotoFileIfAny(override)
        iconOverrideStore.clearByKey(key)
        if (canvasItems.any { it.kind == "shortcut" && it.reference == key }) {
            saveCanvas(canvasItems.filter { !(it.kind == "shortcut" && it.reference == key) })
        }
        var railChanged = false
        for (index in 0 until MAX_RAIL_APPS) {
            val slot = AssignmentSlots.rail(index)
            if (assignments[slot] == key) {
                val oldSlotIcon = slotIconStore.get(slot)
                deletePhotoFileIfAny(oldSlotIcon)
                slotIconStore.clear(slot)
                assignmentStore.clear(slot)
                railChanged = true
            }
        }
        if (railChanged) {
            assignments = assignmentStore.all()
            slotIconVersion++
        }
        if (key in drawerPinned) {
            drawerPinnedStore.set((drawerPinned - key).toList())
            drawerPinned = drawerPinnedStore.all().toSet()
        }
        shortcutState.shortcuts = shortcutState.store.all()
        shortcutState.iconVersion++
    }

    // P4.2 (D30): the system photo picker for "Pick a photo" — no
    // permission needed, the picker hands Otto the image. The result
    // handler crops the photo square, saves it to the app's private
    // files, writes the "photo:..." override for the target app, and
    // refreshes every surface. Registered here (always composed), not
    // in the sheet — the sheet is gone by the time the picker returns.
    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        val target = photoTargetApp
        photoTargetApp = null
        // P5 (D56): the same picker for a SLOT — the photo is saved
        // under the slot's own file and written as the slot override.
        val targetSlot = photoTargetSlot
        photoTargetSlot = null
        if (uri != null && targetSlot != null) {
            scope.launch {
                val path = withContext(Dispatchers.IO) {
                    saveSlotPhoto(context, targetSlot, uri)
                }
                if (path != null) {
                    val old = slotIconStore.get(targetSlot)
                    slotIconStore.set(targetSlot, "photo:$path")
                    deletePhotoFileIfAny(old)
                    slotIconVersion++
                }
                slotIconTarget = null
            }
            return@rememberLauncherForActivityResult
        }
        if (uri != null && target != null) {
            // P115 (D164): a shortcut tile's photo pick writes the
            // "photo:..." override on the string key, like the pack
            // pick above (the app path needs a ComponentName and
            // would no-op here).
            if (target.id.startsWith("shortcut:")) {
                scope.launch {
                    val path = withContext(Dispatchers.IO) {
                        saveCroppedPhoto(context, target, uri)
                    }
                    if (path != null) {
                        val old = iconOverrideStore.getByKey(target.id)
                        iconOverrideStore.setByKey(target.id, "photo:$path")
                        deletePhotoFileIfAny(old)
                        shortcutState.iconVersion++
                    }
                    changeIconApp = null
                }
                return@rememberLauncherForActivityResult
            }
            val component = componentForAppId(target.id)
            if (component != null) {
                scope.launch {
                    val path = withContext(Dispatchers.IO) {
                        saveCroppedPhoto(context, target, uri)
                    }
                    if (path != null) {
                        val old = iconOverrideStore.get(component)
                        iconOverrideStore.set(component, "photo:$path")
                        deletePhotoFileIfAny(old)
                        // P5.10 (item 6): the targeted refresh, not
                        // the pack trigger — the full drawer reload
                        // made every photo pick feel slow.
                        refreshDrawerAppIcon(target)
                    }
                    changeIconApp = null
                }
            }
        }
    }

    // P3.3 (D20): open the app for a tappable default — time → Clock,
    // date → Calendar, Talk → Phone. The PackageManager work (candidate
    // queries + icon decodes) runs on the IO thread; a non-null result
    // means the user must pick, and the sheet opens for that kind.
    fun openDefault(kind: DefaultAppKind) {
        scope.launch {
            val pick = withContext(Dispatchers.IO) {
                resolveDefaultOpen(context, assignmentStore, kind)
            }
            if (pick != null) defaultPick = kind to pick
        }
    }

    // P4.1 (D20): the Settings app-defaults rows open the SAME picker
    // sheet — but always, even when a remembered choice or a system
    // default exists, because the user is choosing explicitly, not
    // tapping through. The pick stores into the kind's slot exactly
    // as the tap flow does (see the defaultPick sheet below).
    fun openDefaultPicker(kind: DefaultAppKind) {
        scope.launch {
            val candidates = withContext(Dispatchers.IO) {
                queryDefaultCandidates(context, kind)
            }
            if (candidates.isNotEmpty()) defaultPick = kind to candidates
        }
    }

    // P1.1 fix 2/6: tell the activity whenever the wallpaper state changes
    // (loaded, failed, or changed on resume) so it can switch the window
    // wallpaper flag. Only after a real load attempt — the initial null
    // (not loaded yet) must not be mistaken for "no wallpaper", or the
    // window format would flip-flop on every startup. P2.5: the
    // status-bar icon colour is NOT set here any more — it follows the
    // actual background behind the status bar via WallpaperColors
    // (MainActivity), never the theme alone and never the bitmap.
    LaunchedEffect(wallpaper, wallpaperLoaded) {
        if (wallpaperLoaded) onWallpaperChanged?.invoke(wallpaper)
    }

    // P4.1 (D22): the long-press home menu only opens from the home
    // screen itself — never over the drawer, the Settings page, or a
    // picker sheet. The detector (below, on the wallpaper layer) is
    // keyed on this, so it installs only when the home screen is the
    // top surface. P5: the canvas states join the gate — no menu
    // while a canvas sheet, a move drag or the overview is open.
    val homeMenuEnabled = !drawerOpen && !settingsOpen &&
        pickerSlot == null && !railAddOpen && defaultPick == null && !homeMenuOpen &&
        moveItemId == null && canvasMenuItem == null &&
        canvasFolderItem == null && !overviewOpen &&
        railMenuApp == null && !railReorderMode && slotIconTarget == null &&
        !addAppPickerOpen && newCanvasFolderApp == null
    // P5.11 (D72 sixth refinement): the page indicator shows only on
    // the home pages — never in the drawer, never over open
    // cards/sheets. Same gate as the home menu, minus the move-mode
    // condition: the indicator stays while an item is being moved
    // (it shows which page the drag is on).
    val indicatorAllowed = !drawerOpen && !settingsOpen &&
        pickerSlot == null && !railAddOpen && defaultPick == null && !homeMenuOpen &&
        canvasMenuItem == null &&
        canvasFolderItem == null && !overviewOpen &&
        railMenuApp == null && !railReorderMode && slotIconTarget == null &&
        !addAppPickerOpen && newCanvasFolderApp == null
    val homeMenuGesture = Modifier.pointerInput(homeMenuEnabled) {
        if (homeMenuEnabled) {
            detectTapGestures(onLongPress = { offset ->
                // P106 (F27): the home menu is a floating popup
                // now — it anchors to the press, left of it, so
                // it never covers the rail. The wallpaper layer
                // fills the root Box, so the press offset is
                // already in root coordinates.
                homeMenuAnchor = IntRect(
                    offset.x.roundToInt(), offset.y.roundToInt(),
                    offset.x.roundToInt() + 1, offset.y.roundToInt() + 1,
                )
                homeMenuOpen = true
            })
        }
    }

    // P5 (D61): the pinch overview — a two-finger pinch-in on the
    // home screen opens the overview. The detector waits for a
    // SECOND finger before consuming anything, so single-finger
    // swipes (the canvas pager, the drawer, the rail) pass through
    // untouched; once two fingers are down it tracks their distance
    // and opens the overview when the pinch-in ratio crosses 0.75.
    // It installs only when home is the top surface (same gate as
    // the long-press menu).
    val pinchGesture = Modifier.pointerInput(homeMenuEnabled) {
        if (!homeMenuEnabled) return@pointerInput
        awaitPointerEventScope {
            while (true) {
                // The first finger — a tap or a scroll until a second
                // finger joins it.
                awaitFirstDown(requireUnconsumed = false)
                var secondDown: Boolean = false
                var startDistance: Float? = null
                var opened = false
                while (true) {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.filter { it.pressed }
                    if (pressed.size < 2) {
                        if (pressed.isEmpty()) break
                        if (!secondDown) {
                            // Still one finger — a tap or a scroll,
                            // not a pinch; wait for the second finger
                            // or the lift, consuming nothing.
                            continue
                        }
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
                        overviewOpen = true
                        opened = true
                    }
                    event.changes.forEach { it.consume() }
                }
            }
        }
    }

    // P4.1 (D4): the theme wraps everything — home, Settings, sheets.
    // The scheme follows settings.theme (Follow system / Light /
    // Dark) with the dynamic system accent and the true-black dark.
    OttoTheme(themeMode = settings.theme, themeFamily = settings.themeFamily, strength = settings.strength, themeVersion = wallpaperVersion, fontFamily = appFontFamily) {
    // P5.10 (rail drag audit step 6): tap-outside exits rail reorder
    // mode — a tap anywhere on home (outside the rail's own tiles,
    // which have no click in reorder mode) ends the mode. The
    // detector only fires on taps, so drags and swipes pass through
    // untouched; Done and Back are the other two exits.
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(railReorderMode) {
                if (railReorderMode) {
                    detectTapGestures(onTap = { railReorderMode = false })
                }
            },
    ) {
        // P106 push 4 (dex guard): the widget-add flow lives
        // HERE, inside the screen body — not at the HomeScreen
        // top level. The outer lambda that builds this content
        // lambda exceeded 255 registers in push 3 (257): it holds
        // every HomeScreen local the body closes over live at
        // once. These states/launchers are used only inside the
        // body, so owning them here drops them from the outer
        // capture. Do NOT move them back up.

        // P5 (D23): the widget id awaiting a bind result.
        var pendingWidgetId by remember { mutableStateOf<Int?>(null) }
        // P106 (F33): the widget id + provider info awaiting a
        // configure result — the configure activity runs after a
        // successful bind, and the widget is placed only on
        // RESULT_OK; a cancel deletes the id (no leaked id, no
        // empty widget).
        var pendingConfigureId by remember { mutableStateOf<Int?>(null) }
        var pendingConfigureInfo by remember { mutableStateOf<AppWidgetProviderInfo?>(null) }
        // P5.19 (D111): the own widget picker — the sheet state. The
        // picker replaces the system ACTION_APPWIDGET_PICK intent:
        // grouped by app, expand-down, previews where supplied, and the
        // existing bind chain (widgetBindLauncher) places the pick.
        // pendingWidgetTarget says where the pick goes — the canvas
        // (the default) or the clock slot (D131).
        var widgetPickerOpen by remember { mutableStateOf(false) }
        var widgetPickerTitle by remember { mutableStateOf("Add widget") }
        var widgetPickerFilter by remember { mutableStateOf<Pair<Int, Int>?>(null) }
        var pendingWidgetTarget by remember { mutableStateOf("canvas") }
        var pendingWidgetRebindItemId by remember { mutableStateOf<String?>(null) }

        // P5.19 (D111/D131): place a bound widget id — on the canvas, or
        // in the clock slot when the pick came from the clock menu. A
        // clock pick replaces the previous replacement (its host id is
        // deleted first). The target resets to the canvas after every
        // placement, so a stale target can never send the next canvas
        // pick to the clock.
        fun placePickedWidget(widgetId: Int, info: AppWidgetProviderInfo) {
            if (pendingWidgetRebindItemId != null) {
                val rebindId = pendingWidgetRebindItemId
                pendingWidgetRebindItemId = null
                saveCanvas(canvasItems.map {
                    if (it.id == rebindId) it.copy(reference = "$widgetId") else it
                })
                return
            }
            if (pendingWidgetTarget == "clock") {
                val old = clockReplacementId
                if (old != ClockWidgetStore.NONE) widgetHost.deleteAppWidgetId(old)
                clockWidgetStore.setWidgetId(widgetId)
                clockReplacementId = widgetId
            } else {
                addWidgetToCanvas(widgetId, info)
            }
            pendingWidgetTarget = "canvas"
        }

        // P106 (F33): the widget configure + re-configure launchers —
        // registered here (always composed), next to the bind launcher.
        // A provider with a configure activity (info.configure != null)
        // gets its settings opened after a successful bind, before the
        // widget is placed: RESULT_OK places it, anything else deletes
        // the allocated id so nothing leaks and no empty widget lands.
        // The re-configure launcher opens the same settings for an
        // already-placed widget from its canvas menu — the widget stays
        // put, so its result needs no handling. Declared before the bind
        // launcher: the bind result calls maybeConfigureWidget below.
        val widgetConfigureLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            val id = pendingConfigureId
            val info = pendingConfigureInfo
            pendingConfigureId = null
            pendingConfigureInfo = null
            if (result.resultCode == Activity.RESULT_OK && id != null && info != null) {
                placePickedWidget(id, info)
            } else if (id != null) {
                widgetHost.deleteAppWidgetId(id)
            }
        }
        val widgetReconfigureLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult(),
        ) { /* already placed: nothing to do on return */ }

        // P106 (F33): the configure intent for a widget id — explicit
        // component (the provider's declared configure activity) plus
        // the allocated id, per the standard widget-host flow.
        fun widgetConfigureIntent(widgetId: Int, info: AppWidgetProviderInfo): Intent {
            return Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE).apply {
                component = info.configure
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
            }
        }

        // P106 (F33): after a bind succeeds, open the provider's
        // configure activity when it has one; place the widget only
        // after the user confirms (RESULT_OK). No configure activity
        // means place at once, as today. Covers both bind branches
        // (direct bind and the bind launcher) and both targets
        // (canvas and the clock slot — placePickedWidget owns that).
        fun maybeConfigureWidget(widgetId: Int, info: AppWidgetProviderInfo) {
            val configure = info.configure
            if (configure != null) {
                pendingConfigureId = widgetId
                pendingConfigureInfo = info
                widgetConfigureLauncher.launch(widgetConfigureIntent(widgetId, info))
            } else {
                placePickedWidget(widgetId, info)
            }
        }

        // P106 (F33): open the settings of an already-placed widget
        // from its canvas menu (the Settings row) — same intent, no
        // placement involved.
        fun openWidgetConfigure(widgetId: Int) {
            val info = widgetManager.getAppWidgetInfo(widgetId) ?: return
            if (info.configure == null) return
            widgetReconfigureLauncher.launch(widgetConfigureIntent(widgetId, info))
        }

        // P5 (D23): the widget bind + pick launchers — registered here
        // (always composed), not in a sheet. The bind launcher is
        // declared first: the pick launcher's result handler calls it
        // (a local val must be declared before its use, even inside a
        // lambda). The pick returns the allocated id; when the provider
        // info is present the widget goes through maybeConfigureWidget
        // (P106 F33 — its configure activity first when it has one)
        // and lands on the canvas at once when it has none. When
        // it is not bound yet (Otto is not the default launcher) the
        // bind flow runs; a failed or cancelled pick releases the id so
        // it never leaks.
        // P5.19 (D111): the system picker is gone — the own picker sheet
        // (WidgetPickerSheet, below) picks, and this bind launcher is
        // the only system dialog left: the first-time bind per provider.
        // A bound id lands through maybeConfigureWidget (P106 F33 —
        // configure first when the provider has one), then
        // placePickedWidget (canvas or clock).
        val widgetBindLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            val id = pendingWidgetId
            pendingWidgetId = null
            if (result.resultCode == Activity.RESULT_OK && id != null) {
                val info = widgetManager.getAppWidgetInfo(id)
                if (info != null) maybeConfigureWidget(id, info)
                else widgetHost.deleteAppWidgetId(id)
            } else if (id != null) {
                widgetHost.deleteAppWidgetId(id)
            }
        }

        // P121 (D48): tap a restored-but-unbound widget placeholder to
        // bind it (Nova pattern). The provider comes from the sidecar
        // (WidgetProviderStore) the restore wrote; the existing bind
        // chain (bindAppWidgetIdIfAllowed, else the bind launcher, then
        // maybeConfigureWidget) runs, and placePickedWidget updates the
        // item's reference instead of adding a new item. Placed after
        // the bind launcher (not after openWidgetConfigure): the body
        // calls widgetBindLauncher, which is declared here — a local
        // fun cannot reference a later local val.
        fun rebindWidgetPlaceholder(item: CanvasItemData) {
            val provider = widgetProviderStore.providerFor(item.id)
                ?.let { ComponentName.unflattenFromString(it) } ?: return
            val id = widgetHost.allocateAppWidgetId()
            pendingWidgetRebindItemId = item.id
            if (widgetManager.bindAppWidgetIdIfAllowed(id, provider)) {
                widgetManager.getAppWidgetInfo(id)?.let { maybeConfigureWidget(id, it) }
            } else {
                pendingWidgetId = id
                widgetBindLauncher.launch(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).apply {
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, provider)
                })
            }
        }

        // P5.19 (D111): open the own widget picker for a new canvas
        // widget — grouped by app, expand-down, previews where
        // supplied. No system intent any more.
        fun launchWidgetPicker() {
            pendingWidgetTarget = "canvas"
            widgetPickerTitle = "Add widget"
            widgetPickerFilter = null
            widgetPickerOpen = true
        }

        // P5.19 (D131): open the own widget picker filtered to the clock
        // slot — only widgets whose minimum size fits the slot (in dp;
        // the measured slot in px, or the 200x110 dp fallback when the
        // clock was never measured) are offered.
        fun launchClockWidgetPicker() {
            val densityValue = context.resources.displayMetrics.density
            val slotWpx = if (clockSlotSizePx.width > 0) clockSlotSizePx.width
                else (200f * densityValue).toInt()
            val slotHpx = if (clockSlotSizePx.height > 0) clockSlotSizePx.height
                else (110f * densityValue).toInt()
            pendingWidgetTarget = "clock"
            widgetPickerTitle = "Replace clock"
            widgetPickerFilter = (slotWpx / densityValue).toInt() to (slotHpx / densityValue).toInt()
            widgetPickerOpen = true
        }

        // P2.1: mockup scale for the drawer (12px gap + 12px corner
        // radius, Mockup.kt) — same pattern as Dock and Rail.
        val s = mockScale(maxWidth)

        // P2.2 (D27): the drawer is inset below the status bar — the
        // phone reports the status-bar height through WindowInsets, so
        // the panel draws to the phone's correct size and shape and its
        // full outline stays visible. (P2.1's .statusBarsPadding()
        // inside Drawer only inset the CONTENT, not the panel — the
        // panel itself still ran to y=0 and its top border ran off the
        // edge, Robert's P2.1 screenshot.)
        val statusBarTop = WindowInsets.statusBars.asPaddingValues()
            .calculateTopPadding()
        // P5.23 (fix 2 — Robert's P5.22 re-test: the drawer card went
        // up off the top of the screen, its rounded top corners
        // clipped away). The plain status-bars inset reports 0 while
        // the status bar is hidden — Otto hides it by default
        // (statusBarVisible=false, MainActivity) — so the card sat
        // at y=0. The 24.dp floor IS the status-bar height, so it
        // covers the hidden state; the card's rounded corners stay
        // visible top and bottom. Only the drawer card uses this —
        // the clock and the other statusBarTop uses keep the plain
        // inset. Fix-2: the Compose statusBarsIgnoringVisibility
        // inset is not in this project's Compose BOM (2024.10.01),
        // so the floor carries the hidden state instead.
        // P102 (F2): the 24.dp floor is NOT enough on its own — the
        // hole-punch camera cutout's bottom edge sits below 24.dp,
        // so the panel's top line ran under it (F2 screenshot: the
        // drawer top at ~24.dp, under the cutout). The cutout's
        // bottom edge (0 when there is no top cutout) joins the
        // maxOf; the 24.dp floor stays as a minimum. P102 (F1)
        // shares this cause: statusBarTop is 0 while the status
        // bar is hidden, so every floating menu's top clamp (topInset
        // + 8.dp) also sat under the cutout — every floating menu
        // takes drawerTop as its topInset, so the same cutout
        // edge bounds them too.
        // Mechanism (P102 push 1 fix): the Compose inset
        // WindowInsets.displayCutout needs Compose 1.8+ (it joined
        // the default inset set in 1.8.0-alpha08) and this project's
        // BOM is 2024.10.01 (Compose 1.7.5) — CI failed compile on
        // it (unresolved reference, run 47707406940). The Android
        // View API reads the same edge with no Compose version
        // dependency: rootWindowInsets.displayCutout.safeInsetTop
        // is the cutout's bottom edge in px (0 with no top cutout),
        // API 28+ guarded.
        val cutoutTop = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val cutoutPx = LocalView.current.rootWindowInsets?.displayCutout?.safeInsetTop ?: 0
            with(LocalDensity.current) { cutoutPx.toDp() }
        } else {
            0.dp
        }
        val drawerTop = maxOf(
            statusBarTop,
            24.dp,
            cutoutTop,
        )

        // P4.1: the Settings page replaces home while open (the
        // sheets below still render above it — the app-defaults rows
        // open the DefaultAppPickerSheet from Settings).
        // P4.8 (D92): the wallpaper is drawn ALWAYS — behind home
        // AND behind the Settings page, so the Settings cards have
        // a live blurred wallpaper to frost over. It used to live
        // in the home-only branch below, which left Settings on a
        // solid background with nothing to blur.
        // Wallpaper drawn INSIDE Compose (D9/D14 — system wallpaper, never
        // dimmed, full brightness in BOTH light and dark themes). Haze
        // cannot blur the window background, so the drawable is drawn here
        // and marked as the blur source for every frosted panel.
        if (wallpaper != null) {
            Image(
                bitmap = wallpaper,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                // P4.1 (D21): the dark-mode wallpaper dimming toggle
                // (OFF by default). When on, Otto dims its OWN drawn
                // wallpaper in dark mode — a 40% black tint with a
                // Darken blend, the same 0.6× the system applied to the
                // wallpaper it drew (P2.5). The tint is part of the
                // wallpaper's own drawing, so the Haze blur samples the
                // dimmed wallpaper too and the panels stay consistent
                // with it. When Otto cannot read the wallpaper (no grant
                // / live wallpaper) the system draws it and this toggle
                // cannot affect it — the batch checklist tests it, and
                // the P2.5 system-dim theory stays UNPROVEN.
                colorFilter = if (settings.dimming && isDark) {
                    ColorFilter.tint(Color.Black.copy(alpha = 0.4f), BlendMode.Darken)
                } else {
                    null
                },
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(hazeState)
                    .then(homeMenuGesture)
                    .then(pinchGesture),
            )
        } else {
            // P1.1 fix 2: transparent, not the old #161616 fill — when no
            // static bitmap could be read, MainActivity sets
            // FLAG_SHOW_WALLPAPER so the system draws the (live) wallpaper
            // behind this surface. A transparent fallback lets it show
            // through; if the flag ever fails, the black window background
            // shows instead, which is no worse than the old fallback.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Transparent)
                    .hazeSource(hazeState)
                    .then(homeMenuGesture)
                    .then(pinchGesture),
            )
        }

        // P5 (D65/D57): Back exits a move drag or the rail reorder
        // mode first — it never closes home itself.
        BackHandler(enabled = moveItemId != null) { moveItemId = null }
        BackHandler(enabled = railReorderMode) { railReorderMode = false }

        // P121 (D48): re-read every store after a restore — the restore
        // writes the stores directly, so HomeScreen's remembered state
        // must be re-loaded from them, and the derived loads re-run.
        fun reloadAfterRestore() {
            settings = settingsStore.all()
            assignments = assignmentStore.all()
            hiddenApps = hiddenAppsStore.all()
            canvasItems = canvasStore.all()
            folders = foldersStore.all()
            drawerOrder = drawerOrderStore.all()
            drawerPinned = drawerPinnedStore.all().toSet()
            shortcutState.shortcuts = shortcutState.store.all()
            clockReplacementId = clockWidgetStore.widgetId().takeIf {
                it != ClockWidgetStore.NONE && widgetManager.getAppWidgetInfo(it) != null
            } ?: ClockWidgetStore.NONE
            iconResolver.refreshPacks()
            packVersion++
            packageVersion++
            customFontVersion++
            labelVersion++
            slotIconVersion++
        }

        if (settingsOpen) {
            SettingsScreen(
                settings = settings,
                store = settingsStore,
                onSettingsChanged = { settings = it },
                // P5.19 (D112): a font import/removal re-resolves the
                // theme-level font (appFontFamily above).
                onCustomFontChanged = { customFontVersion++ },
                // P5.28 (D152): a shape pick re-resolves every
                // surface through the pack trigger (the resolver
                // reads the new shape during the same composition).
                onIconShapeChanged = { packVersion++ },
                onRestored = { reloadAfterRestore() },
                defaultAppLabels = defaultAppLabels,
                onDefaultAppClick = ::openDefaultPicker,
                onDefaultAppReset = { kind ->
                    assignmentStore.clear(kind.slot)
                    assignments = assignmentStore.all()
                },
                // P4.2 (D29/D31): the installed packs, the four pack
                // slots (from the assignment store) and the writer —
                // a pick writes the slot, then refreshes every
                // surface through the pack trigger.
                iconPacks = iconPacks,
                packSelections = assignments,
                onPackSelected = { slot, value ->
                    if (value == null) assignmentStore.clear(slot)
                    else assignmentStore.set(slot, value)
                    assignments = assignmentStore.all()
                    iconResolver.refreshPacks()
                    packVersion++
                },
                // P4.2 (D43): the hidden apps with labels, and the
                // unhide writer.
                hiddenApps = hiddenAppEntries,
                onUnhideApp = { id ->
                    hiddenAppsStore.unhide(id)
                    hiddenApps = hiddenAppsStore.all()
                },
                onBack = { settingsOpen = false; settingsSearchTarget = null },
                // P122 (D49 §4.3): a search result jumps to its row.
                initialSettingKey = settingsSearchTarget,
                // P4.8 (D92): the cards frost over the live wallpaper
                // behind the page, in the effective theme.
                hazeState = hazeState,
                isDark = isDark,
                screenHeight = maxHeight,
            )
        } else {
        // P2.2 (D24): while the drawer is open the clock and the rail
        // fade out with it (same 180ms as the drawer fade), so the live
        // blur samples only the wallpaper — nothing ghosts through the
        // panel. The rail's edge-swipe tab lives inside Rail, so hiding
        // Rail hides the tab too. They stay composed (state preserved:
        // the rail's scroll position, the clock's ticking), just fully
        // transparent — alpha 0 draws no pixels, so nothing shows
        // through the panel's 50%-alpha fill.
        val homeChromeAlpha by animateFloatAsState(
            targetValue = if (drawerOpen) 0f else 1f,
            animationSpec = tween(180),
            label = "homeChromeAlpha",
        )

        // P5 (D23/D46/D52 canvas half/D61/D65/D66/D68/D69/D72/D73):
        // the home canvas — the middle area below the clock, above
        // the dock, left of the rail (the glowing teal box in
        // Robert's D23 reference photo). Nothing is placed by
        // default. It fades with the rest of the home chrome while
        // the drawer is open, so the live blur samples only the
        // wallpaper.
        // P5.3 (item 1): the canvas rect is the D23 reference's
        // fractions of the screen (teal box solid edges, measured
        // from the reference: left 0.0625, top 0.2022, right 0.7442,
        // bottom 0.8051 — audit §0.3), NOT the clock/dock/rail
        // arithmetic P5 used (that put the canvas ~40dp too low and
        // too wide on every side: left flush, right 25dp too far,
        // bottom 44dp too far down). The top is anchored to the
        // reference fraction, not to a gap below the clock — the
        // reference clock is shorter than the device clock, so a
        // gap-anchored top would stay ~13dp too high. Clock hidden:
        // the old 16dp-below-status-bar top stays (no reference
        // evidence to change it). Rail hidden: the right inset goes
        // symmetric with the left (26dp).
        // P106 (D163): the rail-off canvas expansion — the canvas
        // widens into the rail's space when the rail is off OR
        // auto-hidden, and the clock grows ~10% with it. The driver
        // is the SETTING + AUTOHIDE state (settings.railVisible &&
        // railAutohideVisible) — NOT the popup-cover state
        // (popupCoversRail) and NOT sheetHidesRail: the rail also
        // hides transiently when a popup covers the strip or a
        // sheet opens, and the canvas must NOT reflow for those
        // (icons would move under the popup). Both values animate
        // on the shared 300ms tween, so the clock slide + scale
        // and the canvas widening move together, no jumps. The
        // grid keeps its column count; the cells widen.
        // Drag math reads the LIVE animated width: the canvas
        // measures its own size (onSizeChanged -> canvasSize), so
        // as the padding animates the measured size follows and
        // the drag/drop math lands on the right cell mid-animation.
        val railExpanded = !settings.railVisible || !railAutohideVisible
        val canvasEndFrac by animateFloatAsState(
            targetValue = if (railExpanded) 0.0625f else 0.256f,
            animationSpec = tween(300),
            label = "canvasEndPadding",
        )
        val clockScale by animateFloatAsState(
            targetValue = if (railExpanded) 1.1f else 1f,
            animationSpec = tween(300),
            label = "clockScale",
        )
        // P111 (F52): the clock's vertical padding — 8.dp rail-off
        // (thinner card, same width, same size growth), 12.dp
        // rail-on — on the shared 300 ms tween, same driver as
        // the scale/drop above (no second animation).
        val clockVerticalPadding by animateDpAsState(
            targetValue = if (railExpanded) 8.dp else 12.dp,
            animationSpec = tween(300),
            label = "clockVerticalPadding",
        )
        // P108 (F42): the clock slide — derived from the MEASURED
        // clock width, so the clock's CENTRE lands on the wider
        // canvas's centre rail-off. The P107 half-freed-width slide
        // preserved the clock's left-of-centre offset instead of
        // eliminating it (it moved the clock by exactly the amount
        // the canvas centre moved). clockExpandFrac is 0 rail-on,
        // 1 rail-off, derived from the already-animated
        // canvasEndFrac, so the slide IS the shared 300ms tween
        // (no second animation to drift against it) and tracks the
        // animated clockScale. Rail on: 0 — the clock stays at its
        // 18dp anchor (D23 top-left preserved). First frame
        // (width not measured yet) falls back to the P107
        // half-freed slide, the same guard pattern as :1913-1915
        // and :2366-2372.
        val maxWidthPx = with(density) { maxWidth.toPx() }
        val clockAnchorPx = with(density) { 18.dp.toPx() }
        val clockExpandFrac = ((0.256f - canvasEndFrac) / (0.256f - 0.0625f)).coerceIn(0f, 1f)
        val clockSlidePx = if (clockSlotSizePx.width > 0) {
            clockExpandFrac * (maxWidthPx * 0.5f - clockAnchorPx - clockSlotSizePx.width * clockScale / 2f)
        } else {
            (0.256f - canvasEndFrac) * 0.5f * maxWidthPx
        }
        val clockReplacementSlidePx = if (clockSlotSizePx.width > 0) {
            clockExpandFrac * (maxWidthPx * 0.5f - clockAnchorPx - clockSlotSizePx.width / 2f)
        } else {
            (0.256f - canvasEndFrac) * 0.5f * maxWidthPx
        }
        // P109 (F45): the clock's rail-off down-shift — 16dp, the low
        // end of the brief's 16–24dp range.
        // Driven by clockExpandFrac, so the drop IS the shared 300ms
        // tween — no second animation — and it returns with the rail.
        // P113 (F56): restored to 16dp in push 1, then 8dp by Robert's
        // decision (2026-12-07 19:40 EST, "Go with 8dp for a real gap"):
        // the F52 derived drop pushed the clock ~19dp too low on
        // Robert's device (cutoutTop ~59dp, not ~45-47dp) and the clock's
        // true height (~109dp visual) is ~19dp taller than the P111 model.
        // At 8dp the clock bottom lands at 70 + 108.6 = ~178.6dp against
        // a canvas top of ~186.4dp: ~8dp clearance, a real gap (the F52
        // thinning stays; the F54 pill no longer constrains the drop —
        // top-right anchor). The clock top (70dp) still clears the cutout
        // bottom (~59dp) by ~11dp.
        val clockDropDp = 8.dp
        val clockDropPx = clockExpandFrac * with(density) { clockDropDp.toPx() }
        HomeCanvas(
            pagerState = pagerState,
            items = canvasItems,
            appsById = canvasAppById,
            grid = settings.canvasGridSize,
            iconSizeDp = settings.canvasIconSize.dp,
            // P103 (D161): snap to grid cannot be turned off anymore
            // — snap is the only way. The Canvas always snaps now,
            // regardless of the stored setting (which nothing can
            // change anymore, both toggles removed).
            snapToGrid = true,
            showLabels = settings.canvasLabels,
            layoutLocked = settings.layoutLocked,
            showIndicator = settings.pageIndicator,
            indicatorAllowed = indicatorAllowed,
            feedOffset = feedOffset,
            fontFamily = appFontFamily,
            isDark = isDark,
            widgetHost = widgetHost,
            widgetManager = widgetManager,
            // P5.12 (D118): the live widget host views — the canvas
            // registers them as they are created, and the overview
            // snapshots them for the real miniatures.
            widgetHostViews = widgetHostViews,
            moveItemId = moveItemId,
            homeMenuEnabled = homeMenuEnabled,
            hazeState = hazeState,
            chromeAlpha = homeChromeAlpha * feedChromeAlpha,
            // P5.19 (D44): notification badges on the canvas icons.
            badgeCounts = badgeCounts,
            badgesOn = settings.badgesOn,
            onSizeChanged = { canvasSizePx = it },
            onCoordsChanged = { canvasCoords = it },
            onLaunchApp = { app ->
                // P115 (D164): a canvas shortcut tile — re-query live,
                // stored intent as fallback.
                if (app.id.startsWith("shortcut:")) {
                    shortcutState.byId[app.id.removePrefix("shortcut:")]?.let {
                        launchWebShortcut(context, it)
                    }
                } else {
                    val launch = app.launchIntent
                    if (launch != null) {
                        scope.launch {
                            delay(180)
                            startAppWithOttoAnimation(context, launch)
                        }
                    }
                }
            },
            onItemMenu = { item ->
                // P106 (F25): preload the shortcuts NOW, on IO —
                // the menu reads the cache and its contents
                // arrive with the shell instead of a beat later.
                // Only app items have shortcuts; folders and
                // widgets skip it.
                if (item.kind == "app") {
                    canvasAppById[item.reference]?.let { app ->
                        scope.launch(Dispatchers.IO) { preloadAppShortcuts(context, app) }
                    }
                }
                canvasMenuItem = item
            },
            onOpenFolder = { canvasFolderItem = it },
            onWidgetPlaceholderTap = { item -> rebindWidgetPlaceholder(item) },
            onMoveDrop = ::onCanvasMoveDrop,
            onMoveGrab = ::onMoveGrab,
            onWidgetResize = ::onWidgetResize,
            onMovePageChange = ::onMovePageChange,
            onMoveSwap = ::onCanvasMoveSwap,
            onMoveDropRefused = ::onCanvasMoveDropRefused,
            onPinchOverview = { overviewOpen = true },
            // P5.15 (D121): the global widget-rounded-corners
            // argument is gone — each widget carries its own flag.
            // P5.13 (D119): the canvas labels sit on the wallpaper,
            // so they follow the wallpaper hint, not the mode.
            wallpaperDark = wallpaperDark,
            onAddToFolder = ::addAppToCanvasFolder,
            onMoveModeExit = { moveItemId = null },
            // P101 (D123/D126 REVISION): a refused drop does NOT
            // close edit mode — the editor stays open (moveItemId
            // is untouched, the Done pill stays) and the pager
            // returns to the page where editing started. A manual
            // Done tap (onMoveModeExit above) does not move the
            // page. The scroll is a no-op when the refusal
            // happened on the start page itself.
            onMoveModeExitRefused = {
                val target = editStartPage + feedOffset
                if (pagerState.currentPage != target) {
                    scope.launch { pagerState.animateScrollToPage(target) }
                }
            },
            // P5.2 (D22): a long-press on empty canvas opens the home
            // menu directly — the canvas-layer detector (Canvas.kt)
            // calls this; the wallpaper detector stays the fallback
            // for presses outside the canvas.
            onEmptyCanvasLongPress = { offset ->
                // P106 (F27): the canvas press is canvas-local —
                // convert to root coordinates for the popup anchor.
                val root = canvasCoords?.localToRoot(offset) ?: offset
                homeMenuAnchor = IntRect(
                    root.x.roundToInt(), root.y.roundToInt(),
                    root.x.roundToInt() + 1, root.y.roundToInt() + 1,
                )
                homeMenuOpen = true
            },
            feedContent = { FeedPage(client = feedClient, isDark = isDark, hazeState = hazeState) },
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    top = if (settings.clockVisible) maxHeight * 0.202f else statusBarTop + 16.dp,
                    bottom = maxHeight * 0.195f,
                    start = maxWidth * 0.0625f,
                    // P106 (D163): the end padding follows the
                    // rail — 0.256f with the rail visible, 0.0625f
                    // (the old rail-off value, same as the start
                    // padding) with the rail off or auto-hidden.
                    // Animated on the shared 300ms tween (see
                    // canvasEndFrac above), so the cells reflow and
                    // the icons glide outward/inward instead of
                    // jumping. Reverses F7 (P102): the canvas now
                    // resizes with the rail, by Robert's word.
                    end = maxWidth * canvasEndFrac,
                )
                .graphicsLayer { alpha = homeChromeAlpha * feedChromeAlpha },
        )

        // P5.12 (D116): the rail auto-hides COMPLETELY whenever any
        // card/sheet is open — every sheet here is full-bleed (or
        // reaches the rail area), so if one is up the rail is gone
        // entirely, not even a sliver (the Overview sheet left a
        // sliver peeking at the right edge). Same set as the dock
        // below; computed here so the rail can use it too.
        // P5.24 (D147): hoisted ABOVE the clock block, so the bubbles
        // (inside the clockVisible block) AND the rail and dock
        // (outside it) can all read it — the val itself is unchanged,
        // and the rail behaviour is untouched. (Fix-1 put it above
        // the rail but still inside the clockVisible block, below the
        // bubbles call; fix-2 found the block closes before the rail,
        // so the rail could not see it — CI failed on the unresolved
        // reference at the rail and the dock. Declared before use, in
        // the enclosing scope, it is visible everywhere it is read.)
        // P106 (F26/F27): homeMenuOpen is NOT in this set any more
        // — the home menu is a floating popup now (F27), not a
        // sheet. The floating popups (rail/canvas/folder menus)
        // stay in the set: the bubbles' visible gate below still
        // needs them (a canvas popup hides the pills, F21).
        val fullBleedSheetOpen = pickerSlot != null ||
            railAddOpen || defaultPick != null || addAppPickerOpen ||
            railMenuApp != null || canvasMenuItem != null ||
            canvasFolderItem != null || overviewOpen ||
            changeIconApp != null || slotIconTarget != null ||
            newFolderApp != null || folderRenameTarget != null ||
            folderDeleteTarget != null || newCanvasFolderApp != null ||
            // P5.19 (D111/D131): the picker is a sheet too — the rail
            // hides while it is open. (The clock menu is a floating
            // popup now, P107 F38, so it leaves this set.)
            widgetPickerOpen
        // P106 (F26): the dock hides only for full-bleed SHEETS —
        // this set is fullBleedSheetOpen minus the floating
        // popups (railMenuApp, canvasMenuItem, canvasFolderItem)
        // and minus homeMenuOpen (a popup now, F27). The rail's
        // sheetHidesRail below still reads fullBleedSheetOpen —
        // the floating popups hide the rail only through the
        // F17 overlap test, never through this gate.
        val sheetOnlyOpen = pickerSlot != null ||
            railAddOpen || defaultPick != null || addAppPickerOpen ||
            overviewOpen ||
            changeIconApp != null || slotIconTarget != null ||
            newFolderApp != null || folderRenameTarget != null ||
            folderDeleteTarget != null || newCanvasFolderApp != null ||
            widgetPickerOpen
        // P104 (F17): the rail hides only when an open popup's
        // placed bounds actually intersect the rail strip's bounds
        // — the blanket fullBleedSheetOpen gate hid the rail for
        // ANY menu or sheet, so a canvas popup on the left unmounted
        // the rail it never touched (half 1), while a dock popup
        // that only partly covers the strip left a sliver peeking
        // beside it (half 2). The two floating-popup states
        // (railMenuApp, canvasMenuItem) no longer hide the rail by
        // themselves — only a popup whose placed rect actually
        // covers the strip does. True full-bleed sheets still hide
        // it, as before. The strip rect is the measured
        // railStripBounds (root space, the same space as the shell's
        // placement); a null strip or no popup means no overlap.
        // The rail tile's own popup clears the strip: it opens
        // leftward with an 8dp gap, while the strip's start padding
        // is s.mock(6) (~7.25dp on this screen) — so its right edge
        // sits ~0.75dp left of the strip and the rail stays.
        // P105 (F21, Robert 2026-12-06 ~22:10 EST: "Basically if
        // the rail hides those [pills] should too"): the pills
        // hide when a popup hides the rail — the same
        // popupCoversRail gate, hoisted here (above the clock
        // block) so the StatusBubbles call below can use it. The
        // canvas-popup case is unchanged: the rail stays, the
        // pills hide (1.0.3 behaviour).
        val popupRect = popupBounds
        val strip = railStripBounds
        // Plain Int bounds comparison — no Compose rect API: both rect
        // helpers tried before failed CI in this BOM. Edges are computed
        // inline here (not hoisted) so the null checks' smart cast applies.
        // P112 (F55): the P105/1.0.3 decision is overturned
        // (Robert, 2026-12-07 17:22 EST) — the rail-on always-hide
        // term is deleted: a canvas menu hides the bubbles ONLY when it
        // actually covers them, in BOTH rail states
        // (popupCoversBubbles below, the F17 cover test). The
        // rail-on hide was never cover-gated; that is why the short
        // Facebook popup hid the signal bubble with the rail on.
        // P111 (F53): gated on the rail actually being shown — when
        // the rail is disabled it leaves composition and
        // railStripBounds keeps its last on-screen value (stale);
        // without the gate a popup over that ghost rect would hide
        // the rail-off bubbles through the visible gate below.
        // (Autohide needs no guard: the strip's reported bounds
        // follow its slide off-screen, so the overlap test is
        // naturally false while autohidden.)
        val popupCoversRail = settings.railVisible && popupRect != null && strip != null &&
            (strip.rightX - strip.widthPx).roundToInt() < popupRect.right &&
            strip.rightX.roundToInt() > popupRect.left &&
            strip.topY.roundToInt() < popupRect.bottom &&
            (strip.topY + strip.heightPx).roundToInt() > popupRect.top
        // P111 (F53): the same F17 cover test for the bubbles — the
        // open popup's placed rect against the measured bubbles
        // union (signal group + pill; battery excluded, it never
        // hides). Plain Int bounds comparison, no Compose rect API,
        // as above. First frame: popupBounds is null until the menu
        // measures — the same accepted first-frame behaviour as F17.
        val popupCoversBubbles = popupRect != null && bubblesBounds != null &&
            bubblesBounds!!.left < popupRect.right && bubblesBounds!!.right > popupRect.left &&
            bubblesBounds!!.top < popupRect.bottom && bubblesBounds!!.bottom > popupRect.top
        // P4.1 (D22): the clock can be removed entirely in Settings —
        // no clock box at all, time and date both gone.
        if (settings.clockVisible && !feedSettled) {
        if (clockReplacementId != ClockWidgetStore.NONE) {
            // P5.19 (D131): the replacement widget, in the clock's
            // place — same position and padding, sized to the clock
            // slot (measured, or the 200x110 dp fallback). The
            // WidgetLongPressFrame is the same View-level long-press
            // that keeps a canvas widget from launching on
            // long-press (P5.3); here it opens the restore menu.
            // Hides with the clock (clockVisible / feedSettled).
            // key() on the id: AndroidView's factory runs once, so a
            // new pick must recreate the view.
            val slotW = if (clockSlotSizePx.width > 0) {
                with(density) { clockSlotSizePx.width.toDp() }
            } else {
                200.dp
            }
            val slotH = if (clockSlotSizePx.height > 0) {
                with(density) { clockSlotSizePx.height.toDp() }
            } else {
                110.dp
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 18.dp, top = 62.dp)
                    .size(slotW, slotH)
                    // P107 (F38): same anchor capture for the replacement widget.
                    .onGloballyPositioned { coords ->
                        clockMenuAnchor = coords.boundsInRoot().let {
                            IntRect(it.left.roundToInt(), it.top.roundToInt(), it.right.roundToInt(), it.bottom.roundToInt())
                        }
                    }
                    .graphicsLayer {
                        // P108 (F42): slide only, NO scale (a live widget surface —
                        // scaling it would distort it). The slide is the
                        // width-derived centred slide, same as the clock.
                        // P109 (F45): and it drops with the clock
                        // (clockDropPx) — the replacement sits in the
                        // clock's place, so it takes the same drop.
                        translationX = clockReplacementSlidePx
                        translationY = clockDropPx
                        alpha = homeChromeAlpha * feedChromeAlpha
                    },
            ) {
                key(clockReplacementId) {
                    AndroidView(
                        factory = { ctx ->
                            WidgetLongPressFrame(ctx).apply {
                                runCatching {
                                    val info = widgetManager.getAppWidgetInfo(clockReplacementId)
                                    val hostView = widgetHost.createView(ctx, clockReplacementId, info)
                                    addView(
                                        hostView,
                                        FrameLayout.LayoutParams(
                                            FrameLayout.LayoutParams.MATCH_PARENT,
                                            FrameLayout.LayoutParams.MATCH_PARENT,
                                        ),
                                    )
                                }
                                longPressEnabled = true
                                onWidgetLongPress = { clockMenuOpen = true }
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        } else {
        ClockBox(
            hazeState = hazeState,
            isDark = isDark,
            // P3.3 (D20): the time opens the Clock app, the date opens
            // the Calendar app — each through the default flow.
            onTimeClick = { openDefault(DefaultAppKind.CLOCK) },
            onDateClick = { openDefault(DefaultAppKind.CALENDAR) },
            // P5.19 (D131): long-press the clock — 'Replace with
            // widget…' (the menu below).
            onLongPress = { clockMenuOpen = true },
            // P4.1 (D8): the clock Settings choices — box background,
            // 24h/12h, date on/off, date format.
            boxOn = settings.clockBox,
            timeFormat = settings.clockTimeFormat,
            dateOn = settings.dateOn,
            dateFormat = settings.dateFormat,
            // P5 (D73): the font choice — the clock.
            fontFamily = appFontFamily,
            // P111 (F52): the animated vertical padding (8.dp
            // rail-off, 12.dp rail-on).
            verticalPadding = clockVerticalPadding,
            modifier = Modifier
                .align(Alignment.TopStart)
                // P1.1 fix 5: was 48dp — the box's top-right corner crowded
                // the centred camera hole punch (P1 device checklist). A
                // ~14dp nudge down clears it (Robert: "very very slightly
                // too high"). This also matches the mockup's 52px top
                // (52/340 of screen width ≈ 63dp on a 411dp-wide phone).
                // P5.3 (item 1): the clock's measured height no longer
                // sizes the canvas (the canvas is the D23 reference's
                // fractions now). P5.19 (D131): the size IS measured
                // now — the picker filter needs the clock slot.
                .padding(start = 18.dp, top = 62.dp)
                .onSizeChanged { clockSlotSizePx = it }
                // P107 (F38): capture the clock's root-space bounds for the menu anchor.
                .onGloballyPositioned { coords ->
                    clockMenuAnchor = coords.boundsInRoot().let {
                        IntRect(it.left.roundToInt(), it.top.roundToInt(), it.right.roundToInt(), it.bottom.roundToInt())
                    }
                }
                .graphicsLayer {
                    // P106 (D163): the clock grows ~10% with the
                    // rail off, slide + scale together on the
                    // shared 300ms tween — the scale pivots on
                    // the top-start corner, so the box grows
                    // rightward and downward from its anchor
                    // instead of drifting from its centre.
                    // P109 (F45): and it drops 16dp rail-off, on
                    // the same tween (clockDropPx).
                    scaleX = clockScale
                    scaleY = clockScale
                    translationX = clockSlidePx
                    translationY = clockDropPx
                    transformOrigin = TransformOrigin(0f, 0f)
                    alpha = homeChromeAlpha * feedChromeAlpha
                },
        )
        }
        // P5.21 (D138): the immersive status bubbles — battery +
        // signal, anchored to the clock (no clock, no bubbles), only
        // while the status bar is hidden, fading with the clock.
        // P5.24 (D147): they HIDE whenever a card or sheet would
        // cover them — any full-bleed sheet, the drawer, Settings,
        // or the rename sheet — instead of sitting underneath it.
        if (!settings.statusBarVisible) {
            StatusBubbles(
                hazeState = hazeState,
                isDark = isDark,
                alpha = homeChromeAlpha * feedChromeAlpha,
                railStripBounds = if (settings.railVisible) railStripBounds else null,
                // P5.27 (D150): the group follows the rail —
                // railVisible is the rail's autohide state (it
                // hides and returns with the rail), railEnabled
                // is the D22 removal toggle (when the rail is
                // gone the group moves up next to the battery,
                // P5.30 D156 — the P5.29 centred placement is
                // replaced, not kept).
                railVisible = railAutohideVisible,
                railEnabled = settings.railVisible,
                // P112 (F55): a canvas popup hides the pills ONLY
                // when it actually covers them (popupCoversBubbles —
                // the F17 cover test against the measured bubbles
                // union), in BOTH rail states. The P105/1.0.3
                // always-hide-when-by-the-rail decision is
                // overturned (Robert, 2026-12-07 17:22 EST). The
                // folder sheet stays unconditional: it is full-bleed
                // and always covers the top area.
                visible = !(sheetOnlyOpen || drawerOpen || settingsOpen || renameApp != null || popupCoversRail || canvasFolderItem != null || canvasMenuItem != null && popupCoversBubbles),
                // P101 (D159): the notification pill — the two most
                // recent packages, the total count, the apps for
                // their icons; tap opens the shade (or the
                // Accessibility settings when the service is off).
                recentPackages = recentPackages,
                totalNotifications = totalNotifications,
                appsById = appById,
                onNotificationPillClick = { tryShowNotifications(context) },
                // P109 (F45): the pill rides the clock's tween — the
                // shared 300ms fraction — so the pill glides
                // rail-off to the top-right, level with the battery
                // and the signal group (see StatusBubbles, P112 (F54)).
                railExpandFrac = clockExpandFrac,
                // P111 (F53): the measured bubbles union, so the
                // rail-off bubbles hide only when a popup actually
                // covers them.
                onBubblesBounds = { rect -> bubblesBounds = rect },
            )
        }
        }

        // P4.1 (D22): the rail can be removed entirely in Settings —
        // fully gone, not autohide, with no edge-swipe tab while off.
        // The way back into Settings then is the long-press home menu.
        // P105 (F21): popupCoversRail is hoisted above the clock
        // block so the StatusBubbles call uses the same gate.
        val sheetHidesRail = fullBleedSheetOpen && railMenuApp == null && canvasMenuItem == null
        if (settings.railVisible && !feedSettled && !sheetHidesRail && !popupCoversRail) {
        // Rail autohide (D16) defaults OFF in P1 — P4.1 adds the toggle.
        Rail(
            hazeState = hazeState,
            apps = railApps,
            autoHideEnabled = settings.railAutoHide,
            isDark = isDark,
            assignments = assignments,
            onLaunchTarget = ::launchTarget,
            onAddRequest = {
                // P5.10 (rail drag audit step 7): opening the add
                // picker exits reorder mode first — an add mid-drag
                // would re-seed the list under the finger.
                railReorderMode = false
                railAddOpen = true
            },
            // P5 (D57): the tile menu (Set app / Change icon / Move)
            // and the drag-to-reorder mode. P101 (D157): the menu is
            // the shared floating popup — the long-press reports the
            // tile's bounds, so the popup anchors to its left.
            onTileMenu = { app, anchor ->
                railMenuApp = app
                railMenuAnchor = anchor
            },
            // P5.19 (D44): notification badges on the rail tiles.
            badgeCounts = badgeCounts,
            badgesOn = settings.badgesOn,
            // P5.23 (D138): the strip reports its measured bounds
            // so the status bubbles anchor directly above it.
            // P5.27 (D150): the rail reports its autohide visibility
            // so the signal/Wi-Fi group follows it.
            onVisibilityChange = { railAutohideVisible = it },
            onStripBounds = { bounds ->
                val prev = railStripBounds
                val moved = prev == null ||
                    (prev.topY - bounds.topY).let { it > 0.5f || it < -0.5f } ||
                    (prev.rightX - bounds.rightX).let { it > 0.5f || it < -0.5f } ||
                    (prev.widthPx - bounds.widthPx).let { it > 0.5f || it < -0.5f } ||
                    (prev.heightPx - bounds.heightPx).let { it > 0.5f || it < -0.5f }
                if (moved) railStripBounds = bounds
            },
            reorderMode = railReorderMode,
            onReorder = ::saveRailOrder,
            onReorderModeExit = { railReorderMode = false },
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = homeChromeAlpha * feedChromeAlpha },
        )
        }

        // P4.13 (D105): the dock hides while a full-bleed sheet is
        // open over home — the home long-press menu, or any
        // assignment picker. The dock is unreachable under a sheet
        // anyway (FrostedSheet's full-screen tap-catcher dismisses
        // on tap), and a short full-bleed sheet's top edge sits
        // right at the dock's top, so the dock's centre-button arc
        // peeked above the sheet (P4.12 item 1: the home menu). The
        // pickers share the surface: the assignment/rail-add pickers
        // list every app and are always tall, but the default-app
        // picker lists only one kind's candidates and can be short,
        // so the rule covers all four full-bleed sheets. The
        // floating-card sheets (ChangeIcon, folder name/delete) are
        // not full-bleed — they sit 12dp above the bottom and the
        // dock showing below them is correct, not a sliver — so they
        // do not hide the dock. dockHeight keeps its last measured
        // value while the dock is hidden (the remember survives), so
        // the drawer's bottom padding and the popup clamps stay
        // correct. P5: the canvas "Add app" picker is full-bleed too;
        // the other canvas sheets are floating-card.
        // P5.10 (card audit #15): every sheet that is full-bleed (or
        // becomes full-bleed here) hides the dock — the overview,
        // both change-icon sheets, the drawer folder dialogs and
        // the folder-name dialog all join the pickers / add-app
        // list that already hid it. P106 (F26): the floating
        // popups do NOT hide the dock any more — the gate reads
        // sheetOnlyOpen, not fullBleedSheetOpen. The dock hides
        // only behind full-bleed sheets (D105, unchanged).
        // P5.12 (D116): the same set hides the rail too (computed
        // above the rail, so the rail can use it).
        if (!sheetOnlyOpen && !feedSettled) {
            Dock(
                hazeState = hazeState,
                // P4.3 (D47): closing the drawer from the centre button
                // also leaves any open folder — the next open starts at
                // the main grid.
                onDrawerToggle = {
                    if (drawerOpen) openFolderId = null
                    drawerOpen = !drawerOpen
                },
                isDark = isDark,
                assignments = assignments,
                appById = appById,
                onRequestPick = { slot, label -> pickerSlot = slot to label },
                // P101 (D157): long-press opens the shared floating
                // popup for the button instead of the picker.
                onDockLongPress = { slot, label, anchor ->
                    // P106 (F25): preload the shortcuts NOW, on
                    // IO — the menu reads the cache and its
                    // contents arrive with the shell instead of
                    // a beat later. Only app-assigned slots have
                    // shortcuts.
                    AssignmentTargets.appId(assignments[slot] ?: "")
                        ?.let { appById[it] }
                        ?.let { app ->
                            scope.launch(Dispatchers.IO) { preloadAppShortcuts(context, app) }
                        }
                    dockMenuSlot = slot to label
                    dockMenuAnchor = anchor
                },
                onLaunchTarget = ::launchTarget,
                displayMode = dockDisplayMode,
                centreNoIcon = centreNoIcon,
                // P3.3 (D20): Talk with no assignment opens the Phone app
                // through the default flow.
                onOpenPhoneDefault = { openDefault(DefaultAppKind.PHONE) },
                // P4 (D31): the DOCK-surface icons for the assigned apps.
                dockIcons = dockIcons,
                // P5.19 (D44): notification badges on the dock buttons.
                badgeCounts = badgeCounts,
                badgesOn = settings.badgesOn,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .graphicsLayer { alpha = feedChromeAlpha }
                    .onSizeChanged { dockHeight = with(density) { it.height.toDp() } },
            )
        }

        // P2 drawer overlay: a frosted panel over the home content (P2.1
        // — was solid in P2), ending above the dock (bottom padding =
        // the measured dock height + the 12px gap) so the centre button
        // stays visible and tappable to close it. It covers the clock
        // and the rail — the drawer is a full takeover of the home area,
        // and the rail's apps stay reachable from the drawer grid
        // itself. P2.2 (D24): the clock and rail fade out while the
        // drawer is open (homeChromeAlpha above), so the live blur
        // samples only the wallpaper. P2.2 (D27): the panel is inset
        // below the status bar (statusBarTop above) and all four
        // corners are rounded 12px, so its full outline is visible.
        // Tapping an app launches it and closes the drawer.
        //
        // P2.1 fade: a quick smooth fade, ~180ms (mockup .18s), on open
        // AND close — explicit, not the 220ms default. P2 already faded
        // at the default, but on the app-tap path the launch covered it
        // instantly, so the close read as a snap (Robert, device
        // checklist item 6). The launch below is therefore delayed by
        // the fade duration, so the fade reads before the app window
        // takes over; plain closes (Done / Back / centre / tap-outside)
        // need no delay — nothing covers the window there.
        AnimatedVisibility(
            visible = drawerOpen,
            enter = fadeIn(animationSpec = tween(180)),
            exit = fadeOut(animationSpec = tween(180)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Drawer(
                hazeState = hazeState,
                // P4.3 (D47): inside a folder, the drawer shows the
                // folder's apps with its own letter index; the folder
                // tiles are hidden there (folders do not nest).
                apps = if (openFolder == null) visibleApps else folderViewApps,
                entries = if (openFolder == null) visibleEntries else folderViewEntries,
                letterIndex = if (openFolder == null) visibleLetterIndex else folderViewLetterIndex,
                scale = s,
                isDark = isDark,
                // P5.13 (D119): the drawer labels sit on the
                // wallpaper (blurred wallpaper only, D25), so they
                // follow the wallpaper hint, not the mode. The panel
                // kit (title, search, Done, slider) stays mode-driven.
                wallpaperDark = wallpaperDark,
                onClose = {
                    drawerOpen = false
                    openFolderId = null
                },
                onLaunch = { app ->
                    drawerOpen = false
                    openFolderId = null
                    // P115 (D164): a drawer shortcut tile — re-query
                    // live, stored intent as fallback.
                    if (app.id.startsWith("shortcut:")) {
                        shortcutState.byId[app.id.removePrefix("shortcut:")]?.let {
                            launchWebShortcut(context, it)
                        }
                    } else {
                        val launch = app.launchIntent
                        if (launch != null) {
                            scope.launch {
                                delay(180)
                                startAppWithOttoAnimation(context, launch)
                            }
                        }
                    }
                },
                // P4.2 (D40/D41/D30/D43): long-press an app's icon for
                // the menu (shortcuts, App info / Uninstall, Change
                // icon, Hide app).
                onLongPressApp = { app, anchor ->
                    // P115 (D164): a drawer shortcut tile opens the
                    // shortcut menu (Change icon / Remove), not the
                    // app menu — a shortcut has no app shortcuts,
                    // App info, Uninstall, Hide or Move.
                    if (app.id.startsWith("shortcut:")) {
                        shortcutState.drawerMenuShortcut = app
                        shortcutState.drawerMenuShortcutAnchor = anchor
                    } else {
                        // P106 (F25): preload the shortcuts NOW, on
                        // IO — the menu reads the cache and its
                        // contents arrive with the shell instead of
                        // a beat later.
                        scope.launch(Dispatchers.IO) { preloadAppShortcuts(context, app) }
                        drawerMenuApp = app
                        drawerMenuAnchor = anchor
                    }
                },
                // P4.1 (D5/D19): the search Settings choices — on/off
                // and top/bottom.
                searchOn = settings.searchOn,
                searchPosition = settings.searchPosition,
                // P4.3 (D52): the drawer grid size from Settings.
                gridSize = settings.drawerGridSize,
                // P4.3 (D47): the folders, and the folder view.
                folders = if (openFolder == null) folders else emptyList(),
                folderName = openFolder?.name,
                onFolderBack = { openFolderId = null },
                onOpenFolder = { folder -> openFolderId = folder.id },
                onLongPressFolder = { folder, anchor ->
                    folderMenuTarget = folder
                    folderMenuAnchor = anchor
                },
                // P4.5 (D76 REVISED/D71 REVISED AGAIN/D74): the
                // pinned items (long-press popup), the in-drawer
                // drag reorder mode, the custom drawer order, and
                // the full app list (the folder preview looks its
                // member icons up there).
                pinnedIds = drawerPinned,
                pinnedShortcuts = shortcutApps.filter { it.id in drawerPinned },
                customOrder = drawerOrder,
                reorderMode = drawerReorderMode,
                onReorderModeExit = { drawerReorderMode = false },
                onCustomOrderChanged = { newOrder ->
                    drawerOrderStore.set(newOrder)
                    drawerOrder = drawerOrderStore.all()
                },
                allApps = drawerApps ?: emptyList(),
                // P5 (D73): the font choice — the drawer app labels.
                fontFamily = appFontFamily,
                // P5.19 (D44/D50): notification badges on the drawer
                // cells, and the suggestions row at the top.
                badgeCounts = badgeCounts,
                badgesOn = settings.badgesOn,
                suggestedApps = suggestedApps,
                // P122 (D49): universal search — every web shortcut
                // (not just the pinned ones), the per-source
                // toggles, the contacts permission wiring, the
                // settings jump, the screen height for the contact
                // sheet, and the hidden-apps filter for search.
                allShortcuts = shortcutApps,
                searchToggles = SearchToggles(
                    contactsSearchOn = settings.contactsSearchOn,
                    shortcutsSearchOn = settings.shortcutsSearchOn,
                    foldersSearchOn = settings.foldersSearchOn,
                    settingsSearchOn = settings.settingsSearchOn,
                    calculatorSearchOn = settings.calculatorSearchOn,
                    webSearchOn = settings.webSearchOn,
                ),
                contactsPermissionAsked = contactsPermissionAsked,
                onContactsPermissionAsked = { contactsPermissionAsked = true },
                onOpenSettings = { key ->
                    settingsSearchTarget = key
                    drawerOpen = false
                    openFolderId = null
                    settingsOpen = true
                },
                screenHeight = maxHeight,
                hiddenAppIds = hiddenApps,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(
                        // P5.23 (fix 2): drawerTop, not statusBarTop
                        // — the plain inset is 0 while the status
                        // bar is hidden, which put the card at y=0.
                        top = drawerTop,
                        bottom = dockHeight + s.mock(12),
                    ),
            )
        }
        } // else (home content) — the Settings branch is above.

        // P5.19 (D111): the own widget picker — grouped by app,
        // expand-down, previews where supplied; the pick runs the
        // existing bind chain (bindAppWidgetIdIfAllowed, else the
        // bind launcher) and lands on the canvas or in the clock
        // slot (pendingWidgetTarget).
        if (widgetPickerOpen) {
            WidgetPickerSheet(
                widgetManager = widgetManager,
                hazeState = hazeState,
                isDark = isDark,
                screenHeight = maxHeight,
                fontFamily = appFontFamily,
                title = widgetPickerTitle,
                maxWidthDp = widgetPickerFilter?.first,
                maxHeightDp = widgetPickerFilter?.second,
                onDismiss = { widgetPickerOpen = false },
                onPick = { info ->
                    widgetPickerOpen = false
                    val id = widgetHost.allocateAppWidgetId()
                    if (widgetManager.bindAppWidgetIdIfAllowed(id, info.provider)) {
                        maybeConfigureWidget(id, info)
                    } else {
                        pendingWidgetId = id
                        val bindIntent = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).apply {
                            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                            putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
                        }
                        widgetBindLauncher.launch(bindIntent)
                    }
                },
            )
        }

        // P5.19 (D131): the clock's long-press menu — 'Replace with
        // widget…' opens the picker filtered to the clock slot; the
        // replacement widget's menu offers 'Restore clock', which
        // brings the clock back. One popup, one row: the row depends
        // on which is showing.
        // P107 (F38): the clock menu is a floating popup now (F27 treatment), not
        // a full-bleed card. Same rows; only the presentation changes.
        if (clockMenuOpen) {
            ClockMenuPopup(
                anchor = clockMenuAnchor,
                hazeState = hazeState,
                isDark = isDark,
                screenWidth = maxWidth,
                screenHeight = maxHeight,
                // P111 (F51): the top clamp is drawerTop, NOT the
                // bare statusBarTop — the clamp itself
                // (placeFloatingMenu: y >= topInset + 8.dp) holds,
                // but the defeated step was the INPUT: statusBarTop
                // is 0 while the status bar is hidden, so topPx was
                // only 8.dp and the menu's top-left corner sat in
                // the display's rounded corner, off-screen (the
                // Messenger case: the long menu flipped up and
                // clamped to 8.dp). drawerTop clears the cutout,
                // so the clamped top sits below it with its
                // corners visible.
                topInset = drawerTop,
                bottomInset = dockHeight + s.mock(12),
                isReplacement = clockReplacementId != ClockWidgetStore.NONE,
                onReplaceWithWidget = { launchClockWidgetPicker() },
                onRestoreClock = { restoreClock() },
                onDismiss = { clockMenuOpen = false },
                onPlacedBounds = { rect -> popupBounds = rect.takeIf { it != IntRect.Zero } },
            )
        }

        // P3 (D11/D1/D13): the assignment picker sheet, open for one
        // dock or rail slot at a time. Picking writes the choice to the
        // Rust assignment store and reloads the map, so the dock and
        // the rail re-compose with the new assignment at once.
        pickerSlot?.let { (slot, label) ->
            AssignmentPickerSheet(
                slotLabel = label,
                apps = drawerApps,
                currentTarget = assignments[slot],
                showDrawerAction = slot == AssignmentSlots.CENTRE,
                // P4.8 (D94): the picker is a frosted sheet over the
                // live wallpaper, in the effective theme.
                hazeState = hazeState,
                isDark = isDark,
                screenHeight = maxHeight,
                onPick = { target ->
                    assignmentStore.set(slot, target)
                    assignments = assignmentStore.all()
                    pickerSlot = null
                },
                onReset = {
                    assignmentStore.clear(slot)
                    assignments = assignmentStore.all()
                    pickerSlot = null
                },
                onDismiss = { pickerSlot = null },
                // P5 (D56): change this slot's icon — only when the
                // slot already holds an assigned app. P5.10 (item 8):
                // Talk and Centre offer it even when unassigned —
                // their default icons (Phone / the drawer grid) are
                // worth a custom pick too, and the slot store holds
                // the pick with no app behind it.
                onChangeIcon = if ((assignments[slot] != null &&
                    AssignmentTargets.isApp(assignments[slot]!!)) ||
                    slot == AssignmentSlots.TALK || slot == AssignmentSlots.CENTRE
                ) {
                    { slotIconTarget = SlotIconTarget(slot, label) }
                } else {
                    null
                },
                // P5.3 (item 12): a rail slot cannot be set to an app
                // already on the rail (the P5.2 hole — the Set-app
                // picker excluded nothing, so the same app could land
                // on two rail slots). The slot's own current app stays
                // pickable. Dock slots are unchanged.
                excludeTargets = if (slot.startsWith("rail")) {
                    railOccupiedTargets - setOfNotNull(
                        railApps.firstOrNull { it.slot == slot }?.let { railAppTarget(it) },
                    )
                } else {
                    emptySet()
                },
            )
        }

        // P3.2 (D15/D36): the rail ▼ add-apps picker. Picking appends
        // the app to the first free rail slot (rail5..rail14) and
        // reloads the map, so the rail re-composes with the new tile.
        // The sheet itself refuses past 15 (it shows "Rail is full"
        // instead of the app list), so reaching this pick with no free
        // slot is impossible — the null branch below is a guard only.
        // Long-pressing an added tile and choosing "Reset to default"
        // clears its slot (the picker above), which removes the tile.
        if (railAddOpen) {
            RailAddPickerSheet(
                apps = drawerApps,
                isFull = railApps.size >= MAX_RAIL_APPS,
                // P5.3 (item 12): every app on the rail — assigned AND
                // default tiles' resolved apps. The old form
                // (mapNotNull { it.target }) missed the defaults
                // (target null), so Gmail was addable twice — the
                // P5.2 "Gmail" crash.
                alreadyOnRail = railOccupiedTargets,
                // P4.8 (D94): frosted sheet, like the picker above.
                hazeState = hazeState,
                isDark = isDark,
                screenHeight = maxHeight,
                onPick = { target ->
                    val slot = (FIRST_ADDED_RAIL_SLOT until MAX_RAIL_APPS)
                        .firstOrNull { assignments[AssignmentSlots.rail(it)] == null }
                    if (slot != null) {
                        assignmentStore.set(AssignmentSlots.rail(slot), target)
                        assignments = assignmentStore.all()
                    }
                    railAddOpen = false
                },
                onDismiss = { railAddOpen = false },
            )
        }

        // P3.3 (D20): the default-app picker — time → Clock, date →
        // Calendar, Talk → Phone — when no remembered choice and no
        // system default exists. Picking stores the choice in the
        // kind's slot in the Rust assignment store and launches it,
        // so the next tap opens it straight away. P4.1: the Settings
        // app-defaults rows open this same sheet (see openDefaultPicker).
        defaultPick?.let { (kind, candidates) ->
            DefaultAppPickerSheet(
                kind = kind,
                apps = candidates,
                // P4.8 (D94): frosted sheet, like the picker above.
                hazeState = hazeState,
                isDark = isDark,
                screenHeight = maxHeight,
                onPick = { app ->
                    assignmentStore.set(kind.slot, AssignmentTargets.app(app.id))
                    assignments = assignmentStore.all()
                    defaultPick = null
                    val launch = app.launchIntent
                    if (launch != null) startAppWithOttoAnimation(context, launch)
                },
                onDismiss = { defaultPick = null },
            )
        }

        // P4.2 (D40/D41/D30/D43): the drawer long-press menu — the
        // app's shortcuts, App info / Uninstall, Change icon, Hide
        // app. Hiding writes the hidden-apps store and the visible
        // drawer list re-composes at once (visibleApps keys on
        // hiddenApps); the app stays assigned on the dock or rail.
        drawerMenuApp?.let { app ->
            DrawerAppMenu(
                app = app,
                // P4.6 (D84): the floating menu anchors to the
                // pressed cell and renders in Otto's frosted glass.
                anchor = drawerMenuAnchor,
                hazeState = hazeState,
                isDark = isDark,
                screenWidth = maxWidth,
                screenHeight = maxHeight,
                // P102 (F1): the top clamp is drawerTop, NOT the
                // bare statusBarTop — the clamp itself
                // (placeFloatingMenu: y >= topInset + 8.dp) holds,
                // but the defeated step was the INPUT: statusBarTop
                // is 0 while the status bar is hidden, so topPx was
                // only 8.dp and the menu's top edge sat under the
                // camera cutout (the APKMirror case: the menu flipped
                // up — 545.dp tall, no room below the top-row anchor
                // — and clamped to 8.dp, under the cutout's bottom
                // edge, reading as cut off at the screen top).
                // drawerTop clears the cutout (F2), so the clamped
                // top sits below it with its corners visible.
                topInset = drawerTop,
                // P4.7 (D87): the menu is clamped inside the drawer
                // — above the dock + the 12dp gap, the same value
                // the drawer itself is padded with.
                bottomInset = dockHeight + s.mock(12),
                onLaunchShortcut = { shortcut ->
                    drawerMenuApp = null
                    launchShortcut(context, shortcut)
                },
                onChangeIcon = {
                    changeIconApp = app
                    drawerMenuApp = null
                },
                // P5.22 (D145): rename the app — the shared name
                // dialog opens for it (initial name is the current
                // label, custom or system).
                onRename = {
                    renameApp = app
                    drawerMenuApp = null
                },
                onAppInfo = {
                    drawerMenuApp = null
                    openAppInfo(context, app)
                },
                onUninstall = {
                    drawerMenuApp = null
                    openUninstall(context, app)
                },
                onHide = {
                    hiddenAppsStore.hide(app.id)
                    hiddenApps = hiddenAppsStore.all()
                    drawerMenuApp = null
                },
                // P5 (D23): add this app to the home canvas at the
                // first free cell — and close the drawer, so the
                // canvas shows with the new icon.
                onAddToHome = {
                    addAppToCanvas(app)
                    drawerMenuApp = null
                    drawerOpen = false
                    openFolderId = null
                },
                // P4.5 (D71 REVISED AGAIN): Move begins the in-drawer
                // drag reorder — the sheet is gone. Main grid only:
                // inside a folder there is no custom order to drag.
                // P4.6 (D85 REVISED — pinned-only): only a pinned
                // app shows Move; the rest of the drawer is never
                // reorderable.
                onMove = if (openFolder == null && "app:${app.id}" in drawerPinned) {
                    {
                        drawerMenuApp = null
                        drawerReorderMode = true
                    }
                } else {
                    null
                },
                // P4.5 (D76 REVISED): pin the app to the top of the
                // drawer (or unpin it).
                onPin = {
                    toggleDrawerPinned("app:${app.id}")
                    drawerMenuApp = null
                },
                isPinned = "app:${app.id}" in drawerPinned,
                onDismiss = {
                    drawerMenuApp = null
                    drawerMenuAnchor = null
                },
                onPlacedBounds = { rect -> popupBounds = rect.takeIf { it != IntRect.Zero } },
                // P4.3 (D47): move the app into a folder (or make a
                // new one for it); inside a folder, take it back out.
                folders = folders,
                onMoveToFolder = { folder ->
                    foldersStore.addApp(folder.id, app.id)
                    folders = foldersStore.all()
                    drawerMenuApp = null
                },
                onNewFolder = {
                    newFolderApp = app
                    drawerMenuApp = null
                },
                onRemoveFromFolder = if (openFolder != null) {
                    {
                        foldersStore.removeApp(openFolder.id, app.id)
                        folders = foldersStore.all()
                        drawerMenuApp = null
                    }
                } else {
                    null
                },
            )
        }

        // P4.3 (D47): the folder long-press menu — Rename / Delete.
        folderMenuTarget?.let { folder ->
            FolderMenu(
                folder = folder,
                // P4.6 (D84): the floating menu anchors to the
                // pressed folder cell, like the app menu.
                anchor = folderMenuAnchor,
                hazeState = hazeState,
                isDark = isDark,
                screenWidth = maxWidth,
                screenHeight = maxHeight,
                // P102 (F1): drawerTop, not the bare statusBarTop —
                // the folder menu is a drawer popup too, so its top
                // clamp clears the cutout the same way (see the
                // drawer app menu above).
                topInset = drawerTop,
                // P4.7 (D87): clamped inside the drawer, above the
                // dock + the 12dp gap — like the app menu.
                bottomInset = dockHeight + s.mock(12),
                onRename = {
                    folderRenameTarget = folder
                    folderMenuTarget = null
                },
                onDelete = {
                    folderDeleteTarget = folder
                    folderMenuTarget = null
                },
                onDismiss = {
                    folderMenuTarget = null
                    folderMenuAnchor = null
                },
                onPlacedBounds = { rect -> popupBounds = rect.takeIf { it != IntRect.Zero } },
                // P4.5 (D76 REVISED): pin the folder to the top of
                // the drawer (or unpin it).
                onPin = {
                    toggleDrawerPinned("folder:${folder.id}")
                    folderMenuTarget = null
                },
                isPinned = "folder:${folder.id}" in drawerPinned,
                // P4.6 (D85 REVISED — pinned-only): only a pinned
                // folder shows Move.
                onMove = if ("folder:${folder.id}" in drawerPinned) {
                    {
                        folderMenuTarget = null
                        drawerReorderMode = true
                    }
                } else {
                    null
                },
            )
        }

        // P4.3 (D47): the new-folder dialog (from an app's menu) —
        // create the folder and file the app into it at once.
        newFolderApp?.let { app ->
            FolderNameDialog(
                title = "New folder",
                initialName = "",
                onSave = { name ->
                    val created = foldersStore.create(name)
                    if (created != null) {
                        foldersStore.addApp(created.id, app.id)
                    }
                    folders = foldersStore.all()
                    newFolderApp = null
                },
                onDismiss = { newFolderApp = null },
                // P4.9: the dialog is a FrostedSheet now — inline
                // in the activity window, so no dialog window can
                // show the nav bar while it is open.
                hazeState = hazeState,
                isDark = isDark,
                screenHeight = maxHeight,
            )
        }

        // P4.3 (D47): the rename-folder dialog.
        folderRenameTarget?.let { folder ->
            FolderNameDialog(
                title = "Rename folder",
                initialName = folder.name,
                onSave = { name ->
                    foldersStore.rename(folder.id, name)
                    folders = foldersStore.all()
                    folderRenameTarget = null
                },
                onDismiss = { folderRenameTarget = null },
                // P4.9: the dialog is a FrostedSheet now (see above).
                hazeState = hazeState,
                isDark = isDark,
                screenHeight = maxHeight,
            )
        }

        // P4.3 (D47): the delete-folder confirmation — the folder
        // goes, its apps return to the main grid.
        folderDeleteTarget?.let { folder ->
            FolderDeleteDialog(
                folder = folder,
                onDelete = {
                    foldersStore.delete(folder.id)
                    folders = foldersStore.all()
                    if (openFolderId == folder.id) openFolderId = null
                    folderDeleteTarget = null
                },
                onDismiss = { folderDeleteTarget = null },
                // P4.9: the dialog is a FrostedSheet now (see above).
                hazeState = hazeState,
                isDark = isDark,
                screenHeight = maxHeight,
            )
        }

        // P4.2 (D30): the per-app icon change sheet. A photo pick
        // launches the system picker (photoTargetApp remembers which
        // app it is for); a pack-icon pick writes the "pack:..."
        // override; Reset clears it (deleting the old photo file
        // when the override was one). P5.10 (item 6): every write
        // re-resolves just that app (refreshDrawerAppIcon), so the
        // new icon shows on every surface at once without the full
        // drawer reload the pack trigger caused.
        // P115 (D164): the placement dialog — Chrome asked to pin
        // a web shortcut; Otto asks where to put it (Canvas /
        // Drawer / Rail) in the shared D157 floating popup,
        // centred (a pin request has no anchor tile). Cancel
        // The dialog itself is a file-level composable below
        // (P115 push 5 dex guard) — the inlined body pushed the
        // BoxWithConstraints content lambda past 255 registers.
        shortcutState.pinRequest?.let { request ->
            PinPlacementDialog(
                request = request,
                hazeState = hazeState,
                isDark = isDark,
                screenWidth = maxWidth,
                screenHeight = maxHeight,
                topInset = drawerTop,
                bottomInset = dockHeight + s.mock(12),
                onPlace = { destination -> placeWebShortcut(request, destination) },
                onDismiss = { shortcutState.pinRequest = null },
            )
        }

        // P115 (D164): the drawer shortcut tile's long-press menu —
        // Change icon (the same sheet as an app tile, on the
        // string key) and Remove (deletes Otto's record + icon +
        // override + every placement). No app rows: a shortcut has
        // no app shortcuts, App info, Uninstall, Hide or Move.
        // Extracted to a file-level composable below (P115 push 5
        // dex guard).
        shortcutState.drawerMenuShortcut?.let { app ->
            DrawerShortcutMenu(
                app = app,
                anchor = shortcutState.drawerMenuShortcutAnchor,
                hazeState = hazeState,
                isDark = isDark,
                screenWidth = maxWidth,
                screenHeight = maxHeight,
                topInset = drawerTop,
                bottomInset = dockHeight + s.mock(12),
                onChangeIcon = {
                    changeIconApp = app
                    shortcutState.drawerMenuShortcut = null
                },
                onRemove = {
                    shortcutState.drawerMenuShortcut = null
                    removeWebShortcut(app.id.removePrefix("shortcut:"))
                },
                onDismiss = { shortcutState.drawerMenuShortcut = null },
            )
        }
        // P115 (D164): the icon change sheet — an app tile writes
        // the per-app override (D30, ComponentName key); a web-
        // shortcut tile writes the same sheet on its string key
        // "shortcut:<recordId>" (D164 — the picker itself is
        // reusable, only the write path takes the string key).
        // A rail shortcut tile never reaches this block: its icon
        // lives on the slot (SlotChangeIconSheet, as-is).
        changeIconApp?.let { app ->
            if (app.id.startsWith("shortcut:")) {
                // Extracted to a file-level composable below
                // (P115 push 5 dex guard) — the inlined sheet
                // call pushed the BoxWithConstraints content
                // lambda past 255 registers.
                val currentOverride = iconOverrideStore.getByKey(app.id)
                ShortcutChangeIconSheet(
                    app = app,
                    currentOverride = currentOverride,
                    packs = iconPacks,
                    resolver = iconResolver,
                    hazeState = hazeState,
                    isDark = isDark,
                    screenHeight = maxHeight,
                    onPickPhoto = {
                        photoTargetApp = app
                        photoPicker.launch(
                            PickVisualMediaRequest(
                                ActivityResultContracts.PickVisualMedia.ImageOnly,
                            ),
                        )
                    },
                    onPickPackIcon = { packPackage, drawableName ->
                        iconOverrideStore.setByKey(
                            app.id,
                            "pack:$packPackage/$drawableName",
                        )
                        deletePhotoFileIfAny(currentOverride)
                        shortcutState.iconVersion++
                        changeIconApp = null
                    },
                    onReset = {
                        deletePhotoFileIfAny(currentOverride)
                        iconOverrideStore.clearByKey(app.id)
                        shortcutState.iconVersion++
                        changeIconApp = null
                    },
                    onDismiss = { changeIconApp = null },
                )
            } else {
                val component = componentForAppId(app.id)
                if (component != null) {
                    val currentOverride = iconOverrideStore.get(component)
                    ChangeIconSheet(
                        app = app,
                        packs = iconPacks,
                        resolver = iconResolver,
                        hasOverride = currentOverride != null,
                        hazeState = hazeState,
                        isDark = isDark,
                        screenHeight = maxHeight,
                        onPickPhoto = {
                            photoTargetApp = app
                            photoPicker.launch(
                                PickVisualMediaRequest(
                                    ActivityResultContracts.PickVisualMedia.ImageOnly,
                                ),
                            )
                        },
                        onPickPackIcon = { packPackage, drawableName ->
                            iconOverrideStore.set(
                                component,
                                "pack:$packPackage/$drawableName",
                            )
                            deletePhotoFileIfAny(currentOverride)
                            refreshDrawerAppIcon(app)
                            changeIconApp = null
                        },
                        onReset = {
                            deletePhotoFileIfAny(currentOverride)
                            iconOverrideStore.clear(component)
                            refreshDrawerAppIcon(app)
                            changeIconApp = null
                        },
                        onDismiss = { changeIconApp = null },
                    )
                }
            }
        }
        // P5.22 (D145): rename the app — the shared FolderNameDialog
        // (the same sheet as folder create/rename), pre-filled with
        // the current label. Saving writes the label override and
        // bumps labelVersion, so the drawer load re-resolves the list
        // and the new name shows on every surface at once.
        // P5.23 (D145 fix): the load takes ~3s, so the save ALSO
        // applies the rename immediately in place (below) — the
        // label shows at once, and the load re-resolves to the same
        // state as the convergence path.
        renameApp?.let { app ->
            FolderNameDialog(
                title = "Rename ${app.label}",
                initialName = app.label,
                onSave = { name ->
                    labelStore.set(app.id, name)
                    labelVersion++
                    applyRenameImmediately(app, name)
                    renameApp = null
                },
                // P5.24 (D146): one tap back to the default (system)
                // name — clears the override, bumps labelVersion,
                // applies the system label immediately, closes.
                onResetToDefault = {
                    labelStore.clear(app.id)
                    labelVersion++
                    applyRenameImmediately(app, "")
                    renameApp = null
                },
                onDismiss = { renameApp = null },
                hazeState = hazeState,
                isDark = isDark,
                screenHeight = maxHeight,
            )
        }

        // P106 (F27): the long-press home menu is a floating popup
        // now (D157), not a full-bleed card — anchored left of
        // the press, vertically centred, clamped inside the
        // screen. It reports its placed bounds like the other
        // popups, so the F17 overlap test still applies (it
        // opens left, so it should never cover the strip).
        if (homeMenuOpen) {
            HomeMenuPopup(
                anchor = homeMenuAnchor,
                hazeState = hazeState,
                isDark = isDark,
                screenWidth = maxWidth,
                screenHeight = maxHeight,
                // P111 (F51): the top clamp is drawerTop, NOT the
                // bare statusBarTop — the clamp itself
                // (placeFloatingMenu: y >= topInset + 8.dp) holds,
                // but the defeated step was the INPUT: statusBarTop
                // is 0 while the status bar is hidden, so topPx was
                // only 8.dp and the menu's top-left corner sat in
                // the display's rounded corner, off-screen (the
                // Messenger case: the long menu flipped up and
                // clamped to 8.dp). drawerTop clears the cutout,
                // so the clamped top sits below it with its
                // corners visible.
                topInset = drawerTop,
                bottomInset = dockHeight + s.mock(12),
                onSettings = { settingsOpen = true },
                onWallpaper = { wallpaperOpen = true },
                onDismiss = {
                    homeMenuOpen = false
                    homeMenuAnchor = null
                },
                // P5 (D23/D65): the canvas rows.
                onAddApp = { addAppPickerOpen = true },
                onAddWidget = { launchWidgetPicker() },
                layoutLocked = settings.layoutLocked,
                onToggleLock = {
                    settings = settingsStore.setLayoutLocked(!settings.layoutLocked)
                },
                onPlacedBounds = { rect -> popupBounds = rect.takeIf { it != IntRect.Zero } },
            )
        }

        // P5 (D23/D45/D65): the canvas item's long-press menu. P101
        // (D157): the shared floating popup, anchored to the item —
        // the full-bleed sheet is gone. The anchor is the item's
        // root-space bounds: the canvas origin plus the item's
        // cell/fraction rect (the same math CanvasItemView positions
        // with). Null when the canvas is not laid out yet, and the
        // popup centres then.
        canvasMenuItem?.let { item ->
            val canvasAnchor: IntRect? = run {
                val coords = canvasCoords ?: return@run null
                val size = canvasSizePx
                if (size == IntSize.Zero) return@run null
                val cols = settings.canvasGridSize.columns
                val rows = canvasRows(settings.canvasGridSize)
                val cellW = size.width.toFloat() / cols
                val cellH = size.height.toFloat() / rows
                val spanW = cellW * item.spanCols
                val spanH = cellH * item.spanRows
                val left = if (item.col >= 0) item.col * cellW
                    else item.x * size.width - spanW / 2
                val top = if (item.row >= 0) item.row * cellH
                    else item.y * size.height - spanH / 2
                val origin = coords.localToRoot(Offset(left, top))
                val end = coords.localToRoot(Offset(left + spanW, top + spanH))
                IntRect(
                    origin.x.roundToInt(), origin.y.roundToInt(),
                    end.x.roundToInt(), end.y.roundToInt(),
                )
            }
            // P106 (F33): the placed widget's provider info, for the
            // menu's Settings row — shown only when the provider
            // declares a configure activity.
            val menuWidgetInfo = if (item.kind == "widget") {
                item.reference.toIntOrNull()?.let { widgetManager.getAppWidgetInfo(it) }
            } else null
            CanvasItemMenu(
                item = item,
                app = if (item.kind == "app" || item.kind == "shortcut") canvasAppById[item.reference] else null,
                anchor = canvasAnchor,
                layoutLocked = settings.layoutLocked,
                hazeState = hazeState,
                isDark = isDark,
                screenWidth = maxWidth,
                screenHeight = maxHeight,
                // P111 (F51): the top clamp is drawerTop, NOT the
                // bare statusBarTop — the clamp itself
                // (placeFloatingMenu: y >= topInset + 8.dp) holds,
                // but the defeated step was the INPUT: statusBarTop
                // is 0 while the status bar is hidden, so topPx was
                // only 8.dp and the menu's top-left corner sat in
                // the display's rounded corner, off-screen (the
                // Messenger case: the long menu flipped up and
                // clamped to 8.dp). drawerTop clears the cutout,
                // so the clamped top sits below it with its
                // corners visible.
                topInset = drawerTop,
                bottomInset = dockHeight + s.mock(12),
                // P5.12 (D117): the canvas folders on this page, for
                // the menu's "Move to folder" section.
                folders = canvasItems.filter { it.kind == "folder" && it.page == item.page },
                // P101 (D157): the app's shortcuts — new in the
                // canvas menu (the sheet never had them).
                onLaunchShortcut = { shortcut ->
                    canvasMenuItem = null
                    launchShortcut(context, shortcut)
                },
                onMove = {
                    canvasMenuItem = null
                    // P5.16 (D126): capture the page where editing
                    // starts — a refused drop returns here.
                    editStartPage = canvasPage
                    moveItemId = item.id
                },
                onRemove = {
                    canvasMenuItem = null
                    // P115 (D164): removing a shortcut tile deletes
                    // Otto's record + icon + override + every
                    // placement; an app/folder/widget removes as before.
                    if (item.kind == "shortcut") {
                        item.reference.removePrefix("shortcut:").let { removeWebShortcut(it) }
                    } else {
                        removeCanvasItem(item)
                    }
                },
                onChangeIcon = {
                    // The canvas icon change is the per-APP change
                    // (D30) — the app's own icon, not a slot pick. A
                    // shortcut tile opens the same sheet on its
                    // string key (D164 — see the changeIconApp block).
                    val app = canvasAppById[item.reference]
                    canvasMenuItem = null
                    if (app != null) changeIconApp = app
                },
                // P5.22 (D145): rename the app from the canvas menu
                // — the same dialog as the drawer menu.
                onRename = {
                    val app = appById[item.reference]
                    canvasMenuItem = null
                    if (app != null) renameApp = app
                },
                onOpenFolder = {
                    canvasMenuItem = null
                    canvasFolderItem = item
                },
                // P5.12 (D117): file the app into an existing folder
                // (the folder keeps its cell; the app leaves the
                // canvas), or open the name dialog for a new one.
                onMoveToFolder = { folder ->
                    canvasMenuItem = null
                    addAppToCanvasFolder(item, folder)
                },
                onNewFolder = {
                    canvasMenuItem = null
                    newCanvasFolderApp = item
                },
                // P5.15 (D121): flip this widget's rounded-corners
                // flag. The menu stays open on the toggle — the
                // user sees the switch flip and can turn it back —
                // so the menu's own item snapshot is flipped too,
                // or the switch would show the stale value.
                // P5.19 (D121 toggle fix, audit §0): the menu's item
                // is a snapshot — re-read the STORED item after the
                // flip, so the menu shows the value that actually
                // landed (a flip of the stale snapshot re-showed the
                // old value on reopen).
                onToggleRoundedCorners = {
                    toggleWidgetRoundedCorners(item)
                    canvasMenuItem = canvasItems.firstOrNull { it.id == item.id }
                        ?: item.copy(roundedCorners = !item.roundedCorners)
                },
                // P106 (F33): re-configure this widget — the Settings
                // row shows only when its provider declares a
                // configure activity.
                widgetHasConfigure = menuWidgetInfo?.configure != null,
                onConfigureWidget = {
                    val widgetId = item.reference.toIntOrNull()
                    canvasMenuItem = null
                    if (widgetId != null) openWidgetConfigure(widgetId)
                },
                onDismiss = { canvasMenuItem = null },
                onPlacedBounds = { rect -> popupBounds = rect.takeIf { it != IntRect.Zero } },
            )
        }

        // P5 (D45): a canvas folder's contents — tap launches, Remove
        // takes the app back out onto the canvas.
        canvasFolderItem?.let { folder ->
            CanvasFolderSheet(
                folder = folder,
                appsById = appById,
                hazeState = hazeState,
                isDark = isDark,
                screenHeight = maxHeight,
                fontFamily = appFontFamily,
                onLaunchApp = { app ->
                    canvasFolderItem = null
                    val launch = app.launchIntent
                    if (launch != null) {
                        scope.launch {
                            delay(180)
                            startAppWithOttoAnimation(context, launch)
                        }
                    }
                },
                onRemoveApp = { appId ->
                    removeAppFromCanvasFolder(folder, appId)
                    // Refresh the open folder (its member list changed).
                    canvasFolderItem = canvasItems.firstOrNull { it.id == folder.id }
                },
                onDismiss = { canvasFolderItem = null },
            )
        }


        // P5 (D61): the pinch overview — page thumbnails, widgets,
        // Settings.
        // P5.11 (item 6): the overview thumbnails are miniatures now
        // — apps show their real icon, widgets their provider label
        // (the old previews were featureless blocks and blank slabs).
        // P5.12 (D118): the thumbnails are REAL miniatures — each
        // widget draws its snapshot bitmap (its actual content), so
        // the page shows its radar image, Inbox rows and calendar
        // rows. The snapshots are taken when the overview opens
        // (the host views are live on the canvas then).
        // P5.15 (D118, item 6): a BOUNDED retry loop (~2 s) for any
        // widget still missing — the P5.13 single 120 ms retry did
        // not recover the radar or the calendar (their content draws
        // asynchronously / via hardware layers, so the first pass
        // can miss them entirely or capture a placeholder). Each
        // pass re-captures only the missing ids; a blank capture
        // counts as missing (snapshotWidgetViews does not return
        // it), so it is re-captured too. The loop stops when every
        // widget has a snapshot or the budget is spent; anything
        // still missing is logged with its id. The captures merge
        // OVER the last good snapshots — a transient miss keeps the
        // previous miniature, so the polished slab is only for a
        // widget never snapshotted.
        LaunchedEffect(overviewOpen) {
            if (overviewOpen) {
                // P5.17 (item 8, D118 refined): which widgets are
                // rounded on the real screen — the D121 toggle OR
                // self-detected rounding (the same formula the resize
                // outline uses). The host views are live while the
                // overview is open, so the detection runs here,
                // alongside the snapshots.
                widgetRounded = canvasItems.filter { it.kind == "widget" }.associate { item ->
                    val view = widgetHostViews[item.id]
                    item.id to (item.roundedCorners || (view?.let { detectWidgetSelfRounded(it) } ?: false))
                }
                val first = snapshotWidgetViews(widgetHostViews, roundedIds = widgetRounded.filterValues { it }.keys)
                widgetSnapshots = widgetSnapshots + first
                var missing = widgetHostViews.keys - widgetSnapshots.keys
                val deadlineMs = System.currentTimeMillis() + 2000
                while (missing.isNotEmpty() && System.currentTimeMillis() < deadlineMs) {
                    delay(200)
                    val retry = snapshotWidgetViews(widgetHostViews, onlyIds = missing, roundedIds = widgetRounded.filterValues { it }.keys)
                    widgetSnapshots = widgetSnapshots + retry
                    missing = widgetHostViews.keys - widgetSnapshots.keys
                }
                // P5.27 (D118, part 2): re-run the rounding detection
                // AFTER the retry loop, so it reads the final content
                // — the first pass can misread a widget whose content
                // draws asynchronously (radar, calendar).
                widgetRounded = canvasItems.filter { it.kind == "widget" }.associate { item ->
                    val view = widgetHostViews[item.id]
                    item.id to (item.roundedCorners || (view?.let { detectWidgetSelfRounded(it) } ?: false))
                }
                if (missing.isNotEmpty()) {
                    Log.w("OttoOverview", "snapshot still missing after retries: $missing")
                }
            }
        }
        if (overviewOpen) {
            val widgetLabels = canvasItems.filter { it.kind == "widget" }.associate { item ->
                val label = item.reference.toIntOrNull()?.let { id ->
                    runCatching { widgetManager.getAppWidgetInfo(id)?.label?.toString() }.getOrNull()
                } ?: "Widget"
                item.id to label
            }
            CanvasOverviewSheet(
                items = canvasItems,
                appsById = appById,
                widgetLabels = widgetLabels,
                widgetSnapshots = widgetSnapshots,
                widgetRounded = widgetRounded,
                cols = settings.canvasGridSize.columns,
                rows = canvasRows(settings.canvasGridSize),
                hazeState = hazeState,
                isDark = isDark,
                screenHeight = maxHeight,
                onSelectPage = { page ->
                    overviewOpen = false
                    scope.launch { pagerState.scrollToPage(page + feedOffset) }
                },
                onAddWidget = {
                    overviewOpen = false
                    launchWidgetPicker()
                },
                onOpenSettings = {
                    overviewOpen = false
                    settingsOpen = true
                },
                onOpenWallpaper = {
                    overviewOpen = false
                    wallpaperOpen = true
                },
                onDismiss = { overviewOpen = false },
            )
        }

        // P117 (D60): the wallpaper picker sheet — the only
        // HomeScreen-body invocation the picker adds. Everything
        // inside lives in WallpaperPicker.kt; the choice write
        // lands back in this body's state. P118: the simplified
        // preview takes no chrome parameters any more.
        if (wallpaperOpen) {
            WallpaperPickerSheet(
                hazeState = hazeState,
                isDark = isDark,
                screenWidth = maxWidth,
                screenHeight = maxHeight,
                settings = settings,
                onChoiceApplied = { choice -> settings = settingsStore.setWallpaperChoice(choice) },
                onDismiss = { wallpaperOpen = false },
            )
        }

        // P5 (D57): the rail tile's long-press menu — Set app opens
        // the assignment picker for the slot (the old long-press
        // behaviour, one row down); Change icon opens the per-slot
        // icon sheet; Move enters the drag-to-reorder mode. P101
        // (D157): the shared floating popup, anchored to the tile's
        // left — the full-bleed sheet is gone.
        railMenuApp?.let { app ->
            RailTileMenu(
                app = app,
                anchor = railMenuAnchor,
                hazeState = hazeState,
                isDark = isDark,
                screenWidth = maxWidth,
                screenHeight = maxHeight,
                // P111 (F51): the top clamp is drawerTop, NOT the
                // bare statusBarTop — the clamp itself
                // (placeFloatingMenu: y >= topInset + 8.dp) holds,
                // but the defeated step was the INPUT: statusBarTop
                // is 0 while the status bar is hidden, so topPx was
                // only 8.dp and the menu's top-left corner sat in
                // the display's rounded corner, off-screen (the
                // Messenger case: the long menu flipped up and
                // clamped to 8.dp). drawerTop clears the cutout,
                // so the clamped top sits below it with its
                // corners visible.
                topInset = drawerTop,
                bottomInset = dockHeight + s.mock(12),
                onSetApp = {
                    railMenuApp = null
                    railMenuAnchor = null
                    pickerSlot = app.slot to app.label
                },
                onChangeIcon = {
                    railMenuApp = null
                    railMenuAnchor = null
                    slotIconTarget = SlotIconTarget(app.slot, app.label)
                },
                onMove = {
                    railMenuApp = null
                    railMenuAnchor = null
                    railReorderMode = true
                },
                // P102 (F12): Remove — the same clear the picker's
                // "Reset to default" uses: the slot returns to its
                // default and the tile disappears. The picker itself
                // is untouched.
                onRemove = {
                    // P115 (D164): removing a rail shortcut tile
                    // deletes Otto's record + icon + override + every
                    // placement; an app tile clears its slot as before.
                    if (app.target != null && AssignmentTargets.isShortcut(app.target)) {
                        AssignmentTargets.shortcutId(app.target)?.let { removeWebShortcut(it) }
                    } else {
                        assignmentStore.clear(app.slot)
                        assignments = assignmentStore.all()
                    }
                    railMenuApp = null
                    railMenuAnchor = null
                },
                onDismiss = {
                    railMenuApp = null
                    railMenuAnchor = null
                },
                onPlacedBounds = { rect -> popupBounds = rect.takeIf { it != IntRect.Zero } },
            )
        }

        // P101 (D157): the dock button's long-press menu — the
        // shared floating popup (the dock never had one). Tapping
        // an inline app reassigns directly, the same as a direct
        // picker tap; "Change app-action" and "Choose another
        // app…" open the full picker; the first TAP on an
        // unassigned button still opens the picker (D11).
        dockMenuSlot?.let { (slot, label) ->
            val dockTarget = assignments[slot]
            DockSlotMenu(
                slot = slot,
                label = label,
                // P106 (F24): the CENTRE slot (App drawer) opens
                // leftward, so its popup clears the rail strip
                // and the rail + bubbles stay visible. The other
                // dock slots keep the current placement — their
                // popups covering the strip is correct F17
                // behaviour (the rail hides for them).
                openLeftward = slot == AssignmentSlots.CENTRE,
                assignedApp = AssignmentTargets.appId(dockTarget ?: "")
                    ?.let { appById[it] },
                assignedTarget = dockTarget,
                drawerApps = drawerApps ?: emptyList(),
                anchor = dockMenuAnchor,
                hazeState = hazeState,
                isDark = isDark,
                screenWidth = maxWidth,
                screenHeight = maxHeight,
                // P111 (F51): the top clamp is drawerTop, NOT the
                // bare statusBarTop — the clamp itself
                // (placeFloatingMenu: y >= topInset + 8.dp) holds,
                // but the defeated step was the INPUT: statusBarTop
                // is 0 while the status bar is hidden, so topPx was
                // only 8.dp and the menu's top-left corner sat in
                // the display's rounded corner, off-screen (the
                // Messenger case: the long menu flipped up and
                // clamped to 8.dp). drawerTop clears the cutout,
                // so the clamped top sits below it with its
                // corners visible.
                topInset = drawerTop,
                bottomInset = dockHeight + s.mock(12),
                onLaunchShortcut = { shortcut ->
                    dockMenuSlot = null
                    dockMenuAnchor = null
                    launchShortcut(context, shortcut)
                },
                onChangeAction = {
                    dockMenuSlot = null
                    dockMenuAnchor = null
                    pickerSlot = slot to label
                },
                // The picker's Change-icon rule (P5/P5.10 item 8):
                // an assigned app, or an unassigned TALK/CENTRE
                // slot (their default icons are worth a custom
                // pick too).
                onChangeIcon = if ((dockTarget != null &&
                        AssignmentTargets.isApp(dockTarget)) ||
                    slot == AssignmentSlots.TALK || slot == AssignmentSlots.CENTRE
                ) {
                    {
                        dockMenuSlot = null
                        dockMenuAnchor = null
                        slotIconTarget = SlotIconTarget(slot, label)
                    }
                } else {
                    null
                },
                onPickInline = { inlineApp ->
                    assignmentStore.set(slot, AssignmentTargets.app(inlineApp.id))
                    assignments = assignmentStore.all()
                    dockMenuSlot = null
                    dockMenuAnchor = null
                },
                onChooseAnother = {
                    dockMenuSlot = null
                    dockMenuAnchor = null
                    pickerSlot = slot to label
                },
                onDismiss = {
                    dockMenuSlot = null
                    dockMenuAnchor = null
                },
                onPlacedBounds = { rect -> popupBounds = rect.takeIf { it != IntRect.Zero } },
            )
        }

        // P5 (D56): the per-slot icon change sheet — a photo pick
        // launches the system picker with the slot as the target; a
        // pack-icon pick writes the "pack:..." slot override; Reset
        // clears the slot override (deleting the old photo file when
        // the override was one). Every write bumps the slot-icon
        // trigger, so the new icon shows on the rail/dock at once.
        slotIconTarget?.let { target ->
            SlotChangeIconSheet(
                slotLabel = target.label,
                packs = iconPacks,
                resolver = iconResolver,
                hasOverride = slotIconStore.get(target.slot) != null,
                hazeState = hazeState,
                isDark = isDark,
                screenHeight = maxHeight,
                onPickPhoto = {
                    photoTargetSlot = target.slot
                    photoPicker.launch(
                        PickVisualMediaRequest(
                            ActivityResultContracts.PickVisualMedia.ImageOnly,
                        ),
                    )
                },
                onPickPackIcon = { packPackage, drawableName ->
                    val old = slotIconStore.get(target.slot)
                    slotIconStore.set(target.slot, "pack:$packPackage/$drawableName")
                    deletePhotoFileIfAny(old)
                    slotIconVersion++
                    slotIconTarget = null
                },
                onReset = {
                    val old = slotIconStore.get(target.slot)
                    deletePhotoFileIfAny(old)
                    slotIconStore.clear(target.slot)
                    slotIconVersion++
                    slotIconTarget = null
                },
                onDismiss = { slotIconTarget = null },
            )
        }

        // P5 (D23): the "Add app" picker (from the home menu) — the
        // app lands at the first free cell of the current page.
        if (addAppPickerOpen) {
            CanvasAddAppSheet(
                apps = drawerApps,
                hazeState = hazeState,
                isDark = isDark,
                screenHeight = maxHeight,
                onPick = { app ->
                    addAppToCanvas(app)
                    addAppPickerOpen = false
                },
                onDismiss = { addAppPickerOpen = false },
            )
        }

        // P5.12 (D117): the folder-name dialog for one app being filed
        // into a new folder from its long-press menu — the folder
        // lands at the app's cell with just that app inside. (The
        // drag-to-fold dialog is gone with the drag path — folders
        // are made from the menu now, never by dragging.)
        newCanvasFolderApp?.let { app ->
            FolderNameDialog(
                title = "New folder",
                initialName = "",
                onSave = { name -> commitCanvasFolderSingle(name, app) },
                onDismiss = { newCanvasFolderApp = null },
                hazeState = hazeState,
                isDark = isDark,
                screenHeight = maxHeight,
            )
        }
    }
    } // OttoTheme
}

/**
 * P5 (D56): the slot whose icon is being changed — the slot key
 * ("talk", "centre", "empty", "soft1".."soft4", "rail0".."rail14")
 * and the label the sheet shows.
 */
private data class SlotIconTarget(val slot: String, val label: String)

/**
 * System wallpaper as a bitmap, reloaded on resume so a wallpaper change
 * is picked up (D9 — Otto follows the system wallpaper; no in-launcher
 * picker). Returns the bitmap plus whether a load attempt has completed —
 * the initial null is "not loaded yet", not "no wallpaper".
 */
/**
 * P5.13 (D119): also returns the wallpaper-dark hint — is the system
 * wallpaper dark, from WallpaperManager.getWallpaperColors
 * (isStatusBarBackgroundDark, MainActivity.kt)? True = dark wallpaper,
 * false = light wallpaper, null = unknown (live wallpaper, or the
 * read failed). The hint is read in the same load() as the bitmap, so
 * it refreshes on every ON_RESUME — including after the user changes
 * the wallpaper in Settings and comes back — and at first composition.
 * This is the same source the status-bar icons already use, NOT the
 * P2.3 bitmap-luminance read (which failed three times with the same
 * signature, dark when the screen showed light): no bitmap, no
 * permission, the system's own colour analysis.
 */
/**
 * The wallpaper load: the bitmap, whether a load was attempted, the
 * status-bar darkness hint — and a version that bumps on every
 * load, so the theme (OttoTheme's scheme + kit) re-resolves on the
 * same ON_RESUME path that reloads the bitmap (P5.25, D98, plan §6
 * step 6: a wallpaper change re-themes without a restart).
 */
private data class WallpaperLoad(
    val bitmap: ImageBitmap?,
    val loaded: Boolean,
    val dark: Boolean?,
    val version: Int,
)

@Composable
private fun rememberWallpaperBitmap(context: Context): WallpaperLoad {
    var bitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var wallpaperDark by remember { mutableStateOf<Boolean?>(null) }
    var version by remember { mutableIntStateOf(0) }
    val activity = context as? ComponentActivity

    fun load() {
        bitmap = loadWallpaperBitmap(context)
        loaded = true
        wallpaperDark = isStatusBarBackgroundDark(WallpaperManager.getInstance(context))
        version++
    }

    if (activity != null) {
        DisposableEffect(activity) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) load()
            }
            activity.lifecycle.addObserver(observer)
            load()
            onDispose { activity.lifecycle.removeObserver(observer) }
        }
    } else {
        LaunchedEffect(Unit) { load() }
    }
    return WallpaperLoad(bitmap, loaded, wallpaperDark, version)
}

/**
 * P1.1 fix 2 — layered wallpaper load. P1 read only
 * WallpaperManager.drawable and converted it with toBitmap(); on Robert's
 * Pixel 10a that returned null — device background pixels were exactly the
 * #161616 fallback — so the wallpaper never drew. Two real failure modes
 * hide behind that null, and each layer below covers one:
 *
 * (1) Wallpaper FILE first: BitmapFactory always decodes a software
 *     bitmap, so this path is immune to the hardware-bitmap failure.
 * (2) Drawable with a hardware-safe conversion (AppResolve.toImageBitmap
 *     copies HARDWARE bitmaps to software first): covers the case where
 *     the file API fails but the drawable works.
 * (3) Null: a LIVE wallpaper has no static bitmap at all — getDrawable()
 *     and getWallpaperFile() both return null for it. The caller falls
 *     back to FLAG_SHOW_WALLPAPER (MainActivity) so the system draws the
 *     live wallpaper behind the UI instead of a black screen.
 *
 * P2.5 fix 3 — WHY the bitmap is null on Android 14+ (the dark-mode
 * dimming root cause, D14): on Android 14+, BOTH reads above throw
 * SecurityException for a normal app. WallpaperManagerService
 * .getWallpaperWithFeature requires MANAGE_EXTERNAL_STORAGE or
 * READ_WALLPAPER_INTERNAL (or the legacy READ_EXTERNAL_STORAGE check
 * in StorageManager.checkPermissionReadImages, which a targetSdk 36
 * app cannot pass). Otto holds neither, so both paths throw and this
 * returns null in BOTH modes — and the system then draws the wallpaper
 * itself (FLAG_SHOW_WALLPAPER), dimming it 0.4 (brightness 0.6x) in
 * dark mode. That is the dimming: a plain white wallpaper renders
 * mid-grey (153) in dark mode, exactly 0.6x, on every wallpaper type
 * (measured on device, P1.1 + P2.4 shots) — and Otto's window is NOT
 * dimmed (white glyphs render 255 in dark mode), so the dim is in the
 * system-drawn wallpaper, not Otto. The fix is the manifest's
 * MANAGE_EXTERNAL_STORAGE declaration: once granted (one-time, in
 * Settings → Special app access → All files access), the file path
 * above succeeds and Otto draws its own bitmap at full brightness in
 * both modes — and Haze gets a real blur source for the first time
 * (until now it has blurred a transparent fallback, so the panels
 * were unblurred translucent fills). Until the permission is granted
 * the FLAG_SHOW_WALLPAPER fallback (and its dark-mode dim) stays.
 * No toggle is added here — the D21 dimming toggle (off by default)
 * is P4 scope.
 */
private fun loadWallpaperBitmap(context: Context): ImageBitmap? {
    val wm = WallpaperManager.getInstance(context)
    val fromFile: ImageBitmap? = runCatching {
        wm.getWallpaperFile(WallpaperManager.FLAG_SYSTEM)?.use { pfd ->
            val bytes = FileInputStream(pfd.fileDescriptor).readBytes()
            decodeSampled(bytes, maxSize = 2048)?.asImageBitmap()
        }
    }.onFailure { e ->
        // P2.5 fix 3: log WHY the file read failed — on Android 14+
        // this is a SecurityException unless MANAGE_EXTERNAL_STORAGE is
        // granted (see the KDoc above), NOT a missing wallpaper.
        Log.w("Otto", "Wallpaper file unreadable: $e")
    }.getOrNull()
    if (fromFile != null) {
        Log.i("Otto", "Wallpaper loaded from file")
        return fromFile
    }
    val fromDrawable: ImageBitmap? = runCatching {
        wm.drawable?.toImageBitmap(maxSize = 2048)
    }.onFailure { e ->
        Log.w("Otto", "Wallpaper drawable unreadable: $e")
    }.getOrNull()
    if (fromDrawable != null) {
        Log.i("Otto", "Wallpaper loaded from drawable")
        return fromDrawable
    }
    Log.i("Otto", "No static wallpaper bitmap available (live wallpaper, or Android 14+ without MANAGE_EXTERNAL_STORAGE — see loadWallpaperBitmap KDoc)")
    return null
}

/** Decode [bytes] to a bitmap whose longest side is at most [maxSize]. */
private fun decodeSampled(bytes: ByteArray, maxSize: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    if (longest <= 0) return null
    var sample = 1
    while (longest / sample > maxSize) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}

/**
 * P2.4: the luminance machinery is GONE — DARK_LUMINANCE_THRESHOLD,
 * isBackgroundDark, wallpaperLuminance and loadDrawerWallpaperDark were
 * removed, not left unused. They were the wallpaper-driven selector for
 * the panel fills, the drawer labels and the status-bar icons; the
 * reading failed three times with the same signature (dark when the
 * screen showed light), so the panels stayed dark in every mode and the
 * app looked stuck in dark mode. The system theme (isSystemInDarkTheme,
 * above) is the only selector now. The wallpaper bitmap itself is still
 * loaded (loadWallpaperBitmap, above) — it is the IMAGE the panels blur
 * over (D9/D14), never a colour input.
 */

/**
 * P5.19 (D129 SUPERSEDED — auto-detect replaces the toggle, Robert
 * 2026-12-05 00:30 EST): ask the window for the display's CURRENT
 * mode — whatever refresh rate the system is using right now — so
 * Otto holds the system's rate. Never forces higher than the system
 * is using, by construction: the requested mode IS the current one.
 * Called on launch and on every resume. When the window already
 * prefers that mode, the set is a no-op. (The old 120 Hz helpers
 * and key are deleted with the toggle.)
 */
fun applyAutoFps(activity: Activity) {
    runCatching {
        val mode = activity.windowManager.defaultDisplay.mode
        val attrs = activity.window.attributes
        if (attrs.preferredDisplayModeId != mode.modeId) {
            attrs.preferredDisplayModeId = mode.modeId
            activity.window.attributes = attrs
        }
    }.onFailure { Log.w("Otto", "applyAutoFps failed: $it") }
}

// P115 (D164) + P115 push 5 (dex guard): the pin placement dialog —
// Chrome asked to pin a web shortcut; Otto asks where to put it
// (Canvas / Drawer / Rail) in the shared D157 floating popup,
// centred (a pin request has no anchor tile). Cancel dismisses =
// decline: accept() is NOT called, the shortcut stays unpinned.
// On a choice, accept() is called once, then the record is
// persisted and placed; on false nothing is placed. Extracted
// from the HomeScreen body: the inlined body pushed the
// BoxWithConstraints content lambda past 255 registers.
@Composable
private fun PinPlacementDialog(
    request: LauncherApps.PinItemRequest,
    hazeState: HazeState,
    isDark: Boolean,
    screenWidth: Dp,
    screenHeight: Dp,
    topInset: Dp,
    bottomInset: Dp,
    onPlace: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val pinInfo = request.shortcutInfo
    val pinLabel = pinInfo?.shortLabel?.toString()
        ?: pinInfo?.longLabel?.toString()
        ?: "Web shortcut"
    FloatingMenuShell(
        anchor = null,
        hazeState = hazeState,
        isDark = isDark,
        screenWidth = screenWidth,
        screenHeight = screenHeight,
        topInset = topInset,
        bottomInset = bottomInset,
        onDismiss = onDismiss,
    ) {
        Text(
            text = "Add to Home screen",
            color = if (isDark) Color(0xFFF5F5F5) else Color(0xFF1A1A1A),
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
        )
        Text(
            text = pinLabel,
            color = if (isDark) Color(0xFFAAAAAA) else Color(0xFF666666),
            fontSize = 13.sp,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
        )
        MenuRow(
            label = "Canvas",
            textColor = if (isDark) Color(0xFFF5F5F5) else Color(0xFF1A1A1A),
            onClick = { onPlace("canvas") },
        ) { }
        MenuRow(
            label = "Drawer",
            textColor = if (isDark) Color(0xFFF5F5F5) else Color(0xFF1A1A1A),
            onClick = { onPlace("drawer") },
        ) { }
        MenuRow(
            label = "Rail",
            textColor = if (isDark) Color(0xFFF5F5F5) else Color(0xFF1A1A1A),
            onClick = { onPlace("rail") },
        ) { }
        MenuRow(
            label = "Cancel",
            textColor = if (isDark) Color(0xFFAAAAAA) else Color(0xFF666666),
            onClick = onDismiss,
        ) { }
        Spacer(Modifier.height(4.dp))
    }
}

// P115 (D164) + P115 push 5 (dex guard): the drawer shortcut tile's
// long-press menu — Change icon (the same sheet as an app tile, on
// the string key) and Remove (deletes Otto's record + icon +
// override + every placement). No app rows: a shortcut has no app
// shortcuts, App info, Uninstall, Hide or Move. Extracted like the
// dialog above.
@Composable
private fun DrawerShortcutMenu(
    app: DrawerApp,
    anchor: IntRect?,
    hazeState: HazeState,
    isDark: Boolean,
    screenWidth: Dp,
    screenHeight: Dp,
    topInset: Dp,
    bottomInset: Dp,
    onChangeIcon: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    FloatingMenuShell(
        anchor = anchor,
        hazeState = hazeState,
        isDark = isDark,
        screenWidth = screenWidth,
        screenHeight = screenHeight,
        topInset = topInset,
        bottomInset = bottomInset,
        onDismiss = onDismiss,
    ) {
        Text(
            text = app.label,
            color = if (isDark) Color(0xFFF5F5F5) else Color(0xFF1A1A1A),
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
        )
        MenuRow(
            label = "Change icon",
            textColor = if (isDark) Color(0xFFF5F5F5) else Color(0xFF1A1A1A),
            onClick = onChangeIcon,
        ) { }
        MenuRow(
            label = "Remove",
            textColor = if (isDark) Color(0xFFF5F5F5) else Color(0xFF1A1A1A),
            onClick = onRemove,
        ) { }
        Spacer(Modifier.height(4.dp))
    }
}

// P115 (D164) + P115 push 5 (dex guard): the shortcut branch of the
// icon change sheet — the picker itself is reusable, only the
// write path takes the string key "shortcut:<recordId>".
// Extracted like the dialog above.
@Composable
private fun ShortcutChangeIconSheet(
    app: DrawerApp,
    currentOverride: String?,
    packs: List<IconPackInfo>,
    resolver: IconPackResolver,
    hazeState: HazeState,
    isDark: Boolean,
    screenHeight: Dp,
    onPickPhoto: () -> Unit,
    onPickPackIcon: (String, String) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    ChangeIconSheet(
        app = app,
        packs = packs,
        resolver = resolver,
        hasOverride = currentOverride != null,
        hazeState = hazeState,
        isDark = isDark,
        screenHeight = screenHeight,
        onPickPhoto = onPickPhoto,
        onPickPackIcon = onPickPackIcon,
        onReset = onReset,
        onDismiss = onDismiss,
    )
}

// P115 (D164) + P115 push 6 (dex guard): the D164 shortcut state in
// one remembered holder — see the declaration above. The store is
// created once with the holder; the record list + icon version +
// pending pin request + drawer menu state are plain MutableState
// fields, so reads/writes behave exactly as the separate vars did.
// iconVersion is the reload trigger — a custom-icon pick, a
// placement or a removal re-resolves the shortcut tiles' icons at
// once (the override store is read live). byId is a plain getter
// (a fresh map per access — the list is small and every access site
// is a tap handler, an effect or a remember key, never a hot
// composition loop).
private class ShortcutUiState(context: Context) {
    val store = WebShortcutStore(context)
    var shortcuts by mutableStateOf(store.all())
    var iconVersion by mutableIntStateOf(0)
    var pinRequest by mutableStateOf<LauncherApps.PinItemRequest?>(null)
    var drawerMenuShortcut by mutableStateOf<DrawerApp?>(null)
    var drawerMenuShortcutAnchor by mutableStateOf<IntRect?>(null)
    val byId: Map<String, WebShortcutRecord>
        get() = shortcuts.associateBy { it.id }
}

