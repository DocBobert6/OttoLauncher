package com.otto.launcher

import android.app.WallpaperManager
import android.app.WallpaperManager.FLAG_LOCK
import android.app.WallpaperManager.FLAG_SYSTEM
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Wallpaper picker (P117, D60; P118 simplified): a full-bleed
 * FrostedSheet with two states — GRID (the recent wallpapers, the
 * nine bundled wallpapers in Robert's order, a "Pick a photo"
 * tile, and the "Keep system wallpaper" row) and PREVIEW (just a
 * picture of the candidate image, with a per-apply home / lock /
 * both choice). P118: the preview no longer tries to show icons,
 * widgets, or anything like that at all — no clock, no rail, no
 * dock, no pills, no widget snapshots, no preview HazeState.
 * Slide / pinch to zoom / crop work on EVERY preview target
 * through one unconditional gesture overlay, and "Set wallpaper"
 * applies exactly what the preview showed. The checkmark is the
 * text colour, never green.
 *
 * All picker UI lives in this file as file-level composables. The
 * HomeScreen body carries only the one boolean, the one call-site
 * parameter, and the one sheet invocation (D60 §4.3) — nothing is
 * inlined there, and the photo-picker launcher lives here in the
 * sheet, not in HomeScreen.
 */

private data class BundledTile(val id: String, val label: String)

private val BUNDLED_TILES: List<BundledTile> = listOf(
    BundledTile("frog", "Frog"),
    BundledTile("clownfish", "Clownfish"),
    BundledTile("daisy", "Daisy"),
    BundledTile("lily", "Lily"),
    BundledTile("promenade", "Promenade"),
    BundledTile("wave", "Wave"),
    BundledTile("lake", "Lake"),
    BundledTile("fade-dark-lime", "Dark → lime"),
    BundledTile("fade-lime-black", "Lime → black"),
)

/** The per-apply surface choice — a preview state, never a setting. */
private enum class PreviewSurface(val label: String) {
    HOME("Home"), LOCK("Lock"), BOTH("Both"),
}

