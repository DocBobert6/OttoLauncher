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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.HideSource
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var shortcuts by remember(app) { mutableStateOf<List<AppShortcutRow>?>(null) }
    LaunchedEffect(app) {
        shortcuts = withContext(Dispatchers.IO) { loadAppShortcuts(context, app) }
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
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    var menuSize by remember { mutableStateOf(IntSize.Zero) }
    val placement = remember(anchor, menuSize, screenWidth, screenHeight, topInset, bottomInset) {
        placeFloatingMenu(anchor, menuSize, density, screenWidth, screenHeight, topInset, bottomInset)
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
                .verticalScroll(rememberScrollState())
                .clip(RoundedCornerShape(12.dp))
                .frostStrong(hazeState, fill)
                .border(1.5.dp, border, RoundedCornerShape(12.dp))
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
 */
fun placeFloatingMenu(
    anchor: IntRect?,
    menuSize: IntSize,
    density: Density,
    screenWidth: Dp,
    screenHeight: Dp,
    topInset: Dp,
    bottomInset: Dp = 0.dp,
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

/** One tappable row in the drawer menu: a 20dp leading mark + label. */
@Composable
private fun MenuRow(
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
