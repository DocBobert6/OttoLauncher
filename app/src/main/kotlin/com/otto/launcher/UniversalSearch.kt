package com.otto.launcher

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.provider.ContactsContract
import android.util.Log
import com.otto.core.DrawerFolder
import com.otto.core.SearchEntry
import com.otto.core.ottoSearchLabels
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Universal search (P122, D49): the data layer. No composables in
 * this file — the rows live in UniversalSearchUi.kt, the query flow
 * in Drawer.kt.
 *
 * Sources, in the fixed section order: Apps, Contacts, Web
 * shortcuts, Folders, Settings, Calculator, then the web row last.
 * Within each section the Rust rule holds (prefix first, then
 * substring, alphabetical inside each group) — every source ranks
 * through otto_search_labels. Empty sections are omitted; the web
 * row is the only row that shows for every non-blank query.
 */

/** One contact row for universal search: id, display name, number. */
data class SearchContact(
    val id: String,
    val displayName: String,
    val number: String,
)

/** One settings-search entry: the row's title as shown in Settings,
 * and the setting key it jumps to. Built from the actual rows in
 * SettingsScreen.kt — every ToggleRow/ChoiceRow gets an entry; the
 * target is always a real key in SettingsStore.kt. */
data class SettingSearchEntry(
    val id: String,
    val label: String,
)

/** The per-source search toggles (P122, D49 §4.4), read from
 * SettingsState. All default ON. Apps has NO toggle — the search
 * field IS the apps search, and a switch that empties its core
 * would be a footgun. */
data class SearchToggles(
    val contactsSearchOn: Boolean = true,
    val shortcutsSearchOn: Boolean = true,
    val foldersSearchOn: Boolean = true,
    val settingsSearchOn: Boolean = true,
    val calculatorSearchOn: Boolean = true,
    val webSearchOn: Boolean = true,
)

/** One result row, in whichever section it belongs to. */
sealed interface UniversalSearchItem {
    data class App(val app: DrawerApp) : UniversalSearchItem
    data class Contact(val contact: SearchContact) : UniversalSearchItem
    data class Shortcut(val app: DrawerApp) : UniversalSearchItem
    data class Folder(val folder: DrawerFolder) : UniversalSearchItem
    data class Setting(val entry: SettingSearchEntry) : UniversalSearchItem
    data class Calculator(val expression: String, val result: String) : UniversalSearchItem
    data class Web(val query: String) : UniversalSearchItem
    /** The Contacts section's quiet line when the permission is not
     * granted — `Contacts need permission — tap to allow`. */
    data object ContactsPermissionNote : UniversalSearchItem
}

/** One section of results. A null title renders no header — the
 * web row is a lone row, not a section. */
data class UniversalSearchSection(
    val title: String?,
    val items: List<UniversalSearchItem>,
)

/**
 * The contacts query (P122, D49 §4.1): ONE ContentResolver.query
 * on CommonDataKinds.Phone.CONTENT_URI, lean projection (CONTACT_ID,
 * DISPLAY_NAME, NUMBER), no photo blobs, on Dispatchers.IO, inside
 * a `use` block. Dedupe in memory: one row per contact id, first
 * number wins (distinctBy, in query order). The caller caches the
 * returned list (cachedContacts in Drawer.kt) and refreshes it on
 * drawer open — NEVER re-query per keystroke; the ranking runs per
 * keystroke over the cached list, not the provider.
 */
suspend fun loadUniversalSearchContacts(context: Context): List<SearchContact> =
    withContext(Dispatchers.IO) {
        val rows = ArrayList<Triple<String, String, String>>()
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                ),
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} COLLATE LOCALIZED ASC",
            )?.use { cursor ->
                val idCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                val nameCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numberCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val id = cursor.getString(idCol) ?: continue
                    val name = cursor.getString(nameCol)?.takeIf { it.isNotBlank() } ?: continue
                    val number = cursor.getString(numberCol) ?: ""
                    rows.add(Triple(id, name, number))
                }
            }
        }.onFailure {
            Log.w("Otto", "Universal search contacts query failed: $it")
        }
        rows.distinctBy { it.first }.map { SearchContact(id = it.first, displayName = it.second, number = it.third) }
    }

/** Rank [entries] for [query] through the Rust core — the one
 * matcher every source shares. A Rust failure ranks nothing
 * rather than showing an unranked list. */
private fun rankByLabel(entries: List<SearchEntry>, query: String): List<SearchEntry> =
    runCatching { ottoSearchLabels(entries, query) }.getOrNull() ?: emptyList()

