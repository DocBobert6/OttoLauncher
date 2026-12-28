package com.otto.launcher

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Settings (P4.1, plan §7): the Settings page, reached from the
 * long-press home menu's Settings entry (D22 — the only entry
 * into Otto Settings; the rail's Settings tile opens the system
 * Settings app, D3). One page, sections in §7 order. The theme
 * (OttoTheme) wraps this page from HomeScreen, so the switches,
 * radios and text follow the dynamic accent and the true-black
 * dark scheme.
 *
 * What this build wires (every row below writes the Rust settings
 * store through SettingsStore and re-composes HomeScreen at once):
 * Theme (D4), clock (D8), app defaults (D20), search (D5/D19),
 * system bars (D10), dimming (D21, default OFF), clock/rail removal
 * (D22), rail autohide (D16, default OFF), haptics (D17/D37/D38)
 * with per-button Try-it rows, dock display (D6/D34/D35, global).
 *
 * P4.2 (D29/D31): the Icon pack section is real now — the
 * default pack plus one picker per surface (Dock, App drawer,
 * Home screen, Rail — P105 D162 splits the old bundled drawer &
 * home screen row), each defaulting to "Use default pack"; and
 * the Hidden apps list (its own page under Home & drawer since
 * P4.9, icon + name + Unhide per entry). Per-app icon change
 * (D30) is still not a Settings row — long-press an app's icon in
 * the drawer (canvas entry in P5) to change that app's icon only.
 * Notification badges (D44) and app suggestions (D50) land in
 * P5.19, as Home & drawer rows (badges: toggle + notification-access
 * grant; suggestions: toggle + usage-access grant, OFF by default).
 *
 * P4.8 (D92): Settings is frosted-glass category pages now — the
 * main page lists five category cards on the live blurred
 * wallpaper (HomeScreen draws the wallpaper behind this page,
 * so the cards have something to blur over), and each category
 * opens its own page with the same treatment (header card +
 * content card, kit frost 16dp, kit fills, 1dp kit border, 12dp
 * corners). Every row keeps its title, subtitle and wiring —
 * only the shell and the text colours change (the menu's mode
 * colours, not the M3 onBackground, so the labels read on the
 * frost). Back from a category page returns to the main list;
 * Back from the main list exits Settings.
 */

/** One hidden app for the Hidden apps page (P4.9): its id, its label,
 * and its icon bitmap — resolved by the shared icon resolver in
 * HomeScreen (appById carries the DRAWER-surface icon for every app,
 * hidden ones included), so the page shows the app, not a raw id. */
data class HiddenAppEntry(
    val id: String,
    val label: String,
    val icon: ImageBitmap?,
)

/** One Settings category (D92): its page holds that group's rows. */
private enum class SettingsCategory(val title: String, val summary: String) {
    APPEARANCE("Appearance", "Theme, dim wallpaper, icon packs"),
    HOME_DRAWER("Home & drawer", "Clock, search, drawer grid, hidden apps"),
    DOCK_RAIL("Dock & rail", "Dock display, centre button, rail"),
    SOUND_HAPTICS("Sound & haptics", "Haptics, audio click"),
    APPS_SYSTEM("Apps & system", "App defaults, system bars, about"),
    BACKUP_RESTORE("Backup & restore", "Back up your home, restore it on a new phone"),
}

/** The category page a setting key lives on (P122, D49 §4.3) — a
 * search result jumps to its row on this page. Every key in the
 * settings search list maps here; unknown keys open no page. */
private fun settingsCategoryForKey(key: String): SettingsCategory? = when (key) {
    "theme", "themeFamily", "strength", "dimming", "fontChoice" -> SettingsCategory.APPEARANCE
    "clockBox", "clockTimeFormat", "dateOn", "dateFormat", "clockVisible",
    "searchOn", "searchPosition", "contactsSearchOn", "shortcutsSearchOn",
    "foldersSearchOn", "settingsSearchOn", "calculatorSearchOn", "webSearchOn",
    "drawerGridSize", "canvasGridSize", "canvasIconSize", "canvasLabels",
    "pageIndicator", "badgesOn", "suggestionsOn", "suggestionsMode",
    "suggestionsNewAppsFirst", "feedOn", "layoutLocked" -> SettingsCategory.HOME_DRAWER
    "dockDisplay", "centreNoIcon", "railAutoHide", "railVisible" -> SettingsCategory.DOCK_RAIL
    "hapticsOn", "audioClick" -> SettingsCategory.SOUND_HAPTICS
    "navBarsHidden", "statusBarVisible", "updateAutoCheck" -> SettingsCategory.APPS_SYSTEM
    else -> null
}

