package com.otto.launcher

import android.app.WallpaperManager
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import com.otto.core.ottoBackupValidate
import java.io.File
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Backup and restore (P121, D48): one `.ottobackup` file — a standard
 * ZIP holding `manifest.json` (format version, app version, per-entry
 * SHA-256), the ten Rust store strings verbatim under `stores/`, the
 * three Kotlin-only stores, `widgets.json` (the provider per widget
 * id, captured at backup time), and the six `filesDir` binary
 * collections under `files/`.
 *
 * The restore validates everything first, then writes: a half-restored
 * home is worse than a refused restore. A refused restore writes
 * nothing — the live home is untouched. The manifest SHA-256 proves
 * transit integrity only; each Rust store is also validated through
 * [ottoBackupValidate] before it is written, because a corrupt store
 * string would otherwise be silently emptied by Rust's fail-closed
 * parsers on next read. Onboarding is never restored, and canvas
 * widgets are never bound during the restore — the restore writes the
 * provider sidecar and each placeholder is tapped once to bind
 * (the Nova pattern; see [WidgetProviderStore]).
 */

/** The 13 store names, in manifest order (§2.1/§2.2). */
private val BACKUP_STORE_NAMES: List<String> = listOf(
    "assignments",
    "settings",
    "icon-overrides",
    "slot-icons",
    "hidden-apps",
    "folders",
    "drawer-order",
    "drawer-pinned",
    "canvas",
    "shortcuts",
    "label-overrides",
    "clock-widget",
    "custom-font",
)

/** The ten Rust-owned stores (validated through Rust, §3.2). */
private val RUST_STORE_NAMES: List<String> = BACKUP_STORE_NAMES.subList(0, 10)

/** One canvas widget's captured provider (§2.4). */
data class CanvasWidgetProvider(
    val itemId: String,
    val provider: String,
    val oldId: Int,
)

/** The captured providers (§2.4): canvas widgets + the clock widget. */
data class WidgetsJson(
    val canvas: List<CanvasWidgetProvider>,
    val clockProvider: String?,
) {
    fun toJsonString(): String = JSONObject().apply {
        put("canvas", JSONArray().apply {
            for (entry in canvas) {
                put(JSONObject().apply {
                    put("itemId", entry.itemId)
                    put("provider", entry.provider)
                    put("oldId", entry.oldId)
                })
            }
        })
        if (clockProvider != null) put("clockProvider", clockProvider)
        else put("clockProvider", JSONObject.NULL)
    }.toString()
}

/** Parse `widgets.json`; null when it is not the §2.4 shape. */
private fun parseWidgetsJson(text: String): WidgetsJson? {
    return runCatching {
        val obj = JSONObject(text)
        val canvasArr = obj.getJSONArray("canvas")
        val canvas = ArrayList<CanvasWidgetProvider>()
        for (i in 0 until canvasArr.length()) {
            val entry = canvasArr.getJSONObject(i)
            canvas += CanvasWidgetProvider(
                itemId = entry.getString("itemId"),
                provider = entry.getString("provider"),
                oldId = entry.getInt("oldId"),
            )
        }
        val clockRaw = obj.opt("clockProvider")
        val clockProvider = when {
            clockRaw == null || clockRaw == JSONObject.NULL -> null
            clockRaw is String -> clockRaw
            else -> return null
        }
        WidgetsJson(canvas, clockProvider)
    }.getOrNull()
}

/** The suggested file name for a backup made now (§1.1). */
fun suggestedBackupName(nowMs: Long): String =
    "OttoBackup-" + SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.US)
        .format(Date(nowMs)) + ".ottobackup"

/** The SAF intent for writing a backup (§6.1). */
fun backupCreateIntent(suggestedName: String): Intent =
    Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "application/zip"
        putExtra(Intent.EXTRA_TITLE, suggestedName)
        putExtra(
            DocumentsContract.EXTRA_INITIAL_URI,
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
        )
    }

/** The SAF intent for picking a backup to restore (§6.1). */
fun restoreOpenIntent(): Intent =
    Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "application/zip"
        putExtra(
            DocumentsContract.EXTRA_INITIAL_URI,
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
        )
    }

/**
 * Capture the widget providers at backup time (§4.1): one entry per
 * canvas widget item whose provider resolves, plus the clock
 * widget's provider (or null when the clock itself is shown). An
 * item whose provider does not resolve is skipped — nothing to bind.
 */
