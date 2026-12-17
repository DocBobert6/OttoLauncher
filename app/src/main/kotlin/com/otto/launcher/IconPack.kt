package com.otto.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.drawable.Drawable
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import com.otto.core.ottoIconOverrideAll
import com.otto.core.ottoIconOverrideClear
import com.otto.core.ottoIconOverrideGet
import com.otto.core.ottoIconOverrideSet
import com.otto.core.ottoSlotIconAll
import com.otto.core.ottoSlotIconClear
import com.otto.core.ottoSlotIconGet
import com.otto.core.ottoSlotIconSet
import org.xmlpull.v1.XmlPullParser
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

/**
 * P4 — the icon-pack engine (D28, D31, PLAN.md §9).
 *
 * One shared resolver for every icon surface — the drawer grid, the rail
 * tiles and the dock buttons in icon mode (and the home-canvas icons in
 * P5, which will use the same call). The engine is the riskiest piece of
 * the icon-pack work, so it lands first and is testable without UI: no
 * Settings rows and no pickers in P4 — the resolver READS the per-app
 * override and per-surface stores, and P4.2's UI is what writes them.
 * Until then the defaults hold (no override, every surface on "Use
 * default pack", no default pack chosen), so every icon resolves exactly
 * as it did in P3.4: the system icon.
 *
 * FORMAT (D28): the standard appfilter.xml mapping Nova and Lawnchair
 * read. A pack advertises itself with the ADW themes action
 * ("org.adw.launcher.THEMES" — the manifest's <queries> entry covers
 * it, or Android 11+ package visibility hides every pack) and carries
 * an appfilter.xml resource mapping components to drawables:
 *   <item component="ComponentInfo{pkg/cls}" drawable="ic_name" />
 * (a bare "pkg/cls" key works too, and a bare package key covers every
 * activity of that package). Apps the pack does not cover fall back to
 * background/mask/overlay: <iconback img1="..." .../> drawn first, the
 * system icon scaled by <scale factor="..."/> (default 1.0) centred on
 * top, <iconmask img1="..."/> cutting it to shape (DST_IN), then
 * <iconupon img1="..." .../> on top.
 *
 * PRECEDENCE (D31) for any icon shown, in order:
 *   0. per-slot override (SlotIconStore — D56, P5, written by the
 *      rail/dock Change icon): a rail or dock button's icon, set
 *      independently of the drawer/home icon. Applies only when the
 *      caller passes the slot's override value.
 *   1. per-app override (IconOverrideStore — D30, written by P4.2):
 *      "pack:<packPackage>/<drawableName>" — an icon from any pack,
 *      not just the selected one — or "photo:<absolutePath>" — a
 *      cropped square photo stored by P4.2. A malformed override or a
 *      missing drawable/photo falls through to the pack chain, never
 *      to a blank icon.
 *   2. per-surface pack (iconPackDock / iconPackDrawer / iconPackRail
 *      in the Rust assignment store — written by P4.2's Settings
 *      pickers): the pack chosen for that surface. The canvas
 *      (CANVAS) reads the drawer pack slot — D31 groups "App drawer
 *      & home screen" as one surface.
 *   3. default pack (iconPackDefault in the same store).
 *   4. the system icon — the chain ALWAYS ends here, never blank.
 * A per-surface slot holding the "system" sentinel (ICON_PACK_SYSTEM)
 * means that surface uses system icons even when a default pack is
 * set; an absent slot means "Use default pack".
 *
 * SEAM for P4.2: after writing a pack selection or an override, call
 * [IconPackResolver.refreshPacks] (clears the parsed-pack and
 * selection caches) and re-run the drawer load in HomeScreen — the
 * load is a LaunchedEffect(Unit) in P4, so P4.2 must add a reload
 * trigger keyed on the pack selection.
 */

/** The three surfaces an icon can be resolved for (D31). */
enum class IconSurface { DOCK, DRAWER, RAIL, CANVAS }

/** Sentinel value for a per-surface icon-pack slot: that surface uses system icons. */
const val ICON_PACK_SYSTEM = "system"