/**
 * The calculator (P122, D49 §4.2): a small hand-written
 * recursive-descent evaluator. Grammar: digits, `.`, `+ - * /`,
 * parentheses, whitespace. No `%`, no `^`, no functions, no new
 * dependency. Returns the trimmed result (`12*8` → `96`,
 * `10/4` → `2.5`), or null when the query is not a clean
 * expression containing at least one operator, when it does not
 * parse, or on division by zero — invalid input produces NO row,
 * never an error row.
 */
fun evaluateSearchExpression(raw: String): String? {
    // P123 (F69): normalize before the guards, so "12 times 8" ->
    // "12*8" passes both: word operators (longest phrases first,
    // word boundaries, case-insensitive) and x/X between operands.
    // A bare "x" or a word with no numbers still produces NO row:
    // the normalized text either fails the char guard or fails to
    // parse, and invalid input never produces an error row.
    val text = normalizeSearchExpression(raw)
    if (text.isEmpty()) return null
    if (text.any { it !in "0123456789.+-*/() \t" }) return null
    if (text.none { it == '+' || it == '-' || it == '*' || it == '/' }) return null
    val value = runCatching { ExpressionParser(text).parse() }.getOrNull() ?: return null
    if (!value.isFinite()) return null
    return formatSearchResult(value)
}

/**
 * P123 (F69): the calculator's word + x normalization. Word
 * operators, longest phrases first: "multiplied by" -> *, "divided
 * by" -> /, "divide by" -> /, "times" -> *, "plus" -> +, "add" -> +,
 * "minus" -> -, "subtract" -> -. "x"/"X" between operands -> *.
 * "/" is already in the grammar (parseProduct) — verified, not
 * changed: 12/3 = 4.
 */
private fun normalizeSearchExpression(raw: String): String {
    var text = raw.trim()
    for ((word, op) in WORD_OPERATORS) {
        text = Regex("\\b$word\\b", RegexOption.IGNORE_CASE).replace(text, op)
    }
    // x/X only between operands (digits, with optional spaces) —
    // a bare "x" is left alone and the char guard rejects it.
    text = Regex("(?i)(?<=\\d)\\s*x\\s*(?=\\d)").replace(text, "*")
    return text
}

/** P123 (F69): word operators, longest phrases first. */
private val WORD_OPERATORS = listOf(
    "multiplied by" to "*",
    "divided by" to "/",
    "divide by" to "/",
    "times" to "*",
    "plus" to "+",
    "add" to "+",
    "minus" to "-",
    "subtract" to "-",
)

private fun formatSearchResult(value: Double): String {
    if (value.isFinite() && kotlin.math.abs(value) < 1e15) {
        val asLong = value.toLong()
        if (value == asLong.toDouble()) return asLong.toString()
    }
    val text = value.toString()
    return if ('E' in text || 'e' in text) text else text.trimEnd('0').trimEnd('.')
}

/** Recursive-descent parser for evaluateSearchExpression. */
private class ExpressionParser(private val text: String) {
    private var pos = 0

    fun parse(): Double {
        val value = parseSum()
        skipWhitespace()
        if (pos != text.length) throw IllegalArgumentException("trailing input")
        return value
    }

    private fun skipWhitespace() {
        while (pos < text.length && text[pos].isWhitespace()) pos++
    }

    private fun parseSum(): Double {
        var value = parseProduct()
        while (true) {
            skipWhitespace()
            when {
                pos < text.length && text[pos] == '+' -> {
                    pos++
                    value += parseProduct()
                }
                pos < text.length && text[pos] == '-' -> {
                    pos++
                    value -= parseProduct()
                }
                else -> return value
            }
        }
    }

    private fun parseProduct(): Double {
        var value = parseUnary()
        while (true) {
            skipWhitespace()
            when {
                pos < text.length && text[pos] == '*' -> {
                    pos++
                    value *= parseUnary()
                }
                pos < text.length && text[pos] == '/' -> {
                    pos++
                    val divisor = parseUnary()
                    if (divisor == 0.0) throw IllegalArgumentException("division by zero")
                    value /= divisor
                }
                else -> return value
            }
        }
    }

    private fun parseUnary(): Double {
        skipWhitespace()
        if (pos < text.length && text[pos] == '-') {
            pos++
            return -parseUnary()
        }
        if (pos < text.length && text[pos] == '+') {
            pos++
            return parseUnary()
        }
        return parsePrimary()
    }