@Composable
fun SettingsScreen(
    settings: SettingsState,
    store: SettingsStore,
    onSettingsChanged: (SettingsState) -> Unit,
    // P5.19 (D112): a font import/removal re-resolves the
    // theme-level font in HomeScreen.
    onCustomFontChanged: () -> Unit = {},
    // P5.28 (D152): a shape pick re-resolves every icon surface
    // in HomeScreen.
    onIconShapeChanged: () -> Unit = {},
    onRestored: () -> Unit = {},
    defaultAppLabels: Map<DefaultAppKind, String>,
    onDefaultAppClick: (DefaultAppKind) -> Unit,
    onDefaultAppReset: (DefaultAppKind) -> Unit,
    // P4.2 (D29/D31): the installed packs, the four pack slots (from
    // the assignment store — absent = "Use default pack", "system" =
    // system icons) and the writer. A pick writes the slot and
    // HomeScreen refreshes every surface.
    iconPacks: List<IconPackInfo>,
    packSelections: Map<String, String>,
    onPackSelected: (slot: String, value: String?) -> Unit,
    // P4.2 (D43): the hidden apps (id + label + icon) and the unhide writer.
    hiddenApps: List<HiddenAppEntry>,
    onUnhideApp: (String) -> Unit,
    onBack: () -> Unit,
    // P4.8 (D92): the Haze state (the live wallpaper HomeScreen
    // draws behind this page) and the effective theme — the cards
    // frost over the wallpaper in the kit.
    hazeState: HazeState,
    isDark: Boolean,
    screenHeight: Dp,
    // P122 (D49 §4.3): a search result jumps to its row — the
    // setting key to scroll to (null = a plain open). The category
    // is derived from the key inside (settingsCategoryForKey).
    initialSettingKey: String? = null,
) {
    // P4.8 (D92): null = the main category list, otherwise that
    // category's page. Back from a category returns to the list.
    // P122 (D49 §4.3): a search result jumps to its row — the
    // setting key to scroll to, and the category page it lives on.
    val initialCategory = initialSettingKey?.let { settingsCategoryForKey(it) }
    var category by remember { mutableStateOf(initialCategory) }
    // P122 (D49 §4.3): the rows record their Y offset inside the
    // scroll column (via rowAnchor, below); the scroll effect
    // waits for the target row to lay out, then jumps to it. A
    // missing row (a conditional row that is not shown) just
    // leaves the category at the top.
    val rowOffsets = remember { mutableMapOf<String, Int>() }
    var columnTopY by remember { mutableStateOf<Float?>(null) }
    val rowAnchor: (String) -> Modifier = { key ->
        Modifier.onGloballyPositioned { coords ->
            columnTopY?.let { top ->
                rowOffsets[key] = (coords.positionInRoot().y - top).toInt()
            }
        }
    }
    // P4.9: the Hidden apps page — its own page under Home & drawer,
    // not a section inline in that page (audit shot 4).
    var hiddenAppsPage by remember { mutableStateOf(false) }
    // P5.26 (item 2): the Suggestions trace page — its own page
    // under Home & drawer, same pattern as the sync diagnostics.
    var suggestionsTracePage by remember { mutableStateOf(false) }
    // P134: the Feed sources page — its own page under Home &
    // drawer, same pattern as the suggestions trace page.
    var feedSourcesPage by remember { mutableStateOf(false) }
    // P6 (bug report, Robert 2026-12-06 12:13–12:14 EST): the bug
    // report form — its own page under Apps & system, same pattern
    // as the trace pages.
    var bugReportPage by remember { mutableStateOf(false) }
    BackHandler {
        if (feedSourcesPage) {
            feedSourcesPage = false
        } else if (bugReportPage) {
            bugReportPage = false
        } else if (suggestionsTracePage) {
            suggestionsTracePage = false
        } else if (hiddenAppsPage) {
            hiddenAppsPage = false
        } else if (category != null) {
            category = null
        } else {
            onBack()
        }
    }
    val scroll = rememberScrollState()
    // A new page starts at the top, not where the last one scrolled to.
    // P122 (D49 §4.3): a search-result jump — open the target's
    // category, then scroll to the row once it has laid out.
    LaunchedEffect(initialCategory, initialSettingKey) {
        if (initialCategory != null) category = initialCategory
        val key = initialSettingKey ?: return@LaunchedEffect
        var tries = 0
        while (tries < 60) {
            val y = rowOffsets[key]
            if (y != null) {
                scroll.scrollTo(y)
                break
            }
            delay(16)
            tries++
        }
    }
    
    // P4.2 (D29/D31): which slot's pack picker is open, or null.
    var packPickerSlot by remember { mutableStateOf<String?>(null) }
    // The display label for a pack package name — the pack's own
    // label, or the raw package name when it is not installed any
    // more (a stale selection still shows something).
    val packLabel: (String) -> String = { pkg ->
        iconPacks.firstOrNull { it.packageName == pkg }?.label ?: pkg
    }
    // P4.8 (D92): the menu's mode colours on the frosted cards.
    // P4.9: the light subtitle grey was 0xFF666666 — it washed out
    // over the light frost on a bright wallpaper (combined checklist
    // item 6). 0xFF333333 is the D83 drawer-label grey, the darkest
    // muted grey already proven readable on the frost.
    val textColor = if (isDark) Color(0xFFF5F5F5) else Color(0xFF1A1A1A)
    val mutedColor = if (isDark) Color(0xFFAAAAAA) else Color(0xFF333333)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .onGloballyPositioned { columnTopY = it.positionInRoot().y }
            .padding(horizontal = 20.dp)
            .padding(top = 56.dp, bottom = 32.dp),
    ) {
        // Header card: back + the page title (Settings, the open
        // category, or Hidden apps). Back from a sub-page returns
        // to its parent; back from the main list exits Settings.
        SettingsCard(hazeState = hazeState, isDark = isDark) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "‹",
                    color = textColor,
                    fontSize = 30.sp,
                    modifier = Modifier
                        .clickable {
                            if (feedSourcesPage) {
                                feedSourcesPage = false
                            } else if (bugReportPage) {
                                bugReportPage = false
                            } else if (suggestionsTracePage) {
                                suggestionsTracePage = false
                            } else if (hiddenAppsPage) {
                                hiddenAppsPage = false
                            } else if (category != null) {
                                category = null
                            } else {
                                onBack()
                            }
                        }
                        .padding(end = 12.dp),
                )
                Text(
                    // Safe call, not a smart cast: category is a
                    // delegated property, so `category != null`
                    // cannot smart-cast it (compile error, CI run
                    // 46960627738).
                    text = if (feedSourcesPage) {
                        "Feed sources"
                    } else if (bugReportPage) {
                        "Report a bug"
                    } else if (suggestionsTracePage) {
                        "Suggestions trace"
                    } else if (hiddenAppsPage) {
                        "Hidden apps"
                    } else {
                        category?.title ?: "Settings"
                    },
                    color = textColor,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        if (feedSourcesPage) {
            // P134: the Otto Feed source picker — news sources,
            // your own RSS, favourite teams.
            SettingsCard(hazeState = hazeState, isDark = isDark) {
                OttoFeedPickerContent(
                    textColor = textColor,
                    mutedColor = mutedColor,
                )
            }
        } else if (bugReportPage) {
            // P6 (bug report): the in-app report form — device
            // name (pre-filled, editable), a description, and
            // other details; app version, Android version and
            // device model are included automatically. Sending
            // opens the email app; the destination address is
            // never shown in the app.
            SettingsCard(hazeState = hazeState, isDark = isDark) {
                BugReportContent(
                    textColor = textColor,
                    mutedColor = mutedColor,
                    onSent = { bugReportPage = false },
                    onCancel = { bugReportPage = false },
                )
            }
        } else if (suggestionsTracePage) {
            // P5.26 (item 2): the suggestions trace — the last
            // ranking, readable on the phone (no logcat needed).
            SettingsCard(hazeState = hazeState, isDark = isDark) {
                SuggestionsTraceContent(
                    hazeState = hazeState,
                    isDark = isDark,
                    textColor = textColor,
                    mutedColor = mutedColor,
                )
            }
        } else if (hiddenAppsPage) {
            // P4.9: the Hidden apps page — icon + name + Unhide per
            // entry, no raw package/activity text (audit shot 4).
            SettingsCard(hazeState = hazeState, isDark = isDark) {
                HiddenAppsRows(
                    hiddenApps = hiddenApps,
                    onUnhideApp = onUnhideApp,
                    textColor = textColor,
                    mutedColor = mutedColor,
                )
            }
        } else if (category == null) {
            // The main page: one card per category.
            for (cat in SettingsCategory.entries) {
                SettingsCard(
                    hazeState = hazeState,
                    isDark = isDark,
                    onClick = { category = cat },
                ) {
                    Text(
                        text = cat.title,
                        color = textColor,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = cat.summary,
                        color = mutedColor,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        } else {
            // One content card holds the category's rows.
            SettingsCard(hazeState = hazeState, isDark = isDark) {
                when (category) {
                    SettingsCategory.APPEARANCE -> AppearanceRows(
                        settings = settings,
                        store = store,
                        onSettingsChanged = onSettingsChanged,
                        onCustomFontChanged = onCustomFontChanged,
                        onIconShapeChanged = onIconShapeChanged,
                        packSelections = packSelections,
                        packLabel = packLabel,
                        onPackPicker = { packPickerSlot = it },
                        textColor = textColor,
                        mutedColor = mutedColor,
                        rowAnchor = rowAnchor,
                    )
                    SettingsCategory.HOME_DRAWER -> HomeDrawerRows(
                        settings = settings,
                        store = store,
                        onSettingsChanged = onSettingsChanged,
                        hiddenApps = hiddenApps,
                        onHiddenAppsClick = { hiddenAppsPage = true },
                        onSuggestionsTraceClick = { suggestionsTracePage = true },
                        onFeedSourcesClick = { feedSourcesPage = true },
                        textColor = textColor,
                        mutedColor = mutedColor,
                        rowAnchor = rowAnchor,
                    )
                    SettingsCategory.DOCK_RAIL -> DockRailRows(
                        settings = settings,
                        store = store,
                        onSettingsChanged = onSettingsChanged,
                        textColor = textColor,
                        mutedColor = mutedColor,
                        rowAnchor = rowAnchor,
                    )
                    SettingsCategory.SOUND_HAPTICS -> SoundHapticsRows(
                        settings = settings,
                        store = store,
                        onSettingsChanged = onSettingsChanged,
                        textColor = textColor,
                        mutedColor = mutedColor,
                        rowAnchor = rowAnchor,
                    )
                    SettingsCategory.APPS_SYSTEM -> AppsSystemRows(
                        settings = settings,
                        store = store,
                        onSettingsChanged = onSettingsChanged,
                        defaultAppLabels = defaultAppLabels,
                        onDefaultAppClick = onDefaultAppClick,
                        onDefaultAppReset = onDefaultAppReset,
                        onReportBugClick = { bugReportPage = true },
                        textColor = textColor,
                        mutedColor = mutedColor,
                        rowAnchor = rowAnchor,
                    )
                    SettingsCategory.BACKUP_RESTORE -> BackupRestoreContent(
                        textColor = textColor,
                        mutedColor = mutedColor,
                        hazeState = hazeState,
                        isDark = isDark,
                        onRestored = onRestored,
                    )
                    null -> Unit
                }
            }
        }
    }

    // P4.2 (D29/D31): the pack picker for whichever slot was tapped.
    // The default pack offers "System icons" plus the installed
    // packs; a per-surface slot offers "Use default pack" first,
    // then "System icons", then the packs. Picking writes the slot
    // (null clears it) and closes the sheet; HomeScreen refreshes
    // every surface.
    packPickerSlot?.let { slot ->
        val isDefault = slot == AssignmentSlots.ICON_PACK_DEFAULT
        val title = when (slot) {
            AssignmentSlots.ICON_PACK_DEFAULT -> "Default icon pack"
            AssignmentSlots.ICON_PACK_DOCK -> "Dock icons"
            AssignmentSlots.ICON_PACK_DRAWER -> "App drawer icons"
            AssignmentSlots.ICON_PACK_CANVAS -> "Home screen icons"
            AssignmentSlots.ICON_PACK_RAIL -> "Rail icons"
            else -> "Icon pack"
        }
        val options = ArrayList<PackChoice>()
        if (!isDefault) {
            options += PackChoice(
                null,
                "Use default pack",
                "Follow the default icon pack",
            )
        }
        options += PackChoice(
            if (isDefault) null else ICON_PACK_SYSTEM,
            "System icons",
            if (isDefault) "Each app keeps its own icon"
            else "This surface uses system icons",
        )
        for (pack in iconPacks) {
            options += PackChoice(pack.packageName, pack.label)
        }
        IconPackPickerSheet(
            title = title,
            options = options,
            current = packSelections[slot],
            hazeState = hazeState,
            isDark = isDark,
            screenHeight = screenHeight,
            onPick = { value ->
                onPackSelected(slot, value)
                packPickerSlot = null
            },
            onDismiss = { packPickerSlot = null },
        )
    }
}

/**
 * P4.8 (D92): one frosted card on the Settings page — the kit
 * (16dp blur, kit fill, 1dp kit border, 12dp corners) over the
 * live wallpaper behind the page.
 */
@Composable
private fun SettingsCard(
    hazeState: HazeState,
    isDark: Boolean,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    // P5.25 (D98): the card fill comes from the resolved kit
    // (seed-tinted in Material You, today's constants in
    // Neutral); the border stays the neutral kit constant.
    val fill = LocalOttoKit.current.fill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .clip(shape)
            .frost(hazeState, fill)
            .border(1.dp, border, shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        content()
    }
}

/** Appearance: theme, dim wallpaper, icon packs. */
@Composable
private fun ColumnScope.AppearanceRows(
    settings: SettingsState,
    store: SettingsStore,
    onSettingsChanged: (SettingsState) -> Unit,
    onCustomFontChanged: () -> Unit = {},
    onIconShapeChanged: () -> Unit = {},
    packSelections: Map<String, String>,
    packLabel: (String) -> String,
    onPackPicker: (String) -> Unit,
    textColor: Color,
    mutedColor: Color,
    rowAnchor: (String) -> Modifier = { Modifier },
) {
    SettingsSection("Theme", textColor)
    ChoiceRow(
        title = "Theme",
        modifier = rowAnchor("theme"),
        options = listOf(
            ChoiceOption(ThemeMode.FOLLOW, "Follow system"),
            ChoiceOption(ThemeMode.LIGHT, "Light"),
            ChoiceOption(ThemeMode.DARK, "Dark"),
        ),
        selected = settings.theme,
        onSelect = { onSettingsChanged(store.setTheme(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    // P5.25 (D98, Material You, model (d)): the theme family —
    // Neutral (Frost in light, Slate in dark, switching with the
    // system) or Material You (the wallpaper-derived seed tints
    // the frost fills, never the borders). The Mode row above
    // applies to every theme. No seed row — Q3 decided
    // wallpaper-derived only.
    ChoiceRow(
        title = "Colour theme",
        modifier = rowAnchor("themeFamily"),
        options = listOf(
            ChoiceOption(ThemeFamily.NEUTRAL, "Neutral", "Frost in light, Slate in dark"),
            // P5.28 (D153 — Robert, 2026-12-05 21:38 EST): renamed
            // "Wallpaper colours" — the theme only takes the
            // wallpaper/device colour, not the full Material You
            // system. The description changes too, so the name is
            // not repeated underneath.
            ChoiceOption(ThemeFamily.MATERIAL_YOU, "Wallpaper colours", "Tinted by your wallpaper"),
        ),
        selected = settings.themeFamily,
        onSelect = { onSettingsChanged(store.setThemeFamily(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    // P5.25 (D98, Q7 decided): the colour strength — how strongly
    // the seed tints the fills. Standard default. Shown only when
    // Material You is active; Neutral has no tint to strengthen.
    if (settings.themeFamily == ThemeFamily.MATERIAL_YOU) {
        ChoiceRow(
            title = "Colour strength",
            modifier = rowAnchor("strength"),
            options = listOf(
                ChoiceOption(ColourStrength.SUBTLE, "Subtle"),
                ChoiceOption(ColourStrength.STANDARD, "Standard"),
                ChoiceOption(ColourStrength.BOLD, "Bold"),
            ),
            selected = settings.strength,
            onSelect = { onSettingsChanged(store.setStrength(it)) },
            textColor = textColor,
            mutedColor = mutedColor,
        )
    }
    ToggleRow(
        title = "Dim wallpaper in dark mode",
        modifier = rowAnchor("dimming"),
        subtitle = "Darkens the wallpaper in dark mode. Off keeps the wallpaper at full brightness.",
        checked = settings.dimming,
        onCheckedChange = { onSettingsChanged(store.setDimming(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    // P5 (D73): a few font options for the clock and the app
    // labels — not a font store. P5.19 (D112 REFINED, app-wide):
    // a custom .ttf/.otf imported from storage, applied at the
    // theme level to ALL Otto-drawn text (not just clock + labels).
    // The Custom option only appears once a font is stored; a
    // malformed file is rejected with a note and the previous
    // choice kept.
    // P5.26 (Satoshi): Default is no longer the system font — it
    // is Otto's bundled default (Satoshi, Regular for body /
    // labels, Medium for clock / headings), so while it is
    // active NO option is selected. System is its own choice
    // now (FontChoice.SYSTEM); Serif / Monospace as before.
    // No "Satoshi" option, no font section naming the default
    // font — the licence forbids offering it as a selectable
    // font (see the plan in workspace/font-modern/).
    val context = LocalContext.current
    val customFontStore = remember { CustomFontStore(context) }
    var customFontName by remember { mutableStateOf(customFontStore.fileName()) }
    var customFontNote by remember { mutableStateOf<String?>(null) }
    val fontImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val imported = customFontStore.importFont(uri)
        if (imported != null) {
            customFontName = imported
            customFontNote = null
            onSettingsChanged(store.setFontChoice(FontChoice.CUSTOM))
            onCustomFontChanged()
        } else {
            customFontNote = "That file is not a usable font — the previous font stays."
        }
    }
    ChoiceRow(
        title = "Font",
        modifier = rowAnchor("fontChoice"),
        options = listOfNotNull(
            ChoiceOption(FontChoice.SYSTEM, "System"),
            ChoiceOption(FontChoice.SERIF, "Serif"),
            ChoiceOption(FontChoice.MONO, "Monospace"),
            customFontName?.let { ChoiceOption(FontChoice.CUSTOM, "Custom ($it)") },
        ),
        selected = settings.fontChoice,
        onSelect = { onSettingsChanged(store.setFontChoice(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    Text(
        text = "Otto's default font is used unless you choose another.",
        color = mutedColor,
        fontSize = 13.sp,
        modifier = Modifier.padding(top = 2.dp),
    )
    ActionRow(
        title = "Reset to default",
        subtitle = "Goes back to Otto's default font.",
        onClick = { onSettingsChanged(store.setFontChoice(FontChoice.DEFAULT)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    ActionRow(
        title = "Import custom font…",
        subtitle = customFontNote ?: "A .ttf or .otf file, applied to all Otto text.",
        onClick = { fontImportLauncher.launch("*/*") },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    if (customFontName != null) {
        ActionRow(
            title = "Remove custom font",
            subtitle = "Goes back to Otto's default font.",
            onClick = {
                customFontStore.clear()
                customFontName = null
                if (settings.fontChoice == FontChoice.CUSTOM) {
                    onSettingsChanged(store.setFontChoice(FontChoice.DEFAULT))
                }
                onCustomFontChanged()
            },
            textColor = textColor,
            mutedColor = mutedColor,
        )
    }

    SettingsSection("Icon pack", textColor)
    // P4.2 (D29): the default pack — "System icons" is the
    // default (no pack, each app keeps its own icon); the chosen
    // pack applies to every app with no per-app override (D30).
    ActionRow(
        title = "Default icon pack",
        subtitle = packSelections[AssignmentSlots.ICON_PACK_DEFAULT]
            ?.let { packLabel(it) } ?: "System icons",
        onClick = { onPackPicker(AssignmentSlots.ICON_PACK_DEFAULT) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    // P4.2 (D31): one picker per surface — each defaults to "Use
    // default pack" (the D29 default); picking a pack overrides
    // the default for that surface only, "System icons" keeps
    // that surface on system icons even when a default is set.
    // Precedence (in the P4 resolver): per-app override >
    // per-surface pack > default pack > system icon.
    val surfaceRows = listOf(
        AssignmentSlots.ICON_PACK_DOCK to "Dock",
        AssignmentSlots.ICON_PACK_DRAWER to "App drawer",
        AssignmentSlots.ICON_PACK_CANVAS to "Home screen",
        AssignmentSlots.ICON_PACK_RAIL to "Rail",
    )
    for ((slot, title) in surfaceRows) {
        val value = packSelections[slot]
        val subtitle = when {
            value == null -> "Use default pack"
            value == ICON_PACK_SYSTEM -> "System icons"
            else -> packLabel(value)
        }
        ActionRow(
            title = title,
            subtitle = subtitle,
            onClick = { onPackPicker(slot) },
            textColor = textColor,
            mutedColor = mutedColor,
        )
    }
    // P5.30 (D152 ABANDONED): the "Icon shape" row was removed —
    // the shape setting did nothing on Robert's pack icons, and
    // the tile fix would not match the UI. No dead setting.
}

/** Home & drawer: clock, search, drawer grid size, hidden apps. */
@Composable
private fun ColumnScope.HomeDrawerRows(
    settings: SettingsState,
    store: SettingsStore,
    onSettingsChanged: (SettingsState) -> Unit,
    hiddenApps: List<HiddenAppEntry>,
    onHiddenAppsClick: () -> Unit,
    onSuggestionsTraceClick: () -> Unit = {},
    onFeedSourcesClick: () -> Unit = {},
    textColor: Color,
    mutedColor: Color,
    rowAnchor: (String) -> Modifier = { Modifier },
) {
    val context = LocalContext.current
    SettingsSection("Clock", textColor)
    ToggleRow(
        title = "Clock box background",
        modifier = rowAnchor("clockBox"),
        subtitle = "The frosted box behind the time.",
        checked = settings.clockBox,
        onCheckedChange = { onSettingsChanged(store.setClockBox(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    ChoiceRow(
        title = "Time format",
        modifier = rowAnchor("clockTimeFormat"),
        options = listOf(
            ChoiceOption(ClockTimeFormat.SYSTEM, "Follow system"),
            ChoiceOption(ClockTimeFormat.H24, "24-hour"),
            ChoiceOption(ClockTimeFormat.H12, "12-hour"),
        ),
        selected = settings.clockTimeFormat,
        onSelect = { onSettingsChanged(store.setClockTimeFormat(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    ToggleRow(
        title = "Show date",
        modifier = rowAnchor("dateOn"),
        subtitle = "The date below the time.",
        checked = settings.dateOn,
        onCheckedChange = { onSettingsChanged(store.setDateOn(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    ChoiceRow(
        title = "Date format",
        modifier = rowAnchor("dateFormat"),
        options = listOf(
            ChoiceOption(DateFormatChoice.FULL, "Full", "Tuesday, 1 December"),
            ChoiceOption(DateFormatChoice.SHORT, "Short", "Tue, 1 Dec"),
            ChoiceOption(DateFormatChoice.NUMERIC, "Numeric", "01/12/2026"),
            ChoiceOption(DateFormatChoice.US, "US", "Dec 1, 2026"),
        ),
        selected = settings.dateFormat,
        onSelect = { onSettingsChanged(store.setDateFormat(it)) },
        enabled = settings.dateOn,
        textColor = textColor,
        mutedColor = mutedColor,
    )
    ToggleRow(
        title = "Show clock",
        modifier = rowAnchor("clockVisible"),
        subtitle = "Turn off to remove the clock entirely.",
        checked = settings.clockVisible,
        onCheckedChange = { onSettingsChanged(store.setClockVisible(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )

    SettingsSection("Search", textColor)
    ToggleRow(
        title = "Search in drawer",
        modifier = rowAnchor("searchOn"),
        subtitle = "The search field at the top of the app drawer.",
        checked = settings.searchOn,
        onCheckedChange = { onSettingsChanged(store.setSearchOn(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    ChoiceRow(
        title = "Search position",
        modifier = rowAnchor("searchPosition"),
        options = listOf(
            ChoiceOption(SearchPosition.TOP, "Top"),
            ChoiceOption(SearchPosition.BOTTOM, "Bottom"),
        ),
        selected = settings.searchPosition,
        onSelect = { onSettingsChanged(store.setSearchPosition(it)) },
        enabled = settings.searchOn,
        textColor = textColor,
        mutedColor = mutedColor,
    )
    // P122 (D49 §4.4): per-source search toggles — each source
    // switchable off individually. All default ON; Apps has no
    // toggle (the search field IS the apps search).
    ToggleRow(
        title = "Contacts in search",
        subtitle = "Contacts appear in drawer search results.",
        checked = settings.contactsSearchOn,
        onCheckedChange = { onSettingsChanged(store.setContactsSearchOn(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
        modifier = rowAnchor("contactsSearchOn"),
    )
    ToggleRow(
        title = "Web shortcuts in search",
        subtitle = "Your web shortcuts appear in drawer search results.",
        checked = settings.shortcutsSearchOn,
        onCheckedChange = { onSettingsChanged(store.setShortcutsSearchOn(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
        modifier = rowAnchor("shortcutsSearchOn"),
    )
    ToggleRow(
        title = "Folders in search",
        subtitle = "Folders appear in drawer search results.",
        checked = settings.foldersSearchOn,
        onCheckedChange = { onSettingsChanged(store.setFoldersSearchOn(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
        modifier = rowAnchor("foldersSearchOn"),
    )
    ToggleRow(
        title = "Settings in search",
        subtitle = "Settings appear in drawer search results.",
        checked = settings.settingsSearchOn,
        onCheckedChange = { onSettingsChanged(store.setSettingsSearchOn(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
        modifier = rowAnchor("settingsSearchOn"),
    )
    ToggleRow(
        title = "Calculator in search",
        subtitle = "Type an expression to see its answer in search results.",
        checked = settings.calculatorSearchOn,
        onCheckedChange = { onSettingsChanged(store.setCalculatorSearchOn(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
        modifier = rowAnchor("calculatorSearchOn"),
    )
    ToggleRow(
        title = "Web search row",
        subtitle = "The row that opens your search in the default browser.",
        checked = settings.webSearchOn,
        onCheckedChange = { onSettingsChanged(store.setWebSearchOn(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
        modifier = rowAnchor("webSearchOn"),
    )

    // P4.3 (D52): the drawer grid size — four choices, default
    // 4x4. The drawer scrolls, so the row count is density
    // (smaller icons, more rows per screen), not pages. The
    // home-canvas icon/widget sizes in the same decision land
    // with the canvas work in P5; the dock is never resized.
    SettingsSection("Grid & sizes", textColor)
    ChoiceRow(
        title = "Drawer grid size",
        modifier = rowAnchor("drawerGridSize"),
        options = listOf(
            ChoiceOption(DrawerGridSize.FOUR_BY_FOUR, "4 × 4"),
            ChoiceOption(DrawerGridSize.FOUR_BY_SIX, "4 × 6"),
            ChoiceOption(DrawerGridSize.FIVE_BY_FIVE, "5 × 5"),
            ChoiceOption(DrawerGridSize.FIVE_BY_SIX, "5 × 6"),
        ),
        selected = settings.drawerGridSize,
        onSelect = { onSettingsChanged(store.setDrawerGridSize(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )

    // P5 (D23/D52 canvas half/D65/D66/D72): the home canvas —
    // its own grid (default 4x4, separate from the drawer), its
    // icon size, snap-to-grid (default on), canvas labels, the
    // page indicator, and the layout lock.
    SettingsSection("Home canvas", textColor)
    ChoiceRow(
        title = "Canvas grid size",
        modifier = rowAnchor("canvasGridSize"),
        options = listOf(
            ChoiceOption(DrawerGridSize.FOUR_BY_FOUR, "4 × 4"),
            ChoiceOption(DrawerGridSize.FOUR_BY_SIX, "4 × 6"),
            ChoiceOption(DrawerGridSize.FIVE_BY_FIVE, "5 × 5"),
            ChoiceOption(DrawerGridSize.FIVE_BY_SIX, "5 × 6"),
        ),
        selected = settings.canvasGridSize,
        onSelect = { onSettingsChanged(store.setCanvasGridSize(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    ChoiceRow(
        title = "Canvas icon size",
        modifier = rowAnchor("canvasIconSize"),
        options = listOf(
            ChoiceOption(CanvasIconSize.SMALL, "Small"),
            ChoiceOption(CanvasIconSize.MEDIUM, "Medium"),
            ChoiceOption(CanvasIconSize.LARGE, "Large"),
        ),
        selected = settings.canvasIconSize,
        onSelect = { onSettingsChanged(store.setCanvasIconSize(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    ToggleRow(
        title = "Show app labels on canvas",
        modifier = rowAnchor("canvasLabels"),
        subtitle = "Labels under canvas icons. Drawer labels stay.",
        checked = settings.canvasLabels,
        onCheckedChange = { onSettingsChanged(store.setCanvasLabels(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    ToggleRow(
        title = "Show page indicator",
        modifier = rowAnchor("pageIndicator"),
        subtitle = "The small line at the bottom of the home space, showing the page.",
        checked = settings.pageIndicator,
        onCheckedChange = { onSettingsChanged(store.setPageIndicator(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    // P5.19 (D129 SUPERSEDED, Robert 2026-12-05 00:30 EST): the
    // 120 fps toggle is GONE — Otto auto-detects the display's
    // current refresh rate on launch and on resume instead.
    // P5.19 (D44): notification badges — the unread count on every
    // app icon, in Otto's frosted language (never red). The grant
    // opens the system's notification-access screen; without it the
    // counts stay empty.
    ToggleRow(
        title = "Notification badges",
        modifier = rowAnchor("badgesOn"),
        subtitle = "Unread counts on app icons, in Otto's frosted style.",
        checked = settings.badgesOn,
        onCheckedChange = { onSettingsChanged(store.setBadgesOn(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    if (settings.badgesOn && !hasNotificationAccess(LocalContext.current)) {
        ActionRow(
            title = "Grant notification access",
            subtitle = "Otto needs notification access to count unread notifications.",
            onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
                )
            },
            textColor = textColor,
            mutedColor = mutedColor,
        )
    }
    // P101 (D158): the suggestions Settings rows are HIDDEN until
    // the D148 fix lands post-release — the toggle, the grant row,
    // the order choice and the new-apps-first toggle all sit behind
    // SUGGESTIONS_VISIBLE (false). The code, the rankers and the
    // stored setting are untouched; the toggle returns with the
    // D148 fix as a one-line flip. P102 (F4): the trace row is
    // HIDDEN inside this gate too (it was outside it, visible as
    // diagnostics) — it returns with the D148 fix, when the trace
    // is needed on-device to verify the fix. The code stays.
    if (SUGGESTIONS_VISIBLE) {
        // P5.19 (D50): app suggestions — the apps you use most, ranked
        // by the Rust core, as a row at the top of the drawer. OFF by
        // default; the grant opens the system's usage-access screen.
        // Usage data never leaves the phone.
        ToggleRow(
            title = "App suggestions",
            modifier = rowAnchor("suggestionsOn"),
            subtitle = "Your most-used apps at the top of the drawer. Off by default.",
            checked = settings.suggestionsOn,
            onCheckedChange = { onSettingsChanged(store.setSuggestionsOn(it)) },
            textColor = textColor,
            mutedColor = mutedColor,
        )
        if (settings.suggestionsOn && !hasUsageAccess(LocalContext.current)) {
            ActionRow(
                title = "Allow usage access",
                subtitle = "Otto ranks suggestions from your recent app use. Usage data stays on your phone.",
                onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS),
                    )
                },
                textColor = textColor,
                mutedColor = mutedColor,
            )
        }
        // P5.22 (D142): the suggestions mode — Most Used or Recently
        // Used, the user's pick. Recently Used is the ranking the row
        // has always shown.
        if (settings.suggestionsOn) {
            ChoiceRow(
                title = "Suggestions order",
                modifier = rowAnchor("suggestionsMode"),
                options = listOf(
                    ChoiceOption(SuggestionsMode.MOST_USED, "Most used"),
                    ChoiceOption(SuggestionsMode.RECENTLY_USED, "Recently used"),
                ),
                selected = settings.suggestionsMode,
                onSelect = { onSettingsChanged(store.setSuggestionsMode(it)) },
                textColor = textColor,
                mutedColor = mutedColor,
            )
            // P5.22 (D143) + P5.25 (D148): newly installed apps first
            // in the row — new UNOPENED apps only (installed within
            // the last 7 days, never launched). Once opened, an app
            // falls into its normal ranking.
            ToggleRow(
                title = "New apps first",
                modifier = rowAnchor("suggestionsNewAppsFirst"),
                subtitle = "Put new unopened apps installed in the last 7 days at the front of the suggestions row.",
                checked = settings.suggestionsNewAppsFirst,
                onCheckedChange = { onSettingsChanged(store.setSuggestionsNewAppsFirst(it)) },
                textColor = textColor,
                mutedColor = mutedColor,
            )
    }
        // P5.26 (item 2): the suggestions trace — the last ranking,
        // readable on the phone. Robert cannot do logcats; the logcat
        // trace stays, this is the copy he can actually read. P102
        // (F4): HIDDEN inside the SUGGESTIONS_VISIBLE gate with the
        // other suggestions rows (it was outside the gate, visible)
        // — the page branch below becomes unreachable while hidden;
        // it is left in place, ungated, and returns with the D148
        // fix as the same one-line flip. The content composable,
        // the state and the strings stay in the APK by design.
        ActionRow(
            title = "Suggestions trace",
            subtitle = "The last ranking: mode, usage, both rankers' orders, and the row",
            onClick = onSuggestionsTraceClick,
            textColor = textColor,
            mutedColor = mutedColor,
        )
    }
    ToggleRow(
        title = "Otto Feed",
        modifier = rowAnchor("feedOn"),
        subtitle = "Swipe left from home for headlines from the sources you pick.",
        checked = settings.feedOn,
        onCheckedChange = { onSettingsChanged(store.setFeedOn(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    // P134: the feed sources row — the picker on its own page.
    ActionRow(
        title = "Feed sources",
        subtitle = "News sources, your own RSS, favourite teams",
        onClick = onFeedSourcesClick,
        textColor = textColor,
        mutedColor = mutedColor,
    )
    ToggleRow(
        title = "Lock layout",
        modifier = rowAnchor("layoutLocked"),
        subtitle = "Stops canvas apps and widgets being moved or removed accidentally.",
        checked = settings.layoutLocked,
        onCheckedChange = { onSettingsChanged(store.setLayoutLocked(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    // P5.15 (D121): the global rounded-corners toggle is REMOVED
    // — rounded corners are a per-widget toggle in each widget's
    // long-press menu now (next to Resize), OFF by default for
    // every widget. The global toggle also rounded widgets that
    // already round their own corners (Robert, 2026-12-04 14:03
    // EST) — the per-widget form leaves those alone.

    SettingsSection("Hidden apps", textColor)
    // P4.9 (audit shot 4): the list lives on its own page now —
    // this row only opens it. Tapping it shows icon + name + Unhide
    // per entry, never the raw package/activity text inline here.
    ActionRow(
        title = "Hidden apps",
        subtitle = if (hiddenApps.isEmpty()) {
            "No hidden apps."
        } else if (hiddenApps.size == 1) {
            "1 hidden app."
        } else {
            "${hiddenApps.size} hidden apps."
        },
        onClick = onHiddenAppsClick,
        textColor = textColor,
        mutedColor = mutedColor,
    )
}

/** P4.9 (audit shot 4): the Hidden apps page — one row per hidden
 * app: its icon, its name, Unhide. An app no longer installed has
 * no icon; its first letter stands in, never the raw id. */
@Composable
private fun ColumnScope.HiddenAppsRows(
    hiddenApps: List<HiddenAppEntry>,
    onUnhideApp: (String) -> Unit,
    textColor: Color,
    mutedColor: Color,
) {
    if (hiddenApps.isEmpty()) {
        Text(
            text = "No hidden apps.",
            color = mutedColor,
            fontSize = 16.sp,
            modifier = Modifier.padding(vertical = 10.dp),
        )
        return
    }
    for (entry in hiddenApps) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (entry.icon != null) {
                Image(
                    bitmap = entry.icon,
                    contentDescription = null,
                    modifier = Modifier.size(40.dp),
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .border(1.dp, textColor.copy(alpha = 0.3f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = entry.label.firstOrNull()?.toString() ?: "?",
                        color = textColor,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Spacer(modifier = Modifier.width(16.dp))
            Text(
                text = entry.label,
                color = textColor,
                fontSize = 16.sp,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { onUnhideApp(entry.id) }) {
                Text(text = "Unhide", fontSize = 14.sp)
            }
        }
    }
}

/** P6 (bug report, Robert 2026-12-06 12:13–12:14 EST): the
 * in-app bug report form, on its own page under Apps & system. It
 * asks for the device name (pre-filled from the device, editable),
 * a description of the problem, and any other relevant details.
 * The app version, Android version and device model are included
 * automatically. Sending opens the email app with the report
 * ready to send — the destination address is the default
 * recipient only and is NEVER shown in the app. */
@Composable
private fun ColumnScope.BugReportContent(
    textColor: Color,
    mutedColor: Color,
    onSent: () -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    // The user-set device name (API 25+), falling back to the
    // model when the device has no name set.
    val defaultDeviceName = remember {
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            ?: Build.MODEL
    }
    var deviceName by remember { mutableStateOf(defaultDeviceName) }
    var description by remember { mutableStateOf("") }
    var otherDetails by remember { mutableStateOf("") }
    Text(
        text = "Report a bug",
        color = textColor,
        fontSize = 17.sp,
        fontWeight = FontWeight.SemiBold,
    )
    Text(
        text = "Describe what went wrong and we will look into it.",
        color = mutedColor,
        fontSize = 13.sp,
        modifier = Modifier.padding(top = 2.dp, bottom = 12.dp),
    )
    Text(
        text = "Device name",
        color = textColor,
        fontSize = 14.sp,
        modifier = Modifier.padding(bottom = 4.dp),
    )
    OutlinedTextField(
        value = deviceName,
        onValueChange = { deviceName = it },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = textColor,
            unfocusedTextColor = textColor,
            focusedBorderColor = textColor,
            unfocusedBorderColor = textColor.copy(alpha = 0.4f),
            cursorColor = textColor,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
    Text(
        text = "What happened?",
        color = textColor,
        fontSize = 14.sp,
        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
    )
    OutlinedTextField(
        value = description,
        onValueChange = { description = it },
        minLines = 3,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = textColor,
            unfocusedTextColor = textColor,
            focusedBorderColor = textColor,
            unfocusedBorderColor = textColor.copy(alpha = 0.4f),
            cursorColor = textColor,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
    Text(
        text = "Anything else that might help?",
        color = textColor,
        fontSize = 14.sp,
        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
    )
    OutlinedTextField(
        value = otherDetails,
        onValueChange = { otherDetails = it },
        minLines = 2,
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = textColor,
            unfocusedTextColor = textColor,
            focusedBorderColor = textColor,
            unfocusedBorderColor = textColor.copy(alpha = 0.4f),
            cursorColor = textColor,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
    Text(
        text = "Included automatically: Otto Launcher ${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE}) · Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}",
        color = mutedColor,
        fontSize = 13.sp,
        modifier = Modifier.padding(top = 12.dp),
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp),
        horizontalArrangement = Arrangement.End,
    ) {
        TextButton(onClick = onCancel) {
            Text(text = "Cancel", color = mutedColor)
        }
        TextButton(
            onClick = {
                val body = buildString {
                    appendLine("Device name: ${deviceName.trim()}")
                    appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
                    appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                    appendLine("Otto Launcher: ${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})")
                    appendLine()
                    appendLine("What happened:")
                    appendLine(description.trim())
                    if (otherDetails.isNotBlank()) {
                        appendLine()
                        appendLine("Other details:")
                        appendLine(otherDetails.trim())
                    }
                }
                // The destination is the default recipient only —
                // it is never shown in the app.
                val intent = Intent(
                    Intent.ACTION_SENDTO,
                    Uri.parse("mailto:ottodev.reports@yahoo.com"),
                ).apply {
                    putExtra(Intent.EXTRA_SUBJECT, "Otto Launcher bug report")
                    putExtra(Intent.EXTRA_TEXT, body)
                }
                try {
                    context.startActivity(Intent.createChooser(intent, "Send bug report"))
                    onSent()
                } catch (_: android.content.ActivityNotFoundException) {
                    // No email app installed — stay on the form.
                }
            },
            enabled = description.isNotBlank(),
        ) {
            Text(text = "Send report", color = textColor)
        }
    }
}

/** Dock & rail: dock display, centre no icon, rail. */
@Composable
private fun ColumnScope.DockRailRows(
    settings: SettingsState,
    store: SettingsStore,
    onSettingsChanged: (SettingsState) -> Unit,
    textColor: Color,
    mutedColor: Color,
    rowAnchor: (String) -> Modifier = { Modifier },
) {
    SettingsSection("Dock display", textColor)
    ChoiceRow(
        title = "Dock display",
        modifier = rowAnchor("dockDisplay"),
        options = listOf(
            ChoiceOption(DockDisplayMode.ICON, "Icons"),
            ChoiceOption(DockDisplayMode.LABEL, "Labels"),
            ChoiceOption(DockDisplayMode.NO_ICON, "No icon"),
        ),
        selected = settings.dockDisplay,
        onSelect = { onSettingsChanged(store.setDockDisplay(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    ToggleRow(
        title = "Centre button: no icon",
        modifier = rowAnchor("centreNoIcon"),
        subtitle = "The centre button alone shows no icon, whatever the dock display is.",
        checked = settings.centreNoIcon,
        onCheckedChange = { onSettingsChanged(store.setCentreNoIcon(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )

    SettingsSection("Rail", textColor)
    ToggleRow(
        title = "Auto-hide rail",
        modifier = rowAnchor("railAutoHide"),
        subtitle = "The rail slides away and returns with an edge swipe; hides again after about 4 seconds.",
        checked = settings.railAutoHide,
        onCheckedChange = { onSettingsChanged(store.setRailAutoHide(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    ToggleRow(
        title = "Show rail",
        modifier = rowAnchor("railVisible"),
        subtitle = "Turn off to remove the rail entirely — use the long-press home menu to get back here.",
        checked = settings.railVisible,
        onCheckedChange = { onSettingsChanged(store.setRailVisible(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
}

/** Sound & haptics: haptics, audio click. */
@Composable
private fun ColumnScope.SoundHapticsRows(
    settings: SettingsState,
    store: SettingsStore,
    onSettingsChanged: (SettingsState) -> Unit,
    textColor: Color,
    mutedColor: Color,
    rowAnchor: (String) -> Modifier = { Modifier },
) {
    SettingsSection("Haptics", textColor)
    ToggleRow(
        title = "Haptics",
        modifier = rowAnchor("hapticsOn"),
        subtitle = "Dock buttons only — Talk, centre, empty button, softkeys.",
        checked = settings.hapticsOn,
        onCheckedChange = { onSettingsChanged(store.setHapticsOn(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    ToggleRow(
        title = "Audio click",
        modifier = rowAnchor("audioClick"),
        subtitle = "A short click with each dock press. Off by default; silent when the phone is silent.",
        checked = settings.audioClick,
        onCheckedChange = { onSettingsChanged(store.setAudioClick(it)) },
        enabled = settings.hapticsOn,
        textColor = textColor,
        mutedColor = mutedColor,
    )
    // P102 (F3): the per-button Try-it preview rows are REMOVED
    // (Robert, 2026-12-06) — the rows only fired their press
    // effect, changed no setting, and nothing depended on them.
    // Haptics and click sounds themselves are untouched.
}

/** Apps & system: app defaults, system bars, about. */
@Composable
private fun ColumnScope.AppsSystemRows(
    settings: SettingsState,
    store: SettingsStore,
    onSettingsChanged: (SettingsState) -> Unit,
    defaultAppLabels: Map<DefaultAppKind, String>,
    onDefaultAppClick: (DefaultAppKind) -> Unit,
    onDefaultAppReset: (DefaultAppKind) -> Unit,
    // P6 (bug report): opens the in-app report form.
    onReportBugClick: () -> Unit,
    textColor: Color,
    mutedColor: Color,
    rowAnchor: (String) -> Modifier = { Modifier },
) {
    SettingsSection("App defaults", textColor)
    // D20: each default set separately — the apps opened by
    // tapping the time, tapping the date, and Talk. Tapping a row
    // opens the picker; Reset clears the remembered choice back
    // to the system default.
    for (kind in DefaultAppKind.entries) {
        val label = when (kind) {
            DefaultAppKind.CLOCK -> "Clock app"
            DefaultAppKind.CALENDAR -> "Calendar app"
            DefaultAppKind.PHONE -> "Phone app"
        }
        ActionRow(
            title = label,
            subtitle = defaultAppLabels[kind] ?: "System default",
            onClick = { onDefaultAppClick(kind) },
            resetVisible = defaultAppLabels[kind] != null,
            onReset = { onDefaultAppReset(kind) },
            textColor = textColor,
            mutedColor = mutedColor,
        )
    }

    SettingsSection("System bars", textColor)
    ToggleRow(
        title = "Hide navigation bars",
        modifier = rowAnchor("navBarsHidden"),
        subtitle = "Navigation bars stay hidden; turn off to show them.",
        checked = settings.navBarsHidden,
        onCheckedChange = { onSettingsChanged(store.setNavBarsHidden(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    ToggleRow(
        title = "Show status bar",
        modifier = rowAnchor("statusBarVisible"),
        subtitle = "Turn off to hide the status bar.",
        checked = settings.statusBarVisible,
        onCheckedChange = { onSettingsChanged(store.setStatusBarVisible(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )

    SettingsSection("About", textColor)
    Text(
        text = "Otto Launcher",
        color = textColor,
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 4.dp),
    )
    Text(
        text = "Version ${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})",
        color = mutedColor,
        fontSize = 14.sp,
        modifier = Modifier.padding(top = 4.dp),
    )
    // P105 (in-app updater, Robert 2026-12-06 17:45 EST + Q2–Q8
    // answers 2026-12-06 ~23:22–23:27 EST): "Check for updates" —
    // manual by default, automatic behind the toggle below (Q2);
    // the state line reads Up to date / Update available —
    // <version> / Couldn't check / No connection (Q3); the
    // available state shows the update's contents — features
    // listed, fixes/maintenance as one "maintenance" line; the
    // download shows in-app progress (Q4); installing needs the
    // unknown-sources permission — explained + deep-linked here
    // when not granted (Q5), offered in onboarding too; published
    // releases only (Q6); Otto only (Q7); a failed download or a
    // bad SHA shows a message with a retry, never silent (Q8).
    // The download/install path and the contents display cannot
    // be device-proved on 1.1.0 itself — no newer release exists
    // yet — so they are code-verified here and device-proved at
    // 1.2.0, the first newer release. A download started here is
    // cancelled if
    // Settings closes first (in-app progress implies staying in
    // Settings).
    val updateContext = LocalContext.current
    val updateScope = rememberCoroutineScope()
    var updateState by remember { mutableStateOf<UpdateUiState>(UpdateUiState.Idle) }
    fun runUpdateCheck() {
        if (updateState is UpdateUiState.Checking ||
            updateState is UpdateUiState.Downloading
        ) return
        updateState = UpdateUiState.Checking
        updateScope.launch {
            updateState = when (val result = checkForUpdate(updateContext, BuildConfig.VERSION_NAME)) {
                is UpdateCheck.Available -> UpdateUiState.Available(result.info)
                is UpdateCheck.UpToDate -> UpdateUiState.UpToDate(result.version)
                is UpdateCheck.Failed -> UpdateUiState.CheckFailed(result.offline, result.reason)
            }
        }
    }
    fun runUpdateDownload(info: UpdateInfo) {
        updateState = UpdateUiState.Downloading(info, 0f)
        updateScope.launch {
            val result = downloadUpdate(updateContext, info) { progress ->
                val current = updateState
                if (current is UpdateUiState.Downloading) {
                    updateState = current.copy(progress = progress)
                }
            }
            val file = result.file
            updateState = if (file != null) UpdateUiState.ReadyToInstall(info, file)
            else UpdateUiState.DownloadFailed(info, result.reason)
        }
    }
    fun runUpdateInstall(info: UpdateInfo, file: File) {
        if (!canInstallPackages(updateContext)) {
            updateState = UpdateUiState.NeedsPermission(info, file)
            return
        }
        // P140: an installer launch failure is a visible state
        // with its reason, never silent.
        val failure = installUpdate(updateContext, file)
        if (failure != null) {
            updateState = UpdateUiState.InstallFailed(info, file, failure)
        }
    }
    // Q2: automatic checking — when the toggle is on, a check
    // runs when the About page opens, and when the toggle is
    // flipped on. Manual by default.
    LaunchedEffect(settings.updateAutoCheck) {
        if (settings.updateAutoCheck) runUpdateCheck()
    }
    val updateSubtitle = when (val s = updateState) {
        UpdateUiState.Idle -> "Tap to check for the latest version"
        UpdateUiState.Checking -> "Checking…"
        is UpdateUiState.UpToDate -> "Up to date — latest published is ${s.version}"
        is UpdateUiState.Available -> "Update available — ${s.info.version}"
        is UpdateUiState.CheckFailed -> "Couldn't check: ${s.reason} — tap to retry"
        is UpdateUiState.Downloading -> "Downloading… ${(s.progress * 100).toInt()}%"
        is UpdateUiState.ReadyToInstall -> "Ready to install"
        is UpdateUiState.DownloadFailed -> "Download failed: ${s.reason} — tap to retry"
        is UpdateUiState.NeedsPermission -> "Ready to install"
        is UpdateUiState.InstallFailed -> "Install didn't start: ${s.reason} — tap to retry"
    }
    ActionRow(
        title = "Check for updates",
        subtitle = updateSubtitle,
        onClick = {
            when (val s = updateState) {
                is UpdateUiState.Downloading, UpdateUiState.Checking -> Unit
                is UpdateUiState.ReadyToInstall -> runUpdateInstall(s.info, s.file)
                is UpdateUiState.InstallFailed -> runUpdateInstall(s.info, s.file)
                is UpdateUiState.DownloadFailed -> runUpdateDownload(s.info)
                else -> runUpdateCheck()
            }
        },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    ToggleRow(
        title = "Check automatically",
        modifier = rowAnchor("updateAutoCheck"),
        subtitle = "Check for updates when Settings opens.",
        checked = settings.updateAutoCheck,
        onCheckedChange = { onSettingsChanged(store.setUpdateAutoCheck(it)) },
        textColor = textColor,
        mutedColor = mutedColor,
    )
    // The available state's contents + actions: features listed,
    // fixes/maintenance as one "maintenance" line (Q3), Download
    // with in-app progress (Q4), Install with the permission
    // explain + Settings deep link when needed (Q5), retry on a
    // failed download (Q8).
    val updateDetails: UpdateInfo? = when (val s = updateState) {
        is UpdateUiState.Available -> s.info
        is UpdateUiState.Downloading -> s.info
        is UpdateUiState.ReadyToInstall -> s.info
        is UpdateUiState.DownloadFailed -> s.info
        is UpdateUiState.NeedsPermission -> s.info
        is UpdateUiState.InstallFailed -> s.info
        else -> null
    }
    if (updateDetails != null) {
        Column(modifier = Modifier.padding(top = 4.dp, bottom = 8.dp)) {
            Text(
                text = "What's new in ${updateDetails.version}:",
                color = textColor,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            for (feature in updateDetails.features) {
                Text(
                    text = "• $feature",
                    color = mutedColor,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (updateDetails.hasMaintenance) {
                Text(
                    text = "• Maintenance",
                    color = mutedColor,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            when (val s = updateState) {
                is UpdateUiState.Available -> TextButton(onClick = { runUpdateDownload(updateDetails) }) {
                    Text("Download", fontSize = 14.sp)
                }
                is UpdateUiState.Downloading -> Text(
                    text = "Downloading… ${(s.progress * 100).toInt()}%",
                    color = mutedColor,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
                is UpdateUiState.ReadyToInstall -> TextButton(onClick = { runUpdateInstall(updateDetails, s.file) }) {
                    Text("Install", fontSize = 14.sp)
                }
                is UpdateUiState.NeedsPermission -> {
                    Text(
                        text = "Otto needs permission to install updates. Allow it in Settings, then tap Install again.",
                        color = mutedColor,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    TextButton(onClick = { openInstallUnknownSourcesSettings(updateContext) }) {
                        Text("Open Settings", fontSize = 14.sp)
                    }
                    TextButton(onClick = { runUpdateInstall(updateDetails, s.file) }) {
                        Text("Install", fontSize = 14.sp)
                    }
                }
                is UpdateUiState.DownloadFailed -> {
                    Text(
                        text = "Download failed: ${s.reason}",
                        color = mutedColor,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    TextButton(onClick = { runUpdateDownload(updateDetails) }) {
                        Text("Retry download", fontSize = 14.sp)
                    }
                }
                is UpdateUiState.InstallFailed -> {
                    Text(
                        text = "Install didn't start: ${s.reason}",
                        color = mutedColor,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    TextButton(onClick = { runUpdateInstall(updateDetails, s.file) }) {
                        Text("Install", fontSize = 14.sp)
                    }
                }
                else -> Unit
            }
        }
    }
    // P6 (bug report, Robert 2026-12-06 12:13–12:14 EST): a row
    // that opens the in-app report form. The destination address
    // is NOT shown here — it is only the default destination of
    // the email the form sends.
    ActionRow(
        title = "Report a bug",
        subtitle = "Tell us what went wrong",
        onClick = onReportBugClick,
        textColor = textColor,
        mutedColor = mutedColor,
    )
    // P5.27 (D151): the Satoshi credit line is GONE from the app
    // (Robert 2026-12-05 20:40 EST) — it stays in the GitHub README
    // only. The credit is optional under the ITF Free Font License.
    Spacer(modifier = Modifier.height(8.dp))
}

/** One settings option in a ChoiceRow. */
private data class ChoiceOption<T>(val value: T, val label: String, val sublabel: String? = null)

@Composable
private fun SettingsSection(title: String, color: Color) {
    // P4.10 (item 5 finding — the section-header accent washout):
    // the header follows the mode (the caller's text colour), not
    // the dynamic accent — the accent over a red flower wallpaper
    // is red itself, and red-on-red washed every header out. The
    // subtitles already use the mode grey (mutedColor) and read
    // fine; the headers now do the same.
    Text(
        text = title,
        color = color,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    textColor: Color,
    mutedColor: Color,
    // P122 (D49 §4.3): the search jump anchor — the row records its
    // offset when this is rowAnchor("<setting key>").
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp)
            .then(modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = if (enabled) textColor else mutedColor,
                fontSize = 16.sp,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    color = mutedColor,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun <T> ChoiceRow(
    title: String,
    options: List<ChoiceOption<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    enabled: Boolean = true,
    textColor: Color,
    mutedColor: Color,
    // P122 (D49 §4.3): the search jump anchor — see ToggleRow.
    modifier: Modifier = Modifier,
) {
    // P5.26 (item 5 — Robert's P5.25 re-test: Material You adds
    // a background to the option rows and it shouldn't): the
    // selected option row carries NO fill — the radio indicator
    // alone marks the selection, matching Neutral/Slate. The
    // P5.25 primaryContainer fill is gone from option rows;
    // the other Material You accent spots (letter-slider
    // current letter, dock pressed tint) stay.
    Column(modifier = Modifier.padding(vertical = 6.dp).then(modifier)) {
        Text(
            text = title,
            color = if (enabled) textColor else mutedColor,
            fontSize = 16.sp,
            modifier = Modifier.padding(vertical = 4.dp),
        )
        for (option in options) {
            val isSelected = option.value == selected
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = enabled) { onSelect(option.value) }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(
                    selected = isSelected,
                    onClick = null,
                    enabled = enabled,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text(
                        text = option.label,
                        color = if (enabled) textColor else mutedColor,
                        fontSize = 15.sp,
                    )
                    if (option.sublabel != null) {
                        Text(
                            text = option.sublabel,
                            color = mutedColor,
                            fontSize = 13.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionRow(
    title: String,
    subtitle: String,
    onClick: (() -> Unit)?,
    resetVisible: Boolean = false,
    resetLabel: String = "Reset",
    onReset: (() -> Unit)? = null,
    textColor: Color,
    mutedColor: Color,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = textColor,
                fontSize = 16.sp,
            )
            Text(
                text = subtitle,
                color = mutedColor,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        if (resetVisible && onReset != null) {
            TextButton(onClick = onReset) {
                Text(text = resetLabel, fontSize = 14.sp)
            }
        }
    }
}

/** P102 (F3): the preview-row composable is REMOVED with the five
 * preview rows (see SoundHapticsRows) — nothing else used it. */
