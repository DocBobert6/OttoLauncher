package com.otto.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.provider.AlarmClock
import android.provider.Settings
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.AccessTime
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.graphics.drawable.toBitmap

/**
 * Rail app resolution (D3). Each rail tile shows the REAL app icon resolved
 * via PackageManager and launches the app on tap. If a tile cannot be
 * resolved, the tile falls back to a sensible glyph (recorded in the P1
 * report) instead of blocking the build.
 *
 * Resolution needs the <queries> entries in AndroidManifest.xml — without
 * them Android 11+ package visibility hides every app and every tile falls
 * back to its glyph.
 *
 * P3: [slot] is the tile's assignment slot ("rail0".."rail4", top to
 * bottom); [target] is the stored assignment for that slot, or null
 * when the tile keeps its D3 default; [iconBitmap] is the picked app's
 * icon (decoded at load time, like the drawer grid) when the tile is
 * assigned to an app.
 */
data class RailApp(
    val label: String,
    val icon: Drawable?,
    val launchIntent: Intent?,
    val fallbackIcon: ImageVector,
    val slot: String = "",
    val target: String? = null,
    val iconBitmap: ImageBitmap? = null,
)

/** The five rail tiles, top to bottom (D3): Mail, Phone, Music, Settings, Clock.
 *
 * P4 (D28/D31): when [resolver] is given, each tile's icon is resolved
 * through the shared resolver for the RAIL surface (per-app override >
 * per-surface pack > default pack > system icon) — the pack icon when
 * one is selected, the system drawable otherwise. The system drawable
 * stays in [RailApp.icon] as the fallback; the resolved bitmap lands in
 * iconBitmap, which RailTile prefers. */
fun resolveRailApps(context: Context, resolver: IconPackResolver? = null): List<RailApp> {
    val pm = context.packageManager
    return listOf(
        resolve(
            pm,
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_EMAIL),
            "Mail",
            Icons.Outlined.MailOutline,
            resolver,
        ),
        resolve(pm, Intent(Intent.ACTION_DIAL), "Phone", Icons.Filled.Call, resolver),
        resolve(
            pm,
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MUSIC),
            "Music",
            Icons.Filled.MusicNote,
            resolver,
        ),
        resolve(pm, Intent(Settings.ACTION_SETTINGS), "Settings", Icons.Filled.Settings, resolver),
        resolveClock(pm, resolver),
    ).mapIndexed { index, app ->
        // P4.3 (D3): the fourth tile (Settings) is the SYSTEM
        // Settings app — its launch intent above opens it, and no
        // tile opens Otto Settings any more. (P4.1 wired this tile to
        // Otto Settings; the batch checklist reversed it — Otto
        // Settings is reached from the long-press home menu only.)
        app.copy(slot = AssignmentSlots.rail(index))
    }
}

/**
 * P3.2 (D36): the rail holds at most 15 apps — the five D3 defaults
 * plus up to ten added with the ▼ picker. The added apps live in the
 * Rust assignment store as rail5..rail14 (see lib.rs ASSIGNMENT_SLOTS);
 * the first five slots are the defaults below, the rest have no
 * built-in default — an added tile exists only while its slot holds
 * an assignment.
 */
const val MAX_RAIL_APPS = 15

/** First slot index for apps added with the ▼ picker (D15/D36). */
const val FIRST_ADDED_RAIL_SLOT = 5

/**
 * P3: apply the stored assignments to the rail's default tiles. A slot
 * with no assignment keeps its D3 default; a slot assigned to an app
 * shows that app (label, icon, launch intent from the drawer list);
 * a slot assigned to the Lock screen action shows the lock tile. An
 * assignment naming an app that is no longer installed falls back to
 * the default tile for that slot rather than showing a dead tile.
 *
 * P3.2: assignments in rail5..rail14 append EXTRA tiles after the five
 * defaults, in slot order — these are the apps the user added with the
 * ▼ picker. An added tile whose app is gone (or whose target is not an
 * app or the Lock action) is skipped, never shown dead. Clearing an
 * added tile's slot (the picker's "Reset to default") removes the tile.
 *
 * P4 (D31): [railIcons] carries the RAIL-surface icons for the assigned
 * apps (resolved by HomeScreen through the shared resolver — per-app
 * override > per-surface pack > default pack > system icon). An assigned
 * tile shows its RAIL-surface icon when the map holds one; until the
 * resolution lands (or when it returns null — no system icon at all)
 * it falls back to the drawer's icon, so a tile is never blank.
 */
