package com.otto.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.util.Log

/**
 * Tappable clock/date/phone (P3.3, D20): tapping the time opens the
 * Clock app, tapping the date opens the Calendar app, Talk opens the
 * Phone app the same way. If no default app is detected for one of
 * them, the user is prompted to pick an app (a chooser) and the choice
 * is remembered — in the same Rust assignment store as the P3 dock/rail
 * picks (AssignmentSlots.DEFAULT_*), as an "app:package/class" target.
 * The Settings entries for each default (Clock app, Calendar app,
 * Phone app — set independently) land in P4.1, which reads and writes
 * exactly these slots; nothing here builds Settings UI.
 *
 * Resolution order for a tap (resolveDefaultOpen):
 *   1. the remembered choice, if it still resolves — launch it;
 *   2. exactly one candidate app → launch it (no prompt needed);
 *   3. the user's system default, if they set one → launch it;
 *   4. otherwise the picker sheet, and the pick is remembered.
 * Zero candidates: log and do nothing (nothing to open).
 */
enum class DefaultAppKind(val slot: String, val sheetTitle: String) {
    CLOCK(AssignmentSlots.DEFAULT_CLOCK, "Choose a Clock app"),
    CALENDAR(AssignmentSlots.DEFAULT_CALENDAR, "Choose a Calendar app"),
    PHONE(AssignmentSlots.DEFAULT_PHONE, "Choose a Phone app"),
}

/** The intent(s) that answer a kind, in the order they are tried. */
private fun kindIntents(kind: DefaultAppKind): List<Intent> = when (kind) {
    DefaultAppKind.CLOCK -> listOf(Intent(AlarmClock.ACTION_SHOW_ALARMS))
    DefaultAppKind.CALENDAR -> listOf(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR),
        Intent(Intent.ACTION_VIEW, CalendarContract.CONTENT_URI),
    )
    DefaultAppKind.PHONE -> listOf(Intent(Intent.ACTION_DIAL))
}

/**
 * The intents used to FIND candidates for a kind — the intents a
 * picker offers and the intents the system-default step checks.
 * This is deliberately narrower than [kindIntents] for CALENDAR:
 * kindIntents includes a generic VIEW on the calendar provider URI
 * for LAUNCHING a remembered calendar (it opens at today), but that
 * VIEW matches any app with a broad content-scheme VIEW filter —
 * Messages, Google, Select and UniPatcher all answered it on
 * Robert's phone (batch checklist, 2026-12-02) and landed in the
 * Calendar picker. Candidates come only from the category intent,
 * which only real calendar apps answer. Clock and Phone need no
 * such split — their kindIntents are category-only already, so
 * their pickers are unchanged.
 */
private fun candidateIntents(kind: DefaultAppKind): List<Intent> = when (kind) {
    DefaultAppKind.CALENDAR -> listOf(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR),
    )
    else -> kindIntents(kind)
}

/**
 * Every app that answers a kind's intent(s), as DrawerApp rows for the
 * picker — same shape as the drawer list (id, label, icon, launch
 * intent), so the picker sheet renders them as-is. The launch intent
 * is the kind's own intent aimed at the exact activity, so picking a
 * dialer opens the dial pad, picking a clock opens its alarms, and
 * picking a calendar opens it at today.
 *
 * Clock fallback: if no app answers SHOW_ALARMS, fall back to the
 * Google Clock package by name (Pixel default) — the same fallback
 * AppResolve.resolveClock uses for the rail tile.
 */
