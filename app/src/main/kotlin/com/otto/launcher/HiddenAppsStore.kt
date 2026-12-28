package com.otto.launcher

import android.content.Context
import android.util.Log
import com.otto.core.ottoHiddenAppsAll
import com.otto.core.ottoHiddenAppsHide
import com.otto.core.ottoHiddenAppsUnhide

/**
 * The hidden-apps store (P4.2, D43, plan §8): the set of apps the
 * user hid from the drawer. The Rust core owns the schema (versioned
 * JSON, fail-closed — a corrupt store or unknown version resets to
 * an empty set, nothing hidden), Kotlin only persists the JSON
 * string in SharedPreferences and passes it through — the same
 * pattern as the assignment and icon-override stores. If a Rust
 * call ever throws, the store keeps its last good in-memory copy
 * and logs.
 *
 * The set is a filter on the DRAWER list only (HomeScreen applies
 * it when it builds the visible drawer list). An app hidden from
 * the drawer stays assigned on the dock or rail — the assignments
 * read the full app list, never the filtered one. Hidden apps are
 * unhidden from the Hidden apps list in Settings.
 */
class HiddenAppsStore(context: Context) {
    private val prefs = context.getSharedPreferences("otto_hidden_apps", Context.MODE_PRIVATE)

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

    /** Every hidden app ("package/class" keys). */
    fun all(): Set<String> = runCatching {
        ottoHiddenAppsAll(load()).toSet()
    }.onFailure {
        Log.w("Otto", "Hidden apps store read failed: $it")
    }.getOrDefault(emptySet())

    /** Hide [componentKey] ("package/class") from the drawer. */
    fun hide(componentKey: String) {
        runCatching {
            save(ottoHiddenAppsHide(load(), componentKey))
        }.onFailure {
            Log.w("Otto", "Hidden apps hide($componentKey) failed: $it")
        }
    }

    /** Unhide [componentKey] (back in the drawer). */
    fun unhide(componentKey: String) {
        runCatching {
            save(ottoHiddenAppsUnhide(load(), componentKey))
        }.onFailure {
            Log.w("Otto", "Hidden apps unhide($componentKey) failed: $it")
        }
    }
}
