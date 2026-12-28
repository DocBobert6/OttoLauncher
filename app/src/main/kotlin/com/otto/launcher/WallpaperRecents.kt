package com.otto.launcher

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * Recent wallpapers (P118): the current wallpaper plus up to
 * three previous ones, shown at the top of the picker so the user
 * can go back to one. All non-UI recents helpers live here — not
 * in WallpaperStore.kt, so the gate-88(d)5 exactly-one-
 * createBitmap count in WallpaperStore.kt cannot be disturbed
 * by recents code.
 *
 * Storage is a NEW dir, filesDir/wallpaper-recents/ — NOT
 * wallpaper-photos/, whose contract is the single picked slot.
 * Entry files are extensionless (the fades' lesson — a guessed
 * extension would lie), named recent-<epochMs> (unique,
 * sortable). Metadata is recents.json: an ordered array of
 * {id, file, sourceLabel, sourceKey, savedAt}, written with
 * org.json (precedent OttoUpdater.kt:16, no new dependency). A
 * corrupt or missing JSON is treated as empty. Entries[0] is
 * always the current entry; the rest are previous, newest first.
 * Max 4 files in the dir (current + 3 previous).
 *
 * The Rust key stays the single source of truth for "which
 * wallpaper Otto last set": applying from the recents section
 * writes the entry's source key when it has one (a bundled id /
 * "photo" / "system"), and "recent" only for live-imported
 * entries, which have no other Rust value. A restore still
 * writes "system".
 */

/** Max previous entries kept (current + this many). */
const val MAX_RECENT_PREVIOUS = 3

/** The bundled tile label for an id (the picker's grid labels). */
fun bundledWallpaperLabel(id: String): String? = when (id) {
    "frog" -> "Frog"
    "clownfish" -> "Clownfish"
    "daisy" -> "Daisy"
    "lily" -> "Lily"
    "promenade" -> "Promenade"
    "wave" -> "Wave"
    "lake" -> "Lake"
    "fade-dark-lime" -> "Dark → lime"
    "fade-lime-black" -> "Lime → black"
    else -> null
}

/** One recents entry: [fileName] is the file in the recents dir. */
data class RecentEntry(
    val id: String,
    val fileName: String,
    val sourceLabel: String,
    val sourceKey: String?,
    val savedAt: Long,
)

/** The recents dir (created on demand by the writers). */
fun recentsDir(context: Context): File = File(context.filesDir, "wallpaper-recents")

/** The file holding [entry]'s bytes. */
fun recentEntryFile(context: Context, entry: RecentEntry): File =
    File(recentsDir(context), entry.fileName)

/** SHA-256 hex of [bytes] (the seed dedup + the push dedup). */
fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

/** Load the recents list, current first; corrupt/missing -> empty. */
fun loadRecents(context: Context): List<RecentEntry> {
    val jsonFile = File(recentsDir(context), "recents.json")
    if (!jsonFile.exists()) return emptyList()
    return runCatching {
        val arr = JSONArray(jsonFile.readText())
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            RecentEntry(
                id = o.getString("id"),
                fileName = o.getString("file"),
                sourceLabel = o.getString("sourceLabel"),
                sourceKey = if (o.isNull("sourceKey")) null else o.getString("sourceKey"),
                savedAt = o.getLong("savedAt"),
            )
        }
    }.onFailure {
        Log.w("Otto", "Wallpaper recents.json unreadable, treating as empty: $it")
    }.getOrDefault(emptyList())
}

/** Write the recents list (current first). Best-effort. */
fun saveRecents(context: Context, entries: List<RecentEntry>) {
    val dir = recentsDir(context).apply { mkdirs() }
    runCatching {
        val arr = JSONArray()
        for (e in entries) {
            arr.put(JSONObject().apply {
                put("id", e.id)
                put("file", e.fileName)
                put("sourceLabel", e.sourceLabel)
                if (e.sourceKey != null) put("sourceKey", e.sourceKey)
                else put("sourceKey", JSONObject.NULL)
                put("savedAt", e.savedAt)
            })
        }
        File(dir, "recents.json").writeText(arr.toString())
    }.onFailure {
        Log.w("Otto", "Wallpaper recents.json write failed: $it")
    }
}

