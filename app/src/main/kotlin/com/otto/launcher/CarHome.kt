@file:OptIn(ExperimentalHazeApi::class, ExperimentalFoundationApi::class)

package com.otto.launcher

import android.app.WallpaperManager
import android.content.Context
import android.graphics.BitmapFactory
import android.text.format.DateFormat
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.otto.core.AppEntry
import com.otto.core.ottoLetterIndex
import com.otto.core.ottoSortApps
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import java.io.FileInputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The reduced car home (P133, Otto for the car build 1,
 * decisions 1, 3, 4, 6, 7, 8): clock, rail (the first 8 of
 * the phone rail, bigger targets), dock (seeded from the
 * phone dock) — and nothing else. No feed page, no canvas,
 * no widgets in the car. The centre button opens the existing
 * Drawer composable unchanged in a car-side overlay; the wide
 * drawer/search layout and long-press editing with divergence
 * storage are build 2.
 *
 * The face reads the phone's own stores — settings,
 * assignments, icon packs, labels, hidden apps, shortcuts —
 * and writes nothing but the remembered default-app choice a
 * Talk/clock/date tap already writes on the phone. Settings
 * and assignments re-read on resume, so a change made on the
 * phone shows in the car on the next return. Taps launch
 * through the existing paths (launchAssignmentTarget, the
 * default-app flow, startAppWithOttoAnimation) from the
 * activity context, so apps open on the car display.
 *
 * Otto identity throughout: the wallpaper backdrop as the
 * Haze source, frosted surfaces from the resolved kit
 * (wallpaper-derived tint on the fills only, D98 — borders,
 * rings and glyphs stay neutral), the clock bubble, the rail
 * strip with its tonal step, the dock's half-disc ends,
 * centre circle and softkey pills (CarDock.kt). Car-sized
 * targets (nothing under 64dp) and glanceable type.
 */
