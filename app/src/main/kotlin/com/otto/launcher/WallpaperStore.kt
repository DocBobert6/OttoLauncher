package com.otto.launcher

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import kotlin.math.roundToInt

/**
 * Wallpaper store (P117, D60): the non-UI helpers for the wallpaper
 * picker — saving a picked photo, snapshotting the system wallpaper
 * before the first apply, applying a bundled image / a picked photo /
 * a restore, and the one crop computation the preview and the apply
 * share. Every function that touches disk or the WallpaperManager
 * runs on Dispatchers.IO (the callers launch there too; the
 * withContext below makes the threading explicit in one place).
 *
 * The picked photo lives under one fixed name,
 * filesDir/wallpaper-photos/picked — no extension, deliberately:
 * the picked bytes may be JPEG or PNG, and a guessed extension
 * would lie (the fades' lesson). The snapshot files are
 * extensionless for the same reason. Bundled images are applied
 * from the asset stream, never decoded, so their format never
 * matters at apply time.
 */

/** The bundled wallpaper ids, in Robert's pack order. */
val BUNDLED_WALLPAPER_IDS: List<String> = listOf(
    "frog", "clownfish", "daisy", "lily", "promenade", "wave", "lake",
    "fade-dark-lime", "fade-lime-black",
)

/** The asset file for a bundled id — the id maps 1:1, no lookup table. */
fun bundledWallpaperAsset(id: String): String = "wallpaper-$id.jpg"

/** The saved picked photo, or null when no photo was ever picked. */
fun pickedPhotoFile(context: Context): File =
    File(File(context.filesDir, "wallpaper-photos"), "picked")

/**
 * Resolve a stored choice for display (checkmark) and for any
 * re-apply: a key that says photo while the file is gone falls back
 * to system. The stored key is NOT rewritten — the record stands;
 * the file cannot reappear after an app-data clear anyway (clearing
 * app data clears the settings store too).
 */
fun resolveWallpaperChoice(choice: WallpaperChoice, context: Context): WallpaperChoice =
    if (choice == WallpaperChoice.PHOTO && !pickedPhotoFile(context).exists()) {
        WallpaperChoice.SYSTEM
    } else {
        choice
    }

/**
 * Save the picked photo, verbatim bytes, under the fixed name.
 * Runs on the caller's thread — call it from Dispatchers.IO. The
 * copy happens immediately in the picker-result handler: the photo
 * picker's URI grant does not persist, so a later read of the
 * original URI would fail. No re-encode, no square crop, no scale —
 * the full-resolution bytes are kept so the user can re-crop without
 * re-picking. A new pick overwrites the one slot.
 */
suspend fun savePickedWallpaper(context: Context, uri: Uri): Boolean =
    withContext(Dispatchers.IO) {
        val bytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }.onFailure {
            Log.w("Otto", "Wallpaper photo pick unreadable: $it")
        }.getOrNull() ?: return@withContext false
        if (BitmapFactory.decodeByteArray(bytes, 0, bytes.size) == null) {
            Log.w("Otto", "Wallpaper photo pick is not an image")
            return@withContext false
        }
        val dir = File(context.filesDir, "wallpaper-photos").apply { mkdirs() }
        runCatching {
            File(dir, "picked").writeBytes(bytes)
        }.onFailure {
            Log.w("Otto", "Wallpaper photo save failed: $it")
        }.isSuccess
    }

/** Decode [bytes] to a bitmap whose longest side is at most [maxSize]. */
private fun decodeSampled(bytes: ByteArray, maxSize: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    if (longest <= 0) return null
    var sample = 1
    while (longest / sample > maxSize) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}

/** Decode a bundled asset for display, sampled to [maxSize]. */
suspend fun decodeBundledWallpaper(
    context: Context,
    assetName: String,
    maxSize: Int,
): Bitmap? = withContext(Dispatchers.IO) {
    runCatching {
        context.assets.open(assetName).use { it.readBytes() }
    }.onFailure {
        Log.w("Otto", "Wallpaper asset unreadable: $assetName: $it")
    }.getOrNull()?.let { decodeSampled(it, maxSize) }
}

/** Decode the saved picked photo for display, sampled to [maxSize]. */
suspend fun decodePickedWallpaper(context: Context, maxSize: Int): Bitmap? =
    withContext(Dispatchers.IO) {
        val file = pickedPhotoFile(context)
        if (!file.exists()) return@withContext null
        runCatching { file.readBytes() }.getOrNull()?.let { decodeSampled(it, maxSize) }
    }