    private fun parsePrimary(): Double {
        skipWhitespace()
        if (pos < text.length && text[pos] == '(') {
            pos++
            val value = parseSum()
            skipWhitespace()
            if (pos >= text.length || text[pos] != ')') throw IllegalArgumentException("unclosed paren")
            pos++
            return value
        }
        val start = pos
        var seenDot = false
        while (pos < text.length && (text[pos].isDigit() || text[pos] == '.')) {
            if (text[pos] == '.') {
                if (seenDot) throw IllegalArgumentException("two dots")
                seenDot = true
            }
            pos++
        }
        if (pos == start) throw IllegalArgumentException("expected number")
        return text.substring(start, pos).toDouble()
    }
}

/**
 * The static settings list (P122, D49 §4.3): every
 * ToggleRow/ChoiceRow in SettingsScreen.kt, across all six
 * categories (Appearance; Home & drawer; Dock & rail; Sound &
 * haptics; Apps & system; Backup & restore has no rows). Each
 * entry's id is the setting key its row writes — a real key in
 * SettingsStore.kt — so a tap can jump to that row.
 */
fun universalSearchSettingsEntries(): List<SettingSearchEntry> = listOf(
    // Appearance
    SettingSearchEntry(id = "theme", label = "Theme"),
    SettingSearchEntry(id = "themeFamily", label = "Colour theme"),
    SettingSearchEntry(id = "strength", label = "Colour strength"),
    SettingSearchEntry(id = "dimming", label = "Dim wallpaper in dark mode"),
    SettingSearchEntry(id = "fontChoice", label = "Font"),
    // Home & drawer — Clock
    SettingSearchEntry(id = "clockBox", label = "Clock box background"),
    SettingSearchEntry(id = "clockTimeFormat", label = "Time format"),
    SettingSearchEntry(id = "dateOn", label = "Show date"),
    SettingSearchEntry(id = "dateFormat", label = "Date format"),
    SettingSearchEntry(id = "clockVisible", label = "Show clock"),
    // Home & drawer — Search
    SettingSearchEntry(id = "searchOn", label = "Search in drawer"),
    SettingSearchEntry(id = "searchPosition", label = "Search position"),
    SettingSearchEntry(id = "contactsSearchOn", label = "Contacts in search"),
    SettingSearchEntry(id = "shortcutsSearchOn", label = "Web shortcuts in search"),
    SettingSearchEntry(id = "foldersSearchOn", label = "Folders in search"),
    SettingSearchEntry(id = "settingsSearchOn", label = "Settings in search"),
    SettingSearchEntry(id = "calculatorSearchOn", label = "Calculator in search"),
    SettingSearchEntry(id = "webSearchOn", label = "Web search row"),
    // Home & drawer — Grid & sizes / Home canvas
    SettingSearchEntry(id = "drawerGridSize", label = "Drawer grid size"),
    SettingSearchEntry(id = "canvasGridSize", label = "Canvas grid size"),
    SettingSearchEntry(id = "canvasIconSize", label = "Canvas icon size"),
    SettingSearchEntry(id = "canvasLabels", label = "Show app labels on canvas"),
    SettingSearchEntry(id = "pageIndicator", label = "Show page indicator"),
    SettingSearchEntry(id = "badgesOn", label = "Notification badges"),
    // P122 (D158): the three suggestions rows are NOT listed — their
    // UI is hidden behind SUGGESTIONS_VISIBLE = false and the gate
    // asserts the hidden toggle label never reaches the dex.
    // A search result for a hidden row would be a dead target.
    SettingSearchEntry(id = "feedOn", label = "Google Discover feed"),
    SettingSearchEntry(id = "layoutLocked", label = "Lock layout"),
    // Dock & rail
    SettingSearchEntry(id = "dockDisplay", label = "Dock display"),
    SettingSearchEntry(id = "centreNoIcon", label = "Centre button: no icon"),
    SettingSearchEntry(id = "railAutoHide", label = "Auto-hide rail"),
    SettingSearchEntry(id = "railVisible", label = "Show rail"),
    // Sound & haptics
    SettingSearchEntry(id = "hapticsOn", label = "Haptics"),
    SettingSearchEntry(id = "audioClick", label = "Audio click"),
    // Apps & system
    SettingSearchEntry(id = "navBarsHidden", label = "Hide navigation bars"),
    SettingSearchEntry(id = "statusBarVisible", label = "Show status bar"),
    SettingSearchEntry(id = "updateAutoCheck", label = "Check automatically"),
)

