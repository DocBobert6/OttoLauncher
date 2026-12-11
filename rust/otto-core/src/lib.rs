//! Otto core — the Rust side of Otto Launcher.
//!
//! P0 exposes exactly one real UniFFI surface (version + echo) to prove the
//! cargo-ndk + UniFFI bridge end-to-end. P2 grows this into the drawer:
//! app indexing (alphabetical sort), the letter index, and search/ranking
//! (plan §8). P3+ grows it further (settings store, dock/rail assignment
//! store).

/// The core's version string — the crate version, straight from Rust.
#[uniffi::export]
pub fn otto_version() -> String {
    env!("CARGO_PKG_VERSION").to_string()
}

/// Round-trip probe: proves strings cross the FFI boundary both ways.
#[uniffi::export]
pub fn otto_echo(input: String) -> String {
    format!("otto:{input}")
}

/// Validate one backed-up store string before a restore writes it
/// (P121, D48): [name] is the manifest store name ("assignments",
/// "settings", ...). True only when the string parses as that store's
/// document at the current version — a corrupt string, a wrong
/// version, or an unknown name is false, and the restore refuses the
/// whole backup rather than writing a store Rust would silently empty
/// on next read (the `*_all` getters cannot tell an empty store from
/// a corrupt one). An empty string is valid (an untouched store).
/// Additive-only by construction: unknown keys inside a valid document
/// are dropped by the parsers, never rejected here.
#[uniffi::export]
pub fn otto_backup_validate(name: String, store: String) -> bool {
    if store.is_empty() {
        return true;
    }
    match name.as_str() {
        "assignments" => serde_json::from_str::<AssignmentStoreDoc>(&store)
            .map(|d| d.version == ASSIGNMENT_STORE_VERSION).unwrap_or(false),
        "settings" => serde_json::from_str::<SettingsStoreDoc>(&store)
            .map(|d| d.version == SETTINGS_STORE_VERSION).unwrap_or(false),
        "icon-overrides" => serde_json::from_str::<IconOverrideStoreDoc>(&store)
            .map(|d| d.version == ICON_OVERRIDE_STORE_VERSION).unwrap_or(false),
        "slot-icons" => serde_json::from_str::<SlotIconStoreDoc>(&store)
            .map(|d| d.version == SLOT_ICON_STORE_VERSION).unwrap_or(false),
        "hidden-apps" => serde_json::from_str::<HiddenAppsStoreDoc>(&store)
            .map(|d| d.version == HIDDEN_APPS_STORE_VERSION).unwrap_or(false),
        "folders" => serde_json::from_str::<DrawerFolderDoc>(&store)
            .map(|d| d.version == FOLDER_STORE_VERSION).unwrap_or(false),
        "drawer-order" => serde_json::from_str::<DrawerOrderDoc>(&store)
            .map(|d| d.version == DRAWER_ORDER_STORE_VERSION).unwrap_or(false),
        "drawer-pinned" => serde_json::from_str::<DrawerPinnedDoc>(&store)
            .map(|d| d.version == DRAWER_PINNED_STORE_VERSION).unwrap_or(false),
        "canvas" => serde_json::from_str::<CanvasStoreDoc>(&store)
            .map(|d| d.version == CANVAS_STORE_VERSION).unwrap_or(false),
        "shortcuts" => serde_json::from_str::<ShortcutStoreDoc>(&store)
            .map(|d| d.version == SHORTCUT_STORE_VERSION).unwrap_or(false),
        _ => false,
    }
}

/// One launchable app, as the Kotlin side sees it. `id` is the opaque
/// "package/class" key Kotlin uses to map a sorted or ranked entry back to
/// its icon and launch intent; Rust only ever compares it and hands it
/// back. `label` is the display name PackageManager reported.
#[derive(uniffi::Record, Clone, Debug)]
pub struct AppEntry {
    pub id: String,
    pub label: String,
}

/// Case-insensitive sort key for a display name. `to_lowercase` is
/// Unicode-aware; comparison is byte-wise on the lowered string, which
/// puts digits/symbols first, then a–z, then non-ASCII letters — the same
/// order Kotlin's sectioning assumes when it inserts letter headers, so
/// each section stays in one contiguous run.
fn sort_key(label: &str) -> String {
    label.to_lowercase()
}

/// The two fields every ranked entry carries — the display label
/// and the opaque id that breaks ties. AppEntry and SearchEntry
/// share this shape, so one comparator ranks both (P122, D49).
trait RankedEntry {
    fn rank_label(&self) -> &str;
    fn rank_id(&self) -> &str;
}

impl RankedEntry for AppEntry {
    fn rank_label(&self) -> &str {
        &self.label
    }
    fn rank_id(&self) -> &str {
        &self.id
    }
}

fn compare_entries<T: RankedEntry>(a: &T, b: &T) -> std::cmp::Ordering {
    sort_key(a.rank_label())
        .cmp(&sort_key(b.rank_label()))
        .then_with(|| a.rank_id().cmp(b.rank_id()))
}

/// Alphabetical index (P2, plan §8): the drawer list, sorted
/// case-insensitively by display name. Deterministic — the id breaks ties
/// so the order never depends on PackageManager's return order.
#[uniffi::export]
pub fn otto_sort_apps(apps: Vec<AppEntry>) -> Vec<AppEntry> {
    let mut sorted = apps;
    sorted.sort_by(compare_entries);
    sorted
}

/// Letter index (P2, plan §8): 26 entries, one per letter A–Z, giving the
/// index of the first app in the SORTED list whose label starts with that
/// letter, or -1 when no app starts with it. The caller passes the list
/// `otto_sort_apps` returned — the indices are into that order. Kotlin
/// maps an app index to its flat grid position (headers interleaved) and
/// uses this as the authority for which letters have apps: a tap or drag
/// on a letter with no apps jumps to the next letter that has one.
#[uniffi::export]
pub fn otto_letter_index(apps: Vec<AppEntry>) -> Vec<i64> {
    let mut index = vec![-1i64; 26];
    for (i, app) in apps.iter().enumerate() {
        let first = app.label.trim_start().chars().next();
        if let Some(ch) = first {
            // to_uppercase can yield several chars (e.g. ß → SS); only
            // the first matters for the section letter.
            if let Some(upper) = ch.to_uppercase().next() {
                if ('A'..='Z').contains(&upper) {
                    let slot = (upper as u8 - b'A') as usize;
                    if index[slot] == -1 {
                        index[slot] = i as i64;
                    }
                }
            }
        }
    }
    index
}

/// Drawer search/ranking (P2, plan §8): prefix matches first, then
/// substring matches, alphabetical (case-insensitive) within each group.
/// An empty or blank query returns the input list unchanged (it is already
/// sorted). Matching is case-insensitive and ignores leading/trailing
/// whitespace in the query.
#[uniffi::export]
pub fn otto_search_apps(apps: Vec<AppEntry>, query: String) -> Vec<AppEntry> {
    let q = query.trim().to_lowercase();
    if q.is_empty() {
        return apps;
    }
    let mut prefix: Vec<AppEntry> = Vec::new();
    let mut substring: Vec<AppEntry> = Vec::new();
    for app in apps {
        let lowered = app.label.to_lowercase();
        if lowered.starts_with(&q) {
            prefix.push(app);
        } else if lowered.contains(&q) {
            substring.push(app);
        }
    }
    prefix.sort_by(compare_entries);
    substring.sort_by(compare_entries);
    prefix.extend(substring);
    prefix
}

/// One ranked label for the generic search export (P122, D49):
/// `id` is the opaque key Kotlin uses to map a ranked entry back
/// to its record; `label` is the display name. Fields are `id`
/// and `label` ONLY — never `package` or any Kotlin keyword (the
/// P5.22 lesson: a record field named `package` could not be
/// named from Kotlin at all).
#[derive(uniffi::Record, Clone, Debug)]
pub struct SearchEntry {
    pub id: String,
    pub label: String,
}