fun captureWidgetProviders(context: Context): WidgetsJson {
    val widgetManager = AppWidgetManager.getInstance(context)
    val canvas = CanvasStore(context).all()
        .filter { it.kind == "widget" }
        .mapNotNull { item ->
            val id = item.reference.toIntOrNull() ?: return@mapNotNull null
            val info = widgetManager.getAppWidgetInfo(id) ?: return@mapNotNull null
            CanvasWidgetProvider(item.id, info.provider.flattenToString(), id)
        }
    val clockId = ClockWidgetStore(context).widgetId()
    val clockProvider = if (clockId != ClockWidgetStore.NONE) {
        widgetManager.getAppWidgetInfo(clockId)?.provider?.flattenToString()
    } else {
        null
    }
    return WidgetsJson(canvas, clockProvider)
}

/** The raw bytes of one backed-up store (§2.1/§2.5). */
private fun backupStoreBytes(context: Context, name: String): ByteArray {
    val text = when (name) {
        "assignments" -> AssignmentStore(context).rawJson()
        "settings" -> SettingsStore(context).rawJson()
        "icon-overrides" -> IconOverrideStore(context).rawJson()
        "slot-icons" -> SlotIconStore(context).rawJson()
        "hidden-apps" -> HiddenAppsStore(context).rawJson()
        "folders" -> DrawerFoldersStore(context).rawJson()
        "drawer-order" -> DrawerOrderStore(context).rawJson()
        "drawer-pinned" -> DrawerPinnedStore(context).rawJson()
        "canvas" -> CanvasStore(context).rawJson()
        "shortcuts" -> WebShortcutStore(context).rawJson()
        "label-overrides" -> JSONObject().apply {
            for ((key, value) in LabelOverrideStore(context).all()) put(key, value)
        }.toString()
        "clock-widget" -> JSONObject().apply {
            put("widget_id", ClockWidgetStore(context).widgetId())
        }.toString()
        "custom-font" -> JSONObject().apply {
            val fileName = CustomFontStore(context).fileName()
            if (fileName != null) put("font_name", fileName)
            else put("font_name", JSONObject.NULL)
        }.toString()
        else -> error("Unknown backup store: $name")
    }
    return text.toByteArray(Charsets.UTF_8)
}

/** The `files/` entries present (§2.3): ZIP path -> source file. */
private fun collectBackupFiles(
    context: Context,
    out: MutableMap<String, File>,
) {
    pickedPhotoFile(context).takeIf { it.exists() }?.let {
        out["files/wallpaper-photos/picked"] = it
    }
    wallpaperSnapshotFile(context, "home").takeIf { it.exists() }?.let {
        out["files/wallpaper-snapshot/home"] = it
    }
    wallpaperSnapshotFile(context, "lock").takeIf { it.exists() }?.let {
        out["files/wallpaper-snapshot/lock"] = it
    }
    File(recentsDir(context), "recents.json").takeIf { it.exists() }?.let {
        out["files/wallpaper-recents/recents.json"] = it
    }
    for (entry in loadRecents(context)) {
        recentEntryFile(context, entry).takeIf { it.exists() }?.let {
            out["files/wallpaper-recents/${entry.fileName}"] = it
        }
    }
    CustomFontStore(context).file()?.takeIf { it.exists() }?.let {
        out["files/fonts/${it.name}"] = it
    }
    File(context.filesDir, "icon-photos").listFiles()
        ?.sortedBy { it.name }?.forEach { file ->
            if (file.isFile) out["files/icon-photos/${file.name}"] = file
        }
    File(context.filesDir, "shortcut-icons").listFiles()
        ?.sortedBy { it.name }?.forEach { file ->
            if (file.isFile) out["files/shortcut-icons/${file.name}"] = file
        }
}

/**
 * Assemble the backup ZIP in `cacheDir` (§1.1): `manifest.json`
 * first, then `stores/`, then `widgets.json`, then `files/`.
 * Returns the temp file, null on failure (logged). The caller copies
 * it to the SAF URI and deletes it.
 */
