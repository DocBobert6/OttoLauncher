package com.otto.launcher

import android.content.Context
import android.util.Log
import com.otto.core.ottoDrawerOrderAll
import com.otto.core.ottoDrawerOrderSet

/**
 * The drawer custom-order store (P4.4, D71 REVISED, plan §8): the
 * user's own ordering of the drawer items — "app:package/class" for
 * apps, "folder:<uuid>" for folders. Same pattern as the folders
 * store: Rust owns the schema (versioned JSON, fail-closed — a
 * corrupt store or unknown version resets to no custom order, so the
 * drawer falls back to alphabetical), Kotlin only persists the JSON
 * string in SharedPreferences and passes it through. The order is
 * stored wholesale: the reorder sheet computes the new list and
 * saves it. An empty list means no custom order (alphabetical).
 */
class DrawerOrderStore(context: Context) {
    private val prefs = context.getSharedPreferences("otto_drawer_order", Context.MODE_PRIVATE)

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

    /** The stored custom order, empty when the user never reordered. */
    fun all(): List<String> = runCatching {
        ottoDrawerOrderAll(load())
    }.onFailure {
        Log.w("Otto", "Drawer order store read failed: $it")
    }.getOrDefault(emptyList())

    /** Replace the custom order with [items] (empty clears it). */
    fun set(items: List<String>) {
        runCatching {
            save(ottoDrawerOrderSet(load(), items))
        }.onFailure {
            Log.w("Otto", "Drawer order store write failed: $it")
        }
    }
}