impl RankedEntry for SearchEntry {
    fn rank_label(&self) -> &str {
        &self.label
    }
    fn rank_id(&self) -> &str {
        &self.id
    }
}

/// Generic search/ranking (P122, D49): the otto_search_apps rule,
/// generalised — prefix matches first, then substring matches,
/// alphabetical (case-insensitive) within each group, via
/// sort_key / compare_entries. An empty or blank query returns the
/// input list unchanged. Matching is case-insensitive, trims the
/// query, matches the whole query string — no word-splitting, no
/// acronym matching, no typo tolerance (same as apps today).
/// Kotlin ranks contacts, web shortcuts, folders, and settings
/// through this; apps keep calling otto_search_apps.
#[uniffi::export]
pub fn otto_search_labels(entries: Vec<SearchEntry>, query: String) -> Vec<SearchEntry> {
    let q = query.trim().to_lowercase();
    if q.is_empty() {
        return entries;
    }
    let mut prefix: Vec<SearchEntry> = Vec::new();
    let mut substring: Vec<SearchEntry> = Vec::new();
    for entry in entries {
        let lowered = entry.label.to_lowercase();
        if lowered.starts_with(&q) {
            prefix.push(entry);
        } else if lowered.contains(&q) {
            substring.push(entry);
        }
    }
    prefix.sort_by(compare_entries);
    substring.sort_by(compare_entries);
    prefix.extend(substring);
    prefix
}

/// One app's usage, as Kotlin reads it from UsageStatsManager.
/// `last_used_ms` / `total_ms` are wall-clock epoch millis and
/// millis in the foreground over the last 7 days.
#[derive(uniffi::Record, Clone, Debug)]
pub struct UsageEntry {
    pub package: String,
    pub last_used_ms: i64,
    pub total_ms: i64,
}

/// App suggestions (D50, P5.19): rank packages by recency-weighted
/// usage — total foreground time, halved for every day since the
/// app was last used — so a much-used app from yesterday outranks a
/// briefly-used app from an hour ago, and an app untouched for a
/// week sinks. Deterministic: ties break on the package name, so
/// the order never depends on UsageStatsManager's return order.
/// Returns package names, most suggested first, at most 8, each
/// package AT MOST ONCE. Kotlin filters to installed drawer apps
/// and shows the top 6.
///
/// P5.20 (D50 dedupe): UsageStatsManager returns one entry per
/// package PER DAY, so an app used every day contributed 7 entries
/// and filled the whole row with itself (Robert's P5.19 re-test:
/// Muse six times). The entries are collapsed to one per package
/// FIRST — total foreground time summed, last-used the most recent
/// — and only the distinct packages are scored.
#[uniffi::export]
pub fn otto_suggest_rank(usage: Vec<UsageEntry>) -> Vec<String> {
    let now_ms = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0);
    let mut by_package: std::collections::HashMap<String, (i64, i64)> =
        std::collections::HashMap::new();
    for u in usage.into_iter().filter(|u| u.total_ms > 0 && u.last_used_ms > 0) {
        let entry = by_package.entry(u.package).or_insert((0, 0));
        entry.0 += u.total_ms;
        entry.1 = entry.1.max(u.last_used_ms);
    }
    let mut scored: Vec<(f64, String)> = by_package
        .into_iter()
        .map(|(package, (total_ms, last_used_ms))| {
            let hours_since = ((now_ms - last_used_ms).max(0) as f64) / 3_600_000.0;
            let score = total_ms as f64 / (1.0 + hours_since / 24.0);
            (score, package)
        })
        .collect();
    scored.sort_by(|a, b| {
        b.0.partial_cmp(&a.0)
            .unwrap_or(std::cmp::Ordering::Equal)
            .then_with(|| a.1.cmp(&b.1))
    });
    scored.truncate(8);
    scored.into_iter().map(|(_, package)| package).collect()
}

/// App suggestions, Most Used mode (D142, P5.22): the same collapse
/// as otto_suggest_rank — one entry per package, total foreground
/// time summed, last-used the most recent — but ranked by TOTAL
/// foreground time instead of recency-weighted time, so the app
/// used the most overall comes first. Same deterministic tie-break
/// (package name) and the same cap (8, each package AT MOST ONCE).
/// Kotlin calls this for the Most Used mode; it calls
/// otto_suggest_rank for Recently Used. The ranking lives in Rust
/// because Kotlin cannot read UsageEntry.package — `package` is a
/// Kotlin keyword, and the UniFFI record field cannot be named from
/// Kotlin code (the first P5.22 push failed CI on it).
#[uniffi::export]
pub fn otto_suggest_rank_most_used(usage: Vec<UsageEntry>) -> Vec<String> {
    let mut by_package: std::collections::HashMap<String, (i64, i64)> =
        std::collections::HashMap::new();
    for u in usage.into_iter().filter(|u| u.total_ms > 0 && u.last_used_ms > 0) {
        let entry = by_package.entry(u.package).or_insert((0, 0));
        entry.0 += u.total_ms;
        entry.1 = entry.1.max(u.last_used_ms);
    }
    let mut ranked: Vec<(i64, String)> = by_package
        .into_iter()
        .map(|(package, (total_ms, _))| (total_ms, package))
        .collect();
    ranked.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| a.1.cmp(&b.1)));
    ranked.truncate(8);
    ranked.into_iter().map(|(_, package)| package).collect()
}

uniffi::setup_scaffolding!();

// ---------------------------------------------------------------------------
// Assignment store (P3, plan §8): which app or action each dock/rail slot
// opens. Typed + versioned: the store is one JSON string
// {"version":1,"slots":{slot: target, ...}}; Kotlin persists the string
// (SharedPreferences) and Rust owns the schema, the slot list, and every
// mutation — Kotlin never parses it. A corrupt store or an unknown
// version resets to empty rather than crashing the launcher: a bad
// assignment must never brick home. Unknown slots are dropped on read
// and ignored on write, so a store from a newer build cannot smuggle
// slots this build does not know into the UI.
//
// Targets are opaque strings Kotlin interprets:
//   "app:<package>/<class>" — launch that exact launcher activity
//   "action:lock"           — lock the screen (device admin, P3)
//   "action:drawer"         — open the app drawer (centre slot only)
// No assignment for a slot means the slot's built-in default (Talk =
// dialer, centre = drawer, rail0..rail4 = the D3 five, rail5..rail14 /
// empty / softkeys = unset — an added rail tile with no assignment
// simply does not exist).
// ---------------------------------------------------------------------------

const ASSIGNMENT_STORE_VERSION: u32 = 1;

/// Every slot that can hold an assignment (D11/D1/D13/D3/D15/D36):
/// the seven dock buttons plus the fifteen rail slots, in rail order —
/// rail0..rail4 are the five D3 defaults, rail5..rail14 are the apps
/// the user adds with the rail ▼ picker (P3.2, D36 cap of 15).
const ASSIGNMENT_SLOTS: &[&str] = &[
    "talk", "centre", "empty", "soft1", "soft2", "soft3", "soft4", "rail0", "rail1", "rail2",
    "rail3", "rail4", "rail5", "rail6", "rail7", "rail8", "rail9", "rail10", "rail11", "rail12",
    "rail13", "rail14",
    // P3.3 (D20): per-item default apps — the remembered choice for
    // tapping the time (Clock), the date (Calendar) and Talk (Phone).
    // Stored as "app:package/class" targets in this same store, so
    // P4.1's Settings UI reads and writes exactly these slots.
    "defaultClock", "defaultCalendar", "defaultPhone",
    // P4 (D31): icon-pack selection — which pack each surface uses.
    // Stored as the pack's package name; absent means "Use default
    // pack", and the "system" sentinel means system icons for that
    // surface. P4.2's Settings UI writes these slots.
    "iconPackDefault", "iconPackDock", "iconPackDrawer", "iconPackRail", "iconPackCanvas",
];