@Composable
fun CarHomeScreen(
    onWallpaperChanged: ((ImageBitmap?) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hazeState = remember { HazeState() }

    val settingsStore = remember { SettingsStore(context) }
    var settings by remember { mutableStateOf(settingsStore.all()) }
    val assignmentStore = remember { AssignmentStore(context) }
    var assignments by remember { mutableStateOf(assignmentStore.all()) }
    val iconResolver = remember {
        IconPackResolver(context, assignmentStore, IconOverrideStore(context))
    }
    iconResolver.iconShape = settings.iconShape
    val labelStore = remember { LabelOverrideStore(context) }
    val hiddenAppsStore = remember { HiddenAppsStore(context) }
    var hiddenApps by remember { mutableStateOf(hiddenAppsStore.all()) }
    val slotIconStore = remember { SlotIconStore(context) }

    var drawerApps by remember { mutableStateOf<List<DrawerApp>?>(null) }
    var railDefaults by remember { mutableStateOf<List<RailApp>>(emptyList()) }
    var shortcuts by remember { mutableStateOf<Map<String, WebShortcutRecord>>(emptyMap()) }
    var dockIcons by remember { mutableStateOf<Map<String, ImageBitmap?>>(emptyMap()) }
    var railIcons by remember { mutableStateOf<Map<String, ImageBitmap?>>(emptyMap()) }
    var drawerOpen by remember { mutableStateOf(false) }
    var defaultPick by remember {
        mutableStateOf<Pair<DefaultAppKind, List<DrawerApp>>?>(null)
    }
    val badgeCounts by NotificationBadges.counts.collectAsState()

    // The wallpaper backdrop, reloaded on resume like the
    // phone's (HomeScreen's rememberWallpaperBitmap is private
    // to that file; the load itself is replicated below).
    var wallpaper by remember { mutableStateOf<ImageBitmap?>(null) }
    var wallpaperLoaded by remember { mutableStateOf(false) }
    var wallpaperDark by remember { mutableStateOf<Boolean?>(null) }
    var wallpaperVersion by remember { mutableIntStateOf(0) }
    val activity = context as? ComponentActivity
    DisposableEffect(activity) {
        fun load() {
            wallpaper = loadCarWallpaperBitmap(context)
            wallpaperLoaded = true
            wallpaperDark = isStatusBarBackgroundDark(
                WallpaperManager.getInstance(context),
            )
            wallpaperVersion++
            // The phone may have changed settings, assignments
            // or hidden apps while the car face was away.
            settings = settingsStore.all()
            assignments = assignmentStore.all()
            hiddenApps = hiddenAppsStore.all()
        }
        if (activity == null) {
            load()
            onDispose { }
        } else {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) load()
            }
            activity.lifecycle.addObserver(observer)
            load()
            onDispose { activity.lifecycle.removeObserver(observer) }
        }
    }
    LaunchedEffect(wallpaper, wallpaperLoaded) {
        if (wallpaperLoaded) onWallpaperChanged?.invoke(wallpaper)
    }

    // The app list, the rail defaults and the shortcut records,
    // resolved once on IO — the same resolvers the phone uses,
    // so icons, labels and packs agree between the faces.
    LaunchedEffect(Unit) {
        val resolved = withContext(Dispatchers.IO) {
            resolveDrawerApps(context, iconResolver, labelStore)
        }
        val entries = resolved.map { AppEntry(id = it.id, label = it.label) }
        val sorted = runCatching { ottoSortApps(entries) }.getOrNull() ?: entries
        val byId = resolved.associateBy { it.id }
        drawerApps = sorted.mapNotNull { byId[it.id] }
        railDefaults = withContext(Dispatchers.IO) {
            resolveRailApps(context, iconResolver)
        }
        shortcuts = withContext(Dispatchers.IO) {
            WebShortcutStore(context).all().associateBy { it.id }
        }
    }

    val appById = remember(drawerApps) {
        (drawerApps ?: emptyList()).associateBy { it.id }
    }

    // The DOCK- and RAIL-surface icons for the assigned apps,
    // resolved exactly as HomeScreen resolves them (per-slot
    // override, then per-app override, then the surface pack,
    // then the default pack, then the system icon) — the car
    // shows the same icons as the phone, not the drawer's.
    LaunchedEffect(assignments, drawerApps, shortcuts, railDefaults) {
        val apps = drawerApps ?: return@LaunchedEffect
        val byId = apps.associateBy { it.id }
        dockIcons = withContext(Dispatchers.IO) {
            resolveCarDockIcons(iconResolver, slotIconStore, assignments, byId)
        }
        railIcons = withContext(Dispatchers.IO) {
            resolveCarRailIcons(
                iconResolver, slotIconStore, assignments, byId,
                railDefaults, shortcuts,
            )
        }
    }

    // The car rail: the first 8 of the phone rail (slots
    // rail0..rail7, defaults per the existing Rail logic).
    val carRailApps = remember(railDefaults, assignments, appById, railIcons, shortcuts) {
        applyRailAssignments(railDefaults, assignments, appById, railIcons, shortcuts)
            .filter { app ->
                val index = app.slot.removePrefix("rail").toIntOrNull()
                index != null && index in 0..7
            }
            .take(8)
    }

    // The drawer list: hidden apps stay hidden, as on the
    // phone. Folders, pinning and suggestions are phone-drawer
    // state the car overlay does not carry in build 1 — a
    // foldered app simply shows in the car grid.
    val visibleApps = remember(drawerApps, hiddenApps) {
        (drawerApps ?: emptyList()).filter { it.id !in hiddenApps }
    }
    val visibleEntries = remember(visibleApps) {
        visibleApps.map { AppEntry(id = it.id, label = it.label) }
    }
    val visibleLetterIndex = remember(visibleEntries) {
        runCatching { ottoLetterIndex(visibleEntries) }.getOrNull()
            ?: List(26) { -1L }
    }

    fun launchTarget(target: String) {
        if (AssignmentTargets.isShortcut(target)) {
            val record = AssignmentTargets.shortcutId(target)?.let { shortcuts[it] }
            if (record == null || !launchWebShortcut(context, record)) {
                Log.w("Otto", "Car shortcut target did not launch: $target")
            }
            return
        }
        if (target == AssignmentTargets.DRAWER) {
            drawerOpen = true
            return
        }
        if (!launchAssignmentTarget(context, target)) {
            Log.w("Otto", "Car assigned target did not launch: $target")
        }
    }

    fun openDefault(kind: DefaultAppKind) {
        scope.launch {
            val pick = withContext(Dispatchers.IO) {
                resolveDefaultOpen(context, assignmentStore, kind)
            }
            if (pick != null) defaultPick = kind to pick
        }
    }

    // Home never exits on back in the car either: back closes
    // the drawer, and does nothing on the plain car home.
    BackHandler(enabled = drawerOpen) { drawerOpen = false }
    BackHandler(enabled = !drawerOpen) { }

    val isDark = effectiveDark(settings.theme, isSystemInDarkTheme())
    val fontFamily = remember(settings.fontChoice) {
        fontFamilyFor(settings.fontChoice, CustomFontStore(context).loadTypeface())
    }

    OttoTheme(
        themeMode = settings.theme,
        themeFamily = settings.themeFamily,
        strength = settings.strength,
        themeVersion = wallpaperVersion,
        fontFamily = fontFamily,
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            // The wallpaper backdrop — the Haze source every
            // frosted car surface blurs over. Null (live
            // wallpaper, or no grant): transparent, and the
            // system draws the wallpaper behind the window
            // (MainActivity's FLAG_SHOW_WALLPAPER path).
            if (wallpaper != null) {
                Image(
                    bitmap = wallpaper!!,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().hazeSource(hazeState),
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize()
                        .background(Color.Transparent)
                        .hazeSource(hazeState),
                )
            }

            Column(
                modifier = Modifier.fillMaxSize()
                    .padding(horizontal = 28.dp, vertical = 20.dp),
            ) {
                CarClock(
                    hazeState = hazeState,
                    isDark = isDark,
                    settings = settings,
                    fontFamily = fontFamily,
                    onTimeClick = { openDefault(DefaultAppKind.CLOCK) },
                    onDateClick = { openDefault(DefaultAppKind.CALENDAR) },
                )
                Spacer(modifier = Modifier.weight(1f))
                CarRailStrip(
                    hazeState = hazeState,
                    isDark = isDark,
                    apps = carRailApps,
                    fontFamily = fontFamily,
                    badgeCounts = badgeCounts,
                    badgesOn = settings.badgesOn,
                    onLaunchTarget = ::launchTarget,
                    onOpenDrawer = { drawerOpen = true },
                )
                Spacer(modifier = Modifier.height(18.dp))
                CarDockRow(
                    hazeState = hazeState,
                    isDark = isDark,
                    assignments = assignments,
                    appById = appById,
                    dockIcons = dockIcons,
                    displayMode = settings.dockDisplay,
                    centreNoIcon = settings.centreNoIcon,
                    fontFamily = fontFamily,
                    badgeCounts = badgeCounts,
                    badgesOn = settings.badgesOn,
                    onDrawerToggle = { drawerOpen = !drawerOpen },
                    onLaunchTarget = ::launchTarget,
                    onOpenPhoneDefault = { openDefault(DefaultAppKind.PHONE) },
                )
            }

            // The existing drawer, unchanged, in a car-side
            // overlay above the dock — the centre button stays
            // visible and tappable to close it, as on the phone.
            // The wide drawer/search layout is build 2; what
            // opens here is the phone drawer at car size.
            AnimatedVisibility(
                visible = drawerOpen,
                enter = fadeIn(animationSpec = tween(180)),
                exit = fadeOut(animationSpec = tween(180)),
                modifier = Modifier.fillMaxSize(),
            ) {
                Drawer(
                    hazeState = hazeState,
                    apps = visibleApps,
                    entries = visibleEntries,
                    letterIndex = visibleLetterIndex,
                    scale = mockScale(maxHeight),
                    isDark = isDark,
                    wallpaperDark = wallpaperDark,
                    onClose = { drawerOpen = false },
                    onLaunch = { app ->
                        drawerOpen = false
                        val launch = app.launchIntent
                        if (launch != null) {
                            scope.launch {
                                delay(180)
                                startAppWithOttoAnimation(context, launch)
                            }
                        }
                    },
                    searchOn = settings.searchOn,
                    searchPosition = settings.searchPosition,
                    gridSize = settings.drawerGridSize,
                    fontFamily = fontFamily,
                    badgeCounts = badgeCounts,
                    badgesOn = settings.badgesOn,
                    searchToggles = SearchToggles(
                        contactsSearchOn = settings.contactsSearchOn,
                        shortcutsSearchOn = settings.shortcutsSearchOn,
                        // No folders or Otto Settings surface in
                        // the car in build 1, so those search
                        // sections stay off here.
                        foldersSearchOn = false,
                        settingsSearchOn = false,
                        calculatorSearchOn = settings.calculatorSearchOn,
                        webSearchOn = settings.webSearchOn,
                    ),
                    // Never ask for the contacts permission from
                    // the car face; contacts search still answers
                    // when the grant already exists.
                    contactsPermissionAsked = true,
                    hiddenAppIds = hiddenApps,
                    modifier = Modifier.fillMaxSize()
                        .padding(
                            start = 28.dp,
                            end = 28.dp,
                            top = 16.dp,
                            bottom = 146.dp,
                        ),
                )
            }

            // The default-app picker (Talk/clock/date with no
            // remembered choice and no system default) — the
            // same sheet the phone shows.
            defaultPick?.let { (kind, candidates) ->
                DefaultAppPickerSheet(
                    kind = kind,
                    apps = candidates,
                    hazeState = hazeState,
                    isDark = isDark,
                    screenHeight = maxHeight,
                    onPick = { app ->
                        assignmentStore.set(kind.slot, AssignmentTargets.app(app.id))
                        assignments = assignmentStore.all()
                        defaultPick = null
                        val launch = app.launchIntent
                        if (launch != null) {
                            startAppWithOttoAnimation(context, launch)
                        }
                    },
                    onDismiss = { defaultPick = null },
                )
            }
        }
    }
}