suspend fun createBackup(context: Context): File? = withContext(Dispatchers.IO) {
    runCatching {
        val appContext = context.applicationContext
        val storeBytes = LinkedHashMap<String, ByteArray>()
        for (name in BACKUP_STORE_NAMES) {
            storeBytes[name] = backupStoreBytes(appContext, name)
        }
        val widgetsBytes = captureWidgetProviders(appContext)
            .toJsonString().toByteArray(Charsets.UTF_8)
        val files = LinkedHashMap<String, File>()
        collectBackupFiles(appContext, files)
        val manifest = JSONObject().apply {
            put("formatVersion", 1)
            put("appVersionName", BuildConfig.VERSION_NAME)
            put("appVersionCode", BuildConfig.VERSION_CODE)
            put("createdAtEpochMs", System.currentTimeMillis())
            put("stores", JSONArray().apply {
                for (name in BACKUP_STORE_NAMES) {
                    put(JSONObject().apply {
                        put("name", name)
                        put("sha256", sha256Hex(storeBytes.getValue(name)))
                    })
                }
            })
            put("files", JSONArray().apply {
                for ((path, file) in files) {
                    put(JSONObject().apply {
                        put("path", path)
                        put("sha256", sha256Hex(file.readBytes()))
                    })
                }
            })
        }
        val tmp = File(appContext.cacheDir, "otto-backup-tmp")
        if (tmp.exists()) tmp.delete()
        ZipOutputStream(tmp.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest.toString().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            for (name in BACKUP_STORE_NAMES) {
                zip.putNextEntry(ZipEntry("stores/$name.json"))
                zip.write(storeBytes.getValue(name))
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("widgets.json"))
            zip.write(widgetsBytes)
            zip.closeEntry()
            for ((path, file) in files) {
                zip.putNextEntry(ZipEntry(path))
                file.inputStream().use { input -> input.copyTo(zip) }
                zip.closeEntry()
            }
        }
        tmp
    }.onFailure {
        Log.w("Otto", "Backup creation failed: $it")
    }.getOrNull()
}

/**
 * Restore a backup (§5): stages the SAF stream to a `cacheDir` temp
 * file, opens it as a [ZipFile], runs the validation sequence in
 * order, and only then writes. Returns null on success or the
 * refusal message on failure (exact strings in §5.6). Runs on
 * [Dispatchers.IO]. After a successful write it re-applies the
 * wallpaper (§5.7); it does NOT touch onboarding and does NOT bind
 * canvas widgets (§4, §5.5).
 */
suspend fun restoreBackup(context: Context, uri: Uri): String? =
    withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val tmp = File(appContext.cacheDir, "otto-restore-tmp")
        try {
            val staged = runCatching {
                appContext.contentResolver.openInputStream(uri)?.use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                } != null
            }.getOrDefault(false)
            if (!staged) return@withContext "Not an Otto backup file"
            val zip = runCatching { ZipFile(tmp) }.getOrNull()
                ?: return@withContext "Not an Otto backup file"
            try {
                restoreFromZip(appContext, zip)
            } finally {
                zip.close()
            }
        } finally {
            tmp.delete()
        }
    }

/** Read the clock provider out of an already-validated backup file. */
fun readClockProviderFromBackup(context: Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val bytes = input.readBytes()
            // Re-open the staged bytes as a ZIP and read widgets.json.
            val tmp = File(context.cacheDir, "otto-restore-tmp-read")
            try {
                tmp.writeBytes(bytes)
                ZipFile(tmp).use { zip ->
                    val entry = zip.getEntry("widgets.json") ?: return null
                    val widgets = zip.getInputStream(entry)
                        .readBytes().toString(Charsets.UTF_8)
                        .let { parseWidgetsJson(it) } ?: return null
                    widgets.clockProvider
                }
            } finally {
                tmp.delete()
            }
        }
    }.onFailure {
        Log.w("Otto", "Backup clock provider read failed: $it")
    }.getOrNull()
}