fun applyRailAssignments(
    defaults: List<RailApp>,
    assignments: Map<String, String>,
    appById: Map<String, DrawerApp>,
    railIcons: Map<String, ImageBitmap?> = emptyMap(),
    // P115 (D164): the web-shortcut records, by record id — a rail
    // tile whose target is "shortcut:<recordId>" builds from the
    // record (label, cached/live icon, no launchIntent — tap
    // dispatches on the target form, not the intent).
    shortcuts: Map<String, WebShortcutRecord> = emptyMap(),
): List<RailApp> {
    val base = defaults.mapIndexed { index, tile ->
        val slot = AssignmentSlots.rail(index)
        val target = assignments[slot]
        if (target == null) {
            // P5 (D56): a per-slot icon pick on an unassigned default
            // tile — the tile keeps its default app, but shows the
            // slot's icon (resolved by HomeScreen into railIcons).
            val slotIcon = railIcons[slot]
            return@mapIndexed if (slotIcon != null) tile.copy(iconBitmap = slotIcon) else tile
        }
        when {
            target == AssignmentTargets.LOCK -> tile.copy(
                label = "Lock screen",
                icon = null,
                iconBitmap = null,
                launchIntent = null,
                fallbackIcon = Icons.Filled.Lock,
                target = target,
            )
            AssignmentTargets.isApp(target) -> {
                val app = AssignmentTargets.appId(target)?.let { appById[it] }
                    ?: return@mapIndexed tile
                tile.copy(
                    label = app.label,
                    icon = null,
                    iconBitmap = railIcons[AssignmentSlots.rail(index)] ?: app.icon,
                    launchIntent = app.launchIntent,
                    target = target,
                )
            }
            AssignmentTargets.isShortcut(target) -> {
                val record = AssignmentTargets.shortcutId(target)?.let { shortcuts[it] }
                    ?: return@mapIndexed tile
                tile.copy(
                    label = record.label,
                    icon = null,
                    iconBitmap = railIcons[AssignmentSlots.rail(index)]
                        ?: loadShortcutIconBitmap(record.iconPath),
                    launchIntent = null,
                    fallbackIcon = Icons.Filled.Apps,
                    target = target,
                )
            }
            // Unknown target kind (e.g. action:drawer on a rail tile) —
            // keep the default tile rather than showing something
            // unlaunchable.
            else -> tile
        }
    }
    val added = (FIRST_ADDED_RAIL_SLOT until MAX_RAIL_APPS).mapNotNull { index ->
        val slot = AssignmentSlots.rail(index)
        val target = assignments[slot] ?: return@mapNotNull null
        when {
            target == AssignmentTargets.LOCK -> RailApp(
                label = "Lock screen",
                icon = null,
                launchIntent = null,
                fallbackIcon = Icons.Filled.Lock,
                slot = slot,
                target = target,
            )
            AssignmentTargets.isApp(target) -> {
                val app = AssignmentTargets.appId(target)?.let { appById[it] }
                    ?: return@mapNotNull null
                RailApp(
                    label = app.label,
                    icon = null,
                    iconBitmap = railIcons[slot] ?: app.icon,
                    launchIntent = app.launchIntent,
                    // An added tile shows its app's icon; the fallback
                    // only matters if the icon failed to decode.
                    fallbackIcon = Icons.Filled.Apps,
                    slot = slot,
                    target = target,
                )
            }
            AssignmentTargets.isShortcut(target) -> {
                val record = AssignmentTargets.shortcutId(target)?.let { shortcuts[it] }
                    ?: return@mapNotNull null
                RailApp(
                    label = record.label,
                    icon = null,
                    iconBitmap = railIcons[slot] ?: loadShortcutIconBitmap(record.iconPath),
                    launchIntent = null,
                    fallbackIcon = Icons.Filled.Apps,
                    slot = slot,
                    target = target,
                )
            }
            else -> null
        }
    }
    // P5.3 (item 13): dedupe on load — a stored duplicate (the P5.2
    // "Gmail" crash: the same app in two slots, because the add
    // picker did not exclude default tiles' apps) can never reach
    // the list, so the app always starts. The first occurrence wins;
    // non-app tiles (Lock) are never deduped. The store itself is
    // healed by HomeScreen (the later duplicate slot is cleared).
    val seen = mutableSetOf<String>()
    return (base + added).filter { tile ->
        val id = railAppIdentity(tile) ?: return@filter true
        seen.add(id)
    }
}