#[derive(serde::Serialize, serde::Deserialize)]
struct AssignmentStoreDoc {
    version: u32,
    #[serde(default)]
    slots: std::collections::BTreeMap<String, String>,
}

/// Parse the persisted store, failing closed: any corrupt JSON, any
/// version other than the current one, or any unknown slot yields an
/// empty store (version 1, no slots). BTreeMap keeps the serialised
/// form deterministic, so the same assignments always render the same
/// string.
fn parse_store(store: &str) -> AssignmentStoreDoc {
    let mut doc = AssignmentStoreDoc {
        version: ASSIGNMENT_STORE_VERSION,
        slots: std::collections::BTreeMap::new(),
    };
    if let Ok(parsed) = serde_json::from_str::<AssignmentStoreDoc>(store) {
        if parsed.version == ASSIGNMENT_STORE_VERSION {
            for (slot, target) in parsed.slots {
                if ASSIGNMENT_SLOTS.contains(&slot.as_str()) {
                    doc.slots.insert(slot, target);
                }
            }
        }
    }
    doc
}

fn render_store(doc: &AssignmentStoreDoc) -> String {
    serde_json::to_string(doc).unwrap_or_else(|_| String::from("{\"version\":1,\"slots\":{}}"))
}

/// One stored assignment, as the Kotlin side reads it.
#[derive(uniffi::Record, Clone, Debug)]
pub struct Assignment {
    pub slot: String,
    pub target: String,
}

/// The target stored for [slot], or None when the slot has no
/// assignment (its built-in default applies).
#[uniffi::export]
pub fn otto_assignment_get(store: String, slot: String) -> Option<String> {
    parse_store(&store).slots.get(&slot).cloned()
}

/// Store [target] for [slot] and return the new store string. An
/// unknown slot is ignored and the input store is returned unchanged.
#[uniffi::export]
pub fn otto_assignment_set(store: String, slot: String, target: String) -> String {
    if !ASSIGNMENT_SLOTS.contains(&slot.as_str()) {
        return store;
    }
    let mut doc = parse_store(&store);
    doc.slots.insert(slot, target);
    render_store(&doc)
}

/// Clear [slot]'s assignment (back to its built-in default) and return
/// the new store string. Clearing an unassigned slot is a no-op.
#[uniffi::export]
pub fn otto_assignment_clear(store: String, slot: String) -> String {
    let mut doc = parse_store(&store);
    doc.slots.remove(&slot);
    render_store(&doc)
}

/// Every stored assignment, in slot-name order (BTreeMap order). Kotlin
/// reads this into a map, so the order carries no meaning.
#[uniffi::export]
pub fn otto_assignment_all(store: String) -> Vec<Assignment> {
    parse_store(&store)
        .slots
        .into_iter()
        .map(|(slot, target)| Assignment { slot, target })
        .collect()
}

// ---------------------------------------------------------------------------
// Icon-override store (P4, D30/D31): the per-app icon override — one
// value per launcher component ("package/class" key, unbounded, so it
// cannot live in the slot allowlist above). Same shape as the assignment
// store (versioned JSON, Kotlin persists, Rust owns the schema):
// {"version":1,"overrides":{component: value, ...}}.
// Values are opaque strings the Kotlin resolver interprets:
//   "pack:<packPackage>/<drawableName>" — an icon from any pack
//   "photo:<absolutePath>"              — a cropped square photo (P4.2)
// A corrupt store or an unknown version resets to empty; Rust never
// interprets the values, so an unknown value cannot break the store —
// the resolver ignores it and falls through to the pack chain.
// ---------------------------------------------------------------------------

const ICON_OVERRIDE_STORE_VERSION: u32 = 1;

#[derive(serde::Serialize, serde::Deserialize)]
struct IconOverrideStoreDoc {
    version: u32,
    #[serde(default)]
    overrides: std::collections::BTreeMap<String, String>,
}

/// Parse the persisted override store, failing closed: any corrupt JSON
/// or any version other than the current one yields an empty store.
/// Unlike the assignment store there is no key allowlist — component
/// keys are unbounded by design.
fn parse_override_store(store: &str) -> IconOverrideStoreDoc {
    let mut doc = IconOverrideStoreDoc {
        version: ICON_OVERRIDE_STORE_VERSION,
        overrides: std::collections::BTreeMap::new(),
    };
    if let Ok(parsed) = serde_json::from_str::<IconOverrideStoreDoc>(store) {
        if parsed.version == ICON_OVERRIDE_STORE_VERSION {
            doc.overrides = parsed.overrides;
        }
    }
    doc
}

fn render_override_store(doc: &IconOverrideStoreDoc) -> String {
    serde_json::to_string(doc)
        .unwrap_or_else(|_| String::from("{\"version\":1,\"overrides\":{}}"))
}

/// One stored icon override, as the Kotlin side reads it.
#[derive(uniffi::Record, Clone, Debug)]
pub struct IconOverride {
    pub component: String,
    pub value: String,
}

/// The override value stored for [component], or None when it has none.
#[uniffi::export]
pub fn otto_icon_override_get(store: String, component: String) -> Option<String> {
    parse_override_store(&store).overrides.get(&component).cloned()
}

/// Store [value] as the override for [component] and return the new
/// store string.
#[uniffi::export]
pub fn otto_icon_override_set(store: String, component: String, value: String) -> String {
    let mut doc = parse_override_store(&store);
    doc.overrides.insert(component, value);
    render_override_store(&doc)
}

/// Clear [component]'s override (back to the pack chain) and return the
/// new store string. Clearing an unstored component is a no-op.
#[uniffi::export]
pub fn otto_icon_override_clear(store: String, component: String) -> String {
    let mut doc = parse_override_store(&store);
    doc.overrides.remove(&component);
    render_override_store(&doc)
}

/// Every stored override, in component-key order (BTreeMap order).
/// Kotlin reads this into a map, so the order carries no meaning.
#[uniffi::export]
pub fn otto_icon_override_all(store: String) -> Vec<IconOverride> {
    parse_override_store(&store)
        .overrides
        .into_iter()
        .map(|(component, value)| IconOverride { component, value })
        .collect()
}

// ---------------------------------------------------------------------------
// Settings store (P4.1, plan §8): the Settings page's choices. Typed +
// versioned: the store is one JSON string
// {"version":1,"settings":{key: value, ...}}; Kotlin persists the string
// (SharedPreferences) and Rust owns the schema, the key list, and every
// mutation — Kotlin never parses it. A corrupt store or an unknown
// version resets to empty (every setting at its default) rather than
// crashing the launcher. Unknown keys are dropped on read and ignored
// on write, and a value outside its key's allowed set is ignored too,
// so a store from a newer build cannot smuggle settings this build
// does not know into the UI.
//
// Values are plain strings; each key has a fixed allowed set:
//   bool keys: "true" / "false"
//   theme: "follow" / "light" / "dark" (default follow — the system theme)
//   clockTimeFormat: "system" / "24h" / "12h" (default system)
//   dateFormat: "full" / "short" / "numeric" / "us" (default full)
//   searchPosition: "top" / "bottom" (default top)
//   dockDisplay: "icon" / "label" / "noicon" (default icon)
// Kotlin reads the store through SettingsStore, which maps each key to
// its typed default when absent — Rust never stores a default, only a
// choice the user actually made.
// ---------------------------------------------------------------------------

const SETTINGS_STORE_VERSION: u32 = 1;

