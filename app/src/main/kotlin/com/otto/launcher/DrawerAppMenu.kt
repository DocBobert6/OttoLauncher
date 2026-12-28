package com.otto.launcher

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.LauncherApps.ShortcutQuery
import android.content.pm.ShortcutInfo
import android.net.Uri
import android.os.Process
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddHome
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.HideSource
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.otto.core.DrawerFolder
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * The drawer long-press menu (P4.2, plan §6): long-pressing an app's
 * icon in the drawer grid opens this menu. Entries, in §6 order:
 * the app's shortcuts (D40), App info / Uninstall (D41), Change icon
 * (D30), Hide app (D43), Move (D71 REVISED, P4.4).
 *
 * P4.6 (D84): the menu is a compact floating card anchored near the
 * pressed item — the form of the Pixel-style reference photo (a
 * small rounded card with the app's actions and a Shortcuts section),
 * in Otto's matte frosted glass (blur 16dp, the kit's fills and
 * borders), NOT the P4.5 solid-black bottom sheet, which read as a
 * different app. Same entries, same caller-dismisses contract.
 *
 * Shortcuts come from LauncherApps (D40): only the default launcher
 * can query another app's shortcuts — when Otto is not the default
 * home (or the query throws for any other reason) the section is
 * simply omitted, never an error row. Launching goes through
 * LauncherApps.startShortcut with the shortcut's own intent as the
 * fallback.
 */

/** One shortcut row: the ShortcutInfo to launch, its label, its icon. */
data class AppShortcutRow(
    val info: ShortcutInfo,
    val label: String,
    val icon: ImageBitmap?,
)

/**
 * The app's Android shortcuts (D40), enabled ones only. Runs on the
 * caller's thread — call it from Dispatchers.IO (the menu does).
 * Empty when the app has no shortcuts, when Otto is not the default
 * launcher (LauncherApps refuses the query), or when the query fails
 * for any other reason — the caller omits the section then.
 */
// P106 (F25): the shortcut cache — keyed by app id, so the three
// menus (drawer, canvas, dock) share one load per app instead of
// each loading after its shell composes. A long-press preloads
// the entry (see preloadAppShortcuts); a menu reads it first and
// only loads on a miss. Entries live for the process lifetime:
// a shortcut set changes only when the target app updates, and
// the next process start re-reads it. Guarded by a lock — the
// preload runs on IO, the menu read on the main thread.
private val shortcutCache = mutableMapOf<String, List<AppShortcutRow>>()
private val shortcutCacheLock = Any()

/**
 * P106 (F25): the cached read — the entry when the app was
 * preloaded, null on a miss (the menu loads it then, as before).
 */
fun cachedAppShortcuts(app: DrawerApp): List<AppShortcutRow>? {
    synchronized(shortcutCacheLock) { return shortcutCache[app.id] }
}

/**
 * P106 (F25): preload one app's shortcuts into the cache (IO).
 * Called from the long-press handler, BEFORE the menu composes
 * — the menu then reads the cache and its contents arrive with
 * the shell. A no-op when the entry is already cached.
 */
fun preloadAppShortcuts(context: Context, app: DrawerApp) {
    synchronized(shortcutCacheLock) {
        if (shortcutCache.containsKey(app.id)) return
    }
    val rows = loadAppShortcuts(context, app)
    synchronized(shortcutCacheLock) { shortcutCache[app.id] = rows }
}

fun loadAppShortcuts(context: Context, app: DrawerApp): List<AppShortcutRow> {
    val launcherApps = context.getSystemService(LauncherApps::class.java)
        ?: return emptyList()
    val component = componentForAppId(app.id) ?: return emptyList()
    val query = ShortcutQuery().apply {
        setQueryFlags(
            ShortcutQuery.FLAG_MATCH_DYNAMIC or
                ShortcutQuery.FLAG_MATCH_MANIFEST or
                ShortcutQuery.FLAG_MATCH_PINNED,
        )
        setActivity(component)
    }
    val infos = runCatching {
        launcherApps.getShortcuts(query, Process.myUserHandle())
    }.onFailure {
        Log.w("Otto", "Shortcut query for ${app.id} failed: $it")
    }.getOrNull() ?: return emptyList()
    return infos.filter { it.isEnabled }.map { info ->
        val label = info.shortLabel?.toString()
            ?: info.longLabel?.toString()
            ?: app.label
        // ShortcutInfo has NO icon accessor — the icon comes from
        // LauncherApps (density = the device's, so the drawable is
        // drawn at the right size for this screen).
        val icon = runCatching {
            launcherApps.getShortcutIconDrawable(
                info,
                context.resources.displayMetrics.densityDpi,
            )?.toImageBitmap(64)
        }.getOrNull()
        AppShortcutRow(info, label, icon)
    }
}

/** Launch one shortcut (D40): LauncherApps first, its own intent as fallback. */
fun launchShortcut(context: Context, shortcut: ShortcutInfo): Boolean {
    val launcherApps = context.getSystemService(LauncherApps::class.java)
    if (launcherApps != null) {
        val ok = runCatching {
            launcherApps.startShortcut(shortcut, null, null)
        }.onFailure {
            Log.w("Otto", "startShortcut failed: $it")
        }.isSuccess
        if (ok) return true
    }
    val intent = shortcut.intent ?: return false
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching {
        context.startActivity(intent)
    }.onFailure {
        Log.w("Otto", "Shortcut intent launch failed: $it")
    }.isSuccess
}