/**
 * The car clock: Otto's clock bubble at car size — the same
 * frosted box, fill, border and glyph as ClockBox, with the
 * time and date big enough to read at a glance and tap
 * targets to match. ClockBox itself is phone-sized (44sp
 * time) and carries the widget-replacement long-press, which
 * the car does not have, so the car clock is its own
 * composable following the same Settings choices (box on/off,
 * 24h/12h, date on/off and format, font). Tapping the time
 * opens the Clock app and the date the Calendar app, through
 * the same default flow as the phone.
 */
@Composable
private fun CarClock(
    hazeState: HazeState,
    isDark: Boolean,
    settings: SettingsState,
    fontFamily: FontFamily,
    onTimeClick: () -> Unit,
    onDateClick: () -> Unit,
) {
    val context = LocalContext.current
    val fill = LocalOttoKit.current.fill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val glyph = if (isDark) Frost.DarkGlyph else Frost.LightGlyph
    val is24Hour = when (settings.clockTimeFormat) {
        ClockTimeFormat.SYSTEM -> DateFormat.is24HourFormat(context)
        ClockTimeFormat.H24 -> true
        ClockTimeFormat.H12 -> false
    }
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000L - (System.currentTimeMillis() % 1000L))
            now = LocalDateTime.now()
        }
    }
    val timeText = remember(now, is24Hour) {
        val pattern = if (is24Hour) "HH:mm" else "h:mm a"
        now.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
    }
    val datePattern = when (settings.dateFormat) {
        DateFormatChoice.FULL -> "EEEE, d MMMM"
        DateFormatChoice.SHORT -> "EEE, d MMM"
        DateFormatChoice.NUMERIC -> "dd/MM/yyyy"
        DateFormatChoice.US -> "MMM d, yyyy"
    }
    val dateText = remember(now, datePattern) {
        now.format(DateTimeFormatter.ofPattern(datePattern, Locale.getDefault()))
    }
    val shape = RoundedCornerShape(16.dp)
    val boxModifier = if (settings.clockBox) {
        Modifier.clip(shape).frost(hazeState, fill).border(1.dp, border, shape)
    } else {
        Modifier
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = boxModifier.padding(horizontal = 28.dp, vertical = 14.dp),
    ) {
        Text(
            text = timeText,
            color = glyph,
            fontSize = 64.sp,
            fontFamily = fontFamily,
            fontWeight = FontWeight.Medium,
            letterSpacing = 1.sp,
            lineHeight = 64.sp,
            modifier = Modifier.clickable(onClick = onTimeClick)
                .padding(vertical = 4.dp),
        )
        if (settings.dateOn) {
            Spacer(modifier = Modifier.width(24.dp))
            Text(
                text = dateText,
                color = glyph.copy(alpha = 0.92f),
                fontSize = 22.sp,
                fontFamily = fontFamily,
                modifier = Modifier.clickable(onClick = onDateClick)
                    .padding(vertical = 12.dp),
            )
        }
    }
}

