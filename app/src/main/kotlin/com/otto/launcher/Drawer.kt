@file:OptIn(ExperimentalHazeApi::class, ExperimentalFoundationApi::class)

package com.otto.launcher

import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.otto.core.AppEntry
import com.otto.core.DrawerFolder
import com.otto.core.ottoSearchApps
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeState
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * App drawer (P2, PLAN.md §6, mockup.html): opened by the centre grid
 * button only; alphabetical grid of the phone's REAL apps with their real
 * icons (never letter tiles); letter slider on the right edge (A–Z, ALWAYS
 * visible since P2.1 — no auto-hide; drag AND tap to jump, and the letter
 * of the section currently in view is marked inline, bold +
 * high-contrast, never a pop-out bubble); search ON at the top by default
 * (D19), filtering as you type, ranked by the Rust core (prefix first,
 * then substring, alphabetical within each group).
 *
 * Closing: centre grid button again (the dock stays visible below the
 * drawer), Back, tapping the empty space in the drawer, or Done — with a
 * quick smooth fade (~180ms) on open and close (HomeScreen). Tapping an
 * app launches it and closes the drawer. No keyboard appears unless the
 * user taps Search — then it is the system keyboard (scope item 6); the
 * drawer never opens the keyboard on its own.
 *
 * LOOK (P2.1): the drawer is matte frosted glass like the rest of the
 * one-UI-kit — Haze blur 16dp over the wallpaper, light
 * rgba(255,255,255,.42) / dark rgba(22,22,22,.5) at the P2.4 alphas,
 * following the SYSTEM THEME in use (P2.4 — not the wallpaper) — never
 * solid/opaque. Bottom corners rounded 12px in mockup units
 * (scale.mock(12)), matching the clock box. The panel is fully solid
 * when settled: the blur + tint leave no home-screen content legible
 * through it (the P2 video "ghosting" was the old exit fade caught
 * mid-flight, not a settled-panel defect — see the P2.1 record). The
 * drawer sits ABOVE the home content but ENDS ABOVE the dock, with a
 * 12px gap (mockup units) so the centre button stays visible and
 * tappable: the plan's closing rule (centre button again) requires the
 * dock to stay visible, so the drawer cannot cover it (the mockup's
 * fullscreen drawer would make the centre button unreachable). The
 * caller sizes the drawer with bottom padding equal to the measured dock
 * height + the 12px gap. The "Done" button is the mockup's close
 * control, kept for the same reason.
 *
 * P2.2: (D24) the clock and rail are hidden while the drawer is open
 * (HomeScreen), so the live blur samples only the wallpaper — the
 * ghosting in Robert's P2.1 screenshot was the clock/rail showing
 * through the panel's 50%-alpha fill, not the blur itself; (D25
 * REVISED, P2.4) app labels and section headers follow the system
 * theme, not the wallpaper brightness — the wallpaper rule is
 * superseded (Robert, 2026-12-01); (D26) the "Apps" title is gone — Done only, right-aligned;
 * (D27) all four corners rounded 12px, and the panel is inset below
 * the status bar by the caller (WindowInsets.statusBars) — the old
 * .statusBarsPadding() only inset the content, not the panel, which is
 * why the outline ran off the top edge. The letter slider's letters are
 * slightly larger (12sp, line-height 17sp) so the column stands
 * slightly taller.
 *
 * NOT in P2.1: drag an app from the drawer onto the home canvas (D23,
 * P5 — a drag on an app icon here only scrolls the grid, outside the
 * P4.5 reorder mode, where a drag reorders the drawer itself); long-press
 * reassign (D11, P3); the empty-button picker (D1, P3); tappable
 * clock/date (D20, P3); the Settings page and haptics (P4). The letter
 * and Done colours are neutral greys in P2.1 — the system dynamic-colour
 * accent lands with the theme work in P4, and the default MaterialTheme
 * purple is never used.
 */
