package com.otto.launcher

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.LauncherApps.ShortcutQuery
import android.content.pm.ShortcutInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Process
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.otto.core.ShortcutRecord
import com.otto.core.ottoShortcutsAll
import com.otto.core.ottoShortcutsSet
import java.io.File
import java.io.FileOutputStream

/**
 * One web shortcut pinned from the browser (P115, D164): the record
 * Otto persists when it accepts a PinItemRequest. [id] is the
 * Otto-generated UUID (the key); [shortcutId] is ShortcutInfo.id (a
 * field — the already-pinned case legitimately creates a second
 * record for the same shortcut id); [packageName] is the creating
 * app's package (e.g. com.android.chrome); [label] is shortLabel ?:
 * longLabel; [intentUri] is the shortcut's intent as
 * Intent.URI_INTENT_SCHEME (the tap fallback when the live entry is
 * gone); [iconPath] is Chrome's icon, cached as a PNG in Otto's
 * files dir at accept-time ("" when the icon could not be saved).
 */
data class WebShortcutRecord(
    val id: String,
    val shortcutId: String,
    val packageName: String,
    val label: String,
    val intentUri: String,
    val iconPath: String,
)

private fun ShortcutRecord.toData(): WebShortcutRecord = WebShortcutRecord(
    id = id,
    shortcutId = shortcutId,
    packageName = packageName,
    label = label,
    intentUri = intentUri,
    iconPath = iconPath,
)

private fun WebShortcutRecord.toRecord(): ShortcutRecord = ShortcutRecord(
    id = id,
    shortcutId = shortcutId,
    packageName = packageName,
    label = label,
    intentUri = intentUri,
    iconPath = iconPath,
)

/**
 * The web-shortcut store (P115, D164): the records the user placed
 * from the browser. Same pattern as the drawer-pinned store: Rust
 * owns the schema (versioned JSON, fail-closed — a corrupt store or
 * unknown version resets to no shortcuts), Kotlin only persists the
 * JSON string in SharedPreferences and passes it through. If a Rust
 * call ever throws, the store keeps its last good in-memory copy
 * (via the caller's state) and logs.
 */
class WebShortcutStore(context: Context) {
    private val prefs = context.getSharedPreferences("otto_shortcuts", Context.MODE_PRIVATE)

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

    /** Every stored web shortcut, in stored order. */
    fun all(): List<WebShortcutRecord> = runCatching {
        ottoShortcutsAll(load()).map { it.toData() }
    }.onFailure {
        Log.w("Otto", "Shortcut store read failed: $it")
    }.getOrDefault(emptyList())

    /** Replace the stored shortcuts with [items]. */
    fun set(items: List<WebShortcutRecord>) {
        runCatching {
            save(ottoShortcutsSet(load(), items.map { it.toRecord() }))
        }.onFailure {
            Log.w("Otto", "Shortcut store set failed: $it")
        }
    }

    /** Add one record (the caller just accepted its pin request). */
    fun add(record: WebShortcutRecord) {
        set(all() + record)
    }

    /** Remove the record with [recordId] (no-op when it is not there). */
    fun remove(recordId: String) {
        set(all().filter { it.id != recordId })
    }
}

/**
 * Cache Chrome's icon for a just-accepted shortcut as a PNG in
 * Otto's files dir ("shortcut-icons/<recordId>.png") and return its
 * absolute path, or null when the icon could not be read or written.
 * Runs on the caller's thread — call it from Dispatchers.IO. The
 * cache is what makes the tile Otto-owned: if Chrome's pinned entry
 * later disappears, the tile still renders instead of going blank.
 * The D40 live-icon pattern (getShortcutIconDrawable — ShortcutInfo
 * has NO icon accessor) supplies the drawable.
 */
