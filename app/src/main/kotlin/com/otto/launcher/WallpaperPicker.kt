package com.otto.launcher

import android.app.WallpaperManager
import android.app.WallpaperManager.FLAG_LOCK
import android.app.WallpaperManager.FLAG_SYSTEM
import android.appwidget.AppWidgetManager
import android.util.Log
import android.view.View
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
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Wallpaper picker (P117, D60): a full-bleed FrostedSheet with two
 * states — GRID (the nine bundled wallpapers in Robert's order, a
 * "Pick a photo" tile, and the "Keep system wallpaper" row) and
 * PREVIEW (a live miniature of the whole home screen over the
 * candidate, with a per-apply home / lock / both choice).
 *
 * The preview is scaled real chrome (D60 §5.3): the home chrome is
 * composed once at full screen size inside a screen-sized box and
 * scaled down with one graphicsLayer scale. Every callback into the
 * miniature is a no-op — nothing in it launches, opens, or
 * navigates. Widgets are snapshots (the proven D118 path), never a
 * second host. The dock always shows (it has no enable/disable);
 * the rail honours its states — shown, hidden (edge tab only), or
 * disabled (absent). The checkmark is the text colour, never green.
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
    appFontFamily: FontFamily,
    canvasItems: List<CanvasItemData>,
    appsById: Map<String, DrawerApp>,
    widgetHostViews: Map<String, View>,
    widgetSnapshots: Map<String, ImageBitmap>,
    onWidgetSnapshots: (Map<String, ImageBitmap>) -> Unit,
    railApps: List<RailApp>,
    assignments: Map<String, String>,
    badgeCounts: Map<String, Int>,
    dockIcons: Map<String, ImageBitmap?>,
    railAutohideVisible: Boolean,
    recentPackages: List<String>,
    totalNotifications: Int,
    onChoiceApplied: (WallpaperChoice) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val textColor = sheetTextColor(isDark)
    val mutedColor = sheetMutedColor(isDark)
    val fill = LocalOttoKit.current.fill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val previewHaze = remember { HazeState() }
    val resolvedChoice = resolveWallpaperChoice(settings.wallpaperChoice, context)
    val hasSnapshot = remember { hasWallpaperSnapshot(context) }
    val widgetManager = remember { AppWidgetManager.getInstance(context) }

    // The widget labels for the slab fallback (the overview's shape).
    val widgetLabels = remember(canvasItems) {
        canvasItems.filter { it.kind == "widget" }.associate { item ->
            val label = item.reference.toIntOrNull()?.let { id ->
                runCatching { widgetManager.getAppWidgetInfo(id)?.label?.toString() }.getOrNull()
            } ?: "Widget"
            item.id to label
        }
    }

    // Which widgets are rounded on the real screen — the D121 toggle
    // OR self-detected rounding (the overview's detection, run here
    // so the picker does not depend on the overview having opened).
    var widgetRounded by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }

    // Snapshot the live widget views when the picker opens — the
    // same bounded-retry shape as the overview's effect: first pass,
    // then a ~2 s retry loop at 200 ms for missing ids, merged over
    // the existing snapshots.
    LaunchedEffect(Unit) {
        val rounded = canvasItems.filter { it.kind == "widget" }.associate { item ->
            val view = widgetHostViews[item.id]
            item.id to (item.roundedCorners || (view?.let { detectWidgetSelfRounded(it) } ?: false))
        }
        widgetRounded = rounded
        val first = snapshotWidgetViews(widgetHostViews, roundedIds = rounded.filterValues { it }.keys)
        onWidgetSnapshots(first)
        var have = widgetSnapshots.keys + first.keys
        var missing = widgetHostViews.keys - have
        val deadlineMs = System.currentTimeMillis() + 2000
        while (missing.isNotEmpty() && System.currentTimeMillis() < deadlineMs) {
            delay(200)
            val retry = snapshotWidgetViews(
                widgetHostViews,
                onlyIds = missing,
                roundedIds = rounded.filterValues { it }.keys,
            )
            onWidgetSnapshots(retry)
            have = have + retry.keys
            missing = widgetHostViews.keys - have
        }
        if (missing.isNotEmpty()) {
            Log.w("Otto", "Wallpaper picker snapshot still missing after retries: $missing")
        }
    }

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

    // Preview state. previewId is a bundled id or "photo"; null is
    // the grid. The surface resets to Both every time the preview
    // opens; the crop resets with it.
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
        previewBitmap = if (id == "photo") {
            decodePickedWallpaper(context, 2048)?.asImageBitmap()
        } else {
            decodeBundledWallpaper(context, bundledWallpaperAsset(id), 2048)?.asImageBitmap()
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
    // or show the failure text and stay open on failure.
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
            val resultId = if (targetId == "photo") {
                if (frameSizePx.width <= 0 || frameSizePx.height <= 0) {
                    0
                } else {
                    applyPickedWallpaper(
                        context,
                        cropScale,
                        cropOffset.x,
                        cropOffset.y,
                        frameSizePx.width.toFloat(),
                        frameSizePx.height.toFloat(),
                        which,
                    )
                }
            } else {
                applyBundledWallpaper(context, targetId, which)
            }
            applying = false
            if (resultId != 0) {
                onChoiceApplied(
                    if (targetId == "photo") WallpaperChoice.PHOTO
                    else WallpaperChoice.fromKey(targetId),
                )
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
            val previewName = if (targetId == "photo") "Picked photo"
            else BUNDLED_TILES.firstOrNull { it.id == targetId }?.label ?: ""
            // The crop the preview renders with — the same single
            // computation the apply uses, so what is shown is what
            // gets applied. (The clamped outputs do not depend on
            // the source size, so the sampled preview bitmap's size
            // stands in for the full-resolution one here.)
            val bitmapForCrop = previewBitmap
            val crop = if (targetId == "photo" && bitmapForCrop != null &&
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
                // The live miniature: a frame at screen aspect
                // (1080:2424), the candidate filling it exactly as
                // the system will show it, the whole home chrome
                // scaled over it.
                BoxWithConstraints(
                    modifier = Modifier
                        .height(screenHeight * 0.46f)
                        .aspectRatio(1080f / 2424f)
                        .clip(RoundedCornerShape(12.dp))
                        .onSizeChanged { frameSizePx = it },
                ) {
                    val frameWidthDp = maxWidth
                    val scale = frameWidthDp.value / screenWidth.value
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
                                .hazeSource(previewHaze)
                                .graphicsLayer {
                                    scaleX = crop?.clampedScale ?: 1f
                                    scaleY = crop?.clampedScale ?: 1f
                                    translationX = crop?.clampedOffsetX ?: 0f
                                    translationY = crop?.clampedOffsetY ?: 0f
                                },
                        )
                    }
                    // The scaled real chrome, laid out at full
                    // screen size and scaled down as vector.
                    Box(
                        modifier = Modifier
                            .requiredSize(screenWidth, screenHeight)
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                transformOrigin = TransformOrigin(0f, 0f)
                            },
                    ) {
                        WallpaperPreviewChrome(
                            previewHaze = previewHaze,
                            isDark = isDark,
                            screenWidth = screenWidth,
                            screenHeight = screenHeight,
                            settings = settings,
                            appFontFamily = appFontFamily,
                            canvasItems = canvasItems,
                            appsById = appsById,
                            widgetSnapshots = widgetSnapshots,
                            widgetLabels = widgetLabels,
                            widgetRounded = widgetRounded,
                            railApps = railApps,
                            assignments = assignments,
                            badgeCounts = badgeCounts,
                            dockIcons = dockIcons,
                            railAutohideVisible = railAutohideVisible,
                            recentPackages = recentPackages,
                            totalNotifications = totalNotifications,
                        )
                    }
                    // The crop gestures live on an overlay above the
                    // chrome (the chrome's own taps are all no-ops,
                    // so nothing is lost): drag to slide, pinch to
                    // zoom, for a picked photo only. Bundled tiles
                    // preview fixed.
                    if (targetId == "photo") {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(targetId, bitmapForCrop, frameSizePx) {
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

/**
 * The live home-screen miniature's chrome, laid out at full screen
 * size inside the scaled box: page-0 canvas items (real icons,
 * widget snapshots or the polished slab), the clock (or ClockBox as
 * the fallback when a replacement widget is set), the live pills,
 * the rail (or its edge tab when hidden, nothing when disabled),
 * and the dock, always. Every callback is a no-op.
 */
@Composable
private fun BoxScope.WallpaperPreviewChrome(
    previewHaze: HazeState,
    isDark: Boolean,
    screenWidth: Dp,
    screenHeight: Dp,
    settings: SettingsState,
    appFontFamily: FontFamily,
    canvasItems: List<CanvasItemData>,
    appsById: Map<String, DrawerApp>,
    widgetSnapshots: Map<String, ImageBitmap>,
    widgetLabels: Map<String, String>,
    widgetRounded: Map<String, Boolean>,
    railApps: List<RailApp>,
    assignments: Map<String, String>,
    badgeCounts: Map<String, Int>,
    dockIcons: Map<String, ImageBitmap?>,
    railAutohideVisible: Boolean,
    recentPackages: List<String>,
    totalNotifications: Int,
) {
    val textColor = sheetTextColor(isDark)
    val fill = LocalOttoKit.current.fill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val glyph = if (isDark) Frost.DarkGlyph else Frost.LightGlyph
    val labelColor = if (isDark) Color(0xFFDDDDDD) else Color(0xFF333333)
    // The rail state, as static values (no animation in the
    // preview): the clock grows ~10% and drops 8dp with the rail
    // off, on the same driver as the live home.
    val railExpanded = !settings.railVisible || !railAutohideVisible
    val clockScale = if (railExpanded) 1.1f else 1f
    val clockExpandFrac = if (railExpanded) 1f else 0f
    val density = LocalDensity.current
    val maxWidthPx = with(density) { screenWidth.toPx() }
    val canvasEndFrac = if (railExpanded) 0.0625f else 0.256f
    val clockSlidePx = (0.256f - canvasEndFrac) * 0.5f * maxWidthPx
    val clockDropPx = clockExpandFrac * with(density) { 8.dp.toPx() }

    // Canvas: page 0 only, positioned by the overview-thumbnail
    // math, at full screen size.
    val cols = settings.canvasGridSize.columns
    val rows = canvasRows(settings.canvasGridSize)
    val contentW = screenWidth.value
    val contentH = screenHeight.value
    val cellW = contentW / cols
    val cellH = contentH / rows
    val iconSizeDp = settings.canvasIconSize.dp
    for (item in canvasItems.filter { it.page == 0 }) {
        val left = if (item.col >= 0) item.col * cellW
            else item.x * contentW - cellW * item.spanCols / 2
        val top = if (item.row >= 0) item.row * cellH
            else item.y * contentH - cellH * item.spanRows / 2
        val w = cellW * item.spanCols - 2
        val h = cellH * item.spanRows - 2
        if (item.kind == "widget") {
            val rounded = item.roundedCorners || (widgetRounded[item.id] == true)
            val widgetCorner = if (rounded) 6.dp else 0.dp
            val snapshot = widgetSnapshots[item.id]
            if (snapshot != null) {
                Image(
                    bitmap = snapshot,
                    contentDescription = widgetLabels[item.id] ?: "Widget",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .offset(x = left.dp, y = top.dp)
                        .size(width = w.dp, height = h.dp)
                        .clip(RoundedCornerShape(widgetCorner)),
                )
            } else {
                Box(
                    modifier = Modifier
                        .offset(x = left.dp, y = top.dp)
                        .size(width = w.dp, height = h.dp)
                        .clip(RoundedCornerShape(widgetCorner))
                        .background(fill.copy(alpha = 0.85f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = widgetLabels[item.id] ?: "Widget",
                        color = textColor,
                        fontSize = 9.sp,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
        } else {
            // An app shows its real icon; a folder shows its first
            // member's icon; neither shows a blank hole.
            val app = if (item.kind == "folder") {
                appsById[item.apps.firstOrNull()]
            } else {
                appsById[item.reference]
            }
            val itemLabel = if (item.kind == "folder") item.name else app?.label ?: ""
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .offset(x = left.dp, y = top.dp)
                    .size(width = w.dp, height = h.dp),
            ) {
                Box(
                    modifier = Modifier.size(iconSizeDp.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (app?.icon != null) {
                        Image(
                            bitmap = app.icon,
                            contentDescription = app.label,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(width = (iconSizeDp * 0.7f).dp, height = (iconSizeDp * 0.7f).dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(border.copy(alpha = 0.6f)),
                        )
                    }
                }
                if (settings.canvasLabels && itemLabel.isNotEmpty()) {
                    AppLabelText(
                        text = itemLabel,
                        color = labelColor,
                        fontFamily = appFontFamily,
                        fontSize = 12.sp,
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    )
                }
            }
        }
    }

    // Clock: shown iff the setting says so. A replacement widget
    // has no snapshot of its own to draw here — its host view is
    // created inside HomeScreen's AndroidView factory and is not in
    // widgetHostViews — so ClockBox is the fallback in its place.
    if (settings.clockVisible) {
        ClockBox(
            hazeState = previewHaze,
            isDark = isDark,
            onTimeClick = {},
            onDateClick = {},
            onLongPress = {},
            boxOn = settings.clockBox,
            timeFormat = settings.clockTimeFormat,
            dateOn = settings.dateOn,
            dateFormat = settings.dateFormat,
            fontFamily = appFontFamily,
            verticalPadding = if (railExpanded) 8.dp else 12.dp,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 18.dp, top = 62.dp)
                .graphicsLayer {
                    scaleX = clockScale
                    scaleY = clockScale
                    translationX = clockSlidePx
                    translationY = clockDropPx
                    transformOrigin = TransformOrigin(0f, 0f)
                },
        )
    }

    // Pills, live — the bubbles read their own battery/signal state.
    if (!settings.statusBarVisible) {
        StatusBubbles(
            hazeState = previewHaze,
            isDark = isDark,
            alpha = 1f,
            railStripBounds = null,
            railVisible = railAutohideVisible,
            railEnabled = settings.railVisible,
            railExpandFrac = clockExpandFrac,
            visible = true,
            recentPackages = recentPackages,
            totalNotifications = totalNotifications,
            appsById = appsById,
            onNotificationPillClick = {},
            onBubblesBounds = {},
        )
    }

    // Rail: shown, hidden (edge tab only), or disabled (absent).
    // The dock has no enable/disable — it always shows.
    if (settings.railVisible && railAutohideVisible) {
        Rail(
            hazeState = previewHaze,
            apps = railApps,
            autoHideEnabled = false,
            isDark = isDark,
            assignments = assignments,
            onLaunchTarget = {},
            onAddRequest = {},
            onTileMenu = { _, _ -> },
            badgeCounts = badgeCounts,
            badgesOn = settings.badgesOn,
            reorderMode = false,
            onReorder = {},
            onReorderModeExit = {},
            modifier = Modifier.fillMaxSize(),
        )
    } else if (settings.railVisible) {
        // Hidden (autohide on, currently away): only the edge tab —
        // the exact geometry from Rail.kt: 14dp wide, 36% of the
        // height, centred at the right edge, 8dp start corners.
        val tabShape = RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp)
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(14.dp)
                .height(screenHeight * 0.36f)
                .clip(tabShape)
                .frost(previewHaze, fill)
                .border(1.dp, border, tabShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = "‹", color = glyph, fontSize = 10.sp)
        }
    }

    Dock(
        hazeState = previewHaze,
        onDrawerToggle = {},
        isDark = isDark,
        assignments = assignments,
        appById = appsById,
        onRequestPick = { _, _ -> },
        onLaunchTarget = {},
        onDockLongPress = { _, _, _ -> },
        displayMode = settings.dockDisplay,
        centreNoIcon = settings.centreNoIcon,
        onOpenPhoneDefault = {},
        dockIcons = dockIcons,
        badgeCounts = badgeCounts,
        badgesOn = settings.badgesOn,
        modifier = Modifier.align(Alignment.BottomCenter),
    )
}
