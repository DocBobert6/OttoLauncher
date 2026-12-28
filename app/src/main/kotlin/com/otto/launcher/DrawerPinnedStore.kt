package com.otto.launcher

import android.content.Context
import android.util.Log
import com.otto.core.ottoDrawerPinnedAll
import com.otto.core.ottoDrawerPinnedSet

/**
 * The drawer pinned-items store (P4.5, D76 REVISED, plan §8): the
 * order ids ("app:package/class" for apps, "folder:<uuid>" for
 * folders) the user pinned to the top of the drawer via the
 * long-press popup. Same pattern as the drawer-order store: Rust
 * owns the schema (versioned JSON, fail-closed — a corrupt store or
 * unknown version resets to nothing pinned), Kotlin only persists
 * the JSON string in SharedPreferences and passes it through. The
 * list is stored wholesale: pinning or unpinning one item rewrites
 * the set. An empty list means nothing pinned.
 */
class DrawerPinnedStore(context: Context) {
    private val prefs = context.getSharedPreferences("otto_drawer_pinned", Context.MODE_PRIVATE)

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

    /** The pinned item ids, in pin order. Empty when nothing is pinned. */
    fun all(): List<String> = runCatching {
        ottoDrawerPinnedAll(load())
    }.onFailure {
        Log.w("Otto", "Drawer pinned store read failed: $it")
    }.getOrDefault(emptyList())

    /** Replace the pinned items with [items] (empty clears them). */
    fun set(items: List<String>) {
        runCatching {
            save(ottoDrawerPinnedSet(load(), items))
        }.onFailure {
            Log.w("Otto", "Drawer pinned store write failed: $it")
        }
    }
}