/** The web-search intent for [query] — ACTION_WEB_SEARCH with the
 * query, so the user's default browser opens with it. No web page
 * is ever fetched or rendered inside Otto; no suggestions are
 * fetched. */
fun webSearchIntent(query: String): Intent =
    Intent(Intent.ACTION_WEB_SEARCH).apply {
        putExtra(SearchManager.QUERY, query)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

/**
 * Assemble the sectioned results for [query] (P122, D49 §5): the
 * fixed order Apps, Contacts, Web shortcuts, Folders, Settings,
 * Calculator, then the web row last. [rankedApps] arrives already
 * ranked by otto_search_apps and hidden-filtered (Drawer.kt); the
 * other sources rank here, over the cached lists, through
 * otto_search_labels. A source switched off is absent entirely
 * (its section never appears). Empty sections are omitted. The
 * Contacts section shows the permission note instead of rows when
 * the toggle is on but the permission is not granted.
 */
fun assembleUniversalSearchSections(
    query: String,
    rankedApps: List<DrawerApp>,
    contacts: List<SearchContact>,
    contactsGranted: Boolean,
    shortcuts: List<DrawerApp>,
    folders: List<DrawerFolder>,
    settingsEntries: List<SettingSearchEntry>,
    toggles: SearchToggles,
): List<UniversalSearchSection> {
    val sections = ArrayList<UniversalSearchSection>()
    if (rankedApps.isNotEmpty()) {
        sections.add(
            UniversalSearchSection(
                title = "Apps",
                items = rankedApps.map { UniversalSearchItem.App(it) },
            ),
        )
    }
    if (toggles.contactsSearchOn) {
        if (contactsGranted) {
            val ranked = rankByLabel(
                contacts.map { SearchEntry(id = it.id, label = it.displayName) },
                query,
            )
            val byId = contacts.associateBy { it.id }
            val found = ranked.mapNotNull { byId[it.id] }
            if (found.isNotEmpty()) {
                sections.add(
                    UniversalSearchSection(
                        title = "Contacts",
                        items = found.map { UniversalSearchItem.Contact(it) },
                    ),
                )
            }
        } else {
            sections.add(
                UniversalSearchSection(
                    title = "Contacts",
                    items = listOf(UniversalSearchItem.ContactsPermissionNote),
                ),
            )
        }
    }
    if (toggles.shortcutsSearchOn) {
        val ranked = rankByLabel(
            shortcuts.map { SearchEntry(id = it.id, label = it.label) },
            query,
        )
        val byId = shortcuts.associateBy { it.id }
        val found = ranked.mapNotNull { byId[it.id] }
        if (found.isNotEmpty()) {
            sections.add(
                UniversalSearchSection(
                    title = "Web shortcuts",
                    items = found.map { UniversalSearchItem.Shortcut(it) },
                ),
            )
        }
    }
    if (toggles.foldersSearchOn) {
        val ranked = rankByLabel(
            folders.map { SearchEntry(id = it.id, label = it.name) },
            query,
        )
        val byId = folders.associateBy { it.id }
        val found = ranked.mapNotNull { byId[it.id] }
        if (found.isNotEmpty()) {
            sections.add(
                UniversalSearchSection(
                    title = "Folders",
                    items = found.map { UniversalSearchItem.Folder(it) },
                ),
            )
        }
    }
    if (toggles.settingsSearchOn) {
        val ranked = rankByLabel(
            settingsEntries.map { SearchEntry(id = it.id, label = it.label) },
            query,
        )
        val byId = settingsEntries.associateBy { it.id }
        val found = ranked.mapNotNull { byId[it.id] }
        if (found.isNotEmpty()) {
            sections.add(
                UniversalSearchSection(
                    title = "Settings",
                    items = found.map { UniversalSearchItem.Setting(it) },
                ),
            )
        }
    }
    if (toggles.calculatorSearchOn) {
        val result = evaluateSearchExpression(query)
        if (result != null) {
            sections.add(
                UniversalSearchSection(
                    title = "Calculator",
                    items = listOf(UniversalSearchItem.Calculator(expression = query.trim(), result = result)),
                ),
            )
        }
    }
    if (toggles.webSearchOn) {
        sections.add(
            UniversalSearchSection(
                title = null,
                items = listOf(UniversalSearchItem.Web(query = query)),
            ),
        )
    }
    return sections
}
