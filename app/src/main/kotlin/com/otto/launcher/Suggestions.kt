package com.otto.launcher

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process
import android.util.Log
import com.otto.core.UsageEntry
import com.otto.core.ottoSuggestRank
import com.otto.core.ottoSuggestRankMostUsed
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * App suggestions (D50, P5.19): usage-based, OFF by default.
 * Kotlin asks UsageStatsManager for the last 7 days and ranks them;
 * Kotlin filters the ranking to installed drawer apps and shows
 * the top 5 (P5.22, D141 — was 6). The usage-stats permission is
 * explained in Settings and asked in a later onboarding screen —
 * this build only links to the system usage-access screen from
 * Settings.
 *
 * D140 (P5.22): Otto Launcher never suggests itself — its own
 * package is filtered out before the take.
 *
 * D142 (P5.22): the mode is the user's pick — Most Used ranks by
 * total foreground time over the 7 days (the Rust core's
 * otto_suggest_rank_most_used); Recently Used keeps the Rust
 * core's recency-weighted ranking (the ranking the row has always
 * shown, and the default). Both rank the same collapsed
 * per-package entries (total summed, last-used the most recent).
 * The Most Used ranking lives in Rust because Kotlin cannot read
 * UsageEntry.package — `package` is a Kotlin keyword, and the
 * UniFFI record field cannot be named from Kotlin code (the first
 * P5.22 push failed CI on it).
 *
 * D143 (P5.22, fixed P5.24; refined by D148 in P5.25): when
 * new-apps-first is on, new UNOPENED apps installed within the
 * last 7 days (the same window as the usage query) are boosted
 * to the front of the row (most recently installed first); the
 * rest follow in ranked order. An app stops being "new" after
 * 7 days, and (D148) once it has been opened at all.
 *
 * D148 (P5.25, Robert 2026-12-05): new-apps-first applies only to
 * new UNOPENED apps. Once an app has been launched/opened, it no
 * longer counts as new and falls into its normal ranking — it is
 * NOT boosted to the front. "Opened" = has any usage (appears in
 * the usage stats with totalTimeInForeground > 0). The no-usage
 * prepend is unopened by definition and stays (most recently
 * installed first); the change is to the WITH-usage partition,
 * which no longer boosts at all. Ordered = newWithoutUsage +
 * distinct (the full ranked list in order). The 7-day window
 * (D143) stays. One getInstalledPackages(0) call only, as now.
 *
 * P5.26 (D148, the real fix — Robert's P5.25 re-test: opened new
 * apps were STILL boosted to the front). The P5.25 test was
 * `pkg !in rankedPkgs`, where rankedPkgs came from `distinct` —
 * the ranker output, which the Rust core truncates to 8
 * (otto_suggest_rank / otto_suggest_rank_most_used end in
 * truncate(8)). An opened new app ranked 9th or lower was NOT
 * in rankedPkgs, so the code misread it as "without usage" and
 * prepended it. The usage test now reads the raw UsageStats
 * (UsageStats.packageName) — the same filter the entries were
 * built from — not the capped ranker output. No Rust change:
 * the row shows 5, the cap of 8 is fine.
 *
 * P5.27 (D148, the audit's three parts — Robert's hard line:
 * if this build does not fix D148 on device, suggestions /
 * new-apps-first is abandoned): (1) the row RECOMPUTES on
 * return and on drawer open — a suggestionsVersion state bumped
 * in the ON_RESUME observer and keyed into the effect (HomeScreen),
 * because none of the old keys changes when an app is opened;
 * (2) the "opened" test uses the real-time event log
 * (launchCounts from queryLaunchCounts) OR the aggregated stats,
 * because UsageStats aggregation lags minutes behind a launch;
 * (3) the boost runs ONLY in Recently Used mode (Robert
 * 2026-12-05 20:19 EST) — Most Used never boosts a new app.
 *
 * P5.24 (D143, the real bug — Robert's P5.23 re-test): a newly
 * installed app with NO usage could never enter the row at all.
 * The P5.22 partition only reordered apps already in the ranked
 * list, and the usage filter (`totalTimeInForeground > 0`) ran
 * BEFORE the partition — so a new app with no usage entries was
 * filtered out before new-apps-first ever saw it. The P5.23
 * "coinciding rankings" explanation is DISPROVED by that test:
 * the app never showed, not merely ranked low. The fix: when
 * new-apps-first is on, drawer apps installed within 7 days that
 * are NOT in the ranked list are prepended (most recently
 * installed first) ahead of the ranked new apps, ahead of the
 * rest. Install times come from ONE getInstalledPackages(0)
 * call, never a getPackageInfo per app.
 */

/**
 * P101 (D158): the suggestions UI is HIDDEN until the D148 fix
 * lands post-release — the Settings toggle (and its grant row,
 * order choice and new-apps-first toggle), the drawer row query
 * and the onboarding usage ask are all gated on this ONE
 * compile-time constant. It is a const val, so the compiler folds
 * the dead branches away (the hidden strings never reach the
 * dex). The suggestions code, the rankers and the stored
 * `suggestionsOn` setting are untouched — a user with suggestions
 * ON in 1.0.0 keeps their setting, and the toggle returns with
 * the D148 fix as a one-line flip (true).
 */
const val SUGGESTIONS_VISIBLE = false

/** Whether the user granted Otto usage-stats access (Settings grant). */
fun hasUsageAccess(context: Context): Boolean {
    val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
        ?: return false
    return appOps.checkOpNoThrow(
        AppOpsManager.OPSTR_GET_USAGE_STATS,
        Process.myUid(),
        context.packageName,
    ) == AppOpsManager.MODE_ALLOWED
}

/** Otto's own package — never a suggestion (D140). */
private const val OTTO_PACKAGE = "com.otto.launcher"

/** A "new" app for the new-apps-first toggle: installed within the last 7 days. */
private const val NEW_APP_WINDOW_MS = 7L * 24L * 3600L * 1000L

/** Launch counts per package over [startMs]..[endMs] (P5.25,
 * the re-rank trace): MOVE_TO_FOREGROUND events from
 * UsageStatsManager.queryEvents (API 21+). Never throws —
 * diagnostics must never crash suggestions. */
private fun queryLaunchCounts(
    usageStats: UsageStatsManager,
    startMs: Long,
    endMs: Long,
): Map<String, Int> = runCatching {
    val counts = HashMap<String, Int>()
    val events = usageStats.queryEvents(startMs, endMs)
    val event = UsageEvents.Event()
    while (events.hasNextEvent()) {
        events.getNextEvent(event)
        if (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) {
            val pkg = event.packageName ?: continue
            counts[pkg] = (counts[pkg] ?: 0) + 1
        }
    }
    counts
}.getOrDefault(emptyMap())

/** One per-app line of the last suggestions trace. */
data class SuggestionsTraceApp(
    val label: String,
    val pkg: String,
    val lastUsedMs: Long,
    val totalMs: Long,
    val launches: Int,
)

/**
 * The last suggestions trace (P5.26, item 2): the same block the
 * logcat trace carries, kept in memory for the Settings
 * diagnostics page — Robert cannot do logcats, so the trace must
 * be readable on the phone. Orders are package names; the page
 * resolves labels from [perApp].
 */
data class SuggestionsTrace(
    val capturedAtMs: Long,
    val mode: SuggestionsMode,
    val newAppsFirst: Boolean,
    val rankersDiverge: Boolean,
    val top5Diverge: Boolean,
    val perApp: List<SuggestionsTraceApp>,
    val recentOrder: List<String>,
    val mostUsedOrder: List<String>,
    val appliedOrder: List<String>,
    val row: List<String>,
)

/** The last captured suggestions trace, or null before the first query. */
object SuggestionsTraceStore {
    private val _last = MutableStateFlow<SuggestionsTrace?>(null)
    val last: StateFlow<SuggestionsTrace?> = _last.asStateFlow()
    fun record(trace: SuggestionsTrace) {
        _last.value = trace
    }
}

/**
 * The suggested drawer apps, most suggested first (at most 5).
 * Empty when the permission is missing, when there is no usage, or
 * when the ranking fails — suggestions never crash the drawer.
 */
fun querySuggestedApps(
    context: Context,
    drawerApps: List<DrawerApp>,
    mode: SuggestionsMode = SuggestionsMode.RECENTLY_USED,
    newAppsFirst: Boolean = false,
): List<DrawerApp> {
    if (!hasUsageAccess(context)) return emptyList()
    val usageStats = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
        ?: return emptyList()
    val now = System.currentTimeMillis()
    val weekMs = 7L * 24L * 3600L * 1000L
    val stats = runCatching {
        usageStats.queryUsageStats(
            UsageStatsManager.INTERVAL_DAILY,
            now - weekMs,
            now,
        )
    }.getOrNull() ?: return emptyList()
    val entries = stats
        .filter { it.totalTimeInForeground > 0 && it.lastTimeUsed > 0 }
        .map { UsageEntry(it.packageName, it.lastTimeUsed, it.totalTimeInForeground) }
    // D142: Most Used ranks the collapsed per-package entries by
    // total foreground time (ties on the package name, so the order
    // is deterministic); Recently Used keeps the Rust ranker.
    // Both rankers live in the Rust core (see the KDoc above).
    // Both are computed on the same entries every query, so the
    // log below shows both orders and the mechanism is demonstrable
    // from logcat even when the visible top 5 coincides.
    val recentRanked: List<String> =
        runCatching { ottoSuggestRank(entries) }.getOrDefault(emptyList())
    val mostUsedRanked: List<String> =
        runCatching { ottoSuggestRankMostUsed(entries) }.getOrDefault(emptyList())
    val ranked: List<String> = when (mode) {
        SuggestionsMode.MOST_USED -> mostUsedRanked
        SuggestionsMode.RECENTLY_USED -> recentRanked
    }
    // D140: Otto never suggests itself. P5.20 (D50 dedupe,
    // belt-and-braces): the row must never repeat an app whatever
    // the ranker returns — each package at most once, filled with
    // the next most-used.
    val distinct = ranked
        .filter { it != OTTO_PACKAGE }
        .mapNotNull { pkg ->
            drawerApps.firstOrNull { it.id.substringBefore('/') == pkg }
        }.distinctBy { it.id.substringBefore('/') }
    // D143 (P5.24) + D148 (P5.25): new apps first — newly
    // installed drawer apps with NO usage never reach the ranked
    // list, so they are prepended, most recently installed first
    // (newWithoutUsage); they are unopened by definition. D148:
    // an app WITH usage has been opened, so it is NOT new and
    // must NOT be boosted — it stays in the ranked list at its
    // normal position. Ordered = newWithoutUsage + distinct (the
    // full ranked list in order). Install times come from ONE
    // getInstalledPackages(0) call, built into a package ->
    // firstInstallTime map used for the no-usage scan. Otto
    // itself is excluded (D140).
    // P5.27 (D148, the audit's parts 2 + 3): launchCounts is the
    // real-time event log (MOVE_TO_FOREGROUND via queryEvents) —
    // computed BEFORE the boost so the "opened" test can use it.
    // And the boost runs ONLY in Recently Used mode (Robert
    // 2026-12-05 20:19 EST): Most Used never boosts a new app.
    val launchCounts = queryLaunchCounts(usageStats, now - weekMs, now)
    val ordered = if (!newAppsFirst || mode != SuggestionsMode.RECENTLY_USED) {
        distinct
    } else {
        val pm = context.packageManager
        val installTimes: Map<String, Long> = runCatching {
            pm.getInstalledPackages(0)
                .associate { it.packageName to it.firstInstallTime }
        }.getOrDefault(emptyMap())
        fun isNew(pkg: String): Boolean {
            val installed = installTimes[pkg] ?: return false
            return now - installed <= NEW_APP_WINDOW_MS
        }
        // P5.26 (D148, the real fix — see the KDoc above): the
        // usage test reads the raw UsageStats, not the capped
        // ranker output. `distinct` holds at most 8 packages
        // (the Rust rankers truncate to 8), so an opened new
        // app ranked 9th or lower was misread as "without
        // usage" and prepended. `stats` is the Android
        // UsageStats list — Kotlin CAN read
        // UsageStats.packageName (it cannot read
        // UsageEntry.package, a UniFFI record field, because
        // `package` is a Kotlin keyword).
        val usedPkgs = stats
            .filter { it.totalTimeInForeground > 0 && it.lastTimeUsed > 0 }
            .map { it.packageName }
            .toSet()
        val newWithoutUsage = drawerApps
            .filter { app ->
                val pkg = app.id.substringBefore('/')
                pkg != OTTO_PACKAGE && isNew(pkg) && pkg !in usedPkgs && (launchCounts[pkg] ?: 0) == 0
            }
            .sortedByDescending { installTimes[it.id.substringBefore('/')] ?: 0L }
        newWithoutUsage + distinct
    }
    // P5.23 (D142/D143 mechanism proof, Robert's P5.22 re-test):
    // the row must re-read the setting when it changes, and the
    // re-rank must be demonstrable from logcat (filter "Otto",
    // "Suggestions:"). P5.24: the log now carries BOTH rankers'
    // orders on every query, not just the mode's — the two modes
    // can coincide on the visible top 5 (every top app was used
    // within the last day, so the recency divisor barely separates
    // them), and a no-change row proves nothing either way. The
    // Rust divergence tests (suggest_rank_modes_diverge_on_same_input
    // and suggest_rank_modes_diverge_realistic_daily_driver) prove
    // the two rankers order the same input differently.
    // P5.25 (item 3, third attempt — the trace Robert asked for):
    // the mechanism was re-examined first and NO bug was found —
    // the setting writes through the Rust schema, the
    // LaunchedEffect keys on the mode and re-runs, the mode is
    // passed to this query, both rankers are computed every query,
    // and the row is built from the selected ranker. One masking
    // factor WAS found and removed by D148 (this build): with
    // new-apps-first on, new apps WITH usage were boosted to the
    // front in BOTH modes, so the row front was identical whatever
    // the mode. What remains is the trace below: per-app usage
    // data (last used, total time, launch count) and BOTH rankers'
    // orders, so the cause can be seen — whether the rankings
    // genuinely coincide (his usage data does not diverge) or one
    // ranker is not being applied. If the trace shows they
    // coincide, THE TRACE IS THE OUTCOME — do not claim a re-rank
    // fix that cannot be proven. Nothing here states flatly that
    // switching modes re-ranks the row.
    Log.i(
        "Otto",
        "Suggestions: mode=$mode newAppsFirst=$newAppsFirst " +
            "recent=[${recentRanked.joinToString()}] " +
            "mostUsed=[${mostUsedRanked.joinToString()}] " +
            "row=[${ordered.joinToString { it.id.substringBefore('/') }}]",
    )
    // The trace: one clearly-delimited block per query, wrapped
    // in runCatching so it can never crash suggestions. Per
    // candidate app: last used (epoch ms + hours ago), total
    // foreground time (ms + minutes), and launch count — then
    // both rankers' full orders, the mode actually applied, and
    // the final row, plus whether the rankers (and the visible
    // top 5) diverge at all.
    runCatching {
        // P5.27: launchCounts is computed above (before the boost)
        // and reused here — one queryEvents read per query.
        val collapsed = HashMap<String, Pair<Long, Long>>()
        for (s in stats) {
            if (s.totalTimeInForeground <= 0 || s.lastTimeUsed <= 0) continue
            val cur = collapsed[s.packageName]
            collapsed[s.packageName] =
                ((cur?.first ?: 0L) + s.totalTimeInForeground) to
                    maxOf(cur?.second ?: 0L, s.lastTimeUsed)
        }
        val rowPkgs = ordered.map { it.id.substringBefore('/') }
        val traceOrder = (rowPkgs + ranked + recentRanked + mostUsedRanked).distinct()
        Log.i(
            "Otto",
            "Suggestions trace begin: mode=$mode applied=$mode " +
                "rankersDiverge=${recentRanked != mostUsedRanked} " +
                "top5Diverge=${recentRanked.take(5) != mostUsedRanked.take(5)}",
        )
        for (pkg in traceOrder) {
            val (totalMs, lastUsedMs) = collapsed[pkg] ?: (0L to 0L)
            val hoursAgo = if (lastUsedMs > 0) (now - lastUsedMs) / 3_600_000.0 else -1.0
            Log.i(
                "Otto",
                "Suggestions trace: pkg=$pkg lastUsedMs=$lastUsedMs " +
                    "hoursAgo=${"%.1f".format(hoursAgo)} totalMs=$totalMs " +
                    "totalMin=${totalMs / 60_000} launches=${launchCounts[pkg] ?: 0}",
            )
        }
        Log.i(
            "Otto",
            "Suggestions trace end: recent=[${recentRanked.joinToString()}] " +
                "mostUsed=[${mostUsedRanked.joinToString()}] applied=$mode " +
                "row=[${ordered.joinToString { it.id.substringBefore('/') }}]",
        )
        // P5.26 (item 2): the same block, kept for the Settings
        // diagnostics page — the logcat trace above stays, this
        // is the on-phone copy. Labels resolve from the drawer
        // list at capture time, so the page never shows a bare
        // package name for an app it knows.
        val labelFor: (String) -> String = { pkg ->
            drawerApps.firstOrNull { it.id.substringBefore('/') == pkg }?.label ?: pkg
        }
        SuggestionsTraceStore.record(
            SuggestionsTrace(
                capturedAtMs = now,
                mode = mode,
                newAppsFirst = newAppsFirst,
                rankersDiverge = recentRanked != mostUsedRanked,
                top5Diverge = recentRanked.take(5) != mostUsedRanked.take(5),
                perApp = traceOrder.map { pkg ->
                    val (totalMs, lastUsedMs) = collapsed[pkg] ?: (0L to 0L)
                    SuggestionsTraceApp(
                        label = labelFor(pkg),
                        pkg = pkg,
                        lastUsedMs = lastUsedMs,
                        totalMs = totalMs,
                        launches = launchCounts[pkg] ?: 0,
                    )
                },
                recentOrder = recentRanked,
                mostUsedOrder = mostUsedRanked,
                appliedOrder = ranked,
                row = rowPkgs,
            ),
        )
    }
    // D141: 5 visible suggestions, not 6.
    return ordered.take(5)
}
