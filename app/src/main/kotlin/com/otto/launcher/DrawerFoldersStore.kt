package com.otto.launcher

import android.content.Context
import android.util.Log
import com.otto.core.DrawerFolder
import com.otto.core.ottoFolderAddApp
import com.otto.core.ottoFolderCreate
import com.otto.core.ottoFolderDelete
import com.otto.core.ottoFolderRemoveApp
import com.otto.core.ottoFolderRename
import com.otto.core.ottoFoldersAll
import java.util.UUID

/**
 * The drawer-folders store (P4.3, D47, plan §8): the folders the
 * user created in the drawer. The Rust core owns the schema
 * (versioned JSON, fail-closed — a corrupt store or unknown version
 * resets to no folders), Kotlin only persists the JSON string in
 * SharedPreferences and passes it through — the same pattern as the
 * assignment and hidden-apps stores. If a Rust call ever throws,
 * the store keeps its last good in-memory copy and logs.
 *
 * User-created folders only — no auto categories, no presets. An
 * app lives in at most one folder (Rust pulls it out of every other
 * folder on add). Deleting a folder just drops the folder — its
 * apps return to the main drawer grid.
 */
class DrawerFoldersStore(context: Context) {
    private val prefs = context.getSharedPreferences("otto_folders", Context.MODE_PRIVATE)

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

    /** Every folder, in creation order. */
    fun all(): List<DrawerFolder> = runCatching {
        ottoFoldersAll(load())
    }.onFailure {
        Log.w("Otto", "Drawer folders store read failed: $it")
    }.getOrDefault(emptyList())

    /** Create a folder called [name] and return it (or null when the name is blank). */
    fun create(name: String): DrawerFolder? {
        if (name.isBlank()) return null
        val folder = DrawerFolder(id = UUID.randomUUID().toString(), name = name.trim(), apps = emptyList())
        runCatching {
            save(ottoFolderCreate(load(), folder.id, folder.name))
        }.onFailure {
            Log.w("Otto", "Drawer folder create(${folder.name}) failed: $it")
            return null
        }
        return folder
    }

    /** Rename the folder with [id] to [name] (blank names are ignored). */
    fun rename(id: String, name: String) {
        if (name.isBlank()) return
        runCatching {
            save(ottoFolderRename(load(), id, name.trim()))
        }.onFailure {
            Log.w("Otto", "Drawer folder rename($id) failed: $it")
        }
    }

    /** Delete the folder with [id] — its apps return to the main grid. */
    fun delete(id: String) {
        runCatching {
            save(ottoFolderDelete(load(), id))
        }.onFailure {
            Log.w("Otto", "Drawer folder delete($id) failed: $it")
        }
    }

    /** Move [appId] ("package/class") into the folder with [id]. */
    fun addApp(id: String, appId: String) {
        runCatching {
            save(ottoFolderAddApp(load(), id, appId))
        }.onFailure {
            Log.w("Otto", "Drawer folder addApp($id, $appId) failed: $it")
        }
    }

    /** Take [appId] out of the folder with [id] (back to the main grid). */
    fun removeApp(id: String, appId: String) {
        runCatching {
            save(ottoFolderRemoveApp(load(), id, appId))
        }.onFailure {
            Log.w("Otto", "Drawer folder removeApp($id, $appId) failed: $it")
        }
    }
}