/** One installed icon pack, as discovery reports it. */
data class IconPackInfo(val packageName: String, val label: String)

/** "package/class" -> a launcher ComponentName, or null when malformed. */
fun componentForAppId(id: String): ComponentName? {
    val slash = id.indexOf('/')
    if (slash <= 0) return null
    return ComponentName(id.substring(0, slash), id.substring(slash + 1))
}

/**
 * One parsed icon pack (D28): the component->drawable map from its
 * appfilter.xml plus the background/mask/overlay fallback pieces.
 * Parsing is lazy and cached by the resolver — a pack is only read
 * when a surface actually selects it.
 */
class IconPack(
    val packageName: String,
    private val resources: Resources,
    private val componentIcons: Map<String, String>,
    private val iconBacks: List<String>,
    private val iconMask: String?,
    private val iconUpons: List<String>,
    private val scale: Float,
) {
    /** The pack's icon for [component], or null when the pack does not cover it. */
    fun drawableFor(component: ComponentName): Drawable? {
        val name = componentIcons["${component.packageName}/${component.className}"]
            ?: componentIcons[component.packageName]
            ?: return null
        return drawableNamed(name)
    }

    /** A drawable from this pack by resource name, or null when it has none. */
    fun drawableNamed(name: String): Drawable? {
        val id = resources.getIdentifier(name, "drawable", packageName)
        if (id == 0) return null
        return runCatching { resources.getDrawable(id, null) }.getOrNull()
    }

    /**
     * The distinct drawable names this pack maps components to — the
     * pack's icon set (D30). The per-app pick list (P4.2) shows these:
     * every icon the pack actually defines, searchable by name.
     * Sorted, so the pick list order is stable across runs.
     */
    fun iconNames(): List<String> = componentIcons.values.distinct().sorted()

    /**
     * The fallback composite for an app this pack does not cover (D28):
     * iconback(s) fill the canvas, the system icon scaled by the pack's
     * factor sits centred on top (cut to shape by the iconmask, when
     * the pack has one), then iconupon(s) on top. Never blank — with no
     * back, mask or upon at all this is just the system icon, scaled.
     */
    fun composite(systemIcon: Bitmap, size: Int): ImageBitmap {
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        // 1. iconback(s), in order — each fills the canvas.
        for (back in iconBacks) {
            drawableNamed(back)?.let { d ->
                runCatching { d.toBitmap(size, size) }.getOrNull()
                    ?.let { canvas.drawBitmap(it, 0f, 0f, paint) }
            }
        }
        // 2. the system icon, scaled by the pack's factor, centred.
        val scaled = (size * scale).toInt().coerceIn(1, size)
        val scaledIcon = Bitmap.createScaledBitmap(systemIcon, scaled, scaled, true)
        val left = (size - scaled) / 2f
        val top = (size - scaled) / 2f
        if (iconMask != null) {
            // Mask path: draw the icon into a layer, cut it with the
            // mask (DST_IN keeps only the mask's opaque region), then
            // draw the layer onto the canvas.
            val layer = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val layerCanvas = Canvas(layer)
            layerCanvas.drawBitmap(scaledIcon, left, top, paint)
            drawableNamed(iconMask)?.let { maskDrawable ->
                runCatching { maskDrawable.toBitmap(size, size) }.getOrNull()
                    ?.let { maskBmp ->
                        val maskPaint = Paint().apply {
                            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                        }
                        layerCanvas.drawBitmap(maskBmp, 0f, 0f, maskPaint)
                    }
            }
            canvas.drawBitmap(layer, 0f, 0f, paint)
        } else {
            canvas.drawBitmap(scaledIcon, left, top, paint)
        }
        // 3. iconupon(s) on top, in order.
        for (upon in iconUpons) {
            drawableNamed(upon)?.let { d ->
                runCatching { d.toBitmap(size, size) }.getOrNull()
                    ?.let { canvas.drawBitmap(it, 0f, 0f, paint) }
            }
        }
        return out.asImageBitmap()
    }
}

/** The pack selection snapshot the resolver reads: default + one per surface. */
private data class PackSelection(
    val default: String?,
    val dock: String?,
    val drawer: String?,
    // P105 (D162): the canvas has its own slot now.
    val canvas: String?,
    val rail: String?,
)

