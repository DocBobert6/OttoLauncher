package com.otto.launcher

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import com.otto.core.ottoAssignmentAll
import com.otto.core.ottoAssignmentClear
import com.otto.core.ottoAssignmentGet
import com.otto.core.ottoAssignmentSet

/**
 * Assignment slots (P3, D11/D1/D13/D3): every dock button and every rail
 * tile that can hold a user-picked app or action. The slot names are the
 * Rust store's keys (lib.rs ASSIGNMENT_SLOTS) — the two lists must match
 * exactly, or the Rust side ignores the write.
 */
object AssignmentSlots {
    const val TALK = "talk"
    const val CENTRE = "centre"
    const val EMPTY = "empty"
    fun soft(index: Int): String = "soft$index" // 1..4
    fun rail(index: Int): String = "rail$index" // 0..14 (0..4 defaults, 5..14 added)
    // P3.3 (D20): per-item default apps — the remembered choice for
    // tapping the time (Clock), the date (Calendar) and Talk (Phone).
    // These slots live in the same Rust store (lib.rs ASSIGNMENT_SLOTS)
    // and hold "app:package/class" targets, so P4.1's Settings UI reads
    // and writes exactly these slots — no second store, no new schema.
    const val DEFAULT_CLOCK = "defaultClock"
    const val DEFAULT_CALENDAR = "defaultCalendar"
    const val DEFAULT_PHONE = "defaultPhone"
    // P4 (D31): icon-pack selection — which pack each surface uses.
    // These slots live in the same Rust store (lib.rs ASSIGNMENT_SLOTS)
    // and hold a pack's package name; absent means "Use default pack",
    // and the "system" sentinel (IconPack.kt ICON_PACK_SYSTEM) means
    // system icons for that surface. P4.2's Settings UI reads and
    // writes exactly these slots — the resolver only reads them.
    const val ICON_PACK_DEFAULT = "iconPackDefault"
    const val ICON_PACK_DOCK = "iconPackDock"
    const val ICON_PACK_DRAWER = "iconPackDrawer"
    const val ICON_PACK_RAIL = "iconPackRail"
    // P105 (D162): the home-screen canvas gets its own slot — it
    // no longer reads the drawer slot. Q1 migration: fall back to
    // default (the canvas reads the new, empty slot).
    const val ICON_PACK_CANVAS = "iconPackCanvas"
}

/**
 * Assignment targets (P3): opaque strings the Rust store holds and
 * Kotlin interprets. No assignment for a slot means its built-in
 * default (Talk = dialer, centre = drawer, rail = the D3 five,
 * empty/softkeys = unset).
 */
object AssignmentTargets {
    /** Launch that exact launcher activity ("package/class"). */
    fun app(id: String): String = "app:$id"

    /** Lock the screen (Accessibility first, Device Admin fallback — see tryLockScreen). */
    const val LOCK = "action:lock"

    /** Open the app drawer (centre slot only). */
    const val DRAWER = "action:drawer"

    fun isApp(target: String): Boolean = target.startsWith("app:")
    fun appId(target: String): String? =
        if (isApp(target)) target.removePrefix("app:") else null

    /** A web shortcut pinned from the browser (P115, D164):
     * "shortcut:<recordId>" — the record id is Otto-generated (see
     * WebShortcutStore); the tap dispatches on this form, never on
     * the stored intent alone. */
    fun shortcut(recordId: String): String = "shortcut:$recordId"

    fun isShortcut(target: String): Boolean = target.startsWith("shortcut:")
    fun shortcutId(target: String): String? =
        if (isShortcut(target)) target.removePrefix("shortcut:") else null
}

/**
 * The assignment store (P3, plan §8): the Rust core owns the schema,
 * the slot list and every mutation; Kotlin only persists the JSON
 * string in SharedPreferences and passes it through. Rust fails closed
 * (corrupt JSON / unknown version / unknown slot → empty store), so a
 * bad assignment can never brick home. If a Rust call ever throws,
 * the store keeps its last good in-memory copy and logs — the
 * assignment UI degrades to defaults rather than crashing.
 */
class AssignmentStore(context: Context) {
    private val prefs = context.getSharedPreferences("otto_assignments", Context.MODE_PRIVATE)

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

    /** Every stored assignment, slot -> target. */
    fun all(): Map<String, String> = runCatching {
        ottoAssignmentAll(load()).associate { it.slot to it.target }
    }.onFailure {
        Log.w("Otto", "Assignment store read failed: $it")
    }.getOrDefault(emptyMap())