/** Whether a snapshot file exists for [name] ("home" or "lock"). */
fun wallpaperSnapshotFile(context: Context, name: String): File =
    File(File(context.filesDir, "wallpaper-snapshot"), name)

/** Whether any snapshot file exists (either surface). */
fun hasWallpaperSnapshot(context: Context): Boolean =
    wallpaperSnapshotFile(context, "home").exists() ||
        wallpaperSnapshotFile(context, "lock").exists()

/**
 * Save the current system wallpaper, home and lock separately, as
 * raw bytes — lazily, before the first bundled/photo apply only,
 * and only when the file does not already exist. A second apply
 * must never overwrite the original system wallpaper with a bundled
 * one. Returns, per surface, whether a snapshot file exists after
 * the call (pre-existing or newly written). A read can fail per
 * surface, independently: a null read means a live wallpaper on
 * that surface (no static bitmap at all), a SecurityException
 * means no All-files access — either way there is no snapshot for
 * that surface, the apply is NOT blocked, and the caller shows the
 * non-blocking warning line instead.
 */
suspend fun ensureWallpaperSnapshot(context: Context): WallpaperSnapshotStatus =
    withContext(Dispatchers.IO) {
        val wm = WallpaperManager.getInstance(context)
        var home = false
        var lock = false
        for ((flag, name) in listOf(
            WallpaperManager.FLAG_SYSTEM to "home",
            WallpaperManager.FLAG_LOCK to "lock",
        )) {
            val dir = File(context.filesDir, "wallpaper-snapshot").apply { mkdirs() }
            val file = File(dir, name)
            if (file.exists()) {
                if (name == "home") home = true else lock = true
                continue
            }
            runCatching {
                wm.getWallpaperFile(flag)?.use { pfd ->
                    val bytes = FileInputStream(pfd.fileDescriptor).readBytes()
                    if (bytes.isNotEmpty()) file.writeBytes(bytes)
                }
            }.onFailure { e ->
                Log.w("Otto", "Wallpaper snapshot ($name) failed: $e")
            }
            if (file.exists()) {
                if (name == "home") home = true else lock = true
            }
        }
        WallpaperSnapshotStatus(homeExists = home, lockExists = lock)
    }

/** Per-surface snapshot existence after [ensureWallpaperSnapshot]. */
data class WallpaperSnapshotStatus(val homeExists: Boolean, val lockExists: Boolean)

/**
 * Restore the snapshotted system wallpaper: for each surface with
 * a snapshot file, set that surface from the raw bytes. Surfaces
 * without a snapshot file are left untouched — never blanked, never
 * set to a placeholder. The snapshot files are kept, not deleted,
 * so the user may restore again after applying something else.
 * Returns true when at least one surface was restored successfully.
 */
suspend fun restoreSystemWallpaper(context: Context): Boolean =
    withContext(Dispatchers.IO) {
        val wm = WallpaperManager.getInstance(context)
        var restoredAny = false
        for ((flag, name) in listOf(
            WallpaperManager.FLAG_SYSTEM to "home",
            WallpaperManager.FLAG_LOCK to "lock",
        )) {
            val file = wallpaperSnapshotFile(context, name)
            if (!file.exists()) continue
            val id = runCatching {
                FileInputStream(file).use { stream ->
                    wm.setStream(stream, null, true, flag)
                }
            }.onFailure { e ->
                Log.w("Otto", "Wallpaper restore ($name) failed: $e")
            }.getOrDefault(0)
            if (id != 0) restoredAny = true
        }
        restoredAny
    }

/**
 * Apply a bundled wallpaper from its asset stream. Returns the
 * WallpaperManager id, or 0 on failure (the caller shows the
 * failure text in the sheet and does not write the key).
 */
suspend fun applyBundledWallpaper(context: Context, assetId: String, which: Int): Int =
    withContext(Dispatchers.IO) {
        val wm = WallpaperManager.getInstance(context)
        runCatching {
            context.assets.open(bundledWallpaperAsset(assetId)).use { stream ->
                wm.setStream(stream, null, true, which)
            }
        }.onFailure { e ->
            Log.w("Otto", "Wallpaper apply ($assetId) failed: $e")
        }.getOrDefault(0)
    }