/// The allowed values for a settings [key], or None when the key is
/// unknown. Bool keys take "true"/"false"; enum keys take their
/// literals. This is the type check: a value outside the set is
/// rejected on write and dropped on read.
fn setting_allowed_values(key: &str) -> Option<&'static [&'static str]> {
    Some(match key {
        "theme" => &["follow", "light", "dark"],
        "clockBox" | "dateOn" | "searchOn" | "navBarsHidden" | "statusBarVisible"
        | "dimming" | "clockVisible" | "railVisible" | "railAutoHide" | "hapticsOn"
        | "audioClick" | "centreNoIcon" => &["true", "false"],
        "clockTimeFormat" => &["system", "24h", "12h"],
        "dateFormat" => &["full", "short", "numeric", "us"],
        "searchPosition" => &["top", "bottom"],
        "dockDisplay" => &["icon", "label", "noicon"],
        "drawerGridSize" => &["4x4", "4x6", "5x5", "5x6"],
        // P5 (D52 canvas half / D23 / D65 / D66 / D72 / D73): the home
        // canvas settings — grid size, snap default, canvas labels,
        // layout lock, page indicator, font choice, canvas icon size.
        // P5.1 (D32): the feed toggle.
        // P6: the temporary feed trace toggle is REMOVED — the
        // setting, the Settings row and all trace logging are gone.
        // A stale stored value for the removed key is ignored:
        // set() rejects unknown keys and all() just returns stored
        // entries, which Kotlin no longer reads.
        // P5.15 (D121): the global rounded-corners key is REMOVED
        // — rounded corners are a per-widget canvas-item flag now
        // (rounded_corners on CanvasItemData), not a setting. The
        // key is dropped from the schema so nothing can write it
        // any more; the Kotlin side never reads it.
        "canvasGridSize" => &["4x4", "4x6", "5x5", "5x6"],
        // P5.19 (D129 SUPERSEDED, Robert 2026-12-05 00:30 EST): the
        // 120 fps key is REMOVED — the toggle is gone, replaced by
        // 120 fps auto-detect (HomeScreen.applyAutoFps reads the
        // display's current mode on launch + resume). A setting key
        // that no longer exists must leave the schema too, or the
        // schema gate would assert a dead key.
        // P5.19 (D44/D50): badgesOn (notification badges, default
        // ON) and suggestionsOn (app suggestions, OFF by default)
        // join the bool arm.
        "canvasSnap" | "canvasLabels" | "layoutLocked" | "pageIndicator" | "feedOn" | "badgesOn" | "suggestionsOn" | "suggestionsNewAppsFirst" | "updateAutoCheck" | "contactsSearchOn" | "shortcutsSearchOn" | "foldersSearchOn" | "settingsSearchOn" | "calculatorSearchOn" | "webSearchOn" => {
            &["true", "false"]
        }
        // P5.22 (D142): the suggestions mode — Most Used or Recently
        // Used, picked by the user in Settings.
        "suggestionsMode" => &["most", "recent"],
        // P5.25 (D98, Material You): the theme family — Neutral
        // (Frost light / Slate dark, system-switching) or Material
        // You (the wallpaper-derived seed tints the frost fills) —
        // and the colour strength (Subtle / Standard / Bold,
        // Standard default). No seed key: the seed is
        // wallpaper-derived at runtime (Q3 decided).
        "themeFamily" => &["neutral", "material_you"],
        "strength" => &["subtle", "standard", "bold"],
        // P5.19 (D112, app-wide): the font choice gains "custom" —
        // an imported .ttf/.otf (CustomFontStore holds the file
        // name; the name is not a settings literal, so it is not a
        // Rust key). P5.26 (Satoshi): gains "system" — Default is
        // Otto's bundled font now, System is the device font.
        "fontChoice" => &["default", "system", "serif", "mono", "custom"],
        // P5.28 (D152): the default icon shape — adaptive icons
        // are masked into the chosen shape (Circle, Squircle,
        // iOS, OneUI, Otto Default); pack icons and per-app /
        // per-slot picks are NOT reshaped. Default "otto" = no
        // reshaping (the current behaviour).
        "iconShape" => &["otto", "circle", "squircle", "ios", "oneui"],
        // P117 (D60): the wallpaper choice — a closed 11-value
        // enum: "system" (the default: Otto follows the system
        // wallpaper), the 9 bundled IDs (in Robert's pack order),
        // or "photo" (the picked photo, always under one fixed
        // name — see WallpaperStore.kt, so "photo" is a stable
        // value, never a path). P118: a 12th value, "recent" —
        // the recents store's current entry (a live-imported
        // file, which has no other Rust value); the dynamic file
        // list lives in Kotlin (WallpaperRecents.kt).
        "wallpaper" => &["system", "frog", "clownfish", "daisy", "lily", "promenade", "wave", "lake", "fade-dark-lime", "fade-lime-black", "photo", "recent"],
        "canvasIconSize" => &["small", "medium", "large"],
        _ => return None,
    })
}

#[derive(serde::Serialize, serde::Deserialize)]
struct SettingsStoreDoc {
    version: u32,
    #[serde(default)]
    settings: std::collections::BTreeMap<String, String>,
}

/// Parse the persisted settings store, failing closed: any corrupt
/// JSON, any version other than the current one, any unknown key or
/// any value outside its key's allowed set yields an empty store
/// (version 1, no settings — every setting at its default).
/// BTreeMap keeps the serialised form deterministic.
fn parse_settings_store(store: &str) -> SettingsStoreDoc {
    let mut doc = SettingsStoreDoc {
        version: SETTINGS_STORE_VERSION,
        settings: std::collections::BTreeMap::new(),
    };
    if let Ok(parsed) = serde_json::from_str::<SettingsStoreDoc>(store) {
        if parsed.version == SETTINGS_STORE_VERSION {
            for (key, value) in parsed.settings {
                if let Some(allowed) = setting_allowed_values(&key) {
                    if allowed.contains(&value.as_str()) {
                        doc.settings.insert(key, value);
                    }
                }
            }
        }
    }
    doc
}

fn render_settings_store(doc: &SettingsStoreDoc) -> String {
    serde_json::to_string(doc)
        .unwrap_or_else(|_| String::from("{\"version\":1,\"settings\":{}}"))
}

/// One stored setting, as the Kotlin side reads it.
#[derive(uniffi::Record, Clone, Debug)]
pub struct Setting {
    pub key: String,
    pub value: String,
}

/// The value stored for [key], or None when the key has no stored
/// value (its default applies).
#[uniffi::export]
pub fn otto_settings_get(store: String, key: String) -> Option<String> {
    parse_settings_store(&store).settings.get(&key).cloned()
}

/// Store [value] for [key] and return the new store string. An
/// unknown key, or a value outside the key's allowed set, is ignored
/// and the input store is returned unchanged.
#[uniffi::export]
pub fn otto_settings_set(store: String, key: String, value: String) -> String {
    match setting_allowed_values(&key) {
        Some(allowed) if allowed.contains(&value.as_str()) => {
            let mut doc = parse_settings_store(&store);
            doc.settings.insert(key, value);
            render_settings_store(&doc)
        }
        _ => store,
    }
}

/// Every stored setting, in key order (BTreeMap order). Kotlin reads
/// this into a map, so the order carries no meaning.
#[uniffi::export]
pub fn otto_settings_all(store: String) -> Vec<Setting> {
    parse_settings_store(&store)
        .settings
        .into_iter()
        .map(|(key, value)| Setting { key, value })
        .collect()
}

// ---------------------------------------------------------------------------
// Hidden-apps store (P4.2, D43, plan §8): the set of apps the user hid
// from the drawer. Same shape as the other stores (versioned JSON,
// Kotlin persists, Rust owns the schema): {"version":1,"hidden":[
// "package/class", ...]}. A BTreeSet keeps the serialised form
// deterministic and makes hide/unhide idempotent. A corrupt store or
// an unknown version resets to empty (nothing hidden) rather than
// crashing the launcher. The set is a filter on the DRAWER list only —
// Kotlin applies it when it builds the visible drawer list; an app
// hidden from the drawer stays assigned on the dock or rail (the
// assignments read the full app list, never the filtered one).
// ---------------------------------------------------------------------------