fun queryDefaultCandidates(context: Context, kind: DefaultAppKind): List<DrawerApp> {
    val pm = context.packageManager
    val seen = HashSet<String>()
    val out = ArrayList<DrawerApp>()
    for (query in candidateIntents(kind)) {
        val infos = runCatching { pm.queryIntentActivities(query, 0) }.getOrNull()
            ?: continue
        for (info in infos) {
            val pkg = info.activityInfo.packageName
            val cls = info.activityInfo.name
            val id = "$pkg/$cls"
            if (!seen.add(id)) continue
            val label = runCatching { info.loadLabel(pm).toString() }.getOrNull()
                ?: continue
            val icon = runCatching { info.loadIcon(pm)?.toImageBitmap(192) }.getOrNull()
            val launch = Intent(query).apply {
                component = ComponentName(pkg, cls)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            out.add(DrawerApp(id, label, icon, launch))
        }
    }
    if (out.isEmpty() && kind == DefaultAppKind.CLOCK) {
        // No SHOW_ALARMS handler — try the Google Clock package by name.
        val desk = runCatching { pm.getLaunchIntentForPackage("com.google.android.deskclock") }
            .getOrNull()?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        val component = desk?.component
        if (desk != null && component != null) {
            val label = runCatching {
                pm.getApplicationLabel(pm.getApplicationInfo(component.packageName, 0)).toString()
            }.getOrNull() ?: "Clock"
            val icon = runCatching {
                pm.getApplicationIcon(component.packageName)?.toImageBitmap(192)
            }.getOrNull()
            out.add(DrawerApp("${component.packageName}/${component.className}", label, icon, desk))
        }
    }
    return out
}

/**
 * The component the user has set as their system default for [query],
 * or null when there is none. resolveActivity with MATCH_DEFAULT_ONLY
 * answers with the system's own resolver activity when several apps
 * match and no default is set — the resolver lives in the framework
 * "android" package, so that package (or a ResolverActivity class
 * name) means "no default", never a real app.
 */
private fun systemDefaultComponent(pm: PackageManager, query: Intent): ComponentName? {
    val resolved = runCatching {
        pm.resolveActivity(query, PackageManager.MATCH_DEFAULT_ONLY)
    }.getOrNull() ?: return null
    val activity = resolved.activityInfo ?: return null
    if (activity.packageName == "android") return null
    if (activity.name.contains("ResolverActivity")) return null
    return ComponentName(activity.packageName, activity.name)
}

/**
 * Launch the remembered choice for [kind]. Returns false when there
 * is none, or when the stored app no longer resolves — then the slot
 * is cleared, so the next tap re-picks instead of failing forever
 * (the app may have been uninstalled since it was picked).
 *
 * The stored component is launched with the kind's own intent first
 * (dial pad for the dialer, alarms for the clock, today for the
 * calendar) and with its plain launcher intent as a fallback — the
 * two agree on the app, only the entry point differs.
 */
private fun launchStoredDefault(
    context: Context,
    store: AssignmentStore,
    kind: DefaultAppKind,
): Boolean {
    val target = store.get(kind.slot) ?: return false
    val id = AssignmentTargets.appId(target) ?: return false
    val slash = id.indexOf('/')
    if (slash <= 0) {
        store.clear(kind.slot)
        return false
    }
    val component = ComponentName(id.substring(0, slash), id.substring(slash + 1))
    for (launch in kindIntents(kind).map { query ->
        Intent(query).apply {
            this.component = component
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    } + Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).apply {
        this.component = component
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }) {
        if (startAppWithOttoAnimation(context, launch)) return true
    }
    Log.w("Otto", "Stored ${kind.slot} app $id no longer launches — clearing the choice")
    store.clear(kind.slot)
    return false
}

/**
 * Open the app for [kind] — the remembered choice, the only
 * candidate, or the system default, in that order. Returns null when
 * something launched (or when there is nothing to open — zero
 * candidates is logged, not shown). Returns the candidate list when
 * the user must pick: the caller shows DefaultAppPickerSheet, and the
 * pick is stored in the kind's slot by the sheet's onPick.
 *
 * Call off the main thread (PackageManager queries + icon decodes);
 * startActivity is safe from any thread with FLAG_ACTIVITY_NEW_TASK,
 * which every intent here carries.
 */
fun resolveDefaultOpen(
    context: Context,
    store: AssignmentStore,
    kind: DefaultAppKind,
): List<DrawerApp>? {
    // 1. The remembered choice.
    if (launchStoredDefault(context, store, kind)) return null
    // 2. The candidates.
    val candidates = queryDefaultCandidates(context, kind)
    if (candidates.isEmpty()) {
        Log.w("Otto", "No app found for ${kind.slot} — nothing to open")
        return null
    }
    if (candidates.size == 1) {
        val launch = candidates[0].launchIntent
        if (launch != null && startAppWithOttoAnimation(context, launch)) {
            return null
        }
        // The only candidate failed to launch — offer the list rather
        // than failing silently; the pick re-tries the launch.
        return candidates
    }
    // 3. The user's system default, if they set one.
    val pm = context.packageManager
    for (query in candidateIntents(kind)) {
        val def = systemDefaultComponent(pm, query) ?: continue
        val launch = Intent(query).apply {
            component = def
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (startAppWithOttoAnimation(context, launch)) return null
    }
    // 4. No default — the user picks, and the choice is remembered.
    return candidates
}