/**
 * P5.3 (item 12): the assignment-target form ("app:package/class")
 * of the app a rail tile launches — its stored target when assigned,
 * else its resolved launch intent (default tiles have no stored
 * target). Null for non-app tiles (Lock, unlaunchable). Used to
 * exclude apps already on the rail from both pickers, so the same
 * app can never be added twice.
 */
fun railAppTarget(app: RailApp): String? {
    if (app.target != null && AssignmentTargets.isApp(app.target)) return app.target
    return app.launchIntent?.component?.let {
        AssignmentTargets.app("${it.packageName}/${it.className}")
    }
}

/**
 * P5.3 (item 13): the stable app identity of a rail tile — the
 * "package/class" of the app it launches, whether assigned or
 * default. Null for non-app tiles — those are never deduped.
 */
fun railAppIdentity(app: RailApp): String? =
    railAppTarget(app)?.let { AssignmentTargets.appId(it) }

private fun resolve(
    pm: PackageManager,
    query: Intent,
    label: String,
    fallbackIcon: ImageVector,
    resolver: IconPackResolver? = null,
): RailApp {
    val info = runCatching { pm.queryIntentActivities(query, 0) }
        .getOrNull()?.firstOrNull()
        ?: return RailApp(label, null, null, fallbackIcon)
    val component = ComponentName(info.activityInfo.packageName, info.activityInfo.name)
    val launch = Intent(query).apply {
        this.component = component
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val name = runCatching { info.loadLabel(pm).toString() }.getOrNull() ?: label
    val icon = runCatching { info.loadIcon(pm) }.getOrNull()
    // P4 (D31): the tile's icon through the shared resolver for the
    // RAIL surface; the system drawable stays as the fallback.
    val iconBitmap = resolver?.resolveIcon(component, icon, IconSurface.RAIL)
    return RailApp(name, icon, launch, fallbackIcon, iconBitmap = iconBitmap)
}

private fun resolveClock(pm: PackageManager, resolver: IconPackResolver? = null): RailApp {
    val alarms = resolve(
        pm,
        Intent(AlarmClock.ACTION_SHOW_ALARMS),
        "Clock",
        Icons.Outlined.AccessTime,
        resolver,
    )
    if (alarms.launchIntent != null) return alarms
    // Fallback: the Google Clock package by name (Pixel default).
    val desk = runCatching { pm.getLaunchIntentForPackage("com.google.android.deskclock") }
        .getOrNull()
        ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        ?: return RailApp("Clock", null, null, Icons.Outlined.AccessTime)
    val icon = runCatching { pm.getApplicationIcon("com.google.android.deskclock") }.getOrNull()
    // P4 (D31): the fallback clock's icon through the resolver too —
    // its component comes from the launch intent.
    val iconBitmap = desk.component?.let { resolver?.resolveIcon(it, icon, IconSurface.RAIL) }
    return RailApp("Clock", icon, desk, Icons.Outlined.AccessTime, iconBitmap = iconBitmap)
}

/** App icon / wallpaper drawable -> bitmap, scaled down proportionally to [maxSize]. */
fun Drawable.toImageBitmap(maxSize: Int = 512): ImageBitmap {
    // P1.1 fix 2: WallpaperManager's drawable can wrap a HARDWARE bitmap,
    // which cannot be drawn onto the software canvas toBitmap() uses — the
    // draw throws, runCatching swallows it, and the wallpaper silently
    // falls back to the dark fill (P1 on Robert's Pixel 10a). Copy a
    // hardware bitmap to a software bitmap first (copy() does the readback).
    val hardware = (this as? android.graphics.drawable.BitmapDrawable)?.bitmap
    if (hardware != null && hardware.config == android.graphics.Bitmap.Config.HARDWARE) {
        val soft = hardware.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
            ?: return fallbackBitmap(maxSize)
        val scale = minOf(1f, maxSize.toFloat() / maxOf(soft.width, soft.height))
        val w = (soft.width * scale).toInt().coerceAtLeast(1)
        val h = (soft.height * scale).toInt().coerceAtLeast(1)
        return android.graphics.Bitmap.createScaledBitmap(soft, w, h, true).asImageBitmap()
    }
    val rawW = if (intrinsicWidth > 0) intrinsicWidth else 192
    val rawH = if (intrinsicHeight > 0) intrinsicHeight else 192
    // Adaptive icons report no intrinsic size; wallpapers report screen size.
    val scale = minOf(1f, maxSize.toFloat() / maxOf(rawW, rawH))
    val w = (rawW * scale).toInt().coerceAtLeast(1)
    val h = (rawH * scale).toInt().coerceAtLeast(1)
    return toBitmap(w, h).asImageBitmap()
}

/** Last-resort bitmap for a drawable whose hardware copy failed. */
private fun Drawable.fallbackBitmap(maxSize: Int): ImageBitmap {
    val rawW = if (intrinsicWidth > 0) intrinsicWidth else 192
    val rawH = if (intrinsicHeight > 0) intrinsicHeight else 192
    val scale = minOf(1f, maxSize.toFloat() / maxOf(rawW, rawH))
    val w = (rawW * scale).toInt().coerceAtLeast(1)
    val h = (rawH * scale).toInt().coerceAtLeast(1)
    return toBitmap(w, h).asImageBitmap()
}

/**
 * One launchable app for the drawer (P2, PLAN.md §6): every MAIN+LAUNCHER
 * activity PackageManager reports, with its REAL icon and launch intent.
 * [id] is the opaque "package/class" key the Rust core (AppEntry) uses to
 * map a sorted or ranked entry back to this record. The icon bitmap is
 * converted at load time (IO thread) so scrolling the grid never decodes.
 * The list comes back in PackageManager order — Rust (ottoSortApps) owns
 * the alphabetical sort, so Kotlin must NOT sort it.
 */
data class DrawerApp(
    val id: String,
    val label: String,
    val icon: ImageBitmap?,
    val launchIntent: Intent?,
)

/** All launchable apps, in PackageManager order (Rust sorts them).
 *
 * P4 (D28/D31): when [resolver] is given, each icon is resolved
 * through the shared resolver for the DRAWER surface (per-app override
 * > per-surface pack > default pack > system icon) — the pack icon when
 * one is selected, the system icon otherwise. Without a resolver the
 * icon is the system icon, as before.
 *
 * P5.22 (D145): when [labelStore] is given, a renamed app shows its
 * custom label instead of the system label — the override is applied
 * here, at resolution, so the renamed label shows everywhere the
 * drawer list is read (canvas, drawer, rail, dock, folders,
 * suggestions) and sorts by the new name. */
fun resolveDrawerApps(
    context: Context,
    resolver: IconPackResolver? = null,
    labelStore: LabelOverrideStore? = null,
    // P106 (F23): which pack slot the icons resolve from — the
    // drawer list resolves DRAWER (default, as before) and the
    // canvas list resolves CANVAS, so the canvas shows the
    // canvas pack instead of the drawer pack.
    surface: IconSurface = IconSurface.DRAWER,
): List<DrawerApp> {
    val pm = context.packageManager
    val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val infos = runCatching { pm.queryIntentActivities(query, 0) }.getOrNull()
        ?: return emptyList()
    // Dedupe by component: the same activity can be reported twice.
    val seen = HashSet<String>()
    val out = ArrayList<DrawerApp>()
    for (info in infos) {
        val pkg = info.activityInfo.packageName
        val cls = info.activityInfo.name
        val id = "$pkg/$cls"
        if (!seen.add(id)) continue
        val systemLabel = runCatching { info.loadLabel(pm).toString() }.getOrNull()
            ?: continue
        // D145: the user's rename wins over the system label.
        val label = labelStore?.get(id) ?: systemLabel
        val icon = if (resolver != null) {
            val systemIcon = runCatching { info.loadIcon(pm) }.getOrNull()
            resolver.resolveIcon(ComponentName(pkg, cls), systemIcon, surface, 192)
        } else {
            runCatching { info.loadIcon(pm)?.toImageBitmap(192) }.getOrNull()
        }
        // Launch this exact activity (not just its package — a package can
        // have several launcher activities). Same pattern as RailApp.
        val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).apply {
            component = ComponentName(pkg, cls)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        out.add(DrawerApp(id, label, icon, launch))
    }
    return out
}