/** A fresh entry-file name that does not collide (same-ms applies). */
private fun newRecentFile(dir: File): File {
    var ms = System.currentTimeMillis()
    while (true) {
        val file = File(dir, "recent-$ms")
        if (!file.exists()) return file
        ms += 1
    }
}

/** Read the current system wallpaper's bytes, or null (live wallpaper, or no read). */
private fun readSystemWallpaperBytes(context: Context): ByteArray? {
    val wm = WallpaperManager.getInstance(context)
    return runCatching {
        wm.getWallpaperFile(WallpaperManager.FLAG_SYSTEM)?.use { pfd ->
            FileInputStream(pfd.fileDescriptor).readBytes()
        }?.takeIf { it.isNotEmpty() }
    }.onFailure {
        Log.w("Otto", "Wallpaper recents live import failed: $it")
    }.getOrNull()
}

/**
 * Seed the recents store on first use, from the stored key + the
 * snapshot, SHA-deduped — never by re-saving the snapshot. Runs
 * lazily when the picker opens and the store file does not exist
 * yet, on Dispatchers.IO, best-effort: a seed failure never
 * blocks the picker (the grid renders without recents; log only).
 *
 * Current entry, from the stored key: a bundled id copies that
 * asset's bytes; PHOTO copies the picked file; SYSTEM takes the
 * snapshot home file, else live-imports the current system
 * wallpaper. A PHOTO key whose file is gone, or a RECENT key
 * with no store, falls back to the SYSTEM branch — the resolved
 * choice in both cases IS system, so the snapshot is the current
 * wallpaper, not a previous one. Previous #1, from the snapshot
 * home file, but ONLY if its bytes differ (SHA-256) from the
 * current entry's bytes — so after a restore the snapshot IS the
 * current wallpaper and no duplicate previous entry is created.
 * Nothing at all (fresh user, no snapshot, live read null) seeds
 * nothing; the section appears after the first successful apply.
 */
suspend fun seedRecentsIfEmpty(context: Context, choice: WallpaperChoice) =
    withContext(Dispatchers.IO) {
        val dir = recentsDir(context).apply { mkdirs() }
        val jsonFile = File(dir, "recents.json")
        if (jsonFile.exists()) return@withContext
        runCatching {
            val entries = mutableListOf<RecentEntry>()
            var currentBytes: ByteArray? = null
            var currentLabel: String? = null
            var currentKey: String? = null
            when {
                choice.key in BUNDLED_WALLPAPER_IDS -> {
                    val bytes = runCatching {
                        context.assets.open(bundledWallpaperAsset(choice.key))
                            .use { it.readBytes() }
                    }.getOrNull()
                    if (bytes != null) {
                        currentBytes = bytes
                        currentLabel = bundledWallpaperLabel(choice.key)
                        currentKey = choice.key
                    }
                }
                choice == WallpaperChoice.PHOTO -> {
                    val file = pickedPhotoFile(context)
                    if (file.exists()) {
                        val bytes = runCatching { file.readBytes() }.getOrNull()
                        if (bytes != null) {
                            currentBytes = bytes
                            currentLabel = "Photo"
                            currentKey = "photo"
                        }
                    }
                }
            }
            // No current from the key (SYSTEM, a gone PHOTO file,
            // or RECENT with no store): the snapshot home file is
            // the current system wallpaper, else a live import.
            if (currentBytes == null) {
                val snap = wallpaperSnapshotFile(context, "home")
                val snapBytes = if (snap.exists()) {
                    runCatching { snap.readBytes() }.getOrNull()
                } else {
                    null
                }
                if (snapBytes != null) {
                    currentBytes = snapBytes
                    currentLabel = "System"
                    currentKey = "system"
                } else {
                    val live = readSystemWallpaperBytes(context)
                    if (live != null) {
                        currentBytes = live
                        currentLabel = "System"
                        currentKey = "system"
                    }
                }
            }
            if (currentBytes != null) {
                val file = newRecentFile(dir)
                file.writeBytes(currentBytes)
                entries += RecentEntry(
                    id = file.name,
                    fileName = file.name,
                    sourceLabel = currentLabel ?: "System",
                    sourceKey = currentKey,
                    savedAt = System.currentTimeMillis(),
                )
            }
            // Previous #1, from the snapshot — only when its bytes
            // differ from the current entry's (SHA-256).
            val snapFile = wallpaperSnapshotFile(context, "home")
            if (snapFile.exists()) {
                val snapBytes = runCatching { snapFile.readBytes() }.getOrNull()
                if (snapBytes != null &&
                    (currentBytes == null || sha256Hex(snapBytes) != sha256Hex(currentBytes))
                ) {
                    val file = newRecentFile(dir)
                    file.writeBytes(snapBytes)
                    entries += RecentEntry(
                        id = file.name,
                        fileName = file.name,
                        sourceLabel = "System",
                        sourceKey = "system",
                        savedAt = System.currentTimeMillis(),
                    )
                }
            }
            if (entries.isNotEmpty()) saveRecents(context, entries)
        }.onFailure {
            Log.w("Otto", "Wallpaper recents seed failed: $it")
        }
    }

