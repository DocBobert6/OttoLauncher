package com.otto.launcher

import android.content.Context
import android.util.Log

/**
 * The per-app label-override store (P5.22, D145): long-pressing an
 * icon lets the user rename it — the custom label shows everywhere
 * the app's label shows (canvas, drawer, rail, dock, folders,
 * suggestions) and sorts by the new name.
 *
 * Same shape as the icon-override store (D30, IconPack.kt): one
 * value per launcher component ("package/class" key), persisted in
 * SharedPreferences. Unlike the icon store, the value is a plain
 * user-typed label — no schema to interpret, no versioned JSON, so
 * the store is Kotlin-only: each component id is its own
 * SharedPreferences key. A blank label clears the override (the
 * app goes back to its system name).
 *
 * The override is applied where the app list is resolved
 * ([resolveDrawerApps] takes the store) — so every surface that
 * reads the drawer list sees the renamed label, and nothing else
 * needs to know the store exists.
 */
class LabelOverrideStore(context: Context) {
    private val prefs = context.getSharedPreferences("otto_label_overrides", Context.MODE_PRIVATE)

    /** The custom label for [componentId] ("package/class"), or null when it has none. */
    fun get(componentId: String): String? = runCatching {
        prefs.getString(componentId, null)
    }.onFailure {
        Log.w("Otto", "Label override get failed: $it")
    }.getOrNull()

    /** Store [label] as the custom label for [componentId]; a blank label clears it. */
    fun set(componentId: String, label: String) {
        runCatching {
            if (label.isBlank()) {
                prefs.edit().remove(componentId).apply()
            } else {
                prefs.edit().putString(componentId, label).apply()
            }
        }.onFailure {
            Log.w("Otto", "Label override set failed: $it")
        }
    }

    /** Clear [componentId]'s override (back to the system name). */
    fun clear(componentId: String) {
        runCatching {
            prefs.edit().remove(componentId).apply()
        }.onFailure {
            Log.w("Otto", "Label override clear failed: $it")
        }
    }

    /** Every stored override, component id -> custom label. */
    fun all(): Map<String, String> = runCatching {
        prefs.all.mapNotNull { (key, value) ->
            (value as? String)?.let { key to it }
        }.toMap()
    }.onFailure {
        Log.w("Otto", "Label override store read failed: $it")
    }.getOrDefault(emptyMap())

    /** Replace every override with the backed-up map (P121, D48 restore). */
    fun restoreAll(entries: Map<String, String>) {
        prefs.edit().apply {
            clear()
            entries.forEach { (key, value) -> putString(key, value) }
        }.apply()
    }
}