/** App info (D41): the app's system settings page. */
fun openAppInfo(context: Context, app: DrawerApp) {
    val pkg = app.id.substringBefore('/')
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", pkg, null)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }.onFailure {
        Log.w("Otto", "App info did not open for $pkg: $it")
    }
}

/** Uninstall (D41): the system uninstall flow for the app. */
fun openUninstall(context: Context, app: DrawerApp) {
    val pkg = app.id.substringBefore('/')
    val intent = Intent(Intent.ACTION_DELETE).apply {
        data = Uri.fromParts("package", pkg, null)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }.onFailure {
        Log.w("Otto", "Uninstall did not open for $pkg: $it")
    }
}

/**
 * The drawer long-press menu (P4.2, floating since P4.6/D84).
 * [shortcuts] load on the IO thread when the menu opens; while they
 * load the section stays hidden, and when the app has none (or the
 * query is refused) the section never appears — the menu never shows
 * an empty shortcuts block. The caller dismisses the menu in every
 * action handler. [anchor] is the pressed cell's root-space bounds
 * (null centres the menu); [topInset] keeps the card below the
 * status bar.
 */
@Composable
fun DrawerAppMenu(
    app: DrawerApp,
    anchor: IntRect?,
    hazeState: HazeState,
    isDark: Boolean,
    screenWidth: Dp,
    screenHeight: Dp,
    topInset: Dp,
    onLaunchShortcut: (ShortcutInfo) -> Unit,
    onChangeIcon: () -> Unit,
    // P5.22 (D145): rename the app. Null omits the row.
    onRename: (() -> Unit)? = null,
    onAppInfo: () -> Unit,
    onUninstall: () -> Unit,
    onHide: () -> Unit,
    onDismiss: () -> Unit,
    // P4.7 (D87): the drawer's bottom edge, from the screen
    // bottom — the dock height + the 12dp gap (HomeScreen).
    // The menu is clamped above it, so it never runs over the
    // dock.
    bottomInset: Dp = 0.dp,
    // P4.4 (D71 REVISED): Move — begin the in-drawer drag reorder.
    // When onMove is null the row is omitted (P4.6/D85 REVISED:
    // only pinned items show it — the caller gates it on the
    // pinned set).
    onMove: (() -> Unit)? = null,
    // P4.5 (D76 REVISED): pin the app to the top of the drawer (or
    // unpin it). When onPin is null the row is omitted.
    onPin: (() -> Unit)? = null,
    isPinned: Boolean = false,
    // P4.3 (D47): moving the app into a folder. When
    // onMoveToFolder is null the whole section is omitted (the
    // caller is not a drawer context that supports folders).
    folders: List<DrawerFolder> = emptyList(),
    onMoveToFolder: ((DrawerFolder) -> Unit)? = null,
    onNewFolder: (() -> Unit)? = null,
    // P4.3 (D47): inside a folder view, taking the app back out
    // of its folder. Null outside a folder.
    onRemoveFromFolder: (() -> Unit)? = null,
    // P5 (D23): add this app to the home canvas at the first free
    // cell. Null outside a drawer context (the folder sheet's menu
    // is not one — it has no canvas target).
    onAddToHome: (() -> Unit)? = null,
    // P104 (F17): report the popup's placed rect so the caller can
    // test whether it covers the rail strip.
    onPlacedBounds: ((IntRect) -> Unit)? = null,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    // P106 (F25): the cache first — the long-press preloaded the
    // entry, so the contents arrive with the shell. A miss loads
    // on IO as before (and stores it, so the next open is instant).
    var shortcuts by remember(app) { mutableStateOf(cachedAppShortcuts(app)) }
    LaunchedEffect(app) {
        if (shortcuts == null) {
            val loaded = withContext(Dispatchers.IO) { loadAppShortcuts(context, app) }
            synchronized(shortcutCacheLock) { shortcutCache[app.id] = loaded }
            shortcuts = loaded
        }
    }
    val textColor = if (isDark) Color(0xFFF5F5F5) else Color(0xFF1A1A1A)
    // P5.10 (card audit #13): the muted colour is the sheet muted
    // colour, not a hardcoded grey.
    val mutedColor = sheetMutedColor(isDark)
    FloatingMenuShell(
        anchor = anchor,
        hazeState = hazeState,
        isDark = isDark,
        screenWidth = screenWidth,
        screenHeight = screenHeight,
        topInset = topInset,
        onDismiss = onDismiss,
        bottomInset = bottomInset,
        onPlacedBounds = onPlacedBounds,
    ) {
        // Header: the app's icon + label.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
        ) {
            if (app.icon != null) {
                Image(
                    bitmap = app.icon,
                    contentDescription = null,
                    modifier = Modifier.size(40.dp),
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = app.label,
                color = textColor,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        // D40: the app's shortcuts, when it has any.
        val rows = shortcuts
        if (rows != null && rows.isNotEmpty()) {
            Text(
                text = "Shortcuts",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = mutedColor,
                modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 4.dp),
            )
            for (row in rows) {
                MenuRow(
                    label = row.label,
                    textColor = textColor,
                    onClick = { onLaunchShortcut(row.info) },
                ) {
                    if (row.icon != null) {
                        Image(
                            bitmap = row.icon,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = null,
                            tint = textColor,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
        // D41: App info, Uninstall. P4.4 (D78): no Otto
        // confirmation — the tap fires the system's uninstall
        // flow at once, and the system's own confirmation alone
        // stands. (P4.3 asked first in Otto; that dialog is
        // gone — it asked the same question twice.)
        MenuRow(
            label = "App info",
            textColor = textColor,
            onClick = onAppInfo,
        ) {
            Icon(
                imageVector = Icons.Filled.Info,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(20.dp),
            )
        }
        MenuRow(
            label = "Uninstall",
            textColor = textColor,
            onClick = onUninstall,
        ) {
            Icon(
                imageVector = Icons.Filled.Delete,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(20.dp),
            )
        }
        // D30: per-app icon change.
        MenuRow(
            label = "Change icon",
            textColor = textColor,
            onClick = onChangeIcon,
        ) {
            Icon(
                imageVector = Icons.Filled.Image,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(20.dp),
            )
        }
        // D145: rename the app.
        if (onRename != null) {
            MenuRow(
                label = "Rename",
                textColor = textColor,
                onClick = onRename,
            ) {
                Icon(
                    imageVector = Icons.Filled.Edit,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        // D43: hide from the drawer.
        MenuRow(
            label = "Hide app",
            textColor = textColor,
            onClick = onHide,
        ) {
            Icon(
                imageVector = Icons.Filled.HideSource,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(20.dp),
            )
        }
        // P5 (D23): add this app to the home canvas — the guaranteed
        // path, for a finger that cannot drag it out of the drawer.
        if (onAddToHome != null) {
            MenuRow(
                label = "Add to Home screen",
                textColor = textColor,
                onClick = onAddToHome,
            ) {
                Icon(
                    imageVector = Icons.Filled.AddHome,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        // P4.4 (D71 REVISED): Move — begin the in-drawer drag
        // reorder (D71 REVISED AGAIN, P4.5: the sheet is gone).
        if (onMove != null) {
            MenuRow(
                label = "Move",
                textColor = textColor,
                onClick = onMove,
            ) {
                Icon(
                    imageVector = Icons.Filled.DragHandle,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        // P4.5 (D76 REVISED): pin to the top of the drawer (or
        // unpin). Any app can be pinned, not just folders.
        if (onPin != null) {
            MenuRow(
                label = if (isPinned) "Unpin from top" else "Pin to top",
                textColor = textColor,
                onClick = onPin,
            ) {
                Icon(
                    imageVector = Icons.Filled.PushPin,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        // P4.3 (D47): inside a folder, take the app back out.
        if (onRemoveFromFolder != null) {
            MenuRow(
                label = "Remove from folder",
                textColor = textColor,
                onClick = onRemoveFromFolder,
            ) {
                Icon(
                    imageVector = Icons.Filled.FolderOff,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        // P4.3 (D47): move the app into a folder.
        if (onMoveToFolder != null) {
            Text(
                text = "Move to folder",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = mutedColor,
                modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 4.dp),
            )
            for (folder in folders) {
                MenuRow(
                    label = folder.name,
                    textColor = textColor,
                    onClick = { onMoveToFolder(folder) },
                ) {
                    Icon(
                        imageVector = Icons.Filled.Folder,
                        contentDescription = null,
                        tint = textColor,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            MenuRow(
                label = "New folder…",
                textColor = textColor,
                onClick = { onNewFolder?.invoke() },
            ) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

/**
 * P4.6 (D84): the shared shell for the drawer's floating menus —
 * a full-screen transparent tap-catcher (a tap outside the card,
 * or Back, dismisses) holding a compact frosted card anchored
 * near the pressed item. The card is capped at 260dp wide and
 * 75% of the screen tall and scrolls when its content overflows.
 * Both the app menu and the folder menu use it, so the two popups
 * stay the same shape. Taps on the card itself are consumed (a
 * no-op clickable), so they never fall through to the tap-catcher.
 *
 * P4.7 (D87): the card is smaller (260dp max width, was 300dp),
 * stronger-frosted (frostStrong, 24dp blur + the denser menu
 * fills + a touch more border) so it reads as its own surface
 * above the drawer, placed directionally (below the anchor when
 * there is room, above when there isn't) and clamped inside the
 * drawer (bottomInset — the dock + the 12dp gap) so it never runs
 * over the dock. NO dim scrim: the drawer content stays fully
 * visible behind and around the card — separation comes from the
 * card's own frost + border, not from dimming what's behind it.
 *
 * P101 (D157): ONE shared popup everywhere — the drawer, the
 * canvas, the dock and the rail all open this shell (D84/D87
 * style: frosted, anchored near the pressed item, sized to
 * content, directional, clamped inside the screen, never over the
 * dock). The rail opens it leftward ([openLeftward]): the strip
 * sits at the screen's right edge, so the menu goes to the LEFT
 * of the tile, vertically centred on it.
 *
 * P4.10 (item 1 — the popup-open flash): the card fades in over
 * 150 ms (alpha 0→1 with a slight 0.96→1 scale) instead of
 * appearing at full opacity in one frame. Measured on Robert's
 * P4.9 video (item 1): the drawer backdrop does NOT dim — the
 * card appears in a single 30 fps frame, a one-frame brightness
 * step the eye reads as a flash. The fade turns the step into a
 * ramp. The folder menu shares this shell, so it gets the fade
 * too. The tap-catcher stays transparent and unanimated (it is
 * invisible already — nothing there to flash).
 */
@Composable
fun FloatingMenuShell(
    anchor: IntRect?,
    hazeState: HazeState,
    isDark: Boolean,
    screenWidth: Dp,
    screenHeight: Dp,
    topInset: Dp,
    onDismiss: () -> Unit,
    // P4.7 (D87): the drawer's bottom edge, from the screen
    // bottom — the dock height + the 12dp gap the drawer itself
    // ends above (HomeScreen passes the same value it pads the
    // drawer with). The menu is clamped above this line.
    bottomInset: Dp = 0.dp,
    // P101 (D157): open leftward — the menu goes to the LEFT of
    // the anchor, vertically centred on it (the rail: its strip
    // sits at the screen's right edge, so below/above would run
    // off the screen or over the dock).
    openLeftward: Boolean = false,
    // P104 (F17): report the popup's placed rect (root space) so
    // the caller can test whether it covers the rail strip — the
    // rail hides only when a popup actually covers it. The rect is
    // reported once the menu is measured; IntRect.Zero on dispose
    // means no popup is open.
    onPlacedBounds: ((IntRect) -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    var menuSize by remember { mutableStateOf(IntSize.Zero) }
    val placement = remember(anchor, menuSize, screenWidth, screenHeight, topInset, bottomInset, openLeftward) {
        placeFloatingMenu(anchor, menuSize, density, screenWidth, screenHeight, topInset, bottomInset, openLeftward)
    }
    // P104 (F17): the placed rect is the placement offset plus the
    // MEASURED size — the first frame's 260x480 estimate is not
    // the placed rect, so nothing is reported until menuSize is
    // real; a later resize (shortcuts loading in) re-reports.
    LaunchedEffect(placement, menuSize) {
        if (menuSize.width > 0 && menuSize.height > 0) {
            onPlacedBounds?.invoke(
                IntRect(placement.x, placement.y, placement.x + menuSize.width, placement.y + menuSize.height)
            )
        }
    }
    DisposableEffect(Unit) {
        onDispose { onPlacedBounds?.invoke(IntRect.Zero) }
    }
    // P4.10 (item 1): the entrance fade — the card starts
    // transparent and ramps to full opacity over 150 ms, so its
    // appearance is a smooth ramp, not a one-frame step.
    var menuVisible by remember { mutableStateOf(false) }
    val menuAlpha by animateFloatAsState(
        targetValue = if (menuVisible) 1f else 0f,
        animationSpec = tween(150),
        label = "menuAlpha",
    )
    val menuScale by animateFloatAsState(
        targetValue = if (menuVisible) 1f else 0.96f,
        animationSpec = tween(150),
        label = "menuScale",
    )
    LaunchedEffect(Unit) { menuVisible = true }
    // P4.7 (D87): the denser menu fills + stronger border (see
    // Frost.kt) — never the kit fills, which blended into the
    // drawer panel behind the P4.6 menu. P5.25 (D98): the menu
    // fill comes from the resolved kit (seed-tinted at its denser
    // alpha in Material You, today's constants in Neutral); the
    // border stays the neutral kit constant.
    val fill = LocalOttoKit.current.menuFill
    val border = if (isDark) Frost.DarkMenuBorder else Frost.LightMenuBorder
    BackHandler { onDismiss() }
    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onDismiss() },
        )
        Box(
            modifier = Modifier
                .offset { placement }
                .graphicsLayer {
                    alpha = menuAlpha
                    scaleX = menuScale
                    scaleY = menuScale
                }
                .onSizeChanged { menuSize = it }
                .widthIn(max = 260.dp)
                .heightIn(max = screenHeight * 0.75f)
                // P110 (F48): the clip + frost + border sit BEFORE
                // .verticalScroll — OUTSIDE the scroll node. Inside
                // it the clip's outline was sized to the full
                // content height, so on a long menu its bottom
                // corners sat below the viewport and the viewport's
                // rectangular clip cut the visible bottom square.
                // Outside, the outline is viewport-sized: rounded
                // top AND bottom. Order inside the block is
                // unchanged (clip, then frost, then border on top).
                .clip(RoundedCornerShape(12.dp))
                .frostStrong(hazeState, fill)
                .border(1.5.dp, border, RoundedCornerShape(12.dp))
                .verticalScroll(rememberScrollState())
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {},
        ) {
            Column(modifier = Modifier.fillMaxWidth()) { content() }
        }
    }
}

/**
 * P4.6 (D84): where a floating menu goes. Horizontally the menu
 * centres on its anchor (or the screen, with no anchor) and is
 * clamped 8dp from the screen edges. While the menu is still
 * measuring (menuSize zero) an estimated 260dp × 480dp stands in,
 * so the first frame lands near its final spot instead of jumping
 * from the anchor's edge.
 *
 * P4.7 (D87): the placement is directional — DOWN when there is
 * room below the anchor, UP when there isn't — and clamped
 * INSIDE the drawer: between the status bar (topInset) and the
 * drawer's bottom edge (bottomInset), so the menu can never run
 * over the dock. The P4.6 shell preferred above and fell below
 * only when above did not fit, which is how a mid-drawer menu
 * ended up below its item and over the dock.
 *
 * P101 (D157): [openLeftward] places the menu to the LEFT of the
 * anchor, vertically centred on it (the rail tile menu) — the
 * same clamps apply, and when the menu does not fit to the left
 * it clamps to the left edge (P107, F37), never off-screen and
 * never over the rail strip.
 *
 * P102 (F1): the clamp itself (y >= topInset + 8.dp) was never the
 * defeated step — the defeated step was the topInset INPUT at the
 * drawer call sites: the bare statusBarTop is 0 while the status
 * bar is hidden, so topPx was only 8.dp and a menu flipped up from
 * a top-row anchor clamped under the camera cutout (the APKMirror
 * case: the menu is ~545.dp tall, no room below the anchor, so it
 * flips up and clamps — to 8.dp, under the cutout's bottom edge).
 * All call sites now pass the cutout-aware drawerTop (P111, F51:
 * the canvas sites were the last holdouts), so the clamped top
 * sits below the cutout with its corners visible.
 * The anchor space was verified, not the defect: boundsInRoot is
 * root space, the same space the shell's Box sits in (the measured
 * up-flip + clamp to exactly topPx matches root-space anchors).
 */
fun placeFloatingMenu(
    anchor: IntRect?,
    menuSize: IntSize,
    density: Density,
    screenWidth: Dp,
    screenHeight: Dp,
    topInset: Dp,
    bottomInset: Dp = 0.dp,
    openLeftward: Boolean = false,
): IntOffset {
    val gapPx = with(density) { 8.dp.toPx() }.roundToInt()
    val marginPx = gapPx
    val screenW = with(density) { screenWidth.toPx() }.roundToInt()
    val screenH = with(density) { screenHeight.toPx() }.roundToInt()
    val topPx = with(density) { topInset.toPx() }.roundToInt() + marginPx
    // P4.7 (D87): the bottom bound is the drawer's bottom edge
    // (the dock + the 12dp gap), not the screen bottom.
    val bottomPx = screenH - with(density) { bottomInset.toPx() }.roundToInt() - marginPx
    val w = if (menuSize.width > 0) menuSize.width
        else with(density) { 260.dp.toPx() }.roundToInt()
    val h = if (menuSize.height > 0) menuSize.height
        else with(density) { 480.dp.toPx() }.roundToInt()
    if (openLeftward && anchor != null) {
        // P101 (D157): left of the anchor, vertically centred on
        // it; right of the anchor when the left does not fit.
        var x = anchor.left - gapPx - w
        // P107 (F37): when the menu does not fit left of the anchor, CLAMP to the
        // left edge — never fall back to the right. The old fallback put a wide
        // menu over the rail strip: the centre tile has ~150dp to its left and
        // the App drawer menu is ~216dp wide, so openLeftward ALWAYS fell back
        // right and F24 did the opposite of its spec (150742_5_nq37.png). The
        // rail tile menus (the branch's original users) always fit left, so
        // they never took the fallback and are unaffected; a home-menu press
        // near the left edge now also clamps left instead of flipping right
        // over the rail — strictly better for F17.
        if (x < marginPx) x = marginPx
        x = x.coerceIn(marginPx, (screenW - w - marginPx).coerceAtLeast(marginPx))
        var y = anchor.center.y - h / 2
        if (y + h > bottomPx) y = (bottomPx - h).coerceAtLeast(topPx)
        if (y < topPx) y = topPx
        return IntOffset(x, y)
    }
    val centerX = anchor?.center?.x ?: screenW / 2
    var x = centerX - w / 2
    x = x.coerceIn(marginPx, (screenW - w - marginPx).coerceAtLeast(marginPx))
    // Down when there is room below, up when there isn't.
    var y = if (anchor != null) anchor.bottom + gapPx else (screenH - h) / 2
    if (y + h > bottomPx) {
        y = if (anchor != null) anchor.top - gapPx - h else (screenH - h) / 2
    }
    if (y + h > bottomPx) y = (bottomPx - h).coerceAtLeast(topPx)
    if (y < topPx) y = topPx
    return IntOffset(x, y)
}

/** One tappable row in a floating menu: a 20dp leading mark + label. */
@Composable
internal fun MenuRow(
    label: String,
    textColor: Color,
    onClick: () -> Unit,
    leading: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = label,
            color = textColor,
            fontSize = 15.sp,
        )
    }
}

/**
 * P101 (D157): a toggle row in a floating menu — the same shape
 * as [MenuRow], with a Switch at the end instead of a leading
 * mark (the canvas widget's "Rounded corners", D121). Tapping
 * anywhere on the row flips it; the menu stays open.
 */
@Composable
internal fun MenuToggleRow(
    label: String,
    checked: Boolean,
    textColor: Color,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 15.sp,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/**
 * P101 (D157): the canvas item's long-press menu, in the shared
 * floating shell (D84/D87 style) — the full-bleed FrostedSheet
 * is gone. Rows, in sheet order: the app's
 * shortcuts (new — the sheet never had them; loaded via
 * loadAppShortcuts, omitted when empty, as the drawer does) /
 * Move / Resize (widgets — both enter move mode) / Rounded
 * corners (widgets, D121 — the toggle stays open on flip, as the
 * sheet did) / Remove / Move to folder (apps) / Change icon
 * (apps) / Rename (apps) / Open (folders). While the layout is
 * locked (D65) the menu still opens, but Move, Resize and Remove
 * are omitted — the item cannot be moved or removed until
 * unlocked. [anchor] is the item's window-space bounds (null
 * centres the menu).
 */
@Composable
fun CanvasItemMenu(
    item: CanvasItemData,
    app: DrawerApp?,
    anchor: IntRect?,
    hazeState: HazeState,
    isDark: Boolean,
    screenWidth: Dp,
    screenHeight: Dp,
    topInset: Dp,
    bottomInset: Dp = 0.dp,
    layoutLocked: Boolean,
    folders: List<CanvasItemData> = emptyList(),
    onLaunchShortcut: (ShortcutInfo) -> Unit,
    onMove: () -> Unit,
    onRemove: () -> Unit,
    onChangeIcon: () -> Unit,
    onRename: (() -> Unit)? = null,
    onOpenFolder: () -> Unit,
    onMoveToFolder: (CanvasItemData) -> Unit = {},
    onNewFolder: () -> Unit = {},
    onToggleRoundedCorners: () -> Unit = {},
    // P106 (F33): re-configure an already-placed widget — shown only
    // when its provider declares a configure activity.
    widgetHasConfigure: Boolean = false,
    onConfigureWidget: () -> Unit = {},
    onDismiss: () -> Unit,
    // P104 (F17): report the popup's placed rect so the caller can
    // test whether it covers the rail strip.
    onPlacedBounds: ((IntRect) -> Unit)? = null,
) {
    val context = LocalContext.current
    // P106 (F25): the cache first — the long-press preloaded the
    // entry, so the contents arrive with the shell. A miss loads
    // on IO as before (and stores it, so the next open is instant).
    // Non-app items have no shortcuts: their state starts as an
    // empty list, never null, so the effect below is a no-op.
    var shortcuts by remember(item) {
        mutableStateOf(
            if (item.kind == "app") app?.let { cachedAppShortcuts(it) } else emptyList()
        )
    }
    LaunchedEffect(item) {
        if (shortcuts == null && item.kind == "app" && app != null) {
            val loaded = withContext(Dispatchers.IO) { loadAppShortcuts(context, app) }
            synchronized(shortcutCacheLock) { shortcutCache[app.id] = loaded }
            shortcuts = loaded
        } else if (shortcuts == null) {
            shortcuts = emptyList()
        }
    }
    val textColor = if (isDark) Color(0xFFF5F5F5) else Color(0xFF1A1A1A)
    val mutedColor = sheetMutedColor(isDark)
    val headerLabel = when (item.kind) {
        "folder" -> item.name
        "widget" -> "Widget"
        else -> app?.label ?: item.reference.substringAfter('/')
    }
    FloatingMenuShell(
        anchor = anchor,
        hazeState = hazeState,
        isDark = isDark,
        screenWidth = screenWidth,
        screenHeight = screenHeight,
        topInset = topInset,
        onDismiss = onDismiss,
        bottomInset = bottomInset,
        onPlacedBounds = onPlacedBounds,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
        ) {
            when {
                app?.icon != null -> Image(
                    bitmap = app.icon,
                    contentDescription = null,
                    modifier = Modifier.size(40.dp),
                )
                item.kind == "folder" -> Icon(
                    imageVector = Icons.Filled.Folder,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(40.dp),
                )
                item.kind == "widget" -> Icon(
                    imageVector = Icons.Filled.Widgets,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(40.dp),
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = headerLabel,
                color = textColor,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        if (layoutLocked) {
            Text(
                text = "Layout is locked — Move and Remove are off.",
                fontSize = 13.sp,
                color = mutedColor,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            )
        }
        val rows = shortcuts
        if (rows != null && rows.isNotEmpty()) {
            Text(
                text = "Shortcuts",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = mutedColor,
                modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 4.dp),
            )
            for (row in rows) {
                MenuRow(
                    label = row.label,
                    textColor = textColor,
                    onClick = { onLaunchShortcut(row.info) },
                ) {
                    if (row.icon != null) {
                        Image(
                            bitmap = row.icon,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = null,
                            tint = textColor,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
        if (!layoutLocked) {
            MenuRow(
                label = "Move",
                textColor = textColor,
                onClick = onMove,
            ) {
                Icon(
                    imageVector = Icons.Filled.DragHandle,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(20.dp),
                )
            }
            if (item.kind == "widget") {
                MenuRow(
                    label = "Resize",
                    textColor = textColor,
                    onClick = onMove,
                ) {
                    Icon(
                        imageVector = Icons.Filled.OpenInFull,
                        contentDescription = null,
                        tint = textColor,
                        modifier = Modifier.size(20.dp),
                    )
                }
                MenuToggleRow(
                    label = "Rounded corners",
                    checked = item.roundedCorners,
                    textColor = textColor,
                    onCheckedChange = { onToggleRoundedCorners() },
                )
            }
            MenuRow(
                label = "Remove",
                textColor = textColor,
                onClick = onRemove,
            ) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(20.dp),
                )
            }
            if (item.kind == "app") {
                Text(
                    text = "Move to folder",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = mutedColor,
                    modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 4.dp),
                )
                for (folder in folders) {
                    MenuRow(
                        label = folder.name,
                        textColor = textColor,
                        onClick = { onMoveToFolder(folder) },
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Folder,
                            contentDescription = null,
                            tint = textColor,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                MenuRow(
                    label = "New folder…",
                    textColor = textColor,
                    onClick = onNewFolder,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = null,
                        tint = textColor,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        // P106 (F33): re-configure an already-placed widget — shown
        // only when its provider declares a configure activity.
        // Not a layout change, so it stays available while locked.
        if (item.kind == "widget" && widgetHasConfigure) {
            MenuRow(
                label = "Settings",
                textColor = textColor,
                onClick = onConfigureWidget,
            ) {
                Icon(
                    imageVector = Icons.Filled.Settings,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        if (item.kind == "app" || item.kind == "shortcut") {
            MenuRow(
                label = "Change icon",
                textColor = textColor,
                onClick = onChangeIcon,
            ) {
                Icon(
                    imageVector = Icons.Filled.Image,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(20.dp),
                )
            }
            if (onRename != null) {
                MenuRow(
                    label = "Rename",
                    textColor = textColor,
                    onClick = onRename,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Edit,
                        contentDescription = null,
                        tint = textColor,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        if (item.kind == "folder") {
            MenuRow(
                label = "Open",
                textColor = textColor,
                onClick = onOpenFolder,
            ) {
                Icon(
                    imageVector = Icons.Filled.Folder,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

/**
 * P101 (D157): the rail tile's long-press menu, in the shared
 * floating shell — the full-bleed FrostedSheet is gone. Same rows as the sheet (Set app / Change icon / Move),
 * same order, same meaning — only the shape changed. The menu
 * opens LEFTWARD of the tile (the strip sits at the screen's
 * right edge), vertically centred on it, styled to the rail's
 * edge. [anchor] is the tile's window-space bounds (null centres
 * the menu, as the shell does without one).
 * P102 (F12): a fourth row, Remove — the tile disappears and the
 * slot returns to its default (the same clear the assignment
 * picker's "Reset to default" uses).
 */
@Composable
fun RailTileMenu(
    app: RailApp,
    anchor: IntRect?,
    hazeState: HazeState,
    isDark: Boolean,
    screenWidth: Dp,
    screenHeight: Dp,
    topInset: Dp,
    bottomInset: Dp = 0.dp,
    onSetApp: () -> Unit,
    onChangeIcon: () -> Unit,
    onMove: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
    // P104 (F17): report the popup's placed rect so the caller can
    // test whether it covers the rail strip.
    onPlacedBounds: ((IntRect) -> Unit)? = null,
) {
    val textColor = if (isDark) Color(0xFFF5F5F5) else Color(0xFF1A1A1A)
    FloatingMenuShell(
        anchor = anchor,
        hazeState = hazeState,
        isDark = isDark,
        screenWidth = screenWidth,
        screenHeight = screenHeight,
        topInset = topInset,
        onDismiss = onDismiss,
        bottomInset = bottomInset,
        openLeftward = true,
        onPlacedBounds = onPlacedBounds,
    ) {
        Text(
            text = app.label,
            color = textColor,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
        )
        MenuRow(
            label = "Set app",
            textColor = textColor,
            onClick = onSetApp,
        ) {
            Icon(
                imageVector = Icons.Filled.Apps,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(20.dp),
            )
        }
        MenuRow(
            label = "Change icon",
            textColor = textColor,
            onClick = onChangeIcon,
        ) {
            Icon(
                imageVector = Icons.Filled.Image,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(20.dp),
            )
        }
        MenuRow(
            label = "Move",
            textColor = textColor,
            onClick = onMove,
        ) {
            Icon(
                imageVector = Icons.Filled.DragHandle,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(20.dp),
            )
        }
        // P102 (F12): Remove — clears the slot (same clear as the
        // picker's "Reset to default"), so the tile disappears and
        // the slot returns to its default.
        MenuRow(
            label = "Remove",
            textColor = textColor,
            onClick = onRemove,
        ) {
            Icon(
                imageVector = Icons.Filled.Delete,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
    }
}

/**
 * P101 (D157): the dock button's long-press menu, in the shared
 * floating shell — the dock never had a popup (long-press opened
 * the assignment picker directly). Rows for an assigned app: its
 * shortcuts / Change app-action (the full assignment picker) /
 * Change icon, then the inline list of likely replacements (the
 * 5 most recently used apps from the existing Recently Used
 * ranking, excluding the assigned app — omitted entirely when
 * usage access is off or nothing ranks, never an empty list,
 * never a permission prompt) + "Choose another app…" (the full
 * picker). Tapping an inline app reassigns directly, the same as
 * a direct picker tap. An UNASSIGNED slot shows only the inline
 * list + "Choose another app…" (there is no app to show shortcuts
 * for); the first TAP on it still opens the picker (D11).
 * [anchor] is the button's window-space bounds (null centres it).
 */
@Composable
fun DockSlotMenu(
    slot: String,
    label: String,
    assignedApp: DrawerApp?,
    assignedTarget: String?,
    drawerApps: List<DrawerApp>,
    anchor: IntRect?,
    hazeState: HazeState,
    isDark: Boolean,
    screenWidth: Dp,
    screenHeight: Dp,
    topInset: Dp,
    bottomInset: Dp = 0.dp,
    onLaunchShortcut: (ShortcutInfo) -> Unit,
    onChangeAction: () -> Unit,
    onChangeIcon: (() -> Unit)? = null,
    onPickInline: (DrawerApp) -> Unit,
    onChooseAnother: () -> Unit,
    onDismiss: () -> Unit,
    // P104 (F17): report the popup's placed rect so the caller can
    // test whether it covers the rail strip.
    onPlacedBounds: ((IntRect) -> Unit)? = null,
    // P106 (F24): open leftward — the CENTRE slot (App drawer)
    // passes true, so its popup clears the rail strip and the
    // rail + bubbles stay visible.
    openLeftward: Boolean = false,
) {
    val context = LocalContext.current
    // P106 (F25): the cache first — the long-press preloaded the
    // entry, so the contents arrive with the shell. A miss loads
    // on IO as before (and stores it, so the next open is instant).
    // The remember key is the slot; the cache key is the app — a
    // slot reassignment re-reads the cache for the new app.
    var shortcuts by remember(slot) {
        mutableStateOf(assignedApp?.let { cachedAppShortcuts(it) })
    }
    LaunchedEffect(slot) {
        if (shortcuts == null && assignedApp != null) {
            val loaded = withContext(Dispatchers.IO) { loadAppShortcuts(context, assignedApp) }
            synchronized(shortcutCacheLock) { shortcutCache[assignedApp.id] = loaded }
            shortcuts = loaded
        } else if (shortcuts == null) {
            shortcuts = emptyList()
        }
    }
    var inline by remember(slot) { mutableStateOf<List<DrawerApp>?>(null) }
    LaunchedEffect(slot) {
        inline = withContext(Dispatchers.IO) {
            querySuggestedApps(context, drawerApps, SuggestionsMode.RECENTLY_USED, false)
                .filter { it.id != assignedApp?.id }
                .take(5)
        }
    }
    val textColor = if (isDark) Color(0xFFF5F5F5) else Color(0xFF1A1A1A)
    val mutedColor = sheetMutedColor(isDark)
    FloatingMenuShell(
        anchor = anchor,
        hazeState = hazeState,
        isDark = isDark,
        screenWidth = screenWidth,
        screenHeight = screenHeight,
        topInset = topInset,
        onDismiss = onDismiss,
        bottomInset = bottomInset,
        onPlacedBounds = onPlacedBounds,
        openLeftward = openLeftward,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
        ) {
            when {
                assignedApp?.icon != null -> Image(
                    bitmap = assignedApp.icon,
                    contentDescription = null,
                    modifier = Modifier.size(40.dp),
                )
                assignedTarget == AssignmentTargets.LOCK -> Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(40.dp),
                )
                assignedTarget == AssignmentTargets.DRAWER -> Icon(
                    imageVector = Icons.Filled.Apps,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(40.dp),
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = assignedApp?.label ?: label,
                color = textColor,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        val rows = shortcuts
        if (rows != null && rows.isNotEmpty()) {
            Text(
                text = "Shortcuts",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = mutedColor,
                modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 4.dp),
            )
            for (row in rows) {
                MenuRow(
                    label = row.label,
                    textColor = textColor,
                    onClick = { onLaunchShortcut(row.info) },
                ) {
                    if (row.icon != null) {
                        Image(
                            bitmap = row.icon,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = null,
                            tint = textColor,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
        if (assignedTarget != null) {
            MenuRow(
                label = "Change app-action",
                textColor = textColor,
                onClick = onChangeAction,
            ) {
                Icon(
                    imageVector = Icons.Filled.Edit,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        if (onChangeIcon != null) {
            MenuRow(
                label = "Change icon",
                textColor = textColor,
                onClick = onChangeIcon,
            ) {
                Icon(
                    imageVector = Icons.Filled.Image,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        val inlineApps = inline
        if (inlineApps != null && inlineApps.isNotEmpty()) {
            Text(
                text = "Recently used",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = mutedColor,
                modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 4.dp),
            )
            for (inlineApp in inlineApps) {
                MenuRow(
                    label = inlineApp.label,
                    textColor = textColor,
                    onClick = { onPickInline(inlineApp) },
                ) {
                    if (inlineApp.icon != null) {
                        Image(
                            bitmap = inlineApp.icon,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = null,
                            tint = textColor,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
        MenuRow(
            label = "Choose another app…",
            textColor = textColor,
            onClick = onChooseAnother,
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
    }
}