const HIDDEN_APPS_STORE_VERSION: u32 = 1;

#[derive(serde::Serialize, serde::Deserialize)]
struct HiddenAppsStoreDoc {
    version: u32,
    #[serde(default)]
    hidden: std::collections::BTreeSet<String>,
}

/// Parse the persisted hidden-apps store, failing closed: any corrupt
/// JSON or any version other than the current one yields an empty set
/// (nothing hidden). Component keys are unbounded by design — any
/// "package/class" string may be hidden, including one for an app
/// that is no longer installed (it simply never matches).
fn parse_hidden_apps_store(store: &str) -> HiddenAppsStoreDoc {
    let mut doc = HiddenAppsStoreDoc {
        version: HIDDEN_APPS_STORE_VERSION,
        hidden: std::collections::BTreeSet::new(),
    };
    if let Ok(parsed) = serde_json::from_str::<HiddenAppsStoreDoc>(store) {
        if parsed.version == HIDDEN_APPS_STORE_VERSION {
            doc.hidden = parsed.hidden;
        }
    }
    doc
}

fn render_hidden_apps_store(doc: &HiddenAppsStoreDoc) -> String {
    serde_json::to_string(doc)
        .unwrap_or_else(|_| String::from("{\"version\":1,\"hidden\":[]}"))
}

/// Every hidden app ("package/class" keys), in key order. Kotlin
/// reads this into a set and filters the drawer list with it.
#[uniffi::export]
pub fn otto_hidden_apps_all(store: String) -> Vec<String> {
    parse_hidden_apps_store(&store)
        .hidden
        .into_iter()
        .collect()
}

/// Hide [component] from the drawer and return the new store string.
/// Hiding an already-hidden app is a no-op.
#[uniffi::export]
pub fn otto_hidden_apps_hide(store: String, component: String) -> String {
    let mut doc = parse_hidden_apps_store(&store);
    doc.hidden.insert(component);
    render_hidden_apps_store(&doc)
}

/// Unhide [component] (back in the drawer) and return the new store
/// string. Unhiding an app that is not hidden is a no-op.
#[uniffi::export]
pub fn otto_hidden_apps_unhide(store: String, component: String) -> String {
    let mut doc = parse_hidden_apps_store(&store);
    doc.hidden.remove(&component);
    render_hidden_apps_store(&doc)
}

// ---------------------------------------------------------------------------
// Drawer folders (P4.3, D47)
// ---------------------------------------------------------------------------
// User-created folders only — no auto categories, no presets. A
// folder is an ordered list of app component ids ("package/class");
// an app lives in at most one folder (adding it to a folder pulls
// it out of every other one). Deleting a folder just drops the
// folder — its apps stay in the drawer. The store is a versioned
// JSON document, following the assignment/hidden-apps pattern:
// fail-closed (a corrupt store or unknown version resets to no
// folders), and the folder list keeps insertion order.

const FOLDER_STORE_VERSION: u32 = 1;

#[derive(serde::Serialize, serde::Deserialize)]
struct DrawerFolderDoc {
    version: u32,
    #[serde(default)]
    folders: Vec<DrawerFolderData>,
}

#[derive(serde::Serialize, serde::Deserialize, Clone)]
struct DrawerFolderData {
    id: String,
    name: String,
    #[serde(default)]
    apps: Vec<String>,
}

#[derive(uniffi::Record, Clone, Debug)]
pub struct DrawerFolder {
    pub id: String,
    pub name: String,
    pub apps: Vec<String>,
}

fn parse_folder_store(store: &str) -> DrawerFolderDoc {
    match serde_json::from_str::<DrawerFolderDoc>(store) {
        Ok(doc) if doc.version == FOLDER_STORE_VERSION => doc,
        _ => DrawerFolderDoc {
            version: FOLDER_STORE_VERSION,
            folders: Vec::new(),
        },
    }
}

fn render_folder_store(doc: &DrawerFolderDoc) -> String {
    serde_json::to_string(doc)
        .unwrap_or_else(|_| String::from("{\"version\":1,\"folders\":[]}"))
}

/// Every folder, in creation order.
#[uniffi::export]
pub fn otto_folders_all(store: String) -> Vec<DrawerFolder> {
    parse_folder_store(&store)
        .folders
        .into_iter()
        .map(|f| DrawerFolder {
            id: f.id,
            name: f.name,
            apps: f.apps,
        })
        .collect()
}

/// Create a folder with [id] (generated by the caller) and [name],
/// empty, and return the new store string. A blank id or name, or
/// an id that already exists, is a no-op.
#[uniffi::export]
pub fn otto_folder_create(store: String, id: String, name: String) -> String {
    let mut doc = parse_folder_store(&store);
    if !id.is_empty()
        && !name.trim().is_empty()
        && !doc.folders.iter().any(|f| f.id == id)
    {
        doc.folders.push(DrawerFolderData {
            id,
            name: name.trim().to_string(),
            apps: Vec::new(),
        });
    }
    render_folder_store(&doc)
}

/// Rename the folder with [id] and return the new store string.
/// A blank name, or an unknown id, is a no-op.
#[uniffi::export]
pub fn otto_folder_rename(store: String, id: String, name: String) -> String {
    let mut doc = parse_folder_store(&store);
    if !name.trim().is_empty() {
        if let Some(f) = doc.folders.iter_mut().find(|f| f.id == id) {
            f.name = name.trim().to_string();
        }
    }
    render_folder_store(&doc)
}

/// Delete the folder with [id] and return the new store string.
/// The folder's apps are NOT deleted — they return to the main
/// drawer grid. An unknown id is a no-op.
#[uniffi::export]
pub fn otto_folder_delete(store: String, id: String) -> String {
    let mut doc = parse_folder_store(&store);
    doc.folders.retain(|f| f.id != id);
    render_folder_store(&doc)
}

/// Move [app] into the folder with [id] and return the new store
/// string. An app lives in at most one folder, so it is pulled out
/// of every other folder first. An unknown folder id, or an empty
/// app id, leaves the store unchanged (the pull-out still happens
/// first, so a move to a missing folder just un-files the app).
#[uniffi::export]
pub fn otto_folder_add_app(store: String, id: String, app: String) -> String {
    let mut doc = parse_folder_store(&store);
    if app.is_empty() {
        return render_folder_store(&doc);
    }
    for f in doc.folders.iter_mut() {
        f.apps.retain(|a| a != &app);
    }
    if let Some(f) = doc.folders.iter_mut().find(|f| f.id == id) {
        f.apps.push(app);
    }
    render_folder_store(&doc)
}

/// Take [app] out of the folder with [id] and return the new store
/// string. The app returns to the main drawer grid. An unknown
/// folder id, or an app that is not in the folder, is a no-op.
#[uniffi::export]
pub fn otto_folder_remove_app(store: String, id: String, app: String) -> String {
    let mut doc = parse_folder_store(&store);
    if let Some(f) = doc.folders.iter_mut().find(|f| f.id == id) {
        f.apps.retain(|a| a != &app);
    }
    render_folder_store(&doc)
}

// ---------------------------------------------------------------------------
// Drawer custom order (P4.4, D71 REVISED, plan §4): the user's own
// ordering of the drawer items, as a list of item ids — "app:
// package/class" for apps, "folder:<uuid>" for folders. The drawer is
// alphabetical by default; the custom order exists only once the user
// reorders (long-press an app → Move). Same shape as the other stores
// (versioned JSON, Kotlin persists, Rust owns the schema):
// {"version":1,"items":["app:...", "folder:...", ...]}. Fail-closed
// (a corrupt store or unknown version resets to no custom order —
// the drawer falls back to alphabetical). The list is stored
// wholesale: Kotlin computes the new order and saves it.
// ---------------------------------------------------------------------------