/**
 * The shared icon resolver (D28/D31). One instance lives in HomeScreen
 * and is passed to the drawer load, the rail defaults and the rail/dock
 * per-surface effects — every icon on every surface goes through
 * [resolveIcon] or [resolveIconBitmap] with its surface, so the D31
 * precedence is applied in exactly one place.
 */
class IconPackResolver(
    context: Context,
    private val assignmentStore: AssignmentStore,
    private val overrideStore: IconOverrideStore,
) {
    private val pm: PackageManager = context.packageManager
    private val packs = mutableMapOf<String, IconPack?>()
    private var selection: PackSelection? = null
    // P5.28 (D152): the default icon shape — set from the setting
    // by HomeScreen on every composition. P5.29: resolveIconBitmap
    // masks the FINAL resolved bitmap with it (pack icons and the
    // pack composite included); explicit overrides return unshaped.
    var iconShape: IconShape = IconShape.OTTO

    /** Every installed icon pack (ADW themes action), in PackageManager order. */
    fun discoverPacks(): List<IconPackInfo> {
        val infos = runCatching {
            pm.queryIntentActivities(Intent("org.adw.launcher.THEMES"), 0)
        }.getOrNull() ?: return emptyList()
        return infos.mapNotNull { info ->
            val pkg = info.activityInfo.packageName
            val label = runCatching { info.loadLabel(pm).toString() }.getOrNull() ?: pkg
            IconPackInfo(pkg, label)
        }
    }

    /**
     * The icon for [component] on [surface] (D31 precedence — see the
     * file KDoc). Returns null only when the system icon itself could
     * not be loaded AND no override supplied one — the caller then
     * falls back to its glyph, never to a blank tile.
     * [slotOverride] is the per-slot pick for the button showing this
     * icon (D56) — checked before the per-app override.
     */
    fun resolveIcon(
        component: ComponentName,
        systemIcon: Drawable?,
        surface: IconSurface,
        size: Int = 192,
        slotOverride: String? = null,
    ): ImageBitmap? {
        val bitmap = systemIcon?.let {
            runCatching { it.toImageBitmap(size) }.getOrNull()
        }
        return resolveIconBitmap(component, bitmap, surface, size, slotOverride)
    }

    /**
     * Same as [resolveIcon] but taking the system icon already decoded
     * (the rail/dock per-surface effects reuse the drawer-resolved
     * bitmap instead of decoding the drawable a second time).
     */
    fun resolveIconBitmap(
        component: ComponentName,
        systemIcon: ImageBitmap?,
        surface: IconSurface,
        size: Int = 192,
        slotOverride: String? = null,
    ): ImageBitmap? {
        // 0. per-slot override (D56) — this button's own icon.
        slotOverride?.let { value ->
            applyOverride(value, size)?.let { return it }
        }
        // 1. per-app override (D30) — from any pack, or a photo.
        overrideStore.get(component)?.let { value ->
            applyOverride(value, size)?.let { return it }
        }
        // 2. per-surface pack, then 3. default pack, then 4. the
        // system icon — the chain always ends here, never blank.
        // P5.29 (D152 fix): the default icon shape masks the FINAL
        // resolved bitmap, whatever its source. P5.28 only shaped
        // the system-icon fallback, so with a pack set (Robert's
        // device) no icon ever reached the mask and the setting
        // changed nothing on any surface. Pack icons and the pack
        // composite are shaped too; explicit per-slot / per-app
        // overrides (steps 0-1 above) still return unshaped —
        // the user's explicit pick wins as-is. Otto (Default)
        // is no reshaping.
        val base: ImageBitmap? = run {
            val pack = packForSurface(surface)
            if (pack != null) {
                pack.drawableFor(component)?.let { d ->
                    runCatching { d.toImageBitmap(size) }.getOrNull()?.let { return@run it }
                }
                // The pack does not cover this app: back/mask/upon
                // over the system icon (D28 fallback).
                systemIcon?.let { return@run pack.composite(it.asAndroidBitmap(), size) }
            }
            systemIcon
        }
        return if (iconShape == IconShape.OTTO) base
        else base?.let { applyIconShape(it, iconShape) }
    }

    /**
     * P115 (D164): the icon for a web-shortcut tile, keyed
     * "shortcut:<recordId>". The custom override (step 1 of the
     * app precedence, applied here) wins at render over Chrome's
     * cached icon, unshaped like any explicit pick; otherwise the
     * cached icon is returned (shaped like the pack/system chain).
     * A shortcut has no ComponentName and no pack mapping, so the
     * pack chain does not apply — the fallback is Chrome's icon.
     */
    fun resolveShortcutIcon(
        key: String,
        fallback: ImageBitmap?,
        size: Int = 192,
        slotOverride: String? = null,
    ): ImageBitmap? {
        // 0. per-slot override (D56) — this button's own icon.
        slotOverride?.let { value ->
            applyOverride(value, size)?.let { return it }
        }
        // 1. per-shortcut override — the user's explicit pick.
        overrideStore.getByKey(key)?.let { value ->
            applyOverride(value, size)?.let { return it }
        }
        // Otherwise Chrome's cached icon (shaped like the base chain).
        val base = fallback ?: return null
        return if (iconShape == IconShape.OTTO) base
        else base.let { applyIconShape(it, iconShape) }
    }

    /**
     * Forget the parsed packs and the pack selection (P4.2 calls this
     * after writing a pack selection or an override, before re-running
     * the drawer load — see the file KDoc seam note).
     */
    fun refreshPacks() {
        packs.clear()
        selection = null
    }

    /**
     * The icon names of one pack, for the per-app pick list (D30,
     * P4.2): the distinct drawables the pack maps components to.
     * Empty when the pack has no readable appfilter.
     */
    fun packIconNames(packageName: String): List<String> =
        loadPack(packageName)?.iconNames() ?: emptyList()

    /** One drawable from one pack by name, or null when it has none. */
    fun packDrawable(packageName: String, drawableName: String): Drawable? =
        loadPack(packageName)?.drawableNamed(drawableName)

    /** The pack for [surface]: its own slot, else the default pack, else none. */
    private fun packForSurface(surface: IconSurface): IconPack? {
        val sel = selection()
        val pkg = when (surface) {
            IconSurface.DOCK -> sel.dock ?: sel.default
            IconSurface.DRAWER -> sel.drawer ?: sel.default
            IconSurface.RAIL -> sel.rail ?: sel.default
            // P105 (D162): the canvas is its own surface now — it
            // reads the canvas slot, not the drawer slot.
            IconSurface.CANVAS -> sel.canvas ?: sel.default
        }
        if (pkg == null || pkg == ICON_PACK_SYSTEM) return null
        return loadPack(pkg)
    }

    /** The current pack selection, read once and cached until [refreshPacks]. */
    private fun selection(): PackSelection {
        selection?.let { return it }
        val all = assignmentStore.all()
        val sel = PackSelection(
            default = all[AssignmentSlots.ICON_PACK_DEFAULT],
            dock = all[AssignmentSlots.ICON_PACK_DOCK],
            drawer = all[AssignmentSlots.ICON_PACK_DRAWER],
            canvas = all[AssignmentSlots.ICON_PACK_CANVAS],
            rail = all[AssignmentSlots.ICON_PACK_RAIL],
        )
        selection = sel
        return sel
    }

    /** A pack by package name, parsed once and cached (null = no readable appfilter). */
    private fun loadPack(packageName: String): IconPack? {
        if (packs.containsKey(packageName)) return packs[packageName]
        val resources = runCatching { pm.getResourcesForApplication(packageName) }.getOrNull()
        val parsed = if (resources != null) parseAppFilter(resources, packageName) else null
        if (parsed == null) {
            Log.w("Otto", "Icon pack $packageName has no readable appfilter.xml — falling back to system icons")
        }
        packs[packageName] = parsed
        return parsed
    }

    /**
     * P5.10 (item 8): the slot override alone — for an unassigned
     * TALK/CENTRE dock slot (or any slot with an override but no
     * app). The override applies exactly as it does on an assigned
     * app (pack: or photo:), with no pack lookup and no system
     * fallback — null means the slot has no override icon.
     */
    fun resolveSlotOverride(override: String, size: Int = 192): ImageBitmap? =
        applyOverride(override, size)

    /** One override value -> a bitmap, or null when it cannot be applied (fall through). */
    private fun applyOverride(value: String, size: Int): ImageBitmap? {
        return when {
            value.startsWith("pack:") -> {
                // "pack:<packPackage>/<drawableName>" — an icon from any
                // pack, not just the selected one.
                val rest = value.removePrefix("pack:")
                val slash = rest.indexOf('/')
                if (slash <= 0) return null
                val pack = loadPack(rest.substring(0, slash)) ?: return null
                val drawable = pack.drawableNamed(rest.substring(slash + 1)) ?: return null
                runCatching { drawable.toImageBitmap(size) }.getOrNull()
            }
            value.startsWith("photo:") -> {
                // "photo:<absolutePath>" — a cropped square photo stored
                // by P4.2, fitted inside size×size.
                val path = value.removePrefix("photo:")
                decodeSampledFile(path, size)?.asImageBitmap()
            }
            else -> null
        }
    }
}