/** Validate a ZIP in §5 order, then write. Null on success. */
private suspend fun restoreFromZip(context: Context, zip: ZipFile): String? {
    // 1–2. manifest.json must be present and parse as a JSON object.
    val manifestEntry = zip.getEntry("manifest.json")
        ?: return "Unknown backup format"
    val manifestText = runCatching {
        zip.getInputStream(manifestEntry).readBytes().toString(Charsets.UTF_8)
    }.getOrNull() ?: return "Unknown backup format"
    val manifest = runCatching { JSONObject(manifestText) }.getOrNull()
        ?: return "Unknown backup format"
    // 3. formatVersion must be 1.
    if (manifest.optInt("formatVersion", -1) != 1) {
        return "Unknown backup format"
    }
    // 4. A backup made by a newer Otto is refused; an older one is
    // additive-only (new fields ignored, new keys dropped on read).
    val backupCode = manifest.optInt("appVersionCode", -1)
    val backupName = manifest.optString("appVersionName", "")
    if (backupCode > BuildConfig.VERSION_CODE) {
        return "Backup made by a newer Otto ($backupName, code $backupCode) — " +
            "this Otto is ${BuildConfig.VERSION_NAME} " +
            "(code ${BuildConfig.VERSION_CODE}). Update Otto first."
    }
    // The manifest lists exactly the 13 stores, in order (§2.2).
    val manifestStores = manifest.optJSONArray("stores")
        ?: return "Unknown backup format"
    if (manifestStores.length() != BACKUP_STORE_NAMES.size) {
        return "Unknown backup format"
    }
    val storeShas = LinkedHashMap<String, String>()
    for (i in 0 until manifestStores.length()) {
        val entry = manifestStores.optJSONObject(i)
            ?: return "Unknown backup format"
        val name = entry.optString("name", "")
        if (name != BACKUP_STORE_NAMES[i]) return "Unknown backup format"
        storeShas[name] = entry.optString("sha256", "")
    }
    val manifestFiles = manifest.optJSONArray("files")
        ?: return "Unknown backup format"
    val fileShas = LinkedHashMap<String, String>()
    for (i in 0 until manifestFiles.length()) {
        val entry = manifestFiles.optJSONObject(i)
            ?: return "Unknown backup format"
        val path = entry.optString("path", "")
        if (!path.startsWith("files/")) return "Unknown backup format"
        fileShas[path] = entry.optString("sha256", "")
    }
    // 5. Per-entry SHA-256: every listed entry must exist and match.
    for ((name, wantSha) in storeShas) {
        val entry = zip.getEntry("stores/$name.json")
            ?: return "SHA-256 mismatch: stores/$name.json"
        val bytes = zip.getInputStream(entry).readBytes()
        if (sha256Hex(bytes) != wantSha) {
            return "SHA-256 mismatch: stores/$name.json"
        }
    }
    for ((path, wantSha) in fileShas) {
        val entry = zip.getEntry(path) ?: return "SHA-256 mismatch: $path"
        val bytes = zip.getInputStream(entry).readBytes()
        if (sha256Hex(bytes) != wantSha) return "SHA-256 mismatch: $path"
    }
    // 6. Closed set: every ZIP entry must be listed in the manifest.
    for (entry in Collections.list(zip.entries())) {
        val name = entry.name
        val storeName = name.removePrefix("stores/").removeSuffix(".json")
        val known = name == "manifest.json" || name == "widgets.json" ||
            (name.startsWith("stores/") && storeShas.containsKey(storeName)) ||
            fileShas.containsKey(name)
        if (!known) return "Unknown backup format"
    }
    // Read the store strings (their bytes are SHA-verified above).
    val storeTexts = LinkedHashMap<String, String>()
    for (name in BACKUP_STORE_NAMES) {
        val bytes = zip.getInputStream(zip.getEntry("stores/$name.json")).readBytes()
        storeTexts[name] = bytes.toString(Charsets.UTF_8)
    }
    // 7. Per-store schema validation through Rust (§3.2).
    for (name in RUST_STORE_NAMES) {
        if (!ottoBackupValidate(name, storeTexts.getValue(name))) {
            return "Backup store failed validation: $name"
        }
    }
    // 8. Kotlin-only structural checks (same refusal message).
    val labelOverridesJson = runCatching {
        JSONObject(storeTexts.getValue("label-overrides"))
    }.getOrNull() ?: return "Backup store failed validation: label-overrides"
    val labelMap = LinkedHashMap<String, String>()
    val labelKeys = labelOverridesJson.keys()
    while (labelKeys.hasNext()) {
        val key = labelKeys.next()
        val value = labelOverridesJson.get(key)
        if (value !is String) {
            return "Backup store failed validation: label-overrides"
        }
        labelMap[key] = value
    }
    val clockJson = runCatching {
        JSONObject(storeTexts.getValue("clock-widget"))
    }.getOrNull() ?: return "Backup store failed validation: clock-widget"
    if (!clockJson.has("widget_id") || clockJson.opt("widget_id") !is Int) {
        return "Backup store failed validation: clock-widget"
    }
    val fontJson = runCatching {
        JSONObject(storeTexts.getValue("custom-font"))
    }.getOrNull() ?: return "Backup store failed validation: custom-font"
    if (!fontJson.has("font_name")) {
        return "Backup store failed validation: custom-font"
    }
    val fontRaw = fontJson.opt("font_name")
    if (fontRaw != JSONObject.NULL && fontRaw !is String) {
        return "Backup store failed validation: custom-font"
    }
    val fontName = fontRaw as? String
    // 9. widgets.json must parse; a canvas entry whose itemId is not
    // in the restored canvas store is skipped (logged), not a refusal.
    val widgetsEntry = zip.getEntry("widgets.json")
        ?: return "Unknown backup format"
    val widgets = runCatching {
        parseWidgetsJson(
            zip.getInputStream(widgetsEntry).readBytes().toString(Charsets.UTF_8),
        )
    }.getOrNull() ?: return "Unknown backup format"
    val canvasIds = runCatching {
        val items = JSONObject(storeTexts.getValue("canvas"))
            .optJSONArray("items") ?: JSONArray()
        HashSet<String>().apply {
            for (i in 0 until items.length()) {
                add(items.getJSONObject(i).optString("id", ""))
            }
        }
    }.getOrDefault(emptySet())
    val sidecar = LinkedHashMap<String, String>()
    for (entry in widgets.canvas) {
        if (entry.itemId !in canvasIds) {
            Log.w("Otto", "Backup widget ${entry.itemId} is not in the canvas store — skipped")
            continue
        }
        sidecar[entry.itemId] = entry.provider
    }
    // 10–13. The write — only after 1–9 pass.
    for (name in RUST_STORE_NAMES) {
        writeRustStore(context, name, storeTexts.getValue(name))
    }
    LabelOverrideStore(context).restoreAll(labelMap)
    // A name with no bytes would point at a missing file, so the
    // font name is recorded only when the font file is in the backup.
    if (fontName != null && fileShas.keys.any { it.startsWith("files/fonts/") }) {
        CustomFontStore(context).restoreFileName(fontName)
    }
    replaceBackupFiles(context, zip, fileShas.keys)
    WidgetProviderStore(context).restoreAll(sidecar)
    // 5.7. Re-apply the restored wallpaper choice, to both surfaces.
    reapplyWallpaper(context)
    return null
}