const DRAWER_ORDER_STORE_VERSION: u32 = 1;

#[derive(serde::Serialize, serde::Deserialize)]
struct DrawerOrderDoc {
    version: u32,
    #[serde(default)]
    items: Vec<String>,
}

fn parse_drawer_order_store(store: &str) -> DrawerOrderDoc {
    match serde_json::from_str::<DrawerOrderDoc>(store) {
        Ok(doc) if doc.version == DRAWER_ORDER_STORE_VERSION => doc,
        _ => DrawerOrderDoc {
            version: DRAWER_ORDER_STORE_VERSION,
            items: Vec::new(),
        },
    }
}

fn render_drawer_order_store(doc: &DrawerOrderDoc) -> String {
    serde_json::to_string(doc)
        .unwrap_or_else(|_| String::from("{\"version\":1,\"items\":[]}"))
}

/// The stored custom order, empty when the user never reordered
/// (the drawer is alphabetical then).
#[uniffi::export]
pub fn otto_drawer_order_all(store: String) -> Vec<String> {
    parse_drawer_order_store(&store).items
}

/// Replace the custom order with [items] and return the new store
/// string. Blank ids are dropped, duplicates collapse to the first
/// occurrence (an item has one position). An empty list clears the
/// custom order — the drawer goes back to alphabetical.
#[uniffi::export]
pub fn otto_drawer_order_set(store: String, items: Vec<String>) -> String {
    let mut doc = parse_drawer_order_store(&store);
    let mut seen = std::collections::HashSet::new();
    doc.items = items
        .into_iter()
        .filter(|id| !id.trim().is_empty())
        .filter(|id| seen.insert(id.clone()))
        .collect();
    render_drawer_order_store(&doc)
}

// P4.5 (D76 REVISED): the pinned drawer items — the order ids
// ("app:..." / "folder:...") the user pinned via the long-press
// popup. Same shape as the drawer-order store (versioned JSON,
// Kotlin persists, Rust owns the schema):
// {"version":1,"items":["app:...", "folder:...", ...]}. Fail-closed
// (a corrupt store or unknown version resets to nothing pinned).
// ---------------------------------------------------------------------------

const DRAWER_PINNED_STORE_VERSION: u32 = 1;

#[derive(serde::Serialize, serde::Deserialize)]
struct DrawerPinnedDoc {
    version: u32,
    #[serde(default)]
    items: Vec<String>,
}

fn parse_drawer_pinned_store(store: &str) -> DrawerPinnedDoc {
    match serde_json::from_str::<DrawerPinnedDoc>(store) {
        Ok(doc) if doc.version == DRAWER_PINNED_STORE_VERSION => doc,
        _ => DrawerPinnedDoc {
            version: DRAWER_PINNED_STORE_VERSION,
            items: Vec::new(),
        },
    }
}

fn render_drawer_pinned_store(doc: &DrawerPinnedDoc) -> String {
    serde_json::to_string(doc)
        .unwrap_or_else(|_| String::from("{\\\"version\\\":1,\\\"items\\\":[]}"))
}

/// The pinned drawer items, empty when the user pinned nothing.
#[uniffi::export]
pub fn otto_drawer_pinned_all(store: String) -> Vec<String> {
    parse_drawer_pinned_store(&store).items
}

/// Replace the pinned items with [items] and return the new store
/// string. Blank ids are dropped, duplicates collapse to the first
/// occurrence (an item is pinned once).
#[uniffi::export]
pub fn otto_drawer_pinned_set(store: String, items: Vec<String>) -> String {
    let mut doc = parse_drawer_pinned_store(&store);
    let mut seen = std::collections::HashSet::new();
    doc.items = items
        .into_iter()
        .filter(|id| !id.trim().is_empty())
        .filter(|id| seen.insert(id.clone()))
        .collect();
    render_drawer_pinned_store(&doc)
}

// ---------------------------------------------------------------------------
// Home canvas (P5, D23/D45/D46/D52 canvas half, plan §4/§9): the items
// the user placed in the middle area of the home screen — apps,
// folders and widgets, on one of two pages. Same shape as the other
// stores (versioned JSON, Kotlin persists, Rust owns the schema):
// {"version":1,"items":[{...}, ...]}. Fail-closed (a corrupt store
// or unknown version resets to an empty canvas — nothing placed, the
// D23 default — rather than crashing the launcher).
//
// One item:
//   id         — unique item id ("c:<uuid>", generated by Kotlin)
//   kind       — "app" | "folder" | "widget" | "shortcut"
//                (P115, D164: a web shortcut pinned from the browser;
//                reference is "shortcut:<recordId>", the Otto record id)
//   reference  — app: the component id ("package/class"); folder: the
//                folder id (== id); widget: the AppWidgetHost id, as a
//                decimal string
//   page       — 0 = home, 1 = the extra page right of home (D46)
//   col, row   — grid cell when snap-to-grid placed; -1 when
//                free-placed (x/y below hold the position instead)
//   x, y       — free-placement fractions of the canvas size (0..1)
//   span_cols, span_rows — widget span in cells (apps/folders are 1x1)
//   name       — folder name (empty for apps/widgets)
//   apps       — folder members, component ids in order (empty for
//                apps/widgets)
// Kotlin computes the new list wholesale and saves it (same pattern
// as the drawer-order store); Rust only validates the shape.
// ---------------------------------------------------------------------------

const CANVAS_STORE_VERSION: u32 = 1;

#[derive(serde::Serialize, serde::Deserialize)]
struct CanvasStoreDoc {
    version: u32,
    #[serde(default)]
    items: Vec<CanvasItemData>,
}

#[derive(serde::Serialize, serde::Deserialize, Clone)]
struct CanvasItemData {
    id: String,
    kind: String,
    reference: String,
    page: i64,
    col: i64,
    row: i64,
    x: f64,
    y: f64,
    span_cols: i64,
    span_rows: i64,
    #[serde(default)]
    name: String,
    #[serde(default)]
    apps: Vec<String>,
    // P5.15 (D121): per-widget rounded corners — OFF by default for
    // every widget (serde default = false, so items stored before
    // this field existed read as OFF). Only widgets use it.
    #[serde(default)]
    rounded_corners: bool,
}

/// One canvas item, as the Kotlin side reads it.
#[derive(uniffi::Record, Clone, Debug)]
pub struct CanvasItem {
    pub id: String,
    pub kind: String,
    pub reference: String,
    pub page: i64,
    pub col: i64,
    pub row: i64,
    pub x: f64,
    pub y: f64,
    pub span_cols: i64,
    pub span_rows: i64,
    pub name: String,
    pub apps: Vec<String>,
    // P5.15 (D121): per-widget rounded corners — OFF by default.
    pub rounded_corners: bool,
}

fn parse_canvas_store(store: &str) -> CanvasStoreDoc {
    match serde_json::from_str::<CanvasStoreDoc>(store) {
        Ok(doc) if doc.version == CANVAS_STORE_VERSION => doc,
        _ => CanvasStoreDoc {
            version: CANVAS_STORE_VERSION,
            items: Vec::new(),
        },
    }
}

fn render_canvas_store(doc: &CanvasStoreDoc) -> String {
    serde_json::to_string(doc)
        .unwrap_or_else(|_| String::from("{\"version\":1,\"items\":[]}"))
}

fn canvas_item_to_record(item: CanvasItemData) -> CanvasItem {
    CanvasItem {
        id: item.id,
        kind: item.kind,
        reference: item.reference,
        page: item.page,
        col: item.col,
        row: item.row,
        x: item.x,
        y: item.y,
        span_cols: item.span_cols,
        span_rows: item.span_rows,
        name: item.name,
        apps: item.apps,
        rounded_corners: item.rounded_corners,
    }
}