/** Parse a pack's appfilter.xml (D28) into an [IconPack], or null when it has none. */
private fun parseAppFilter(resources: Resources, packageName: String): IconPack? {
    val xmlId = resources.getIdentifier("appfilter", "xml", packageName)
    if (xmlId == 0) return null
    val parser = runCatching { resources.getXml(xmlId) }.getOrNull() ?: return null
    val components = mutableMapOf<String, String>()
    val backs = mutableListOf<String>()
    var mask: String? = null
    val upons = mutableListOf<String>()
    var scale = 1.0f
    try {
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "item" -> {
                        val component = parser.getAttributeValue(null, "component")
                        val drawable = parser.getAttributeValue(null, "drawable")
                        if (component != null && drawable != null) {
                            components[normalizeComponent(component)] = drawable
                        }
                    }
                    "iconback" -> {
                        var i = 0
                        while (true) {
                            val img = parser.getAttributeValue(null, "img$i") ?: break
                            backs.add(img)
                            i++
                        }
                    }
                    "iconmask" -> {
                        parser.getAttributeValue(null, "img1")?.let { mask = it }
                    }
                    "iconupon" -> {
                        var i = 0
                        while (true) {
                            val img = parser.getAttributeValue(null, "img$i") ?: break
                            upons.add(img)
                            i++
                        }
                    }
                    "scale" -> {
                        parser.getAttributeValue(null, "factor")?.toFloatOrNull()
                            ?.let { scale = it }
                    }
                }
            }
            event = parser.next()
        }
    } catch (e: Exception) {
        Log.w("Otto", "Icon pack $packageName appfilter unreadable: $e")
        return null
    } finally {
        runCatching { parser.close() }
    }
    return IconPack(packageName, resources, components, backs, mask, upons, scale)
}