    /** The target stored for [slot], or null when it has no assignment. */
    fun get(slot: String): String? = runCatching {
        ottoAssignmentGet(load(), slot)
    }.onFailure {
        Log.w("Otto", "Assignment get($slot) failed: $it")
    }.getOrNull()

    /** Store [target] for [slot] (unknown slots are ignored by Rust). */
    fun set(slot: String, target: String) {
        runCatching {
            save(ottoAssignmentSet(load(), slot, target))
        }.onFailure {
            Log.w("Otto", "Assignment set($slot) failed: $it")
        }
    }

    /** Clear [slot] back to its built-in default. */
    fun clear(slot: String) {
        runCatching {
            save(ottoAssignmentClear(load(), slot))
        }.onFailure {
            Log.w("Otto", "Assignment clear($slot) failed: $it")
        }
    }
}

/**
 * Launch an assignment [target]. Returns true when something was
 * launched. "action:drawer" is NOT launched here — the caller
 * (HomeScreen) opens the drawer itself, since that is home-screen
 * state, not an activity launch.
 */
fun launchAssignmentTarget(context: Context, target: String): Boolean {
    return when {
        AssignmentTargets.isApp(target) -> {
            val id = AssignmentTargets.appId(target) ?: return false
            val slash = id.indexOf('/')
            if (slash <= 0) return false
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).apply {
                component = ComponentName(id.substring(0, slash), id.substring(slash + 1))
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startAppWithOttoAnimation(context, intent)
        }
        target == AssignmentTargets.LOCK -> tryLockScreen(context)
        else -> false
    }
}

/**
 * Lock the screen (P3 picker action; D101 order, P4.12). Tries the
 * AccessibilityService first (GLOBAL_ACTION_LOCK_SCREEN behaves like
 * the power button, so fingerprint unlock still works); falls back to
 * DevicePolicyManager.lockNow() when the service is not connected
 * (the P3 path — lockNow forces a PIN/pattern, AOSP
 * requireStrongAuth STRONG_AUTH_REQUIRED_AFTER_DPM_LOCK_NOW). If
 * neither is set up, opens the Accessibility settings so the user
 * can enable the service — the one-time, app-guided step (sideloaded
 * apps also need "Allow restricted settings" first on Android 13+).
 * The admin can lock and nothing else (res/xml/device_admin.xml
 * declares force-lock only).
 */
fun tryLockScreen(context: Context): Boolean {
    if (OttoLockAccessibilityService.lockScreen()) return true
    val activity = context as? Activity ?: return false
    val dpm = activity.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        ?: return false
    val admin = ComponentName(activity, OttoDeviceAdminReceiver::class.java)
    if (!dpm.isAdminActive(admin)) {
        // P4.14 (D106 rework): the Accessibility attempt is the
        // FIRST move — tapping Otto there is what makes the
        // "Allow restricted settings" option appear in App info
        // (it only appears after the first blocked attempt), so
        // the toast tells the user the whole path up front instead
        // of leaving them at the denial with nowhere to go.
        Toast.makeText(
            activity,
            "Tap Otto, then allow restricted settings in Otto's App info (⋮ menu) and switch Otto on here.",
            Toast.LENGTH_LONG,
        ).show()
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        runCatching { activity.startActivity(intent) }.onFailure {
            Log.w("Otto", "Accessibility settings did not launch: $it")
        }
        return false
    }
    return runCatching {
        dpm.lockNow()
        true
    }.onFailure {
        Log.w("Otto", "lockNow failed: $it")
    }.getOrDefault(false)
}

/**
 * P101 (D159): open the notification shade through the lock
 * service (GLOBAL_ACTION_NOTIFICATIONS) — the notification pill's
 * tap. The same just-in-time enable prompt as Lock: when the
 * service is not connected, open the Accessibility settings so
 * the user can enable it. There is no Device Admin fallback (the
 * shade is an accessibility action only), and no swipe-down
 * gesture anywhere (D53 stands declined).
 */
fun tryShowNotifications(context: Context): Boolean {
    if (OttoLockAccessibilityService.showNotifications()) return true
    val activity = context as? Activity ?: return false
    Toast.makeText(
        activity,
        "Tap Otto, then allow restricted settings in Otto's App info (⋮ menu) and switch Otto on here.",
        Toast.LENGTH_LONG,
    ).show()
    val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
    runCatching { activity.startActivity(intent) }.onFailure {
        Log.w("Otto", "Accessibility settings did not launch: $it")
    }
    return false
}