/// Every canvas item, in stored order.
#[uniffi::export]
pub fn otto_canvas_all(store: String) -> Vec<CanvasItem> {
    parse_canvas_store(&store)
        .items
        .into_iter()
        .map(canvas_item_to_record)
        .collect()
}

/// Replace the canvas items with [items] and return the new store
/// string. Blank ids are dropped, duplicates collapse to the first
/// occurrence (an item has one position), and items with an unknown
/// kind are dropped — a bad item can never brick home. An empty list
/// clears the canvas (the D23 default: nothing placed).
#[uniffi::export]
pub fn otto_canvas_set(store: String, items: Vec<CanvasItem>) -> String {
    let mut doc = parse_canvas_store(&store);
    let mut seen = std::collections::HashSet::new();
    doc.items = items
        .into_iter()
        .filter(|item| !item.id.trim().is_empty())
        .filter(|item| {
            item.kind == "app"
                || item.kind == "folder"
                || item.kind == "widget"
                || item.kind == "shortcut"
        })
        .filter(|item| seen.insert(item.id.clone()))
        .map(|item| CanvasItemData {
            id: item.id,
            kind: item.kind,
            reference: item.reference,
            page: item.page,
            col: item.col,
            row: item.row,
            x: item.x.clamp(0.0, 1.0),
            y: item.y.clamp(0.0, 1.0),
            span_cols: item.span_cols.max(1),
            span_rows: item.span_rows.max(1),
            name: item.name,
            apps: item.apps,
            rounded_corners: item.rounded_corners,
        })
        .collect();
    render_canvas_store(&doc)
}

// ---------------------------------------------------------------------------
// Web-shortcut store (P115, D164): the web shortcuts pinned from the
// browser — Chrome's "Add to Home screen" arrives as a PinItemRequest
// and Otto persists one record per placed shortcut, alongside the
// canvas/drawer/rail placements that point at it. Same shape as the
// other stores (versioned JSON, Kotlin persists, Rust owns the
// schema):
// {"version":1,"items":[{...}, ...]}. Fail-closed (a corrupt store
// or unknown version resets to no shortcuts, rather than crashing
// the launcher).
//
// One record:
//   id           — Otto-generated UUID, the KEY (the shortcut id is a
//                  field, not the key: the already-pinned case
//                  legitimately creates a second record for the same
//                  shortcut id, and accept() must still be called)
//   shortcut_id  — ShortcutInfo.id (e.g. the Chrome shortcut id)
//   package_name — ShortcutInfo.getPackage() (e.g. com.android.chrome)
//   label        — shortLabel ?: longLabel
//   intent_uri   — ShortcutInfo.intent, as Intent.URI_INTENT_SCHEME
//                  (restored with Intent.parseUri; the tap fallback
//                  when the live entry is gone)
//   icon_path    — Chrome-supplied icon, cached as a PNG in Otto's
//                  files dir at accept-time (the tile stays rendered
//                  even if Chrome's pinned entry later disappears)
// ShortcutInfo itself is Parcelable, not JSON-persistable; it must be
// decomposed into these fields. Kotlin computes the new list
// wholesale and saves it (same pattern as the drawer-order store);
// Rust only validates the shape. There is no launcher-side unpin
// call in the framework — removal deletes Otto's record (plus the
// cached icon + the override, on the Kotlin side) only.
// ---------------------------------------------------------------------------

const SHORTCUT_STORE_VERSION: u32 = 1;

#[derive(serde::Serialize, serde::Deserialize)]
struct ShortcutStoreDoc {
    version: u32,
    #[serde(default)]
    items: Vec<ShortcutRecordData>,
}

#[derive(serde::Serialize, serde::Deserialize, Clone)]
struct ShortcutRecordData {
    id: String,
    shortcut_id: String,
    package_name: String,
    label: String,
    intent_uri: String,
    #[serde(default)]
    icon_path: String,
}

/// One web shortcut, as the Kotlin side reads it.
#[derive(uniffi::Record, Clone, Debug)]
pub struct ShortcutRecord {
    pub id: String,
    pub shortcut_id: String,
    pub package_name: String,
    pub label: String,
    pub intent_uri: String,
    pub icon_path: String,
}

fn parse_shortcut_store(store: &str) -> ShortcutStoreDoc {
    match serde_json::from_str::<ShortcutStoreDoc>(store) {
        Ok(doc) if doc.version == SHORTCUT_STORE_VERSION => doc,
        _ => ShortcutStoreDoc {
            version: SHORTCUT_STORE_VERSION,
            items: Vec::new(),
        },
    }
}

fn render_shortcut_store(doc: &ShortcutStoreDoc) -> String {
    serde_json::to_string(doc)
        .unwrap_or_else(|_| String::from("{\"version\":1,\"items\":[]}"))
}

fn shortcut_record_to_data(item: ShortcutRecord) -> ShortcutRecordData {
    ShortcutRecordData {
        id: item.id,
        shortcut_id: item.shortcut_id,
        package_name: item.package_name,
        label: item.label,
        intent_uri: item.intent_uri,
        icon_path: item.icon_path,
    }
}

fn shortcut_data_to_record(item: ShortcutRecordData) -> ShortcutRecord {
    ShortcutRecord {
        id: item.id,
        shortcut_id: item.shortcut_id,
        package_name: item.package_name,
        label: item.label,
        intent_uri: item.intent_uri,
        icon_path: item.icon_path,
    }
}

/// Every stored web shortcut, in stored order.
#[uniffi::export]
pub fn otto_shortcuts_all(store: String) -> Vec<ShortcutRecord> {
    parse_shortcut_store(&store)
        .items
        .into_iter()
        .map(shortcut_data_to_record)
        .collect()
}

/// Replace the stored web shortcuts with [items] and return the new
/// store string. Blank ids are dropped, duplicates collapse to the
/// first occurrence (a shortcut has one record per placement), and an
/// empty list clears the store.
#[uniffi::export]
pub fn otto_shortcuts_set(store: String, items: Vec<ShortcutRecord>) -> String {
    let mut doc = parse_shortcut_store(&store);
    let mut seen = std::collections::HashSet::new();
    doc.items = items
        .into_iter()
        .filter(|item| !item.id.trim().is_empty())
        .filter(|item| seen.insert(item.id.clone()))
        .map(shortcut_record_to_data)
        .collect();
    render_shortcut_store(&doc)
}

// ---------------------------------------------------------------------------
// Per-slot icon picks (P5, D56, plan §4): a rail or dock button's icon
// set independently of the drawer/home icon. Mirror of the per-app
// icon-override store, keyed by SLOT ("talk", "centre", "empty",
// "soft1".."soft4", "rail0".."rail14") instead of by component.
// Same shape (versioned JSON, Kotlin persists, Rust owns the schema):
// {"version":1,"overrides":{slot: value, ...}}. Values are the same
// opaque strings the Kotlin resolver already interprets ("pack:..."
// / "photo:..." — see IconPack.kt). A corrupt store or an unknown
// version resets to empty; Rust never interprets the values, so an
// unknown value cannot break the store — the resolver ignores it and
// falls through to the per-app override, then the pack chain.
// Precedence (D31, extended by D56): per-slot > per-app > per-surface
// pack > default pack > system icon.
// ---------------------------------------------------------------------------

const SLOT_ICON_STORE_VERSION: u32 = 1;

#[derive(serde::Serialize, serde::Deserialize)]
struct SlotIconStoreDoc {
    version: u32,
    #[serde(default)]
    overrides: std::collections::BTreeMap<String, String>,
}

fn parse_slot_icon_store(store: &str) -> SlotIconStoreDoc {
    let mut doc = SlotIconStoreDoc {
        version: SLOT_ICON_STORE_VERSION,
        overrides: std::collections::BTreeMap::new(),
    };
    if let Ok(parsed) = serde_json::from_str::<SlotIconStoreDoc>(store) {
        if parsed.version == SLOT_ICON_STORE_VERSION {
            doc.overrides = parsed.overrides;
        }
    }
    doc
}