/**
 * Push [bytes] as the new current entry, shifting the outgoing
 * current to previous #1, #1 -> #2, #2 -> #3, and evicting past
 * [MAX_RECENT_PREVIOUS] previous (its file is deleted and its
 * JSON entry dropped). Called only from the apply success path.
 * Two guards: a same-wallpaper re-apply (same SHA as the current
 * entry) pushes nothing, and an entry already in the list with
 * the same bytes is dropped first (a previous entry re-applied
 * moves to current, it does not duplicate). A failed write
 * returns null and leaves the store untouched; it never blocks
 * the apply (the key is already written by the caller).
 */
suspend fun pushRecent(
    context: Context,
    bytes: ByteArray,
    sourceLabel: String,
    sourceKey: String?,
): RecentEntry? = withContext(Dispatchers.IO) {
    val dir = recentsDir(context).apply { mkdirs() }
    runCatching {
        val existing = loadRecents(context)
        val current = existing.firstOrNull()
        if (current != null) {
            val curFile = File(dir, current.fileName)
            if (curFile.exists() &&
                sha256Hex(runCatching { curFile.readBytes() }.getOrNull() ?: ByteArray(0)) ==
                sha256Hex(bytes)
            ) {
                return@withContext current
            }
        }
        val newSha = sha256Hex(bytes)
        val kept = existing.filter { entry ->
            val f = File(dir, entry.fileName)
            !f.exists() || sha256Hex(runCatching { f.readBytes() }.getOrNull() ?: ByteArray(0)) != newSha
        }
        // Drop the duplicate entries' files (a re-applied previous
        // entry's old file goes with it).
        for (dropped in existing - kept.toSet()) {
            runCatching { File(dir, dropped.fileName).delete() }
        }
        val file = newRecentFile(dir)
        file.writeBytes(bytes)
        val entry = RecentEntry(
            id = file.name,
            fileName = file.name,
            sourceLabel = sourceLabel,
            sourceKey = sourceKey,
            savedAt = System.currentTimeMillis(),
        )
        val shifted = listOf(entry) + kept
        val stored = shifted.take(1 + MAX_RECENT_PREVIOUS)
        for (evicted in shifted.drop(1 + MAX_RECENT_PREVIOUS)) {
            runCatching { File(dir, evicted.fileName).delete() }
        }
        saveRecents(context, stored)
        entry
    }.onFailure {
        Log.w("Otto", "Wallpaper recents push failed: $it")
    }.getOrNull()
}

/**
 * Whether the recents CURRENT tile shows a check for [choice]
 * (the stored key, unresolved): true when the key is RECENT, or
 * the current entry's source key resolves to the stored choice,
 * or the entry's source is "system" and the choice is SYSTEM.
 * Bundled grid tiles keep their own rule
 * (resolvedChoice.key == tile.id). When the current wallpaper is
 * a bundled one, BOTH its bundled tile and the recents current
 * tile show a check — the same wallpaper in two views.
 */
fun isRecentsCurrentChecked(choice: WallpaperChoice, currentEntry: RecentEntry?): Boolean {
    if (currentEntry == null) return false
    if (choice == WallpaperChoice.RECENT) return true
    val sourceKey = currentEntry.sourceKey ?: return false
    if (sourceKey == "system" && choice == WallpaperChoice.SYSTEM) return true
    return WallpaperChoice.fromKey(sourceKey) == choice
}

/** Decode a recents entry file for display, sampled to [maxSize]. */
fun decodeRecentWallpaper(context: Context, file: File, maxSize: Int): Bitmap? {
    if (!file.exists()) return null
    val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    if (longest <= 0) return null
    var sample = 1
    while (longest / sample > maxSize) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}