/** "ComponentInfo{pkg/cls}" -> "pkg/cls"; a bare "pkg/cls" (or "pkg") passes through. */
private fun normalizeComponent(raw: String): String {
    val trimmed = raw.trim()
    return if (trimmed.startsWith("ComponentInfo{") && trimmed.endsWith("}")) {
        trimmed.removePrefix("ComponentInfo{").removeSuffix("}")
    } else {
        trimmed
    }
}

/** Decode a photo file down to a bitmap fitting inside [size]×[size], centred. */
private fun decodeSampledFile(path: String, size: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    if (longest <= 0) return null
    var sample = 1
    while (longest / sample > size) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    val decoded = BitmapFactory.decodeFile(path, opts) ?: return null
    // Fit inside size×size, centred on a transparent canvas (the photo
    // is cropped square by P4.2, so this is normally a straight scale).
    val scale = minOf(1f, size.toFloat() / maxOf(decoded.width, decoded.height))
    val w = (decoded.width * scale).toInt().coerceAtLeast(1)
    val h = (decoded.height * scale).toInt().coerceAtLeast(1)
    val fitted = Bitmap.createScaledBitmap(decoded, w, h, true)
    if (fitted.width == size && fitted.height == size) return fitted
    val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    Canvas(out).drawBitmap(fitted, (size - w) / 2f, (size - h) / 2f, null)
    return out
}