/**
 * The car rail: the first 8 phone rail apps as one frosted
 * strip of big tiles across the landscape width — the strip
 * fill under the tile fill, the phone rail's tonal step. Each
 * tile is at least 64dp in both directions (the row stretches
 * to the space between clock and dock), icon above label,
 * badge number at the corner. A tile with an assignment
 * launches it; a default tile launches its app; a tile that
 * resolves to nothing opens the drawer rather than sitting
 * dead. No add button, no autohide, no reorder in the car —
 * the rail is read-only in build 1.
 */
@Composable
private fun CarRailStrip(
    hazeState: HazeState,
    isDark: Boolean,
    apps: List<RailApp>,
    fontFamily: FontFamily,
    badgeCounts: Map<String, Int>,
    badgesOn: Boolean,
    onLaunchTarget: (String) -> Unit,
    onOpenDrawer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val kit = LocalOttoKit.current
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val glyph = if (isDark) Frost.DarkGlyph else Frost.LightGlyph
    val stripShape = RoundedCornerShape(22.dp)
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth()
            .clip(stripShape)
            .frost(hazeState, kit.stripFill)
            .border(1.dp, border, stripShape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        for (app in apps) {
            CarRailTile(
                hazeState = hazeState,
                isDark = isDark,
                app = app,
                tileFill = kit.tileFill,
                border = border,
                glyph = glyph,
                fontFamily = fontFamily,
                badgeCounts = badgeCounts,
                badgesOn = badgesOn,
                onLaunchTarget = onLaunchTarget,
                onOpenDrawer = onOpenDrawer,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** One car rail tile: frosted, icon above label, big target. */
@Composable
private fun CarRailTile(
    hazeState: HazeState,
    isDark: Boolean,
    app: RailApp,
    tileFill: Color,
    border: Color,
    glyph: Color,
    fontFamily: FontFamily,
    badgeCounts: Map<String, Int>,
    badgesOn: Boolean,
    onLaunchTarget: (String) -> Unit,
    onOpenDrawer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val tileIcon = remember(app.iconBitmap, app.icon) {
        app.iconBitmap ?: app.icon?.let {
            runCatching { it.toImageBitmap() }.getOrNull()
        }
    }
    val tileShape = RoundedCornerShape(18.dp)
    Box(modifier = modifier) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxWidth()
                .height(104.dp)
                .clip(tileShape)
                .frost(hazeState, tileFill)
                .border(1.dp, border, tileShape)
                .clickable {
                    val target = app.target
                    val intent = app.launchIntent
                    when {
                        target != null -> onLaunchTarget(target)
                        intent != null -> startAppWithOttoAnimation(context, intent)
                        else -> onOpenDrawer()
                    }
                }
                .padding(horizontal = 8.dp, vertical = 10.dp),
        ) {
            when {
                app.target == AssignmentTargets.LOCK -> Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = app.label,
                    tint = glyph,
                    modifier = Modifier.size(44.dp),
                )
                tileIcon != null -> Image(
                    bitmap = tileIcon,
                    contentDescription = app.label,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(48.dp),
                )
                else -> Icon(
                    imageVector = app.fallbackIcon,
                    contentDescription = app.label,
                    tint = glyph,
                    modifier = Modifier.size(44.dp),
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = app.label,
                color = glyph,
                fontSize = 15.sp,
                fontFamily = fontFamily,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (badgesOn) {
            val count = when {
                app.target != null && AssignmentTargets.isApp(app.target) ->
                    badgeCountFor(
                        badgeCounts,
                        AssignmentTargets.appId(app.target) ?: "",
                    )
                app.launchIntent?.component != null -> {
                    val component = app.launchIntent.component!!
                    badgeCountFor(
                        badgeCounts,
                        "${component.packageName}/${component.className}",
                    )
                }
                else -> 0
            }
            BadgeNumber(
                count = count,
                isDark = isDark,
                modifier = Modifier.align(Alignment.TopEnd)
                    .padding(top = 6.dp, end = 10.dp),
            )
        }
    }
}

/**
 * The DOCK-surface icons for the car dock slots — HomeScreen's
 * resolution, replicated for the car face (that effect is
 * private to HomeScreen): per-slot override first, then the
 * shared resolver's precedence. An unassigned Talk or centre
 * can still carry a slot icon; the other slots resolve only
 * with an app behind them. Runs on IO.
 */
private fun resolveCarDockIcons(
    iconResolver: IconPackResolver,
    slotIconStore: SlotIconStore,
    assignments: Map<String, String>,
    appById: Map<String, DrawerApp>,
): Map<String, ImageBitmap?> {
    val slots = listOf(
        AssignmentSlots.TALK, AssignmentSlots.CENTRE, AssignmentSlots.EMPTY,
        AssignmentSlots.soft(1), AssignmentSlots.soft(2),
        AssignmentSlots.soft(3), AssignmentSlots.soft(4),
    )
    return slots.mapNotNull { slot ->
        val override = slotIconStore.get(slot)
        val target = assignments[slot]
        if (target == null) {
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

/**
 * The RAIL-surface icons for the car rail slots (rail0..rail7)
 * — HomeScreen's resolution, replicated for the car face,
 * capped at the car rail's eight slots. Runs on IO.
 */
private fun resolveCarRailIcons(
    iconResolver: IconPackResolver,
    slotIconStore: SlotIconStore,
    assignments: Map<String, String>,
    appById: Map<String, DrawerApp>,
    railDefaults: List<RailApp>,
    shortcuts: Map<String, WebShortcutRecord>,
): Map<String, ImageBitmap?> {
    val map = mutableMapOf<String, ImageBitmap?>()
    for (index in 0..7) {
        val slot = AssignmentSlots.rail(index)
        val override = slotIconStore.get(slot)
        val target = assignments[slot]
        if (target != null) {
            if (AssignmentTargets.isShortcut(target)) {
                val record = AssignmentTargets.shortcutId(target)
                    ?.let { shortcuts[it] } ?: continue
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
    return map
}

/**
 * The system wallpaper as a bitmap for the car backdrop —
 * HomeScreen's layered load (file first, then the drawable,
 * then null for the system-drawn fallback), replicated
 * because loadWallpaperBitmap is private to HomeScreen.kt.
 * The same permission story: without All files access both
 * reads throw on Android 14+ and the system draws the
 * wallpaper behind the translucent window instead.
 */
private fun loadCarWallpaperBitmap(context: Context): ImageBitmap? {
    val wm = WallpaperManager.getInstance(context)
    val fromFile: ImageBitmap? = runCatching {
        wm.getWallpaperFile(WallpaperManager.FLAG_SYSTEM)?.use { pfd ->
            val bytes = FileInputStream(pfd.fileDescriptor).readBytes()
            decodeCarSampled(bytes, maxSize = 2048)?.asImageBitmap()
        }
    }.onFailure { e ->
        Log.w("Otto", "Car wallpaper file unreadable: $e")
    }.getOrNull()
    if (fromFile != null) return fromFile
    return runCatching {
        wm.drawable?.toImageBitmap(maxSize = 2048)
    }.onFailure { e ->
        Log.w("Otto", "Car wallpaper drawable unreadable: $e")
    }.getOrNull()
}

/** Decode [bytes] to a bitmap whose longest side is at most [maxSize]. */
private fun decodeCarSampled(bytes: ByteArray, maxSize: Int): android.graphics.Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    if (longest <= 0) return null
    var sample = 1
    while (longest / sample > maxSize) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}