@Composable
fun Drawer(
    hazeState: HazeState,
    apps: List<DrawerApp>?,
    entries: List<AppEntry>,
    letterIndex: List<Long>,
    scale: Float,
    isDark: Boolean,
    // P5.13 (D119): is the wallpaper dark, from the system's
    // WallpaperColors hint (null when unknown) — drives the app labels
    // and section headers, which sit on the wallpaper. The panel kit
    // (title, search, Done, slider) stays mode-driven.
    wallpaperDark: Boolean? = null,
    onClose: () -> Unit,
    onLaunch: (DrawerApp) -> Unit,
    modifier: Modifier = Modifier,
    // P4.2 (D40/D41/D30/D43): long-press an app's icon for the menu
    // (shortcuts, App info / Uninstall, Change icon, Hide app).
    // Tap still launches; a drag still scrolls the grid.
    // P4.6 (D84): the callback carries the pressed cell's
    // root-space bounds (or null when the cell is not laid out) so
    // the floating menu can anchor to the item that opened it.
    onLongPressApp: (DrawerApp, IntRect?) -> Unit = { _, _ -> },
    // P124 (F72): like onLongPressApp — a contact tap carries the
    // tapped row's root-space bounds, so the action popup can
    // anchor directly under the row. HomeScreen renders the popup
    // (like every other floating menu); the Drawer holds no sheet
    // state of its own any more.
    onContactAction: (SearchContact, IntRect?) -> Unit = { _, _ -> },
    // P4.1 (D5/D19): the Settings choices — search on/off, and its
    // position (top or bottom). Defaults preserve the P2 behaviour:
    // ON, at the TOP. With search off the field is gone entirely
    // (the query stays empty, so the full list shows).
    searchOn: Boolean = true,
    searchPosition: SearchPosition = SearchPosition.TOP,
    // P4.3 (D52): the drawer grid size (columns + density) from
    // Settings — 4x4, 4x6, 5x5, 5x6, default 4x4.
    gridSize: DrawerGridSize = DrawerGridSize.FOUR_BY_FOUR,
    // P4.3 (D47): the user's folders, interleaved alphabetically
    // with the apps. When folderName is non-null the drawer is
    // showing that folder's apps instead of the main grid.
    folders: List<DrawerFolder> = emptyList(),
    folderName: String? = null,
    onFolderBack: () -> Unit = {},
    onOpenFolder: (DrawerFolder) -> Unit = {},
    // P4.6 (D84): like onLongPressApp — the pressed folder cell's
    // root-space bounds travel with the callback for the menu anchor.
    onLongPressFolder: (DrawerFolder, IntRect?) -> Unit = { _, _ -> },
    // P4.5 (D76 REVISED): the pinned drawer items — the order ids
    // ("app:package/class" / "folder:<uuid>") the user pinned via
    // the long-press popup. Pinned items sit at the top of the main
    // grid in their own section, marked by a thumbtack glyph; the
    // old global "Pin folders to top" Settings toggle is gone
    // (D76 REVISED, Robert 2026-12-02 — per-item pinning replaces
    // it, and any app can be pinned, not just folders).
    pinnedIds: Set<String> = emptySet(),
    // P115 (D164): the pinned web shortcuts, as DrawerApps (id
    // "shortcut:<recordId>") — they render ONLY in the pinned
    // section, never in the alphabetical list (a shortcut is not in
    // appById). Tap and long-press flow through the existing
    // onLaunch / onLongPressApp callbacks; HomeScreen routes on the
    // id prefix.
    pinnedShortcuts: List<DrawerApp> = emptyList(),
    // P4.4 (D71 REVISED): the user's custom drawer order (stored
    // rank of "app:package/class" / "folder:<uuid>" ids) — empty
    // means alphabetical. Applies to the main grid only, never
    // inside a folder view.
    customOrder: List<String> = emptyList(),
    // P4.5 (D71 REVISED AGAIN): in-drawer drag reorder — no sheet.
    // When reorderMode is on, the grid stops scrolling and a drag
    // on an app or folder moves it in the grid; the new order is
    // live-saved through onCustomOrderChanged on every move.
    // Tap-outside / Back / Done exits reorder mode first (the
    // caller closes the drawer on the next one).
    reorderMode: Boolean = false,
    onReorderModeExit: () -> Unit = {},
    onCustomOrderChanged: (List<String>) -> Unit = {},
    // P4.4 (D74): the FULL app list, foldered apps included — the
    // folder preview looks its member icons up here, because
    // foldered apps are filtered out of [apps].
    allApps: List<DrawerApp> = emptyList(),
    // P5 (D73): the font choice — the drawer app labels.
    fontFamily: FontFamily = FontFamily.Default,
    // P5.19 (D44): notification badges — counts per package + the
    // Settings toggle; app cells and folders read them through the
    // shared resolver (Badges.kt).
    badgeCounts: Map<String, Int> = emptyMap(),
    badgesOn: Boolean = true,
    // P5.19 (D50): app suggestions — the ranked apps, most suggested
    // first (empty when off, unpermitted, or nothing to suggest).
    // They render as a row at the top of the main grid.
    suggestedApps: List<DrawerApp> = emptyList(),
    // P122 (D49): universal search — the extra sources, the
    // per-source toggles, the contacts permission wiring, and the
    // settings jump. Defaults preserve the apps-only search.
    // allShortcuts is EVERY web shortcut (not just the pinned
    // ones); folders arrives already (the folders param above).
    allShortcuts: List<DrawerApp> = emptyList(),
    searchToggles: SearchToggles = SearchToggles(),
    // P122 (D49 §6): the contacts permission was asked once this
    // process (flag held in HomeScreen); the callback marks it.
    contactsPermissionAsked: Boolean = false,
    onContactsPermissionAsked: () -> Unit = {},
    // P122 (D49 §4.3): a settings result jumps to that setting —
    // the key of the row to scroll to.
    onOpenSettings: (String) -> Unit = {},
    // P124 (F72): the screenHeight param went with the bottom
    // sheet — the anchored popup takes its own screen dims from
    // HomeScreen, where it is rendered.
    // P122 (D49 Q7): hidden apps stay hidden in search — the
    // explicit filter in the search path (the main grid is already
    // filtered by the caller, but a folder view can hold a hidden
    // app, and a typed query must never find it).
    hiddenAppIds: Set<String> = emptySet(),
) {
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    val gridState = rememberLazyGridState()
    val columnClick = remember { MutableInteractionSource() }
    val letterClick = remember { MutableInteractionSource() }

    // P2.4: panel colours follow the SYSTEM THEME (isDark), not the
    // wallpaper brightness. In dark mode on a light wallpaper the panel
    // is dark frosted glass (with the more see-through P2.4 dark fill,
    // so it reads as glass, not a slab), in light mode it is light.
    // The P2.3 wallpaper-driven selection is removed: it read a
    // remembered state defaulting to dark, so the panel stayed dark in
    // every mode. The whole panel kit — fill, border and every text
    // colour that sits on the panel (title, search, Done, slider) —
    // follows the fill: a light panel with light text would be
    // unreadable. Same values, same blur: only which kit is selected
    // changes. The search pill and slider pill stay solid, as in the
    // mockup.
    // P5.25 (D98): the panel fill and the two SOLID surfaces
    // (search pill, letter rail) come from the resolved kit
    // (seed-tinted in Material You, today's constants in
    // Neutral); the border and every text colour stay neutral.
    // The search pill and slider pill stay solid, as in the
    // mockup — the seed tint is applied to their solid colour,
    // not to a frost fill.
    val kit = LocalOttoKit.current
    val fill = kit.fill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val titleColor = if (isDark) Color(0xFFF5F5F5) else Color(0xFF1A1A1A)
    // P2.4 (D25 REVISED): app labels and section headers follow the
    // SYSTEM THEME (isDark), not the wallpaper brightness — dark labels
    // in light mode, white labels in dark mode (Robert, 2026-12-01).
    // The wallpaper rule is superseded: the brightness reading failed
    // three times with the same signature (dark when the screen showed
    // light), so the labels stayed white on a light wallpaper. See
    // drawerLabelColor / drawerHeaderColor below.
    // P5.13 (D119): the app labels and section headers sit on the
    // wallpaper, so they follow the wallpaper hint (null falls back
    // to the mode colour). The panel kit below stays mode-driven.
    val labelColor = labelColorForWallpaperHint(wallpaperDark, isDark)
    val headerColor = headerColorForWallpaperHint(wallpaperDark, isDark)
    val searchFill = kit.searchFill
    val searchText = if (isDark) Color(0xFFAAAAAA) else Color(0xFF666666)
    // P4.6 (D83): "Done" follows the label colour in both modes —
    // black in light mode, the app-label colour in dark mode. The
    // letter-slider's muted letters keep the old greys (a different
    // element — the D83 finding was the Done button, not the slider).
    // P5.13 (D119): Done sits on the panel (frost), so it stays on
    // the MODE label colour — not the wallpaper-driven one above.
    val doneColor = if (isDark) drawerLabelColor(isDark) else Color.Black
    val sliderMutedColor = if (isDark) Color(0xFFBBBBBB) else Color(0xFF555555)
    val sliderFill = kit.sliderFill

    // Visible apps: the full sorted list, or the Rust-ranked search results
    // while a query is typed. The Rust call is cheap (a few hundred short
    // labels) and runs per keystroke.
    val sortedApps = apps ?: emptyList()
    val visibleApps by remember(query, sortedApps) {
        derivedStateOf {
            if (query.isBlank()) {
                sortedApps
            } else {
                val ranked = runCatching { ottoSearchApps(entries, query) }.getOrNull()
                    ?: return@derivedStateOf emptyList()
                val byId = sortedApps.associateBy { it.id }
                ranked.mapNotNull { byId[it.id] }
            }
        }
    }
    val searching = query.isNotBlank()
    // P4.5 (D71 REVISED AGAIN): in reorder mode the search query is
    // ignored — the grid shows the full drawer, not the ranked
    // results, because the drag reorders the drawer itself, never a
    // search ranking. The query text stays; leaving reorder mode
    // brings the results back.
    val effectiveSearching = searching && !reorderMode

    // P122 (D49 §6): the contacts permission — READ_CONTACTS is
    // asked the first time the user types in the drawer search
    // field, from the search screen itself, with one line
    // explaining why (the READ_PHONE_STATE precedent,
    // HomeScreen.kt:347–361): rememberLauncherForActivityResult
    // (RequestPermission()), asked once per process
    // (contactsPermissionAsked, held in HomeScreen), only while the
    // search field is in front of the user. Never in onboarding,
    // never at install.
    val context = LocalContext.current
    var contactsGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> contactsGranted = granted }
    // P122 (D49 §4.1): the cached contact list — loaded once per
    // drawer open (or when the permission is granted), on
    // Dispatchers.IO inside loadUniversalSearchContacts. Never
    // re-queried per keystroke: the ranking runs per keystroke
    // over this cached list, not the provider — the provider query
    // lives in the loader, never inside the query derivedStateOf
    // below.
    var cachedContacts by remember { mutableStateOf<List<SearchContact>?>(null) }
    LaunchedEffect(contactsGranted) {
        if (contactsGranted) {
            cachedContacts = loadUniversalSearchContacts(context)
        } else {
            cachedContacts = null
        }
    }
    // P122 (D49 §6): ask the first time a query is typed in this
    // session — permission neither granted nor asked yet. The flag
    // flip (via onContactsPermissionAsked) stops any re-ask, so a
    // denial never loops: only a tap on the note row asks again.
    LaunchedEffect(query, contactsGranted) {
        if (query.isNotBlank() && !contactsGranted && !contactsPermissionAsked) {
            onContactsPermissionAsked()
            contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
        }
    }
    // P122 (D49 §5): the sectioned results while searching — the
    // flat ranked list is replaced by sections in the fixed order
    // Apps, Contacts, Web shortcuts, Folders, Settings, Calculator,
    // then the web row last. The ranking runs per keystroke over
    // the cached lists (contacts cached above, shortcuts/folders
    // from the stores, settings static) — never a provider query
    // here. Hidden apps are filtered out of the app results
    // exactly as they are filtered out of the drawer list.
    val searchSections by remember(query, visibleApps, cachedContacts, contactsGranted, allShortcuts, folders, searchToggles, hiddenAppIds) {
        derivedStateOf {
            if (query.isBlank()) {
                emptyList()
            } else {
                assembleUniversalSearchSections(
                    query = query,
                    rankedApps = visibleApps.filter { it.id !in hiddenAppIds },
                    contacts = cachedContacts ?: emptyList(),
                    contactsGranted = contactsGranted,
                    shortcuts = allShortcuts,
                    folders = folders,
                    settingsEntries = universalSearchSettingsEntries(),
                    toggles = searchToggles,
                )
            }
        }
    }
    // P122 (D49 §5): the sectioned results flattened for the grid —
    // section headers full-span, app cells in the grid (the
    // existing AppCell rendering), every other row full-span.
    val searchFlatItems = remember(searchSections) {
        val items = ArrayList<SearchFlatItem>()
        for (section in searchSections) {
            if (section.title != null) items.add(SearchFlatItem.Header(section.title))
            for (item in section.items) items.add(SearchFlatItem.Row(item))
        }
        items.toList()
    }
    val baseApps = if (reorderMode) sortedApps else visibleApps

    // P4.4 (D74): the folder preview shows the icons of the apps
    // inside the folder — looked up in the FULL app list (allApps),
    // because foldered apps are filtered out of visibleApps. Up to
    // four icons per folder, in folder order.
    val folderMemberIcons = remember(allApps, folders) {
        val byId = allApps.associateBy { it.id }
        folders.associate { folder ->
            folder.id to folder.apps.mapNotNull { byId[it]?.icon }.take(4)
        }
    }

    // P4.5 (D76 REVISED + D71 REVISED AGAIN): the main grid's two
    // regions — the pinned section and the rest. Pinned items are
    // the ones whose order id is in pinnedIds (any app or folder,
    // pinned from the long-press popup). By default (no custom
    // order): pinned folders first, then pinned apps, each group
    // alphabetical. With a custom order, the pinned items follow
    // their stored rank — a pinned app can sit above a pinned
    // folder — with anything missing alphabetical at the end. The
    // rest follows the stored rank the same way, else alphabetical.
    // Inside a folder view there is no pinned section and no custom
    // order: a folder's apps stay alphabetical. The drag-reorder
    // handlers below read these two lists, so they are derived
    // separately from the flat list.
    val (pinnedData, restData) = remember(baseApps, effectiveSearching, folders, pinnedIds, pinnedShortcuts, customOrder, folderName, reorderMode) {
        if (effectiveSearching || (baseApps.isEmpty() && folders.isEmpty())) {
            emptyList<DrawerItem>() to emptyList()
        } else if (folderName != null) {
            val all = baseApps.map { DrawerItem.App(it) } +
                folders.map { DrawerItem.Folder(it) }
            emptyList<DrawerItem>() to all.sortedBy { drawerItemLabel(it).lowercase() }
        } else {
            val allData = baseApps.map { DrawerItem.App(it) } +
                folders.map { DrawerItem.Folder(it) }
            val (pin, rest) = allData.partition { drawerItemOrderId(it) in pinnedIds }
            // P115 (D164): pinned shortcuts join the pinned section
            // (label-sorted, after the ranked apps/folders) — they
            // are pinned by construction (the param only holds pinned
            // ones), so they never enter the rest list.
            val shortcutItems = pinnedShortcuts.map { DrawerItem.Shortcut(it) }
                .sortedBy { it.app.label.lowercase() }
            (orderPinnedItems(pin, customOrder) + shortcutItems) to orderRestItems(rest)
        }
    }

    // Sectioned flat list (headers only when not searching) + the flat
    // position of each section header, for the letter-slider jumps.
    // The pinned section comes first, marked by a thumbtack glyph
    // (PinnedHeader) instead of a letter header; the header positions
    // count the pinned prefix, so the slider's jumps still land on
    // the right rows.
    val (flatItems, headerPosition) = remember(pinnedData, restData, effectiveSearching, baseApps, suggestedApps) {
        if (effectiveSearching || (baseApps.isEmpty() && folders.isEmpty())) {
            baseApps.map { DrawerItem.App(it) } to emptyMap<Char, Int>()
        } else {
            val items = ArrayList<DrawerItem>()
            val headers = HashMap<Char, Int>()
            var current: Char? = null
            // P5.19 (D50): the suggestions row sits above the pinned
            // section — it is a row, not a section, so it takes no
            // header position.
            if (suggestedApps.isNotEmpty()) {
                items.add(DrawerItem.Suggestions(suggestedApps))
            }
            if (pinnedData.isNotEmpty()) {
                items.add(DrawerItem.PinnedHeader)
                items.addAll(pinnedData)
            }
            for (item in restData) {
                val key = sectionKey(drawerItemLabel(item))
                if (key != current) {
                    current = key
                    headers[key] = items.size
                    items.add(DrawerItem.Header(key))
                }
                items.add(item)
            }
            items.toList() to headers.toMap()
        }
    }

    // P2.1: the slider is ALWAYS visible now (no auto-hide). The letter
    // of the section currently in view is marked inline in the slider
    // (bold + high-contrast), never a pop-out bubble.
    val currentLetter by remember(flatItems) {
        derivedStateOf {
            currentSectionLetter(flatItems, gridState.firstVisibleItemIndex)
        }
    }

    // P4.6 (D84): the on-screen bounds of every app/folder cell,
    // keyed by order id ("app:<id>" / "folder:<id>") — the
    // long-press menu anchors to the pressed item's bounds. A plain
    // map, not state: it is written during layout
    // (onGloballyPositioned) and read only in the long-press
    // handlers, so it never triggers a recomposition.
    val cellBounds = remember { mutableMapOf<String, LayoutCoordinates>() }
    val density = LocalDensity.current

    // P4.6 (D84): the root-space bounds of the cell with this order
    // id, or null when the cell is not laid out — the floating
    // menu's anchor (a null anchor centres the menu on screen).
    fun anchorFor(orderId: String): IntRect? {
        val coords = cellBounds[orderId] ?: return null
        val rect = coords.boundsInRoot()
        return IntRect(
            rect.left.roundToInt(), rect.top.roundToInt(),
            rect.right.roundToInt(), rect.bottom.roundToInt(),
        )
    }

    // P124 (F72): the on-screen bounds of every contact search row,
    // keyed by contact id — the same cellBounds pattern: a plain
    // map, written during layout (onGloballyPositioned) and read
    // only in the tap handler, so it never triggers recomposition.
    val contactRowBounds = remember { mutableMapOf<String, LayoutCoordinates>() }

    // P124 (F72): the root-space bounds of the tapped contact row,
    // or null when the row is not laid out — the action popup's
    // anchor (a null anchor centres the popup on screen).
    fun contactAnchorFor(contact: SearchContact): IntRect? {
        val coords = contactRowBounds[contact.id] ?: return null
        val rect = coords.boundsInRoot()
        return IntRect(
            rect.left.roundToInt(), rect.top.roundToInt(),
            rect.right.roundToInt(), rect.bottom.roundToInt(),
        )
    }

    // P4.5 (D71 REVISED AGAIN): in-drawer drag reorder. The drag
    // runs on the grid itself (pointerInput, below): the pointer
    // position resolves to the item under it from the grid's layout
    // info, and a move across a cell swaps the dragged item into
    // that slot, live-saving the whole order on every move — the
    // same live-save the P4.4 sheet had. A drag never crosses the
    // pinned/rest boundary: dropping a pinned item among the rest
    // (or the reverse) is ignored, so a drag cannot silently pin
    // or unpin. Headers are not drop targets either — dragging
    // past one just keeps going to the next cell. The pointer Y is
    // held in a plain holder, not Compose state: it is written on
    // every drag event, and making it state would re-compose the
    // whole drawer at pointer rate. The refs are rememberUpdatedState,
    // so the gesture block (keyed on reorderMode, so it is not
    // restarted by re-composition) always reads the current lists.
    // P4.10 (item 2 — the finite drag): the dragged item now
    // follows the finger (dragPointer / dragCellCenter, below).
    // Measured on Robert's P4.9 video: the drag never ended early
    // — the swap worked, then the item swapped BACK while the
    // finger was still held, because the finger drifted left
    // across the cell the item had just vacated and
    // moveDraggedTo re-targeted on every move. The item stayed
    // in its slot while the finger wandered, so the return read
    // as the drag ending and the item snapping back. Glued to
    // the finger, the item visibly stays held until lift.
    var dragId by remember { mutableStateOf<String?>(null) }
    var autoScrollJob by remember { mutableStateOf<Job?>(null) }
    val dragPointerY = remember { DragPointerY() }
    // P4.10 (item 2 — the drag follows the finger): the dragged
    // item renders glued to the finger (see the graphicsLayer in
    // the cell, below), so the drag cannot end in the user's eyes
    // while the finger is still held. dragPointer is the item's
    // rendered centre in grid-local coordinates — it starts at
    // the picked cell's centre (no jump at pickup) and then
    // tracks the finger's movement 1:1. The dragged cell's
    // layout centre comes from the grid's layout info (see the
    // item lambda, below); the translation is pointer minus
    // centre, so the item stays on the finger through a swap
    // with no jump. dragPointer is read ONLY by the dragged
    // cell's graphicsLayer, so only that one cell re-composes
    // at pointer rate — the rest of the drawer never sees these
    // writes. gridCoords is the grid's own coordinates, for
    // converting a cell's bounds into grid-local space at pickup.
    var dragPointer by remember { mutableStateOf<Offset?>(null) }
    var gridCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val flatRef = rememberUpdatedState(flatItems)
    val pinnedRef = rememberUpdatedState(pinnedData)
    val restRef = rememberUpdatedState(restData)
    val pinnedIdsRef = rememberUpdatedState(pinnedIds)

    fun endDrag() {
        autoScrollJob?.cancel()
        autoScrollJob = null
        dragId = null
        dragPointerY.y = null
        dragPointer = null
    }

    // P4.5 (D71 REVISED AGAIN): edge auto-scroll while a drag is
    // held near the top or bottom edge (120px band). LazyGridState
    // has no pixel scrollBy in Compose 1.7 (CI run 46917461940:
    // unresolved reference), so the loop steps one item at a time
    // with the proven scrollToItem, every 120 ms — steady, and a
    // jump past the end clamps to a no-op.
    fun startAutoScroll() {
        autoScrollJob = scope.launch {
            while (true) {
                val y = dragPointerY.y ?: break
                val viewport =
                    gridState.layoutInfo.viewportSize.height
                when {
                    y < 120f -> {
                        val target = (gridState.firstVisibleItemIndex - 1)
                            .coerceAtLeast(0)
                        if (target != gridState.firstVisibleItemIndex) {
                            gridState.scrollToItem(target)
                        }
                    }
                    y > viewport - 120f -> {
                        gridState.scrollToItem(
                            gridState.firstVisibleItemIndex + 1,
                        )
                    }
                    else -> Unit
                }
                delay(120)
            }
        }
    }

    // P4.5: leaving reorder mode ends any drag in flight.
    LaunchedEffect(reorderMode) {
        if (!reorderMode) endDrag()
    }

    fun itemAt(offset: Offset): DrawerItem? {
        val info = gridState.layoutInfo.visibleItemsInfo.firstOrNull { item ->
            val x = offset.x.toInt()
            val y = offset.y.toInt()
            x in item.offset.x..(item.offset.x + item.size.width) &&
                y in item.offset.y..(item.offset.y + item.size.height)
        } ?: return null
        return flatRef.value.getOrNull(info.index)
    }

    // P4.6 (D86): the nearest app/folder to a press point, within
    // 48dp — the pickup fallback for presses landing in the gaps
    // between cells or on a header row (itemAt returns null there).
    // Headers are never pickup targets.
    fun nearestItemAt(offset: Offset): DrawerItem? {
        var best: DrawerItem? = null
        var bestDist = Float.MAX_VALUE
        for (info in gridState.layoutInfo.visibleItemsInfo) {
            val item = flatRef.value.getOrNull(info.index) ?: continue
            if (item !is DrawerItem.App && item !is DrawerItem.Folder) continue
            val cx = info.offset.x + info.size.width / 2f
            val cy = info.offset.y + info.size.height / 2f
            val dx = offset.x - cx
            val dy = offset.y - cy
            val dist = dx * dx + dy * dy
            if (dist < bestDist) {
                bestDist = dist
                best = item
            }
        }
        val thresholdPx = with(density) { 48.dp.toPx() }
        return if (bestDist <= thresholdPx * thresholdPx) best else null
    }

    fun moveDraggedTo(position: Offset) {
        val id = dragId ?: return
        val target = itemAt(position) ?: return
        val targetId = drawerItemOrderId(target)
        if (targetId.isEmpty() || targetId == id) return
        // P4.6 (D85 REVISED — pinned-only): a drag can only land on
        // another pinned item; anything else is ignored, so a drag
        // can never leave the pinned section (and cannot pin/unpin).
        // dragId itself is always pinned — the pickup gate in
        // onDragStart, below, enforces that.
        if (targetId !in pinnedIdsRef.value) return
        val region = pinnedRef.value
        val from = region.indexOfFirst { drawerItemOrderId(it) == id }
        val to = region.indexOfFirst { drawerItemOrderId(it) == targetId }
        if (from < 0 || to < 0 || from == to) return
        val next = region.toMutableList().apply { add(to, removeAt(from)) }
        // The stored order is one list for the whole grid: the
        // pinned display order followed by the rest display order.
        // The derivation re-partitions by pinned state and ranks
        // within each region, so saving both regions in display
        // order round-trips exactly.
        val fullOrder = (next + restRef.value)
            .map { drawerItemOrderId(it) }
        onCustomOrderChanged(fullOrder)
    }

    // P4.15 (D108): the last letter the slider produced — the
    // letter-switch tick fires only when the effective letter
    // actually changes, not on every drag event for the same letter.
    var lastSliderLetter by remember { mutableStateOf<Char?>(null) }

    fun jumpToLetter(letter: Char, animate: Boolean) {
        val slot = (letter - 'A').coerceIn(0, 25)
        var effective: Char? = null
        // Rust's letter index is the authority for which letters have apps:
        // a letter with no apps jumps to the next letter that has one.
        for (i in slot..25) {
            if ((letterIndex.getOrNull(i) ?: -1L) >= 0) {
                effective = 'A' + i
                break
            }
        }
        if (effective == null) {
            for (i in slot - 1 downTo 0) {
                if ((letterIndex.getOrNull(i) ?: -1L) >= 0) {
                    effective = 'A' + i
                    break
                }
            }
        }
        // Fallback if the Rust index is unavailable: the section headers.
        if (effective == null) {
            val letters = headerPosition.keys.filter { it in 'A'..'Z' }.sorted()
            effective = letters.firstOrNull { it >= letter } ?: letters.lastOrNull()
        }
        val target = effective?.let { headerPosition[it] } ?: return
        // P4.15 (D108): tick once per letter switch — drag-scrub
        // and tap both land here, and the dedup keeps the motor from
        // buzzing on every move event for one letter.
        if (effective != lastSliderLetter) {
            lastSliderLetter = effective
            Haptics.playLetterSwitch()
        }
        scope.launch {
            if (animate) gridState.animateScrollToItem(target)
            else gridState.scrollToItem(target)
        }
    }

    var sliderHeightPx by remember { mutableStateOf(0) }
    fun dragToLetter(yPx: Float) {
        if (sliderHeightPx <= 0) return
        val index = ((yPx / sliderHeightPx) * 26f).toInt().coerceIn(0, 25)
        jumpToLetter('A' + index, animate = false)
    }

    // P4.5 (D71 REVISED AGAIN): Back exits reorder mode first —
    // the drawer itself closes on the next Back.
    BackHandler { if (reorderMode) onReorderModeExit() else onClose() }

    // P2.1: frosted glass panel (one-UI-kit). P2.2 (D27): ALL four
    // corners rounded 12px in mockup units — the top corners match the
    // bottom ones now that the panel is inset below the status bar by the
    // caller (HomeScreen, WindowInsets.statusBars), so the panel's full
    // outline is visible. Modifier order matches ClockBox: shadow, clip
    // (the blur is clipped to the rounded shape), frost, border.
    val drawerShape = RoundedCornerShape(scale.mock(12))
    Column(
        modifier = modifier
            .fillMaxSize()
            // P5.20 (D135): a few dp of inset on the sides — the panel
            // ran flush against both screen edges and labels like
            // 'Aura Weather' nearly touched the letter rail.
            .padding(horizontal = 8.dp)
            .shadow(4.dp, drawerShape)
            .clip(drawerShape)
            .frost(hazeState, fill)
            .border(1.dp, border, drawerShape)
            // P2.2 (D27): NO .statusBarsPadding() here any more. It only
            // inset the CONTENT, not the panel — the panel itself still
            // ran to y=0 and its top border ran off the edge (Robert's
            // P2.1 screenshot). The top inset now lives on the panel's
            // own bounds, applied by the caller (HomeScreen).
            // Tap-outside: a tap on empty space in the drawer closes it.
            // Taps on apps, search, the slider and Done are consumed by
            // those children, so they never reach this. A scroll drag is
            // consumed by the grid, so it never closes either.
            // P4.5 (D71 REVISED AGAIN): in reorder mode a tap on
            // empty space exits reorder mode first — the drawer
            // itself closes on the next tap.
            .clickable(
                interactionSource = columnClick,
                indication = null,
            ) { if (reorderMode) onReorderModeExit() else onClose() },
    ) {
        // Header: Done only (P2.2, D26 — the "Apps" title is gone; the
        // grid and search make it obvious what the drawer is). Done stays
        // right-aligned, as in the mockup (.dhead justify-content:
        // flex-end). P4.3 (D47): inside a folder, the folder's name
        // sits at the left with a back chevron, Done stays right.
        // P4.5 (D71 REVISED AGAIN): in reorder mode the header says
        // what to do — drag the apps — and Done finishes reordering
        // (it exits reorder mode, it does not close the drawer).
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 10.dp),
            horizontalArrangement = if (folderName != null || reorderMode) Arrangement.SpaceBetween
                else Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (folderName != null) {
                TextButton(onClick = onFolderBack) {
                    Text(
                        text = "‹ $folderName",
                        color = doneColor,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            if (reorderMode) {
                Text(
                    text = "Drag apps to reorder",
                    color = doneColor,
                    fontSize = 13.sp,
                )
            }
            TextButton(onClick = { if (reorderMode) onReorderModeExit() else onClose() }) {
                Text(text = "Done", color = doneColor, fontSize = 14.sp)
            }
        }

        // Search: ON at the TOP by default (D19). No on/off or position
        // toggles in P2 — those come with the Settings page in P4.
        // Tapping it focuses the field and the SYSTEM keyboard appears
        // (scope item 6); the drawer never opens the keyboard on its own.
        // P4.1 (D5/D19): the field is a local composable placed at the
        // top or the bottom per the Settings choice — or gone entirely
        // when search is off.
        val searchField: @Composable () -> Unit = {
            TextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 18.dp, bottom = 10.dp),
                placeholder = { Text(text = "Search apps, contacts and web…", color = searchText) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                shape = RoundedCornerShape(50),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = searchFill,
                    unfocusedContainerColor = searchFill,
                    disabledContainerColor = searchFill,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    focusedTextColor = titleColor,
                    unfocusedTextColor = titleColor,
                    cursorColor = titleColor,
                    focusedPlaceholderColor = searchText,
                    unfocusedPlaceholderColor = searchText,
                ),
            )
        }
        // P4.5 (D71 REVISED AGAIN): the search field is hidden in
        // reorder mode — the grid shows the full drawer there, not
        // search results, and the field would only filter the list
        // being reordered.
        if (searchOn && searchPosition == SearchPosition.TOP && !reorderMode) searchField()

        // Grid + letter slider.
        Box(modifier = Modifier.weight(1f)) {
            if (apps == null) {
                // Still loading (first open before the IO load finished).
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = "Loading apps…", color = searchText, fontSize = 14.sp)
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(gridSize.columns),
                    state = gridState,
                    // P4.5 (D71 REVISED AGAIN): in reorder mode the
                    // grid does not scroll under the user's finger —
                    // the drag moves the item instead. Edge auto-scroll
                    // during a drag is driven by the loop in
                    // onDragStart, below.
                    userScrollEnabled = !reorderMode,
                    modifier = Modifier
                        .fillMaxSize()
                        .onGloballyPositioned { gridCoords = it }
                        .pointerInput(reorderMode) {
                            if (!reorderMode) return@pointerInput
                            // P4.7 (D90): the latch is immediate. In
                            // reorder mode any press on a pinned item
                            // IS a drag attempt, so the item latches
                            // on finger-down (tick + lift) — not after
                            // the touch-slop move detectDragGestures
                            // waited for (the P4.6 latch felt slow,
                            // and nothing said it had latched at all).
                            // A press on anything else is ignored; a
                            // press that never moves unlatches on
                            // release. The drag itself still waits for
                            // touch slop before it moves the item.
                            awaitEachGesture {
                                // P4.9 (D90 fix — root cause, verified
                                // against the framework source): the
                                // P4.7 rebuild used awaitFirstDown()
                                // with the DEFAULT requireUnconsumed =
                                // true, so the detector NEVER SAW the
                                // down — the cell's combinedClickable
                                // (detectTapGestures) consumes it in
                                // the Main pass (children first) before
                                // the grid-level detector runs, and
                                // awaitFirstDown() skips consumed
                                // downs. No down, no latch: no lift,
                                // no tick, no drag — exactly the P4.8
                                // device symptom. detectDragGestures
                                // (the proven P4.6 detector) reads the
                                // down with requireUnconsumed = false
                                // (DragGestureDetector.kt), so this
                                // does the same. The latch stays on
                                // finger-down (D90) — a verbatim
                                // detectDragGestures restore would fire
                                // onDragStart only AFTER touch slop,
                                // back to P4.6's slow latch.
                                val down = awaitFirstDown(requireUnconsumed = false)
                                // P4.6 (D85 REVISED — pinned-only):
                                // only a pinned item can be picked
                                // up; the rest of the drawer is
                                // never reorderable. P4.6 (D86): a
                                // press landing in a gap between
                                // cells (or on a header) falls back
                                // to the nearest app/folder within
                                // 48dp — the P4.5 pickup only fired
                                // on an exact cell hit, which is
                                // part of why the drag felt hard to
                                // start.
                                val item = itemAt(down.position)
                                    ?: nearestItemAt(down.position)
                                // P115 (D164): shortcuts are not
                                // reorderable — a drag never picks one
                                // up (it has no custom-order rank to
                                // move within; its pinned position is
                                // label order).
                                if (item is DrawerItem.Shortcut) return@awaitEachGesture
                                val id = item?.let { drawerItemOrderId(it) }
                                if (id.isNullOrEmpty() || id !in pinnedIdsRef.value) {
                                    return@awaitEachGesture
                                }
                                dragId = id
                                dragPointerY.y = down.position.y
                                // P4.10 (item 2): the rendered
                                // centre starts at the picked cell's
                                // centre — the item does not jump to
                                // the down point at pickup — and then
                                // tracks the finger 1:1 (below).
                                dragPointer = cellBounds[id]?.let { cell ->
                                    gridCoords?.localBoundingBoxOf(cell)?.center
                                } ?: down.position
                                Haptics.playDragLatch()
                                startAutoScroll()
                                var prevPos = down.position
                                val slop = awaitTouchSlopOrCancellation(down.id) { change, _ ->
                                    change.consume()
                                }
                                if (slop == null) {
                                    // P4.11 (drag audit §9): instrumented
                                    // log behind the debug flag — if the
                                    // device test is ambiguous, logcat
                                    // shows whether the slop wait was
                                    // starved (the P4.10 failure: the
                                    // cell's long press consumed every
                                    // move) or the drag ran. Release
                                    // builds compile the call out via
                                    // BuildConfig.DEBUG.
                                    if (BuildConfig.DEBUG) {
                                        Log.d("OttoDrag", "slop == null after hold — drag never started")
                                    }
                                }
                                if (slop != null) {
                                    dragPointerY.y = slop.position.y
                                    dragPointer = dragPointer?.plus(slop.position - prevPos)
                                    prevPos = slop.position
                                    moveDraggedTo(slop.position)
                                    drag(down.id) { change ->
                                        change.consume()
                                        dragPointerY.y = change.position.y
                                        dragPointer = dragPointer?.plus(change.position - prevPos)
                                        prevPos = change.position
                                        moveDraggedTo(change.position)
                                    }
                                }
                                endDrag()
                            }
                        },
                    contentPadding = PaddingValues(
                        start = 14.dp,
                        end = 30.dp,
                        top = 0.dp,
                        bottom = 20.dp,
                    ),
                    // P4.3 (D52): the 6-row sizes are denser — smaller
                    // cells, tighter spacing — so more rows fit per
                    // screen. The drawer scrolls; the row count is
                    // density, not pages.
                    verticalArrangement = Arrangement.spacedBy(if (gridSize.compact) 6.dp else 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(if (gridSize.compact) 6.dp else 10.dp),
                ) {
                    // P4.6 (crash fix): itemsIndexed, not items — the
                    // header key carries the header's flat position
                    // ("hdr:<letter>@<index>"), so two headers for the
                    // same letter can never share a key. The P4.5 key
                    // ("h:<letter>") assumed each letter appears in
                    // exactly one run, which a custom order breaks —
                    // dragging Burger King (B) into the A section
                    // emitted two Header('A') items and the LazyGrid
                    // threw "Key h:A was already used" (crash
                    // 2026-12-02 11:45:42). Apps, folders and the
                    // pinned header keep stable id keys, so their
                    // move animations still work; headers only
                    // re-compose in place when their index shifts.
                    if (effectiveSearching) {
                        itemsIndexed(
                            items = searchFlatItems,
                            key = { index, item ->
                                when (item) {
                                    is SearchFlatItem.Header -> "srch-hdr:${item.title}@$index"
                                    is SearchFlatItem.Row -> when (val row = item.item) {
                                        is UniversalSearchItem.App -> "srch-a:${row.app.id}"
                                        is UniversalSearchItem.Contact -> "srch-c:${row.contact.id}"
                                        is UniversalSearchItem.Shortcut -> "srch-s:${row.app.id}"
                                        is UniversalSearchItem.Folder -> "srch-f:${row.folder.id}"
                                        is UniversalSearchItem.Setting -> "srch-set:${row.entry.id}"
                                        is UniversalSearchItem.Calculator -> "srch-calc"
                                        is UniversalSearchItem.Web -> "srch-web"
                                        is UniversalSearchItem.ContactsPermissionNote -> "srch-note"
                                    }
                                }
                            },
                            span = { _, item ->
                                when (item) {
                                    is SearchFlatItem.Header -> GridItemSpan(maxLineSpan)
                                    is SearchFlatItem.Row -> when (item.item) {
                                        is UniversalSearchItem.App -> GridItemSpan(1)
                                        else -> GridItemSpan(maxLineSpan)
                                    }
                                }
                            },
                        ) { _, item ->
                            when (item) {
                                is SearchFlatItem.Header -> SearchSectionHeader(
                                    title = item.title,
                                    headerColor = headerColor,
                                    fontFamily = fontFamily,
                                )
                                is SearchFlatItem.Row -> when (val row = item.item) {
                                    is UniversalSearchItem.App -> AppCell(
                                        app = row.app,
                                        labelColor = labelColor,
                                        iconSize = if (gridSize.compact) 40.dp else 52.dp,
                                        labelSize = if (gridSize.compact) 10 else 11,
                                        fontFamily = fontFamily,
                                        badgeCount = if (badgesOn) badgeCountFor(badgeCounts, row.app.id) else 0,
                                        isDark = isDark,
                                        onClick = { onLaunch(row.app) },
                                        onLongClick = { onLongPressApp(row.app, anchorFor("app:${row.app.id}")) },
                                    )
                                    is UniversalSearchItem.Contact -> ContactSearchRow(
                                        contact = row.contact,
                                        labelColor = labelColor,
                                        mutedColor = searchText,
                                        fontFamily = fontFamily,
                                        // P123 (F68): clear focus (dismiss the
                                        // keyboard) BEFORE opening the popup —
                                        // the popup lands under the open
                                        // keyboard otherwise.
                                        onClick = {
                                            focusManager.clearFocus()
                                            onContactAction(row.contact, contactAnchorFor(row.contact))
                                        },
                                        // P124 (F72): capture the tapped
                                        // row's position for the popup
                                        // anchor.
                                        onPositioned = { coords ->
                                            contactRowBounds[row.contact.id] = coords
                                        },
                                    )
                                    is UniversalSearchItem.Shortcut -> ShortcutSearchRow(
                                        app = row.app,
                                        labelColor = labelColor,
                                        mutedColor = searchText,
                                        fontFamily = fontFamily,
                                        onClick = { onLaunch(row.app) },
                                    )
                                    is UniversalSearchItem.Folder -> FolderSearchRow(
                                        folder = row.folder,
                                        labelColor = labelColor,
                                        mutedColor = searchText,
                                        fontFamily = fontFamily,
                                        onClick = { onOpenFolder(row.folder) },
                                    )
                                    is UniversalSearchItem.Setting -> SettingSearchRow(
                                        entry = row.entry,
                                        labelColor = labelColor,
                                        fontFamily = fontFamily,
                                        onClick = { onOpenSettings(row.entry.id) },
                                    )
                                    is UniversalSearchItem.Calculator -> CalculatorSearchRow(
                                        expression = row.expression,
                                        result = row.result,
                                        labelColor = labelColor,
                                        mutedColor = searchText,
                                        fontFamily = fontFamily,
                                    )
                                    is UniversalSearchItem.Web -> WebSearchRow(
                                        query = row.query,
                                        labelColor = labelColor,
                                        fontFamily = fontFamily,
                                        onClick = {
                                            runCatching { context.startActivity(webSearchIntent(row.query)) }
                                        },
                                    )
                                    is UniversalSearchItem.ContactsPermissionNote -> ContactsPermissionNoteRow(
                                        labelColor = labelColor,
                                        mutedColor = searchText,
                                        fontFamily = fontFamily,
                                        onClick = { contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS) },
                                    )
                                }
                            }
                        }
                    } else {
                    itemsIndexed(
                        items = flatItems,
                        key = { index, item ->
                            when (item) {
                                is DrawerItem.Header -> "hdr:${item.letter}@$index"
                                is DrawerItem.PinnedHeader -> "pinned-header"
                                is DrawerItem.App -> "a:${item.app.id}"
                                is DrawerItem.Folder -> "f:${item.folder.id}"
                                is DrawerItem.Shortcut -> "s:${item.app.id}"
                                is DrawerItem.Suggestions -> "suggestions"
                            }
                        },
                        span = { _, item ->
                            when (item) {
                                is DrawerItem.Header -> GridItemSpan(maxLineSpan)
                                is DrawerItem.PinnedHeader -> GridItemSpan(maxLineSpan)
                                is DrawerItem.Suggestions -> GridItemSpan(maxLineSpan)
                                is DrawerItem.App -> GridItemSpan(1)
                                is DrawerItem.Folder -> GridItemSpan(1)
                                is DrawerItem.Shortcut -> GridItemSpan(1)
                            }
                        },
                    ) { index, item ->
                        // P4.5 (D71 REVISED AGAIN): the picked-up item
                        // lifts so it reads as held, and every cell
                        // animates to its new slot as the order changes
                        // under the drag. P4.6 (D86): in reorder mode
                        // the app/folder cells wiggle (iOS-style) so
                        // the mode is unmistakable — the P4.5 lift
                        // (1.06×) was barely visible on device and
                        // nothing else said the drawer was editable.
                        // The dragged item lifts clearly (1.12×) and
                        // stops wiggling while held; the other cells
                        // wiggle in anti-phase by index parity so the
                        // motion reads as organic, not lockstep.
                        val isDragging = dragId != null &&
                            dragId == drawerItemOrderId(item)
                        // P4.7 (D89): only the pinned (movable) apps
                        // wiggle — the rest of the drawer is not
                        // movable and stays still.
                        val isPinnedCell = drawerItemOrderId(item) in pinnedIds
                        val wiggle = if (reorderMode && !isDragging && isPinnedCell &&
                            (item is DrawerItem.App || item is DrawerItem.Folder)
                        ) {
                            wiggleAngle(index)
                        } else {
                            0f
                        }
                        // P4.12 (drag smoothness): the dragged cell's
                        // layout centre, from the grid's layout info
                        // — the PLACEMENT offset, which animateItem
                        // moves but the cell's own graphicsLayer
                        // translation never touches. P4.10/P4.11 read
                        // it from onGloballyPositioned +
                        // localBoundingBoxOf, which INCLUDES the cell's
                        // own translation (framework, NodeCoordinator
                        // .rectInParent: layer.mapBounds applies the
                        // cell's own graphicsLayer transform) — so the
                        // centre chased the finger and the drawn
                        // translation collapsed to ~0: the icon sat at
                        // slot centres and jumped on swaps (P4.11
                        // item 1, Robert's video). Layout info breaks
                        // the loop: the centre is the layout centre,
                        // the translation is pointer minus centre, and
                        // the icon stays on the finger. Read only
                        // while dragging, so only the dragged cell
                        // subscribes to layout changes. The offset is
                        // in the same grid-local space as dragPointer
                        // (itemAt already compares them).
                        val dragCellCenter: Offset? = if (isDragging) {
                            gridState.layoutInfo.visibleItemsInfo
                                .firstOrNull { it.index == index }
                                ?.let { info ->
                                    Offset(
                                        info.offset.x + info.size.width / 2f,
                                        info.offset.y + info.size.height / 2f,
                                    )
                                }
                        } else {
                            null
                        }
                        val cellModifier = Modifier
                            // P101 (D86 refinement): the reorder drag
                            // settles slightly slower / less snappy — an
                            // explicit 250 ms placement tween instead of
                            // the framework default spec. Only the
                            // placement spec changed: the dragged cell
                            // still translates 1:1 with the finger,
                            // swaps still fire on entry, and the latch
                            // tick is untouched.
                            .animateItem(placementSpec = tween(250))
                            // P4.11 (drag audit §6.1): the dragged cell
                            // draws above the displaced cell during a
                            // swap — without this the two icons merge
                            // into one cell mid-swap (the P4.10 ghost
                            // frames).
                            .zIndex(if (isDragging) 1f else 0f)
                            .graphicsLayer {
                                val s = if (isDragging) 1.12f else 1f
                                scaleX = s
                                scaleY = s
                                rotationZ = wiggle
                                // P4.10 (item 2): the dragged item
                                // renders glued to the finger — its
                                // centre is dragPointer, whatever slot
                                // it is animating between, so the item
                                // never teleports away from the finger
                                // mid-drag and the drag lasts as long
                                // as the touch is held.
                                if (isDragging) {
                                    val pointer = dragPointer
                                    val center = dragCellCenter
                                    if (pointer != null && center != null) {
                                        translationX = pointer.x - center.x
                                        translationY = pointer.y - center.y
                                    }
                                }
                            }
                        when (item) {
                            is DrawerItem.Suggestions -> {
                                // P5.19 (D50): the suggestions row —
                                // a "Suggestions" header over a row of
                                // the ranked apps (tap launches; the
                                // long-press menu anchors at screen
                                // centre — the row cells are not in
                                // cellBounds). Badges ride on the
                                // cells like everywhere else.
                                Column(
                                    modifier = Modifier.padding(
                                        start = 6.dp,
                                        end = 6.dp,
                                        top = 12.dp,
                                        bottom = 6.dp,
                                    ),
                                ) {
                                    Text(
                                        text = "Suggestions",
                                        color = headerColor,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = fontFamily,
                                        modifier = Modifier.padding(bottom = 4.dp),
                                    )
                                    Row {
                                        for (suggested in item.apps) {
                                            Box(Modifier.weight(1f)) {
                                                AppCell(
                                                    app = suggested,
                                                    labelColor = labelColor,
                                                    iconSize = if (gridSize.compact) 40.dp else 52.dp,
                                                    labelSize = if (gridSize.compact) 10 else 11,
                                                    // P5.19 (D50): the suggestions row sits
                                                    // outside the reorderable grid, so its
                                                    // cells are never reorder-gated — no
                                                    // reorderMode is passed (the default
                                                    // false stands) and taps always launch.
                                                    fontFamily = fontFamily,
                                                    badgeCount = if (badgesOn) badgeCountFor(badgeCounts, suggested.id) else 0,
                                                    isDark = isDark,
                                                    onClick = { onLaunch(suggested) },
                                                    onLongClick = { onLongPressApp(suggested, null) },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            is DrawerItem.Header -> {
                                Text(
                                    text = item.letter.toString(),
                                    color = headerColor,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(
                                        start = 6.dp,
                                        top = 12.dp,
                                        bottom = 6.dp,
                                    ),
                                )
                            }
                            is DrawerItem.PinnedHeader -> {
                                // P4.5 (D76 REVISED): the pinned
                                // section's mark — a thumbtack glyph
                                // in the header colour, the same size
                                // as the section letters (12dp), on
                                // the left where the letters sit.
                                Box(
                                    modifier = Modifier.padding(
                                        start = 6.dp,
                                        top = 12.dp,
                                        bottom = 6.dp,
                                    ),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.PushPin,
                                        contentDescription = null,
                                        tint = headerColor,
                                        modifier = Modifier.size(12.dp),
                                    )
                                }
                            }
                            is DrawerItem.App -> {
                                Box(
                                    modifier = cellModifier
                                        .onGloballyPositioned { coords ->
                                            cellBounds[drawerItemOrderId(item)] = coords
                                        },
                                ) {
                                    AppCell(
                                        app = item.app,
                                        labelColor = labelColor,
                                        iconSize = if (gridSize.compact) 40.dp else 52.dp,
                                        labelSize = if (gridSize.compact) 10 else 11,
                                        reorderMode = reorderMode,
                                        // P5 (D73): the font choice.
                                        fontFamily = fontFamily,
                                        // P5.19 (D44): this app's
                                        // unread count (0 = no dot).
                                        badgeCount = if (badgesOn) badgeCountFor(badgeCounts, item.app.id) else 0,
                                        isDark = isDark,
                                        // P4.5: in reorder mode taps
                                        // do nothing — the drag moves
                                        // the app, and a tap must not
                                        // launch it (or open its menu)
                                        // mid-reorder. The empty
                                        // handlers still consume the
                                        // tap, so it never reaches the
                                        // tap-outside close.
                                        onClick = if (reorderMode) {
                                            {}
                                        } else {
                                            { onLaunch(item.app) }
                                        },
                                        onLongClick = if (reorderMode) {
                                            {}
                                        } else {
                                            {
                                                onLongPressApp(
                                                    item.app,
                                                    anchorFor("app:${item.app.id}"),
                                                )
                                            }
                                        },
                                    )
                                }
                            }
                            is DrawerItem.Shortcut -> {
                                // P115 (D164): a pinned web shortcut
                                // renders like an app cell (same
                                // AppCell, no badge — a shortcut has
                                // no package to count for). Tap and
                                // long-press flow through the app
                                // callbacks; HomeScreen routes on the
                                // "shortcut:" id prefix. Never
                                // reorderable (see the pickup guard):
                                // in reorder mode the cell is inert.
                                Box(
                                    modifier = cellModifier
                                        .onGloballyPositioned { coords ->
                                            cellBounds[drawerItemOrderId(item)] = coords
                                        },
                                ) {
                                    AppCell(
                                        app = item.app,
                                        labelColor = labelColor,
                                        iconSize = if (gridSize.compact) 40.dp else 52.dp,
                                        labelSize = if (gridSize.compact) 10 else 11,
                                        // P115 (D164): never
                                        // reorder-gated — no
                                        // reorderMode is passed (the
                                        // default false stands, as in
                                        // the suggestions row) and
                                        // the empty callbacks below
                                        // make the cell inert in
                                        // reorder mode. Passing it
                                        // would break gate 34, which
                                        // counts exactly two gated
                                        // cell call sites (App +
                                        // Folder).
                                        fontFamily = fontFamily,
                                        badgeCount = 0,
                                        isDark = isDark,
                                        onClick = if (reorderMode) {
                                            {}
                                        } else {
                                            { onLaunch(item.app) }
                                        },
                                        onLongClick = if (reorderMode) {
                                            {}
                                        } else {
                                            {
                                                onLongPressApp(
                                                    item.app,
                                                    anchorFor(drawerItemOrderId(item)),
                                                )
                                            }
                                        },
                                    )
                                }
                            }
                            is DrawerItem.Folder -> {
                                Box(
                                    modifier = cellModifier
                                        .onGloballyPositioned { coords ->
                                            cellBounds[drawerItemOrderId(item)] = coords
                                        },
                                ) {
                                    FolderTile(
                                        folder = item.folder,
                                        memberIcons = folderMemberIcons[item.folder.id] ?: emptyList(),
                                        hazeState = hazeState,
                                        isDark = isDark,
                                        // P4.5 (D82): the folder label
                                        // takes the drawer's label
                                        // colour — white like the app
                                        // labels in dark mode, dark in
                                        // light mode — instead of the
                                        // default text colour (black in
                                        // both modes, which is why the
                                        // label was unreadable on a
                                        // dark drawer).
                                        labelColor = labelColor,
                                        iconSize = if (gridSize.compact) 40.dp else 52.dp,
                                        labelSize = if (gridSize.compact) 10 else 11,
                                        reorderMode = reorderMode,
                                        // P5 (D73): the font choice.
                                        fontFamily = fontFamily,
                                        // P5.19 (D44): the folder's
                                        // badge is the sum of its
                                        // members' counts.
                                        badgeCount = if (badgesOn) badgeCountForFolder(badgeCounts, item.folder.apps) else 0,
                                        onOpen = if (reorderMode) {
                                            {}
                                        } else {
                                            { onOpenFolder(item.folder) }
                                        },
                                        onLongPress = if (reorderMode) {
                                            {}
                                        } else {
                                            {
                                                onLongPressFolder(
                                                    item.folder,
                                                    anchorFor("folder:${item.folder.id}"),
                                                )
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                    }
                }
            }

            // Letter slider: right edge, A–Z, ALWAYS visible (P2.1 — no
            // auto-hide). Tap a letter to jump; DRAG along it to scrub
            // through the letters (the mockup only taps — the real drawer
            // must do both). Hidden while searching: the ranked results
            // have no sections to jump to. P4.5: hidden in reorder mode
            // too — the grid is not scrolling there, and the slider
            // would sit over the cells being dragged. A plain `if`, not
            // AnimatedVisibility: the ColumnScope AnimatedVisibility
            // overload cannot be called inside this Box (the Box's
            // BoxScope receiver shadows the ColumnScope receiver — CI
            // caught it in P2).
            if (!effectiveSearching && !reorderMode) {
                Column(
                    modifier = Modifier
                        // P4.15 (D5 refinement): the strip sits 2dp from
                        // the panel's right edge (was 4dp) — closer
                        // to the edge but never touching it.
                        // P4.16 (D5 refinement): the width goes back to
                        // the P4.14 form — horizontal padding 5dp -> 4dp —
                        // Robert: "It's a little wide now". The 2dp end
                        // padding stays (the rightward shift he asked
                        // for, which he did not complain about), so the
                        // strip's right edge still sits 2dp off the edge
                        // and its left edge stays clear of the icons
                        // (Robert: "Don't impede on icon").
                        // P104 (F19): 2dp reads as touching — the
                        // strip is back to 4dp off the edge (the
                        // P4.14 form), a visible gap to the card's
                        // edge, still clear of the icons.
                        .align(Alignment.CenterEnd)
                        .padding(end = 4.dp)
                        .onSizeChanged { sliderHeightPx = it.height }
                        .pointerInput(sliderHeightPx) {
                            detectVerticalDragGestures(
                                onDragStart = { offset -> dragToLetter(offset.y) },
                                onVerticalDrag = { change, _ ->
                                    dragToLetter(change.position.y)
                                },
                            )
                        }
                        .clip(RoundedCornerShape(50))
                        .background(sliderFill)
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    for (letter in 'A'..'Z') {
                        // P2.1: the letter of the section in view is
                        // marked inline — bold + high-contrast — never a
                        // pop-out bubble. P5.25 (D98, accent spot): in
                        // the Material You family the CURRENT letter is
                        // the scheme's primary; every other letter stays
                        // neutral (titleColor in Neutral).
                        val isCurrent = letter == currentLetter
                        Text(
                            text = letter.toString(),
                            color = if (isCurrent) (kit.accentPrimary ?: titleColor) else sliderMutedColor,
                            fontWeight = if (isCurrent) FontWeight.Bold
                                else FontWeight.Normal,
                            // P2.2: slightly larger letters (mockup 12px,
                            // was 10px) with a taller line-height (1.45,
                            // was 1.35) — the column grows taller from the
                            // larger letters. Behaviour unchanged: always
                            // visible, current letter marked inline.
                            // P4.15 (D5 refinement): letters very slightly
                            // bigger again (13sp, line-height 19sp) —
                            // the strip is slightly larger overall.
                            // P4.16 (D5 refinement): the letters STAY 13sp
                            // (Robert: "with current letter size"), but the
                            // line-height goes back to 17sp — the strip's
                            // height is 26 x line-height + 2 x vertical
                            // padding, so only the row spacing restores
                            // the P4.14 height; the glyphs still fit
                            // (13sp cap height ~9.4sp < 17sp). Robert:
                            // "back to previous height".
                            fontSize = 13.sp,
                            lineHeight = 17.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .clickable(
                                    interactionSource = letterClick,
                                    indication = null,
                                ) { jumpToLetter(letter, animate = true) }
                                .padding(horizontal = 3.dp),
                        )
                    }
                }
            }
        }
        // P4.1 (D5/D19): search at the bottom, per the Settings choice.
        // P4.5: hidden in reorder mode, like the top field.
        if (searchOn && searchPosition == SearchPosition.BOTTOM && !reorderMode) searchField()
    }

}

/** One row of the drawer grid: a section header, one app, or one folder. */
private sealed interface DrawerItem {
    data class Header(val letter: Char) : DrawerItem
    /** P4.5 (D76 REVISED): the pinned section's mark — a thumbtack
     * glyph row, not a letter header. */
    data object PinnedHeader : DrawerItem
    data class App(val app: DrawerApp) : DrawerItem
    /** P115 (D164): a pinned web shortcut — the DrawerApp carries
     * id "shortcut:<recordId>", the record's label and icon. */
    data class Shortcut(val app: DrawerApp) : DrawerItem
    data class Folder(val folder: DrawerFolder) : DrawerItem
    /** P5.19 (D50): the usage-based suggestions row — a full-span
     * row at the top of the main grid (never while searching). */
    data class Suggestions(val apps: List<DrawerApp>) : DrawerItem
}

/** One row of the sectioned search list (P122, D49 §5): a section
 * header, or one result row (app cells render in the grid, every
 * other row full-span). */
private sealed interface SearchFlatItem {
    data class Header(val title: String) : SearchFlatItem
    data class Row(val item: UniversalSearchItem) : SearchFlatItem
}

/**
 * P2.4 (D25 REVISED): drawer text colours follow the SYSTEM THEME, not
 * the wallpaper brightness — dark labels in light mode, white labels in
 * dark mode (Robert, 2026-12-01). The P2.2/P2.3 wallpaper rule is
 * superseded: the brightness reading failed three times with the same
 * signature (dark when the screen showed light), so the labels stayed
 * white on a light wallpaper. The values are the drawer's existing
 * label/header colours, just re-driven by the theme. Gate 11 greps the
 * dex for drawerLabelColor: it exists only in P2.4, never in P2.3
 * (which had wallpaperLabelColor).
 */
private fun drawerLabelColor(isDark: Boolean): Color =
    if (isDark) Color(0xFFDDDDDD) else Color(0xFF333333)

/** P2.4 (D25 REVISED) + P4.5 (D79/D82): section headers follow the
 * same theme rule as labels — but pinned to pure black in light mode
 * (D79: the old 0xFF555555 grey was hard to read) and to the app-label
 * colour in dark mode (D82: white like the app labels — the old
 * 0xFFBBBBBB grey was hard to read against the dark panel). The
 * thumbtack glyph uses this colour too. */
private fun drawerHeaderColor(isDark: Boolean): Color =
    if (isDark) drawerLabelColor(isDark) else Color.Black

/**
 * P5.13 (D119): the section-header colour driven by the wallpaper
 * hint — dark wallpaper: the app-label colour (D82, white like the
 * app labels); light wallpaper: pure black (D79, the light-mode
 * header rule); unknown: the mode header colour.
 */
private fun headerColorForWallpaperHint(wallpaperDark: Boolean?, isDark: Boolean): Color =
    when (wallpaperDark) {
        true -> Color(0xFFDDDDDD)
        false -> Color.Black
        null -> drawerHeaderColor(isDark)
    }

/**
 * P2.1: the letter of the section currently in view. [flatItems] is the
 * sectioned flat list (headers + apps); [firstVisible] is the grid's
 * first visible item index. The nearest header at or before that
 * position is the current section — including the header itself when it
 * is the first visible item. Null when the list is empty or has no
 * headers (while searching there are none). Gate 10 greps the dex for
 * this name: it exists only in P2.1, never in P2.
 */
private fun currentSectionLetter(flatItems: List<DrawerItem>, firstVisible: Int): Char? {
    if (flatItems.isEmpty()) return null
    var current: Char? = null
    val end = firstVisible.coerceIn(0, flatItems.size - 1)
    for (i in 0..end) {
        val item = flatItems[i]
        if (item is DrawerItem.Header) current = item.letter
    }
    return current
}

/**
 * P4.4 (D71 REVISED): the order-store id of a drawer item — the id
 * the Rust drawer-order store keys on. Apps and folders live in one
 * list, so the prefixes keep the two id spaces apart ("app:" + the
 * "package/class" key, "folder:" + the folder uuid).
 */
/**
 * P4.6 (D86): the reorder-mode wiggle angle for one cell — a gentle
 * ±2° oscillation. Anti-phase by index parity so neighbouring cells
 * do not move in lockstep. Driven by animateFloatAsState with a
 * LaunchedEffect loop flipping the target every 150ms (the same
 * 150ms tween) — InfiniteTransition.animateFloat does not resolve
 * in this tree (CI run 46932999055: "Unresolved reference
 * 'animateFloat'"), so the wiggle uses the animateFloatAsState
 * form the codebase already proves (Dock.kt, HomeScreen.kt).
 * Each cell owns its state; only visible cells compose, so the
 * cost stays small. The loop is cancelled when the cell leaves
 * composition (or stops wiggling while held).
 */
@Composable
private fun wiggleAngle(index: Int): Float {
    var target by remember(index) { mutableStateOf(if (index % 2 == 0) -2f else 2f) }
    val angle by animateFloatAsState(
        targetValue = target,
        animationSpec = tween(150, easing = LinearEasing),
        label = "wiggleAngle",
    )
    LaunchedEffect(Unit) {
        while (true) {
            delay(150)
            target = -target
        }
    }
    return angle
}

private fun drawerItemOrderId(item: DrawerItem): String = when (item) {
    is DrawerItem.App -> "app:${item.app.id}"
    is DrawerItem.Folder -> "folder:${item.folder.id}"
    is DrawerItem.Shortcut -> item.app.id
    is DrawerItem.Header -> ""
    is DrawerItem.PinnedHeader -> ""
    is DrawerItem.Suggestions -> ""
}

/** P4.4 (D71 REVISED): the label a drawer item sorts by. */
private fun drawerItemLabel(item: DrawerItem): String = when (item) {
    is DrawerItem.App -> item.app.label
    is DrawerItem.Folder -> item.folder.name
    is DrawerItem.Shortcut -> item.app.label
    is DrawerItem.Header -> ""
    is DrawerItem.PinnedHeader -> ""
    is DrawerItem.Suggestions -> ""
}

/**
 * P4.5 (D76 REVISED): the pinned section's order. By default (no
 * custom order): pinned folders first, then pinned apps, each group
 * alphabetical. With a custom order, the pinned items follow their
 * stored rank — a pinned app can sit above a pinned folder — with
 * anything missing alphabetical at the end.
 */
private fun orderPinnedItems(items: List<DrawerItem>, customOrder: List<String>): List<DrawerItem> {
    if (customOrder.isEmpty()) {
        val folders = items.filterIsInstance<DrawerItem.Folder>()
            .sortedBy { it.folder.name.lowercase() }
        val apps = items.filterIsInstance<DrawerItem.App>()
            .sortedBy { it.app.label.lowercase() }
        return folders + apps
    }
    val rank = customOrder.withIndex().associate { (i, id) -> id to i }
    val (inOrder, notInOrder) = items.partition { drawerItemOrderId(it) in rank }
    return inOrder.sortedBy { rank[drawerItemOrderId(it)] } +
        notInOrder.sortedBy { drawerItemLabel(it).lowercase() }
}

/**
 * P4.6 (D85 REVISED — custom order is pinned-only): the rest of
 * the grid is ALWAYS alphabetical — the stored custom order never
 * applies here. Only the pinned section is reorderable (see
 * orderPinnedItems); a stored rank containing rest ids (saved by
 * P4.5's whole-drawer drag) is simply ignored, so the drawer
 * cannot lose its letters and rail. The rest's letters therefore
 * always run in one contiguous run each, which is also what keeps
 * the letter headers unique (the grid's key is unique per instance
 * regardless — see the crash fix in the grid's key lambda).
 */
private fun orderRestItems(items: List<DrawerItem>): List<DrawerItem> {
    return items.sortedBy { drawerItemLabel(it).lowercase() }
}

/**
 * P4.5 (D71 REVISED AGAIN): the drag pointer's Y, held in a plain
 * holder — written on every drag event and read by the auto-scroll
 * loop, so it must not be Compose state (that would re-compose the
 * drawer at pointer rate).
 */
private class DragPointerY {
    var y: Float? = null
}

/**
 * Section key for an app's header: A–Z for ASCII letters, the uppercased
 * letter itself for other letters (e.g. É), '#' for anything that is not
 * a letter. The Rust sort (lowercase byte order) keeps each group in one
 * contiguous run — non-letters first, then A–Z, then other letters — so
 * headers inserted in sequence order never repeat WHILE the list is
 * alphabetical. A custom order CAN interleave letters, so the header
 * KEY must still be unique per instance (P4.6 crash fix: the grid
 * keys headers "hdr:<letter>@<index>", never the bare letter).
 */
private fun sectionKey(label: String): Char {
    val first = label.trimStart().firstOrNull() ?: return '#'
    val upper = first.uppercaseChar()
    return when {
        upper in 'A'..'Z' -> upper
        first.isLetter() -> upper
        else -> '#'
    }
}

/** One app cell: real icon (52dp, 40dp when the grid is compact) with its label below. */
@Composable
private fun AppCell(
    app: DrawerApp,
    labelColor: Color,
    iconSize: Dp = 52.dp,
    labelSize: Int = 11,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    reorderMode: Boolean = false,
    // P5 (D73): the font choice — the drawer app labels.
    fontFamily: FontFamily = FontFamily.Default,
    // P5.19 (D44): this app's unread count (0 = no dot).
    badgeCount: Int = 0,
    isDark: Boolean = false,
) {
    val cellClick = remember { MutableInteractionSource() }
    Column(
        // P4.7 (D88): the cell fills its grid slot, so the icon
        // centres on the CELL, not on the label — without this the
        // Column sizes to its widest child (the label) and sits at
        // the slot's left edge, pushing long-label icons right
        // (APKMirror ~+40, Amazon ~+35 on the 0–1000 scale).
        modifier = Modifier
            .fillMaxWidth()
            // P4.11 (drag audit §6.1, Option A): in reorder mode
            // the cell installs NO combinedClickable — its
            // non-null onLongClick made the cell consume every
            // pointer move after ~500 ms, starving the grid
            // detector (the P4.10 dead hold). Taps are already
            // no-ops in reorder mode (the call site passes {}),
            // so removing the modifier changes no behaviour; the
            // grid detector becomes the sole detector on the
            // gesture. Outside reorder mode the cell keeps its
            // tap/long-press behaviour untouched.
            .then(
                if (reorderMode) Modifier
                else Modifier.combinedClickable(
                    interactionSource = cellClick,
                    indication = null,
                    onClick = onClick,
                    onLongClick = onLongClick,
                ),
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // P5.19 (D44): the badge sits on the icon's top-end
        // corner, in Otto's frosted language — never red. P5.22
        // (item 2): it STRADDLES the corner now, half out, half in.
        if (app.icon != null) {
            Box {
                Image(
                    bitmap = app.icon,
                    contentDescription = app.label,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(iconSize),
                )
                BadgeDot(
                    count = badgeCount,
                    isDark = isDark,
                    // P5.22 (item 2): straddle the icon's top-right
                    // corner — half out, half in.
                    modifier = Modifier.align(Alignment.TopEnd)
                        .offset(x = 9.dp, y = -9.dp),
                )
            }
        } else {
            // Last-resort fallback: a plain square with a generic glyph.
            // Never a letter tile (P2 scope: real icons only).
            Box(
                modifier = Modifier
                    .size(iconSize)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.Gray.copy(alpha = 0.3f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Android,
                    contentDescription = null,
                    tint = labelColor,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
        // P5.21 (D136/D137) + P5.22 (D144): the shared label — one
        // line, full size, ellipsis when too long, plus the faint shadow.
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            AppLabelText(
                text = app.label,
                color = labelColor,
                fontFamily = fontFamily,
                fontSize = labelSize.sp,
                modifier = Modifier.padding(top = 5.dp),
            )
        }
    }
}