/**
 * The one crop computation (P117, D60 §6.2): the preview transform
 * and the apply rect come from this single function, so they cannot
 * drift. The preview renders the photo cover-fit in the frame, then
 * scales it by [scale] about the frame centre and slides it by
 * ([offsetX], [offsetY]) in frame px; the returned source rect is
 * exactly the window the preview shows. Scale is clamped to
 * [1.0, 3.0] (1.0 = cover-fit, the framing the system would produce
 * on its own) and the offset is clamped so the scaled photo always
 * covers the frame (no gaps at any edge). The stored photo stays
 * full-resolution, so re-cropping later needs no re-pick.
 */
data class CropResult(
    val srcRect: Rect,
    val clampedScale: Float,
    val clampedOffsetX: Float,
    val clampedOffsetY: Float,
)

fun computeCrop(
    srcW: Int,
    srcH: Int,
    frameW: Float,
    frameH: Float,
    scale: Float,
    offsetX: Float,
    offsetY: Float,
): CropResult {
    val clampedScale = scale.coerceIn(1f, 3f)
    // The cover rect: the source window that fills the frame at
    // scale 1 — centre-anchored, frame aspect.
    val frameAspect = frameW / frameH
    val srcAspect = srcW.toFloat() / srcH.toFloat()
    val coverW: Float
    val coverH: Float
    val coverX: Float
    val coverY: Float
    if (srcAspect > frameAspect) {
        coverH = srcH.toFloat()
        coverW = srcH.toFloat() * frameAspect
        coverX = (srcW.toFloat() - coverW) / 2f
        coverY = 0f
    } else {
        coverW = srcW.toFloat()
        coverH = srcW.toFloat() / frameAspect
        coverX = 0f
        coverY = (srcH.toFloat() - coverH) / 2f
    }
    // Clamp the offset so the scaled photo always covers the frame.
    val maxX = (frameW * clampedScale - frameW) / 2f
    val maxY = (frameH * clampedScale - frameH) / 2f
    val clampedOffsetX = offsetX.coerceIn(-maxX, maxX)
    val clampedOffsetY = offsetY.coerceIn(-maxY, maxY)
    // The visible window: the cover rect shrunk by the scale and
    // shifted against the offset (the image moving right moves the
    // window left in source coordinates).
    val visW = coverW / clampedScale
    val visH = coverH / clampedScale
    val visX = (coverX + coverW / 2f - visW / 2f -
        clampedOffsetX * coverW / (frameW * clampedScale))
        .coerceIn(coverX, coverX + coverW - visW)
    val visY = (coverY + coverH / 2f - visH / 2f -
        clampedOffsetY * coverH / (frameH * clampedScale))
        .coerceIn(coverY, coverY + coverH - visH)
    val left = visX.roundToInt().coerceIn(0, srcW - 1)
    val top = visY.roundToInt().coerceIn(0, srcH - 1)
    val right = (left + visW.roundToInt()).coerceIn(left + 1, srcW)
    val bottom = (top + visH.roundToInt()).coerceIn(top + 1, srcH)
    return CropResult(
        srcRect = Rect(left, top, right, bottom),
        clampedScale = clampedScale,
        clampedOffsetX = clampedOffsetX,
        clampedOffsetY = clampedOffsetY,
    )
}

/**
 * Apply the picked photo, pre-cropped to the preview rect: decode
 * the saved file, cut the rect [computeCrop] returns for the
 * preview's scale/offset/frame, and set that bitmap. The system is
 * never asked to crop (the hint is always null) — the applied
 * bitmap is literally the preview rect. Returns the
 * WallpaperManager id, or 0 on failure.
 */
suspend fun applyPickedWallpaper(
    context: Context,
    scale: Float,
    offsetX: Float,
    offsetY: Float,
    frameW: Float,
    frameH: Float,
    which: Int,
): Int = withContext(Dispatchers.IO) {
    val wm = WallpaperManager.getInstance(context)
    val file = pickedPhotoFile(context)
    if (!file.exists()) return@withContext 0
    val bytes = runCatching { file.readBytes() }.getOrNull() ?: return@withContext 0
    val source = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        ?: return@withContext 0
    val crop = computeCrop(source.width, source.height, frameW, frameH, scale, offsetX, offsetY)
    val rect = crop.srcRect
    val cropped = Bitmap.createBitmap(source, rect.left, rect.top, rect.width(), rect.height())
    runCatching {
        wm.setBitmap(cropped, null, true, which)
    }.onFailure { e ->
        Log.w("Otto", "Wallpaper apply (photo) failed: $e")
    }.getOrDefault(0)
}