fn render_slot_icon_store(doc: &SlotIconStoreDoc) -> String {
    serde_json::to_string(doc)
        .unwrap_or_else(|_| String::from("{\"version\":1,\"overrides\":{}}"))
}

/// One stored per-slot icon override, as the Kotlin side reads it.
#[derive(uniffi::Record, Clone, Debug)]
pub struct SlotIcon {
    pub slot: String,
    pub value: String,
}

/// The override value stored for [slot], or None when it has none.
#[uniffi::export]
pub fn otto_slot_icon_get(store: String, slot: String) -> Option<String> {
    parse_slot_icon_store(&store).overrides.get(&slot).cloned()
}

/// Store [value] as the override for [slot] and return the new store
/// string. A blank slot is ignored.
#[uniffi::export]
pub fn otto_slot_icon_set(store: String, slot: String, value: String) -> String {
    if slot.trim().is_empty() {
        return store;
    }
    let mut doc = parse_slot_icon_store(&store);
    doc.overrides.insert(slot, value);
    render_slot_icon_store(&doc)
}

/// Clear [slot]'s override (back to the per-app override, then the
/// pack chain) and return the new store string.
#[uniffi::export]
pub fn otto_slot_icon_clear(store: String, slot: String) -> String {
    let mut doc = parse_slot_icon_store(&store);
    doc.overrides.remove(&slot);
    render_slot_icon_store(&doc)
}

/// Every stored per-slot override, in slot order (BTreeMap order).
/// Kotlin reads this into a map, so the order carries no meaning.
#[uniffi::export]
pub fn otto_slot_icon_all(store: String) -> Vec<SlotIcon> {
    parse_slot_icon_store(&store)
        .overrides
        .into_iter()
        .map(|(slot, value)| SlotIcon { slot, value })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn entry(package: &str, last_used_ms: i64, total_ms: i64) -> UsageEntry {
        UsageEntry {
            package: package.to_string(),
            last_used_ms,
            total_ms,
        }
    }

    /// P5.20 (D50 dedupe): one app dominating usage — seven daily
    /// entries for the same package (what UsageStatsManager returns
    /// for an app used every day) — must appear AT MOST ONCE, and
    /// the other apps must still fill the row behind it.
    #[test]
    fn suggest_rank_dedupes_packages() {
        let now_ms = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_millis() as i64)
            .unwrap_or(0);
        let day_ms = 24 * 3_600_000i64;
        let mut usage = Vec::new();
        for d in 0..7 {
            usage.push(entry("com.muse", now_ms - d * day_ms, 3_600_000));
        }
        usage.push(entry("com.example.mail", now_ms - day_ms, 1_800_000));
        usage.push(entry("com.example.maps", now_ms - 2 * day_ms, 900_000));
        usage.push(entry("com.example.music", now_ms - 3 * day_ms, 600_000));
        let ranked = otto_suggest_rank(usage);
        assert_eq!(ranked.iter().filter(|p| *p == "com.muse").count(), 1);
        assert_eq!(ranked.len(), 4);
        assert_eq!(ranked[0], "com.muse");
        let mut distinct = ranked.clone();
        distinct.sort();
        distinct.dedup();
        assert_eq!(distinct.len(), ranked.len());
    }

    /// P5.22 (D142): Most Used ranks by TOTAL foreground time — an
    /// app used briefly every day outranks an app used once for a
    /// long time, and the same package still appears AT MOST ONCE.
    #[test]
    fn suggest_rank_most_used_orders_by_total() {
        let now_ms = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_millis() as i64)
            .unwrap_or(0);
        let day_ms = 24 * 3_600_000i64;
        let mut usage = Vec::new();
        for d in 0..7 {
            usage.push(entry("com.muse", now_ms - d * day_ms, 600_000));
        }
        usage.push(entry("com.example.mail", now_ms - day_ms, 1_800_000));
        usage.push(entry("com.example.maps", now_ms - 2 * day_ms, 900_000));
        let ranked = otto_suggest_rank_most_used(usage);
        assert_eq!(ranked.iter().filter(|p| *p == "com.muse").count(), 1);
        assert_eq!(ranked.len(), 3);
        // Muse: 7 x 600s = 4200s total — most used overall, even
        // though mail's single day (1800s) beats any one Muse day.
        assert_eq!(ranked[0], "com.muse");
        assert_eq!(ranked[1], "com.example.mail");
        assert_eq!(ranked[2], "com.example.maps");
    }

    /// P5.23 (D142/D143 mechanism proof, Robert's P5.22 re-test):
    /// the two modes MUST diverge on the same input, or the mode
    /// picker cannot visibly re-rank the row. Steady: 7 x 600s =
    /// 4200s total, but all of it 6-12 days stale. Binge: one
    /// 1800s session today. Most Used ranks by total, so Steady
    /// wins (4200s > 1800s); Recently Used divides by recency
    /// (Steady's last use 6 days ago: 4200s / 7 = 600s), so Binge
    /// wins (1800s > 600s). If this test ever goes green on both
    /// rankers returning the same order, the picker is decorative.
    #[test]
    fn suggest_rank_modes_diverge_on_same_input() {
        let now_ms = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_millis() as i64)
            .unwrap_or(0);
        let day_ms = 24 * 3_600_000i64;
        let mut usage = Vec::new();
        for d in 6..13 {
            usage.push(entry("com.example.steady", now_ms - d * day_ms, 600_000));
        }
        usage.push(entry("com.example.binge", now_ms, 1_800_000));
        let recent = otto_suggest_rank(usage.clone());
        let most_used = otto_suggest_rank_most_used(usage);
        assert_eq!(recent.len(), 2);
        assert_eq!(most_used.len(), 2);
        assert_eq!(recent[0], "com.example.binge");
        assert_eq!(recent[1], "com.example.steady");
        assert_eq!(most_used[0], "com.example.steady");
        assert_eq!(most_used[1], "com.example.binge");
        assert_ne!(recent, most_used);
    }

    /// P5.24 (D142 mechanism proof, REALISTIC daily-driver data):
    /// a stale heavy app vs a fresh moderate one. Steady: 10000s
    /// total, last used 3 days ago. Fresh: 3000s total, last used
    /// 10 minutes ago. Most Used ranks by total, so Steady wins
    /// (10000s > 3000s); Recently Used divides by recency
    /// (Steady: 10000s / (1 + 72/24) = 2500s; Fresh: 3000s /
    /// (1 + 0.167/24) = ~2979s), so Fresh wins. The orders
    /// diverge — the rankers are not decorative. (On typical
    /// daily-driver data the VISIBLE top 5 can still coincide:
    /// every top app was used within the last day, so the recency
    /// divisor barely separates them. That coincidence is why the
    /// row can look unchanged when the mode flips — it is not
    /// proof the mechanism is broken, and the P5.24 Suggestions.kt
    /// log now carries both rankers' orders so it is demonstrable
    /// from logcat.)
    #[test]
    fn suggest_rank_modes_diverge_realistic_daily_driver() {
        let now_ms = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_millis() as i64)
            .unwrap_or(0);
        let usage = vec![
            entry("com.example.steady", now_ms - 3 * 24 * 3_600_000, 10_000_000),
            entry("com.example.fresh", now_ms - 10 * 60_000, 3_000_000),
        ];
        let recent = otto_suggest_rank(usage.clone());
        let most_used = otto_suggest_rank_most_used(usage);
        assert_eq!(recent.len(), 2);
        assert_eq!(most_used.len(), 2);
        assert_eq!(recent[0], "com.example.fresh");
        assert_eq!(recent[1], "com.example.steady");
        assert_eq!(most_used[0], "com.example.steady");
        assert_eq!(most_used[1], "com.example.fresh");
        assert_ne!(recent, most_used);
    }
}