/** Write one Rust store string verbatim (§5.5 step 10). */
private fun writeRustStore(context: Context, name: String, json: String) {
    when (name) {
        "assignments" -> AssignmentStore(context).restoreRawJson(json)
        "settings" -> SettingsStore(context).restoreRawJson(json)
        "icon-overrides" -> IconOverrideStore(context).restoreRawJson(json)
        "slot-icons" -> SlotIconStore(context).restoreRawJson(json)
        "hidden-apps" -> HiddenAppsStore(context).restoreRawJson(json)
        "folders" -> DrawerFoldersStore(context).restoreRawJson(json)
        "drawer-order" -> DrawerOrderStore(context).restoreRawJson(json)
        "drawer-pinned" -> DrawerPinnedStore(context).restoreRawJson(json)
        "canvas" -> CanvasStore(context).restoreRawJson(json)
        "shortcuts" -> WebShortcutStore(context).restoreRawJson(json)
        else -> error("Unknown backup store: $name")
    }
}

/**
 * Replace the six `filesDir` collections (§5.5 step 12): delete each
 * collection's current contents, then copy the restored files to the
 * same relative paths. Replace, don't merge — the backup is the
 * truth; a stale file the backup does not name must not survive.
 */
private fun replaceBackupFiles(
    context: Context,
    zip: ZipFile,
    paths: Set<String>,
) {
    for (dirName in listOf(
        "wallpaper-photos",
        "wallpaper-snapshot",
        "wallpaper-recents",
        "fonts",
        "icon-photos",
        "shortcut-icons",
    )) {
        File(context.filesDir, dirName).listFiles()?.forEach { it.delete() }
    }
    for (path in paths) {
        val target = File(context.filesDir, path.removePrefix("files/"))
        target.parentFile?.mkdirs()
        zip.getInputStream(zip.getEntry(path)).use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
    }
}

/** Re-apply the restored wallpaper choice, to both surfaces (§5.7). */
private suspend fun reapplyWallpaper(context: Context) {
    val choice = resolveWallpaperChoice(
        SettingsStore(context).all().wallpaperChoice,
        context,
    )
    val which = WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK
    when (choice) {
        WallpaperChoice.SYSTEM -> restoreSystemWallpaper(context)
        WallpaperChoice.PHOTO -> applyImageFileUncropped(
            context,
            pickedPhotoFile(context),
            which,
        )
        WallpaperChoice.RECENT -> {
            // A live-imported recents entry has no other Rust value —
            // apply its bytes, as the picker does.
            val entry = loadRecents(context).firstOrNull()
            if (entry != null) {
                applyImageFileUncropped(
                    context,
                    recentEntryFile(context, entry),
                    which,
                )
            } else {
                restoreSystemWallpaper(context)
            }
        }
        else -> applyBundledWallpaper(context, choice.key, which)
    }
}