fun cacheShortcutIcon(context: Context, recordId: String, info: ShortcutInfo): String? {
    val launcherApps = context.getSystemService(LauncherApps::class.java) ?: return null
    val bitmap = runCatching {
        launcherApps.getShortcutIconDrawable(
            info,
            context.resources.displayMetrics.densityDpi,
        )?.toImageBitmap(192)?.asAndroidBitmap()
    }.onFailure {
        Log.w("Otto", "Shortcut icon read failed: $it")
    }.getOrNull() ?: return null
    val dir = File(context.filesDir, "shortcut-icons").apply { mkdirs() }
    val file = File(dir, "$recordId.png")
    val ok = runCatching {
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }.onFailure {
        Log.w("Otto", "Shortcut icon save failed: $it")
    }.isSuccess
    return if (ok) file.absolutePath else null
}

/** Delete a cached shortcut icon file, if the record has one. */
fun deleteShortcutIconFile(iconPath: String) {
    if (iconPath.isNotEmpty()) {
        runCatching { File(iconPath).delete() }
    }
}

/** Decode a cached shortcut icon file (the PNG from [cacheShortcutIcon]). */
fun loadShortcutIconBitmap(iconPath: String): ImageBitmap? {
    if (iconPath.isEmpty()) return null
    val decoded = BitmapFactory.decodeFile(iconPath) ?: return null
    return decoded.asImageBitmap()
}

/**
 * The live ShortcutInfo for [record], or null when Chrome's pinned
 * entry is gone (or Otto is not the default launcher, or the query
 * fails) — the caller then falls back to the stored intent. Only the
 * default launcher can query another app's shortcuts (D40).
 */
fun queryLiveShortcut(context: Context, record: WebShortcutRecord): ShortcutInfo? {
    val launcherApps = context.getSystemService(LauncherApps::class.java) ?: return null
    val query = ShortcutQuery().apply {
        setQueryFlags(ShortcutQuery.FLAG_MATCH_PINNED)
        setPackage(record.packageName)
    }
    val infos = runCatching {
        launcherApps.getShortcuts(query, Process.myUserHandle())
    }.onFailure {
        Log.w("Otto", "Shortcut re-query failed: $it")
    }.getOrNull() ?: return null
    return infos.firstOrNull { it.id == record.shortcutId && it.isEnabled }
}

/**
 * Launch one web shortcut (D164): the live ShortcutInfo through the
 * existing launchShortcut() (startShortcut, the D40 path), the
 * stored intent as fallback when the live entry is gone.
 */
fun launchWebShortcut(context: Context, record: WebShortcutRecord): Boolean {
    val live = queryLiveShortcut(context, record)
    if (live != null) return launchShortcut(context, live)
    val intent = record.intentUri.takeIf { it.isNotEmpty() }?.let {
        runCatching { Intent.parseUri(it, Intent.URI_INTENT_SCHEME) }.getOrNull()
    } ?: return false
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching {
        context.startActivity(intent)
    }.onFailure {
        Log.w("Otto", "Stored shortcut intent launch failed: $it")
    }.isSuccess
}

/**
 * A web-shortcut record as a DrawerApp (id "shortcut:<recordId>") —
 * the tile every surface renders. The icon is the custom override
 * when one is set (it wins at render over Chrome's icon), else
 * Chrome's cached icon; the launch intent is the stored intent (the
 * tap path re-queries live first — see launchWebShortcut — and only
 * falls back to this when the live entry is gone).
 */
fun shortcutDrawerApp(
    context: Context,
    record: WebShortcutRecord,
    resolver: IconPackResolver,
): DrawerApp {
    val key = "shortcut:${record.id}"
    val cached = loadShortcutIconBitmap(record.iconPath)
    val icon = resolver.resolveShortcutIcon(key, cached)
    val launch = record.intentUri.takeIf { it.isNotEmpty() }?.let {
        runCatching { Intent.parseUri(it, Intent.URI_INTENT_SCHEME) }.getOrNull()
    }
    return DrawerApp(id = key, label = record.label, icon = icon, launchIntent = launch)
}