/**
 * The per-app icon-override store (P4, D30/D31): one value per launcher
 * component ("package/class" key, unbounded — so it cannot live in the
 * slot allowlist of the assignment store). Same shape as the assignment
 * store: the Rust core owns the schema (versioned JSON, fail-closed),
 * Kotlin persists the string in SharedPreferences. P4.2's UI writes it
 * (per-app icon change — a pack icon or a photo); P4 only builds the
 * resolver so it READS it. Values are opaque strings the resolver
 * interprets ("pack:..." / "photo:..." — see [IconPackResolver]).
 */
class IconOverrideStore(context: Context) {
    private val prefs = context.getSharedPreferences("otto_icon_overrides", Context.MODE_PRIVATE)

    companion object {
        private const val KEY = "store_v1"
    }

    private fun load(): String = prefs.getString(KEY, "") ?: ""

    private fun save(json: String) {
        prefs.edit().putString(KEY, json).apply()
    }

    /** The raw store string, verbatim (P121, D48 backup). */
    fun rawJson(): String = load()

    /** Replace the whole store with a backed-up string (P121, D48 restore). */
    fun restoreRawJson(json: String) { save(json) }

    /** The override value for [component], or null when it has none. */
    fun get(component: ComponentName): String? = getByKey(componentKey(component))

    /** Store [value] as the override for [component]. */
    fun set(component: ComponentName, value: String) {
        setByKey(componentKey(component), value)
    }

    /** Clear [component]'s override (back to the pack chain). */
    fun clear(component: ComponentName) {
        clearByKey(componentKey(component))
    }

    /** P115 (D164): the override value for a string [key], or null
     * when it has none. A web shortcut has no ComponentName, so its
     * tile's override is keyed "shortcut:<recordId>" — the Rust side
     * already accepts unbounded string keys (lib.rs:344-346), so no
     * Rust change. The value is the same opaque "pack:..." /
     * "photo:..." string as a per-app override. */
    fun getByKey(key: String): String? = runCatching {
        ottoIconOverrideGet(load(), key)
    }.onFailure {
        Log.w("Otto", "Icon override get failed: $it")
    }.getOrNull()

    /** P115 (D164): store [value] as the override for string [key]
     * ("shortcut:<recordId>" for a web-shortcut tile). */
    fun setByKey(key: String, value: String) {
        runCatching {
            save(ottoIconOverrideSet(load(), key, value))
        }.onFailure {
            Log.w("Otto", "Icon override set failed: $it")
        }
    }

    /** P115 (D164): clear the override for string [key] (back to
     * Chrome's cached icon). */
    fun clearByKey(key: String) {
        runCatching {
            save(ottoIconOverrideClear(load(), key))
        }.onFailure {
            Log.w("Otto", "Icon override clear failed: $it")
        }
    }

    /** Every stored override, component key -> value. */
    fun all(): Map<String, String> = runCatching {
        ottoIconOverrideAll(load()).associate { it.component to it.value }
    }.onFailure {
        Log.w("Otto", "Icon override store read failed: $it")
    }.getOrDefault(emptyMap())

    private fun componentKey(component: ComponentName): String =
        "${component.packageName}/${component.className}"
}

/**
 * The per-slot icon-override store (P5, D56/D31): one value per dock
 * or rail slot ("talk", "centre", "empty", "soft1".."soft4",
 * "rail0".."rail14"). Same shape as the per-app override store: the
 * Rust core owns the schema (versioned JSON, fail-closed), Kotlin
 * persists the string in SharedPreferences. The rail/dock Change icon
 * UI writes it (a pack icon or a photo, same "pack:..."/"photo:..."
 * values); the resolver reads it first (D56 precedence: per-slot >
 * per-app > per-surface pack > default pack > system icon).
 */
