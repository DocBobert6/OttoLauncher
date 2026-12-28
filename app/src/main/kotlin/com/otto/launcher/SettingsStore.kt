package com.otto.launcher

import android.content.Context
import android.util.Log
import com.otto.core.ottoSettingsAll
import com.otto.core.ottoSettingsGet
import com.otto.core.ottoSettingsSet

/**
 * Settings choices (P4.1, plan §7/§8): the Settings page's state.
 * The store itself is owned by the Rust core (lib.rs — typed,
 * versioned, persisted JSON, same pattern as the assignment store):
 * Kotlin only persists the JSON string in SharedPreferences and
 * passes it through. Rust fails closed (corrupt JSON / unknown
 * version / unknown key / value outside the key's allowed set →
 * empty store), so a bad settings store can never brick home — every
 * setting just falls back to its default below. If a Rust call ever
 * throws, the store keeps its last good in-memory copy and logs.
 *
 * Defaults are Kotlin-side only — Rust never stores a default, only
 * a choice the user actually made. An absent key means the default.
 */
enum class ThemeMode(val key: String) {
    FOLLOW("follow"), LIGHT("light"), DARK("dark");

    companion object {
        fun fromKey(key: String?): ThemeMode =
            entries.firstOrNull { it.key == key } ?: FOLLOW
    }
}

enum class ClockTimeFormat(val key: String) {
    SYSTEM("system"), H24("24h"), H12("12h");