@Composable
fun WallpaperPickerSheet(
    hazeState: HazeState,
    isDark: Boolean,
    screenWidth: Dp,
    screenHeight: Dp,
    settings: SettingsState,
    onChoiceApplied: (WallpaperChoice) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val textColor = sheetTextColor(isDark)
    val mutedColor = sheetMutedColor(isDark)
    val fill = LocalOttoKit.current.fill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val resolvedChoice = resolveWallpaperChoice(settings.wallpaperChoice, context)
    val hasSnapshot = remember { hasWallpaperSnapshot(context) }
    // Live-wallpaper detection: wallpaperInfo is the test, not a
    // null bitmap — a null bitmap also means "no All-files access",
    // which would warn on every wallpaper. Recomputed when the
    // preview opens (the system wallpaper could have changed while
    // the sheet was open).
    var isLiveWallpaper by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        isLiveWallpaper = WallpaperManager.getInstance(context).wallpaperInfo != null
    }

    // Grid thumbnails: the asset JPEGs sampled to ~512px.
    var thumbs by remember { mutableStateOf<Map<String, ImageBitmap>>(emptyMap()) }
    LaunchedEffect(Unit) {
        val loaded = BUNDLED_WALLPAPER_IDS.mapNotNull { id ->
            val bitmap = decodeBundledWallpaper(context, bundledWallpaperAsset(id), 512)
                ?.asImageBitmap() ?: return@mapNotNull null
            id to bitmap
        }.toMap()
        thumbs = loaded
    }

    // Preview state. previewId is a bundled id, "photo", or
    // "recent:<id>"; null is the grid. The surface resets to Both
    // every time the preview opens; the crop resets with it.
    var previewId by remember { mutableStateOf<String?>(null) }
    var previewBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var surface by remember { mutableStateOf(PreviewSurface.BOTH) }
    var cropScale by remember { mutableStateOf(1f) }
    var cropOffset by remember { mutableStateOf(Offset.Zero) }
    var confirmLive by remember { mutableStateOf(false) }
    var failureText by remember { mutableStateOf<String?>(null) }
    var snapshotWarning by remember { mutableStateOf(false) }
    var gridError by remember { mutableStateOf<String?>(null) }
    var frameSizePx by remember { mutableStateOf(IntSize.Zero) }
    var pickedVersion by remember { mutableIntStateOf(0) }

    // Recents: the current wallpaper + up to three previous ones,
    // seeded on first open from the stored key + the snapshot
    // (WallpaperRecents.kt) and loaded when the picker opens.
    var recents by remember { mutableStateOf<List<RecentEntry>>(emptyList()) }
    var recentThumbs by remember { mutableStateOf<Map<String, ImageBitmap>>(emptyMap()) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { seedRecentsIfEmpty(context, settings.wallpaperChoice) }
        recents = withContext(Dispatchers.IO) { loadRecents(context) }
    }
    LaunchedEffect(recents) {
        if (recents.isEmpty()) return@LaunchedEffect
        recentThumbs = withContext(Dispatchers.IO) {
            recents.mapNotNull { entry ->
                decodeRecentWallpaper(context, File(recentsDir(context), entry.fileName), 512)
                    ?.asImageBitmap()?.let { entry.id to it }
            }.toMap()
        }
    }

    LaunchedEffect(previewId) {
        isLiveWallpaper = WallpaperManager.getInstance(context).wallpaperInfo != null
        cropScale = 1f
        cropOffset = Offset.Zero
        confirmLive = false
        failureText = null
        snapshotWarning = false
        surface = PreviewSurface.BOTH
    }

    LaunchedEffect(previewId, pickedVersion) {
        val id = previewId ?: return@LaunchedEffect
        previewBitmap = null
        previewBitmap = when {
            id == "photo" -> decodePickedWallpaper(context, 2048)?.asImageBitmap()
            id.startsWith("recent:") -> {
                val entry = recents.firstOrNull { it.id == id.removePrefix("recent:") }
                entry?.let {
                    decodeRecentWallpaper(context, File(recentsDir(context), it.fileName), 2048)
                        ?.asImageBitmap()
                }
            }
            else -> decodeBundledWallpaper(context, bundledWallpaperAsset(id), 2048)?.asImageBitmap()
        }
    }

    // The system photo picker, registered here in the sheet — the
    // sheet stays composed (and open) behind the picker, so the
    // result lands here. The photo is saved immediately (the URI
    // grant does not persist) and the sheet moves to the preview.
    // A cancelled pick stays on the grid, silently.
    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = savePickedWallpaper(context, uri)
            if (ok) {
                pickedVersion++
                previewId = "photo"
            } else {
                gridError = "Couldn't save that photo. Try again."
            }
        }
    }

    // The Set handler, in the exact §9.4 order: ensure snapshot
    // (best-effort, never blocking), build the bitmap/stream, set
    // with the chosen flags, then write the key and close on success
    // or show the failure text and stay open on failure. The
    // applied bytes are pushed to recents on success (what was
    // set is what gets remembered, cropped exactly as shown).
    var applying by remember { mutableStateOf(false) }
    fun doApply() {
        val targetId = previewId ?: return
        if (applying) return
        applying = true
        failureText = null
        snapshotWarning = false
        scope.launch {
            val status = ensureWallpaperSnapshot(context)
            val which = when (surface) {
                PreviewSurface.HOME -> FLAG_SYSTEM
                PreviewSurface.LOCK -> FLAG_LOCK
                PreviewSurface.BOTH -> FLAG_SYSTEM or FLAG_LOCK
            }
            // Non-blocking snapshot warning: a surface about to be
            // replaced with no snapshot cannot be restored from
            // here. A live wallpaper shows the banner instead, not
            // both lines.
            if (!isLiveWallpaper) {
                val missingHome = (surface == PreviewSurface.HOME || surface == PreviewSurface.BOTH) &&
                    !status.homeExists
                val missingLock = (surface == PreviewSurface.LOCK || surface == PreviewSurface.BOTH) &&
                    !status.lockExists
                if (missingHome || missingLock) snapshotWarning = true
            }
            val recentEntry = if (targetId.startsWith("recent:")) {
                recents.firstOrNull { it.id == targetId.removePrefix("recent:") }
            } else {
                null
            }
            val modified = cropScale != 1f || cropOffset != Offset.Zero
            val frameOk = frameSizePx.width > 0 && frameSizePx.height > 0
            val frameW = frameSizePx.width.toFloat()
            val frameH = frameSizePx.height.toFloat()
            // The bytes + label + key the successful apply pushes
            // to recents (J9): the applied bytes, not the source.
            var recentsBytes: ByteArray? = null
            var recentsLabel = ""
            var recentsKey: String? = null
            val resultId = when {
                targetId == "photo" -> {
                    if (!frameOk) {
                        0
                    } else {
                        val (id, cropped) = applyPickedWallpaper(
                            context,
                            cropScale,
                            cropOffset.x,
                            cropOffset.y,
                            frameW,
                            frameH,
                            which,
                        )
                        recentsBytes = cropped
                        recentsLabel = "Photo"
                        recentsKey = "photo"
                        id
                    }
                }
                recentEntry != null -> {
                    val file = File(recentsDir(context), recentEntry.fileName)
                    recentsLabel = recentEntry.sourceLabel
                    recentsKey = recentEntry.sourceKey
                    if (!modified) {
                        recentsBytes = runCatching { file.readBytes() }.getOrNull()
                        applyImageFileUncropped(context, file, which)
                    } else if (!frameOk) {
                        0
                    } else {
                        val (id, cropped) = applyImageFile(
                            context,
                            file,
                            cropScale,
                            cropOffset.x,
                            cropOffset.y,
                            frameW,
                            frameH,
                            which,
                        )
                        recentsBytes = cropped
                        id
                    }
                }
                !modified -> {
                    recentsBytes = runCatching {
                        context.assets.open(bundledWallpaperAsset(targetId))
                            .use { it.readBytes() }
                    }.getOrNull()
                    recentsLabel = BUNDLED_TILES.firstOrNull { it.id == targetId }?.label ?: ""
                    recentsKey = targetId
                    applyBundledWallpaper(context, targetId, which)
                }
                !frameOk -> 0
                else -> {
                    val (id, cropped) = applyBundledWallpaperCropped(
                        context,
                        targetId,
                        cropScale,
                        cropOffset.x,
                        cropOffset.y,
                        frameW,
                        frameH,
                        which,
                    )
                    recentsBytes = cropped
                    recentsLabel = BUNDLED_TILES.firstOrNull { it.id == targetId }?.label ?: ""
                    recentsKey = targetId
                    id
                }
            }
            applying = false
            if (resultId != 0) {
                if (recentsBytes != null) {
                    pushRecent(context, recentsBytes, recentsLabel, recentsKey)
                }
                // The key names what was set: the entry's source
                // key when it has one (bundled id / "photo" /
                // "system"), and "recent" only for live-imported
                // entries, which have no other Rust value (J5).
                val choiceToWrite = when {
                    targetId == "photo" -> WallpaperChoice.PHOTO
                    recentEntry != null -> recentEntry.sourceKey
                        ?.let { WallpaperChoice.fromKey(it) }
                        ?: WallpaperChoice.RECENT
                    else -> WallpaperChoice.fromKey(targetId)
                }
                onChoiceApplied(choiceToWrite)
                onDismiss()
            } else {
                failureText = "Couldn't set that wallpaper. Try again."
            }
        }
    }

    FrostedSheet(
        hazeState = hazeState,
        isDark = isDark,
        screenHeight = screenHeight,
        onDismiss = onDismiss,
        fullBleed = true,
    ) {
        if (previewId == null) {
            // ---- GRID ----
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            ) {
                Text(
                    text = "Wallpaper",
                    color = textColor,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Text(
                    text = "Choose a wallpaper for your home screen.",
                    fontSize = 13.sp,
                    color = mutedColor,
                    modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                )
                if (gridError != null) {
                    Text(
                        text = gridError ?: "",
                        fontSize = 13.sp,
                        color = mutedColor,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                ) {
                    // Recent wallpapers, at the top of the grid, in
                    // the same 3-column flow as the bundled tiles —
                    // current first, then previous newest-first.
                    // The current tile reads "Current"; previous
                    // tiles read their source label.
                    if (recents.isNotEmpty()) {
                        Text(
                            text = "Recent wallpapers",
                            fontSize = 13.sp,
                            color = mutedColor,
                            modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                        )
                        val currentEntry = recents.firstOrNull()
                        for (row in recents.chunked(3)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                for (entry in row) {
                                    Box(modifier = Modifier.weight(1f)) {
                                        WallpaperGridTile(
                                            bitmap = recentThumbs[entry.id],
                                            label = if (entry.id == currentEntry?.id) "Current"
                                            else entry.sourceLabel,
                                            checked = entry.id == currentEntry?.id &&
                                                isRecentsCurrentChecked(
                                                    settings.wallpaperChoice,
                                                    currentEntry,
                                                ),
                                            textColor = textColor,
                                            onClick = { previewId = "recent:${entry.id}" },
                                        )
                                    }
                                }
                                repeat(3 - row.size) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                    // The nine bundled tiles in Robert's order, plus
                    // the tenth "Pick a photo" tile, in rows of three.
                    for (rowIndex in 0..3) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            for (colIndex in 0..2) {
                                val index = rowIndex * 3 + colIndex
                                Box(modifier = Modifier.weight(1f)) {
                                    when {
                                        index < BUNDLED_TILES.size -> {
                                            val tile = BUNDLED_TILES[index]
                                            WallpaperGridTile(
                                                bitmap = thumbs[tile.id],
                                                label = tile.label,
                                                checked = resolvedChoice.key == tile.id,
                                                textColor = textColor,
                                                onClick = { previewId = tile.id },
                                            )
                                        }
                                        index == BUNDLED_TILES.size -> {
                                            WallpaperPickPhotoTile(
                                                textColor = textColor,
                                                borderColor = border,
                                                onClick = {
                                                    photoPicker.launch(
                                                        PickVisualMediaRequest(
                                                            ActivityResultContracts.PickVisualMedia.ImageOnly,
                                                        ),
                                                    )
                                                },
                                            )
                                        }
                                        else -> Spacer(modifier = Modifier.fillMaxSize())
                                    }
                                }
                            }
                        }
                    }
                }
                // "Keep system wallpaper" — restores the snapshotted
                // system wallpaper when one exists; a no-op close
                // when nothing was ever saved.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            scope.launch {
                                if (!hasWallpaperSnapshot(context)) {
                                    onDismiss()
                                    return@launch
                                }
                                val ok = restoreSystemWallpaper(context)
                                if (ok) {
                                    // A restore counts as a change
                                    // for recents (J10): the outgoing
                                    // current shifts to previous and
                                    // the snapshot bytes become the
                                    // new current entry.
                                    val snapBytes = runCatching {
                                        wallpaperSnapshotFile(context, "home").readBytes()
                                    }.getOrNull()
                                    if (snapBytes != null) {
                                        pushRecent(context, snapBytes, "System", "system")
                                    }
                                    onChoiceApplied(WallpaperChoice.SYSTEM)
                                    onDismiss()
                                } else {
                                    gridError = "Couldn't restore that wallpaper. Try again."
                                }
                            }
                        }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = "Keep system wallpaper",
                            color = textColor,
                            fontSize = 16.sp,
                        )
                        Text(
                            text = if (hasSnapshot) "Restore the wallpaper Otto replaced"
                            else "Nothing saved to restore",
                            color = mutedColor,
                            fontSize = 13.sp,
                        )
                    }
                }
            }
        } else {
            // ---- PREVIEW ----
            val targetId = previewId ?: ""
            val recentEntry = if (targetId.startsWith("recent:")) {
                recents.firstOrNull { it.id == targetId.removePrefix("recent:") }
            } else {
                null
            }
            val previewName = when {
                targetId == "photo" -> "Picked photo"
                recentEntry != null -> if (recentEntry.id == recents.firstOrNull()?.id) "Current"
                else recentEntry.sourceLabel
                else -> BUNDLED_TILES.firstOrNull { it.id == targetId }?.label ?: ""
            }
            // The crop the preview renders with — the same single
            // computation the apply uses, so what is shown is what
            // gets applied. (The clamped outputs do not depend on
            // the source size, so the sampled preview bitmap's size
            // stands in for the full-resolution one here.)
            val bitmapForCrop = previewBitmap
            val crop = if (bitmapForCrop != null &&
                frameSizePx.width > 0 && frameSizePx.height > 0
            ) {
                computeCrop(
                    bitmapForCrop.width,
                    bitmapForCrop.height,
                    frameSizePx.width.toFloat(),
                    frameSizePx.height.toFloat(),
                    cropScale,
                    cropOffset.x,
                    cropOffset.y,
                )
            } else {
                null
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // The simplified preview: a frame at screen
                // aspect (1080:2424) holding just a picture of the
                // candidate, exactly as the system will show it —
                // no icons, widgets, clock, rail, dock, or pills.
                BoxWithConstraints(
                    modifier = Modifier
                        .height(screenHeight * 0.46f)
                        .aspectRatio(1080f / 2424f)
                        .clip(RoundedCornerShape(12.dp))
                        .onSizeChanged { frameSizePx = it },
                ) {
                    val bitmap = previewBitmap
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            // D21: the dark-mode dimming toggle
                            // applies to the candidate exactly as
                            // home applies it to the live wallpaper.
                            colorFilter = if (settings.dimming && isDark) {
                                ColorFilter.tint(Color.Black.copy(alpha = 0.4f), BlendMode.Darken)
                            } else {
                                null
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = crop?.clampedScale ?: 1f
                                    scaleY = crop?.clampedScale ?: 1f
                                    translationX = crop?.clampedOffsetX ?: 0f
                                    translationY = crop?.clampedOffsetY ?: 0f
                                },
                        )
                    }
                    // The crop gestures live on an overlay above
                    // the image: drag to slide, pinch to zoom, for
                    // EVERY preview target (bundled, photo, recents).
                    // The detector is keyed on the target id only —
                    // the bitmap/frame-size keys that restarted it
                    // in 1.3.0 are gone with the chrome.
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(targetId) {
                                    detectTransformGestures { _, panChange, zoomChange, _ ->
                                        val bitmap = previewBitmap ?: return@detectTransformGestures
                                        if (frameSizePx.width <= 0 || frameSizePx.height <= 0) {
                                            return@detectTransformGestures
                                        }
                                        val next = computeCrop(
                                            bitmap.width,
                                            bitmap.height,
                                            frameSizePx.width.toFloat(),
                                            frameSizePx.height.toFloat(),
                                            cropScale * zoomChange,
                                            cropOffset.x + panChange.x,
                                            cropOffset.y + panChange.y,
                                        )
                                        cropScale = next.clampedScale
                                        cropOffset = Offset(next.clampedOffsetX, next.clampedOffsetY)
                                    }
                                },
                        )
                }
                Text(
                    text = previewName,
                    fontSize = 13.sp,
                    color = mutedColor,
                    modifier = Modifier.padding(top = 8.dp),
                )
                // The per-apply surface choice, default Both.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (option in PreviewSurface.entries) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (surface == option) fill else Color.Transparent,
                                )
                                .border(1.dp, border, RoundedCornerShape(12.dp))
                                .clickable { surface = option }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = option.label,
                                color = if (surface == option) textColor else mutedColor,
                                fontSize = 14.sp,
                            )
                        }
                    }
                }
                // Live-wallpaper warning: banner + two-tap confirm
                // on the Set button. No new dialog.
                if (isLiveWallpaper) {
                    Text(
                        text = "Your current wallpaper is a live wallpaper. Setting a still image will replace it, and Otto can't bring it back — you'd need to re-pick it in your system wallpaper settings.",
                        fontSize = 13.sp,
                        color = mutedColor,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Cancel",
                        color = mutedColor,
                        fontSize = 16.sp,
                        modifier = Modifier
                            .clickable { onDismiss() }
                            .padding(vertical = 12.dp, horizontal = 8.dp),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(fill)
                            .border(1.dp, border, RoundedCornerShape(12.dp))
                            .clickable {
                                if (isLiveWallpaper && !confirmLive) {
                                    confirmLive = true
                                } else {
                                    doApply()
                                }
                            }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (isLiveWallpaper && confirmLive) "Replace live wallpaper"
                            else "Set wallpaper",
                            color = textColor,
                            fontSize = 16.sp,
                        )
                    }
                }
                if (failureText != null) {
                    Text(
                        text = failureText ?: "",
                        fontSize = 13.sp,
                        color = mutedColor,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                if (snapshotWarning) {
                    Text(
                        text = "Couldn't save your current wallpaper — it can't be restored from here.",
                        fontSize = 13.sp,
                        color = mutedColor,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }
    }
}

/** One bundled tile in the grid: centre-cropped portrait image, 12dp corners, 13sp label. */
@Composable
private fun WallpaperGridTile(
    bitmap: ImageBitmap?,
    label: String,
    checked: Boolean,
    textColor: Color,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.62f)
                .clip(RoundedCornerShape(12.dp))
                .background(LocalOttoKit.current.fill)
                .clickable(onClick = onClick),
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = label,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (checked) {
                Text(
                    text = "✓",
                    color = textColor,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp),
                )
            }
        }
        Text(
            text = label,
            color = textColor,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** The tenth tile: a frosted tile with a + glyph, labelled "Pick a photo". */
@Composable
private fun WallpaperPickPhotoTile(
    textColor: Color,
    borderColor: Color,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.62f)
                .clip(RoundedCornerShape(12.dp))
                .background(LocalOttoKit.current.fill)
                .border(1.dp, borderColor, RoundedCornerShape(12.dp))
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "+",
                color = textColor,
                fontSize = 32.sp,
            )
        }
        Text(
            text = "Pick a photo",
            color = textColor,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}