class SlotIconStore(context: Context) {
    private val prefs = context.getSharedPreferences("otto_slot_icons", Context.MODE_PRIVATE)

    companion object {
        private const val KEY = "store_v1"
    }

    private fun load(): String = prefs.getString(KEY, "") ?: ""

    private fun save(json: String) {
        prefs.edit().putString(KEY, json).apply()
    }

    /** The raw store string, verbatim (P121, D48 backup). */
    fun rawJson(): String = load()

    /** Replace the whole store with a backed-up string (P121, D48 restore). */
    fun restoreRawJson(json: String) { save(json) }

    /** The override value for [slot], or null when it has none. */
    fun get(slot: String): String? = runCatching {
        ottoSlotIconGet(load(), slot)
    }.onFailure {
        Log.w("Otto", "Slot icon get failed: $it")
    }.getOrNull()

    /** Store [value] as the override for [slot]. */
    fun set(slot: String, value: String) {
        runCatching {
            save(ottoSlotIconSet(load(), slot, value))
        }.onFailure {
            Log.w("Otto", "Slot icon set failed: $it")
        }
    }

    /** Clear [slot]'s override (back to the per-app override, then the pack chain). */
    fun clear(slot: String) {
        runCatching {
            save(ottoSlotIconClear(load(), slot))
        }.onFailure {
            Log.w("Otto", "Slot icon clear failed: $it")
        }
    }

    /** Every stored override, slot -> value. */
    fun all(): Map<String, String> = runCatching {
        ottoSlotIconAll(load()).associate { it.slot to it.value }
    }.onFailure {
        Log.w("Otto", "Slot icon store read failed: $it")
    }.getOrDefault(emptyMap())
}

 /**
  * P5.28 (D152): the default icon shape — masks an icon bitmap
  * into the chosen shape. P5.29: the mask applies to the FINAL
  * resolved bitmap (pack icons and the pack composite included);
  * only explicit per-app / per-slot picks return unshaped. The
  * three squircles are
  * superellipses (|x|^n + |y|^n = 1): iOS is the roundest
  * (n = 4), the generic Squircle sits between (n = 5), OneUI
  * is the squarest (n = 7). Otto (Default) is no reshaping.
  */
private fun applyIconShape(bitmap: ImageBitmap, shape: IconShape): ImageBitmap {
    val androidBitmap = bitmap.asAndroidBitmap()
    val w = androidBitmap.width.toFloat()
    val h = androidBitmap.height.toFloat()
    val out = Bitmap.createBitmap(androidBitmap.width, androidBitmap.height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.clipPath(iconShapePath(shape, w, h))
    canvas.drawBitmap(androidBitmap, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    return out.asImageBitmap()
}

private fun iconShapePath(shape: IconShape, w: Float, h: Float): Path = when (shape) {
    IconShape.OTTO -> Path().apply { addRect(RectF(0f, 0f, w, h), Path.Direction.CW) }
    IconShape.CIRCLE -> Path().apply { addOval(RectF(0f, 0f, w, h), Path.Direction.CW) }
    IconShape.SQUIRCLE -> superellipsePath(w, h, 5.0)
    IconShape.IOS -> superellipsePath(w, h, 4.0)
    IconShape.ONE_UI -> superellipsePath(w, h, 7.0)
}

private fun superellipsePath(w: Float, h: Float, n: Double): Path {
    // |x/a|^n + |y/b|^n = 1, sampled: x = a*sign(cos t)*|cos t|^(2/n),
    // y = b*sign(sin t)*|sin t|^(2/n). n = 2 is the ellipse; higher n
    // is squarer. 64 segments is smooth at 192px.
    val cx = w / 2f
    val cy = h / 2f
    val rx = w / 2f
    val ry = h / 2f
    val path = Path()
    val steps = 64
    for (i in 0..steps) {
        val t = (i.toDouble() / steps) * 2.0 * PI
        val c = cos(t)
        val s = sin(t)
        val x = cx + (rx * sign(c) * abs(c).pow(2.0 / n)).toFloat()
        val y = cy + (ry * sign(s) * abs(s).pow(2.0 / n)).toFloat()
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    return path
}