    companion object {
        fun fromKey(key: String?): ClockTimeFormat =
            entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

enum class DateFormatChoice(val key: String) {
    FULL("full"), SHORT("short"), NUMERIC("numeric"), US("us");

    companion object {
        fun fromKey(key: String?): DateFormatChoice =
            entries.firstOrNull { it.key == key } ?: FULL
    }
}

enum class SearchPosition(val key: String) {
    TOP("top"), BOTTOM("bottom");

    companion object {
        fun fromKey(key: String?): SearchPosition =
            entries.firstOrNull { it.key == key } ?: TOP
    }
}

/**
 * Drawer grid size (D52, P4.3): four grid-size choices — the
 * columns, and whether the cells are compact. The drawer scrolls,
 * so the row count is density (smaller icons, more rows per
 * screen), not pages. Default stays 4x4.
 */
enum class DrawerGridSize(val key: String, val columns: Int, val compact: Boolean) {
    FOUR_BY_FOUR("4x4", 4, false),
    FOUR_BY_SIX("4x6", 4, true),
    FIVE_BY_FIVE("5x5", 5, false),
    FIVE_BY_SIX("5x6", 5, true);

    companion object {
        fun fromKey(key: String?): DrawerGridSize =
            entries.firstOrNull { it.key == key } ?: FOUR_BY_FOUR
    }
}

/**
 * Font choice (D73, P5; D112 REFINED app-wide, P5.19): a few options
 * for the clock and the app labels — plus CUSTOM, an imported
 * .ttf/.otf (CustomFontStore holds the file; the choice itself is
 * the setting). P5.26 (Satoshi): Default is Otto's bundled
 * default font (Satoshi), NOT the system face — SYSTEM is the
 * system default face (FontFamily.Default).
 */
enum class FontChoice(val key: String) {
    DEFAULT("default"), SYSTEM("system"), SERIF("serif"), MONO("mono"), CUSTOM("custom");

    companion object {
        fun fromKey(key: String?): FontChoice =
            entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}

/**
 * Canvas icon size (D52 canvas half, P5): the home-canvas app icons
 * are user-changeable (the dock is never resized). Medium is the
 * P4 drawer icon size.
 */
/**
 * Suggestions mode (D142, P5.22): how the suggestions row ranks —
 * Most Used (total foreground time) or Recently Used (the
 * recency-weighted ranking the Rust core has always done). The user
 * picks in Settings. Default is Recently Used: it preserves the
 * ranking the row has always shown.
 */
enum class SuggestionsMode(val key: String) {
    MOST_USED("most"), RECENTLY_USED("recent");

    companion object {
        fun fromKey(key: String?): SuggestionsMode =
            entries.firstOrNull { it.key == key } ?: RECENTLY_USED
    }
}

/**
 * Theme family (D98, P5.25, Material You, model (d)): the neutral
 * theme (Frost in light, Slate in dark, switching with the system)
 * or Material You (the wallpaper-derived seed tints the frost
 * fills, never the borders). Default is Neutral: Frost/Slate stay
 * pure (Q5). No seed choice — the seed is wallpaper-derived only
 * (Q3 decided).
 */
enum class ThemeFamily(val key: String) {
    NEUTRAL("neutral"), MATERIAL_YOU("material_you");

    companion object {
        fun fromKey(key: String?): ThemeFamily =
            entries.firstOrNull { it.key == key } ?: NEUTRAL
    }
}

/**
 * Colour strength (D98, P5.25, Q7 decided): how strongly the seed
 * tints the fills when Material You is active. Standard default.
 * Shown in Settings only when Material You is active.
 */
enum class ColourStrength(val key: String) {
    SUBTLE("subtle"), STANDARD("standard"), BOLD("bold");

    companion object {
        fun fromKey(key: String?): ColourStrength =
            entries.firstOrNull { it.key == key } ?: STANDARD
    }
}

/**
 * Default icon shape (D152, P5.28): how the system icon (the
 * adaptive-icon fallback) is masked. Circle, Squircle, iOS and
 * OneUI are all rounded squares with continuous-curvature
 * corners, differing only in corner radius/curve — iOS is the
 * roundest, OneUI the squarest, the generic Squircle between.
 * Otto (Default) is no reshaping — the current behaviour.
 * Pack icons and per-app / per-slot picks are NOT reshaped.
 */
enum class IconShape(val key: String) {
    CIRCLE("circle"), SQUIRCLE("squircle"), IOS("ios"), ONE_UI("oneui"), OTTO("otto");

    companion object {
        fun fromKey(key: String?): IconShape =
            entries.firstOrNull { it.key == key } ?: OTTO
    }
}

/**
 * Wallpaper choice (D60, P117): which wallpaper Otto set —
 * SYSTEM (the default: Otto follows the system wallpaper), one
 * of the 9 bundled IDs (in Robert's pack order), or PHOTO (the
 * picked photo, always under the one fixed name in
 * WallpaperStore.kt, so "photo" is a stable value, never a
 * path). P118: RECENT — the recents store's current entry (a
 * live-imported file, which has no other Rust value); the
 * dynamic file list lives in Kotlin (WallpaperRecents.kt). The
 * Rust schema holds the same closed 12-value enum and rejects
 * anything outside it on write.
 */
enum class WallpaperChoice(val key: String) {
    SYSTEM("system"), FROG("frog"), CLOWNFISH("clownfish"), DAISY("daisy"), LILY("lily"),
    PROMENADE("promenade"), WAVE("wave"), LAKE("lake"), FADE_DARK_LIME("fade-dark-lime"),
    FADE_LIME_BLACK("fade-lime-black"), PHOTO("photo"), RECENT("recent");

    companion object {
        fun fromKey(key: String?): WallpaperChoice =
            entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

enum class CanvasIconSize(val key: String, val dp: Int) {
    SMALL("small", 48), MEDIUM("medium", 56), LARGE("large", 64);

    companion object {
        fun fromKey(key: String?): CanvasIconSize =
            entries.firstOrNull { it.key == key } ?: MEDIUM
    }
}

/** Every Settings choice, with its default (D4/D8/D10/D16/D17/D19/D21/D22/D37/D38). */
data class SettingsState(
    // Theme (D4): Follow system by default; Light = neutral light,
    // Dark = true black; the accent always follows the phone's
    // system colour (dynamic colour).
    val theme: ThemeMode = ThemeMode.FOLLOW,
    // P5.25 (D98, Material You, model (d)): the theme family
    // (Neutral by default — Frost/Slate stay pure) and the colour
    // strength (Standard default), for the Material You family.
    val themeFamily: ThemeFamily = ThemeFamily.NEUTRAL,
    val strength: ColourStrength = ColourStrength.STANDARD,
    // Clock (D8): box on, system 24h/12h, date on, full format.
    val clockBox: Boolean = true,
    val clockTimeFormat: ClockTimeFormat = ClockTimeFormat.SYSTEM,
    val dateOn: Boolean = true,
    val dateFormat: DateFormatChoice = DateFormatChoice.FULL,
    // Search (D5/D19): on, at the top.
    val searchOn: Boolean = true,
    val searchPosition: SearchPosition = SearchPosition.TOP,
    // P122 (D49): per-source search toggles — each source
    // switchable off individually. All default ON; Apps has no
    // toggle (the search field IS the apps search).
    val contactsSearchOn: Boolean = true,
    val shortcutsSearchOn: Boolean = true,
    val foldersSearchOn: Boolean = true,
    val settingsSearchOn: Boolean = true,
    val calculatorSearchOn: Boolean = true,
    val webSearchOn: Boolean = true,
    // System bars (D10): nav bars hidden, status bar hidden (D139).
    val navBarsHidden: Boolean = true,
    val statusBarVisible: Boolean = false,
    // Dark-mode wallpaper dimming (D21): OFF by default.
    val dimming: Boolean = false,
    // Clock / rail removal (D22): both shown.
    val clockVisible: Boolean = true,
    val railVisible: Boolean = true,
    // Rail autohide (D16): OFF by default.
    val railAutoHide: Boolean = false,
    // Haptics (D17/D37/D38): on, dock-only; audio click OFF.
    val hapticsOn: Boolean = true,
    val audioClick: Boolean = false,
    // Dock display (D6/D34/D35): icons, centre icon on.
    val dockDisplay: DockDisplayMode = DockDisplayMode.ICON,
    val centreNoIcon: Boolean = false,
    // Drawer grid size (D52): 4x4 by default.
    val drawerGridSize: DrawerGridSize = DrawerGridSize.FOUR_BY_FOUR,
    // P5 home canvas (D52 canvas half / D23 / D65 / D66 / D72 / D73):
    // canvas grid (own setting, default 4x4), canvas icon size,
    // snap-to-grid default ON, canvas labels shown, page indicator
    // shown, layout unlocked, default font, feed on.
    val canvasGridSize: DrawerGridSize = DrawerGridSize.FOUR_BY_FOUR,
    val canvasIconSize: CanvasIconSize = CanvasIconSize.MEDIUM,
    val canvasSnap: Boolean = true,
    val canvasLabels: Boolean = true,
    val layoutLocked: Boolean = false,
    val pageIndicator: Boolean = true,
    val feedOn: Boolean = true,
    // P5.8: temporary feed trace (remove at P6) — default OFF.
    // P5.19 (D129 SUPERSEDED): the 120 fps setting is REMOVED —
    // 120 fps is auto-detected now (HomeScreen.applyAutoFps), so
    // there is no toggle and no stored value any more.
    // P105 (in-app updater, Q2): automatic update checking —
    // OFF by default; manual check is the default.
    val updateAutoCheck: Boolean = false,
    // P5.19 (D44): notification badges — ON by default; the
    // Settings toggle turns them off.
    val badgesOn: Boolean = true,
    // P5.19 (D50): app suggestions — OFF by default.
    val suggestionsOn: Boolean = false,
    // P5.22 (D142/D143): the suggestions mode (Recently Used by
    // default — the ranking the row has always shown) and the
    // new-apps-first toggle (OFF by default).
    val suggestionsMode: SuggestionsMode = SuggestionsMode.RECENTLY_USED,
    val suggestionsNewAppsFirst: Boolean = false,
    // P5.15 (D121): the global widgetRoundedCorners setting is
    // REMOVED — rounded corners are a per-widget canvas-item flag
    // now (CanvasItemData.roundedCorners, OFF by default).
    val fontChoice: FontChoice = FontChoice.DEFAULT,
    // P5.28 (D152): the default icon shape — OTTO (Default) is
    // no reshaping (the current behaviour).
    val iconShape: IconShape = IconShape.OTTO,
    // P117 (D60): the wallpaper choice — SYSTEM by default.
    val wallpaperChoice: WallpaperChoice = WallpaperChoice.SYSTEM,
)

/**
 * The settings store (P4.1, plan §8): the Rust core owns the schema,
 * the key list and every mutation; Kotlin only persists the JSON
 * string in SharedPreferences and passes it through. Each typed
 * setter writes one key and returns the fresh state, so the caller
 * (HomeScreen) re-composes with the new choice at once.
 */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("otto_settings", Context.MODE_PRIVATE)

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

    /** Every stored setting, with defaults for absent keys. */
    fun all(): SettingsState = runCatching {
        val map = ottoSettingsAll(load()).associate { it.key to it.value }
        SettingsState(
            theme = ThemeMode.fromKey(map["theme"]),
            themeFamily = ThemeFamily.fromKey(map["themeFamily"]),
            strength = ColourStrength.fromKey(map["strength"]),
            clockBox = map["clockBox"]?.toBooleanStrictOrNull() ?: true,
            clockTimeFormat = ClockTimeFormat.fromKey(map["clockTimeFormat"]),
            dateOn = map["dateOn"]?.toBooleanStrictOrNull() ?: true,
            dateFormat = DateFormatChoice.fromKey(map["dateFormat"]),
            searchOn = map["searchOn"]?.toBooleanStrictOrNull() ?: true,
            searchPosition = SearchPosition.fromKey(map["searchPosition"]),
            contactsSearchOn = map["contactsSearchOn"]?.toBooleanStrictOrNull() ?: true,
            shortcutsSearchOn = map["shortcutsSearchOn"]?.toBooleanStrictOrNull() ?: true,
            foldersSearchOn = map["foldersSearchOn"]?.toBooleanStrictOrNull() ?: true,
            settingsSearchOn = map["settingsSearchOn"]?.toBooleanStrictOrNull() ?: true,
            calculatorSearchOn = map["calculatorSearchOn"]?.toBooleanStrictOrNull() ?: true,
            webSearchOn = map["webSearchOn"]?.toBooleanStrictOrNull() ?: true,
            navBarsHidden = map["navBarsHidden"]?.toBooleanStrictOrNull() ?: true,
            statusBarVisible = map["statusBarVisible"]?.toBooleanStrictOrNull() ?: false,
            dimming = map["dimming"]?.toBooleanStrictOrNull() ?: false,
            clockVisible = map["clockVisible"]?.toBooleanStrictOrNull() ?: true,
            railVisible = map["railVisible"]?.toBooleanStrictOrNull() ?: true,
            railAutoHide = map["railAutoHide"]?.toBooleanStrictOrNull() ?: false,
            hapticsOn = map["hapticsOn"]?.toBooleanStrictOrNull() ?: true,
            audioClick = map["audioClick"]?.toBooleanStrictOrNull() ?: false,
            dockDisplay = when (map["dockDisplay"]) {
                "label" -> DockDisplayMode.LABEL
                "noicon" -> DockDisplayMode.NO_ICON
                else -> DockDisplayMode.ICON
            },
            centreNoIcon = map["centreNoIcon"]?.toBooleanStrictOrNull() ?: false,
            drawerGridSize = DrawerGridSize.fromKey(map["drawerGridSize"]),
            canvasGridSize = DrawerGridSize.fromKey(map["canvasGridSize"]),
            canvasIconSize = CanvasIconSize.fromKey(map["canvasIconSize"]),
            canvasSnap = map["canvasSnap"]?.toBooleanStrictOrNull() ?: true,
            canvasLabels = map["canvasLabels"]?.toBooleanStrictOrNull() ?: true,
            layoutLocked = map["layoutLocked"]?.toBooleanStrictOrNull() ?: false,
            pageIndicator = map["pageIndicator"]?.toBooleanStrictOrNull() ?: true,
            feedOn = map["feedOn"]?.toBooleanStrictOrNull() ?: true,
            updateAutoCheck = map["updateAutoCheck"]?.toBooleanStrictOrNull() ?: false,
            badgesOn = map["badgesOn"]?.toBooleanStrictOrNull() ?: true,
            suggestionsOn = map["suggestionsOn"]?.toBooleanStrictOrNull() ?: false,
            suggestionsMode = SuggestionsMode.fromKey(map["suggestionsMode"]),
            suggestionsNewAppsFirst = map["suggestionsNewAppsFirst"]?.toBooleanStrictOrNull() ?: false,
            fontChoice = FontChoice.fromKey(map["fontChoice"]),
            iconShape = IconShape.fromKey(map["iconShape"]),
            wallpaperChoice = WallpaperChoice.fromKey(map["wallpaper"]),
        )
    }.onFailure {
        Log.w("Otto", "Settings store read failed: $it")
    }.getOrDefault(SettingsState())

    /** The raw value stored for [key], or null when it has no stored value. */
    fun get(key: String): String? = runCatching {
        ottoSettingsGet(load(), key)
    }.onFailure {
        Log.w("Otto", "Settings get($key) failed: $it")
    }.getOrNull()

    private fun setRaw(key: String, value: String): SettingsState {
        runCatching {
            save(ottoSettingsSet(load(), key, value))
        }.onFailure {
            Log.w("Otto", "Settings set($key) failed: $it")
        }
        return all()
    }

    fun setTheme(mode: ThemeMode): SettingsState = setRaw("theme", mode.key)
    fun setThemeFamily(family: ThemeFamily): SettingsState =
        setRaw("themeFamily", family.key)
    fun setStrength(strength: ColourStrength): SettingsState =
        setRaw("strength", strength.key)
    fun setClockBox(on: Boolean): SettingsState = setRaw("clockBox", on.toString())
    fun setClockTimeFormat(format: ClockTimeFormat): SettingsState =
        setRaw("clockTimeFormat", format.key)
    fun setDateOn(on: Boolean): SettingsState = setRaw("dateOn", on.toString())
    fun setDateFormat(format: DateFormatChoice): SettingsState =
        setRaw("dateFormat", format.key)
    fun setSearchOn(on: Boolean): SettingsState = setRaw("searchOn", on.toString())
    fun setSearchPosition(position: SearchPosition): SettingsState =
        setRaw("searchPosition", position.key)
    fun setContactsSearchOn(on: Boolean): SettingsState = setRaw("contactsSearchOn", on.toString())
    fun setShortcutsSearchOn(on: Boolean): SettingsState = setRaw("shortcutsSearchOn", on.toString())
    fun setFoldersSearchOn(on: Boolean): SettingsState = setRaw("foldersSearchOn", on.toString())
    fun setSettingsSearchOn(on: Boolean): SettingsState = setRaw("settingsSearchOn", on.toString())
    fun setCalculatorSearchOn(on: Boolean): SettingsState = setRaw("calculatorSearchOn", on.toString())
    fun setWebSearchOn(on: Boolean): SettingsState = setRaw("webSearchOn", on.toString())
    fun setNavBarsHidden(hidden: Boolean): SettingsState =
        setRaw("navBarsHidden", hidden.toString())
    fun setStatusBarVisible(visible: Boolean): SettingsState =
        setRaw("statusBarVisible", visible.toString())
    fun setDimming(on: Boolean): SettingsState = setRaw("dimming", on.toString())
    fun setClockVisible(visible: Boolean): SettingsState =
        setRaw("clockVisible", visible.toString())
    fun setRailVisible(visible: Boolean): SettingsState =
        setRaw("railVisible", visible.toString())
    fun setRailAutoHide(on: Boolean): SettingsState = setRaw("railAutoHide", on.toString())
    fun setHapticsOn(on: Boolean): SettingsState = setRaw("hapticsOn", on.toString())
    fun setAudioClick(on: Boolean): SettingsState = setRaw("audioClick", on.toString())
    fun setDockDisplay(mode: DockDisplayMode): SettingsState = setRaw(
        "dockDisplay",
        when (mode) {
            DockDisplayMode.ICON -> "icon"
            DockDisplayMode.LABEL -> "label"
            DockDisplayMode.NO_ICON -> "noicon"
        },
    )
    fun setCentreNoIcon(on: Boolean): SettingsState = setRaw("centreNoIcon", on.toString())
    fun setDrawerGridSize(size: DrawerGridSize): SettingsState =
        setRaw("drawerGridSize", size.key)
    fun setCanvasGridSize(size: DrawerGridSize): SettingsState =
        setRaw("canvasGridSize", size.key)
    fun setCanvasIconSize(size: CanvasIconSize): SettingsState =
        setRaw("canvasIconSize", size.key)
    fun setCanvasSnap(on: Boolean): SettingsState = setRaw("canvasSnap", on.toString())
    fun setCanvasLabels(on: Boolean): SettingsState = setRaw("canvasLabels", on.toString())
    fun setLayoutLocked(locked: Boolean): SettingsState =
        setRaw("layoutLocked", locked.toString())
    fun setPageIndicator(on: Boolean): SettingsState = setRaw("pageIndicator", on.toString())
    fun setFeedOn(on: Boolean): SettingsState = setRaw("feedOn", on.toString())
    fun setUpdateAutoCheck(on: Boolean): SettingsState =
        setRaw("updateAutoCheck", on.toString())
    fun setBadgesOn(on: Boolean): SettingsState = setRaw("badgesOn", on.toString())
    fun setSuggestionsOn(on: Boolean): SettingsState =
        setRaw("suggestionsOn", on.toString())
    fun setSuggestionsMode(mode: SuggestionsMode): SettingsState =
        setRaw("suggestionsMode", mode.key)
    fun setSuggestionsNewAppsFirst(on: Boolean): SettingsState =
        setRaw("suggestionsNewAppsFirst", on.toString())
    fun setFontChoice(choice: FontChoice): SettingsState =
        setRaw("fontChoice", choice.key)
    fun setIconShape(shape: IconShape): SettingsState =
        setRaw("iconShape", shape.key)
    fun setWallpaperChoice(choice: WallpaperChoice): SettingsState =
        setRaw("wallpaper", choice.key)
}
