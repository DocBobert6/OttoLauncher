package com.otto.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Per-app icon change (P4.2, D30, plan §6): long-press an app's icon
 * in the drawer, Change icon — pick a picture from Photos (cropped
 * square, stored per-app) or pick an icon from a pack (searchable),
 * overriding the default pack for that app only; Reset clears it
 * back to the pack chain. The override is written in the P4 store
 * ("pack:<packPackage>/<drawableName>" or "photo:<absolutePath>");
 * the canvas entry lands in P5, not here.
 *
 * The photo is centre-cropped to a square and scaled to 512px, then
 * saved under the app's private files dir (icon-photos/) as a PNG —
 * P5.10 (D115): PNG keeps the alpha channel, so a transparent PNG
 * picked as a custom icon stays transparent. JPEG has no alpha, and
 * the P5.9 code saved JPEG — a transparent PNG flattened to black.
 * Existing .jpg photo overrides keep working (the resolver reads any
 * file by path); they are not migrated or deleted.
 */

/**
 * Save the picked photo as the app's cropped-square icon file and
 * return its absolute path, or null when the photo could not be read
 * or written. Runs on the caller's thread — call it from
 * Dispatchers.IO (HomeScreen does). P5.10 (D115): saved as PNG —
 * JPEG has no alpha channel, so a transparent PNG picked as a
 * custom icon would flatten to black.
 */
fun saveCroppedPhoto(context: Context, app: DrawerApp, uri: Uri): String? {
    val bytes = runCatching {
        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
    }.onFailure {
        Log.w("Otto", "Photo pick unreadable: $it")
    }.getOrNull() ?: return null
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        ?: return null
    // Centre-crop to a square, then scale to 512px.
    val side = minOf(bitmap.width, bitmap.height)
    val x = (bitmap.width - side) / 2
    val y = (bitmap.height - side) / 2
    val cropped = Bitmap.createBitmap(bitmap, x, y, side, side)
    val scaled = Bitmap.createScaledBitmap(cropped, 512, 512, true)
    val dir = File(context.filesDir, "icon-photos").apply { mkdirs() }
    val file = File(dir, app.id.replace(Regex("[^A-Za-z0-9]"), "_") + ".png")
    val ok = runCatching {
        FileOutputStream(file).use { out ->
            // PNG, not JPEG: the quality value is ignored for PNG,
            // but the format keeps the alpha channel (D115).
            scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }.onFailure {
        Log.w("Otto", "Photo save failed: $it")
    }.isSuccess
    return if (ok) file.absolutePath else null
}

/** Delete the photo file an override value points at, if it is one. */
fun deletePhotoFileIfAny(value: String?) {
    if (value != null && value.startsWith("photo:")) {
        runCatching { File(value.removePrefix("photo:")).delete() }
    }
}

/**
 * The per-app icon change sheet (D30). [onPickPhoto] opens the
 * system photo picker (HomeScreen owns the launcher); [onPickPackIcon]
 * writes the "pack:..." override; [onReset] clears the override.
 * Picking a pack swaps the sheet's content to that pack's searchable
 * icon grid — one sheet, no nesting.
 *
 * P4.8 (D94): the sheet is a FrostedSheet now — the same
 * black-sheet defect as the assignment pickers, on a picker
 * screen, so it goes with the rest rather than staying black
 * alone.
 */
@Composable
fun ChangeIconSheet(
    app: DrawerApp,
    packs: List<IconPackInfo>,
    resolver: IconPackResolver,
    hasOverride: Boolean,
    hazeState: HazeState,
    isDark: Boolean,
    screenHeight: Dp,
    onPickPhoto: () -> Unit,
    onPickPackIcon: (packPackage: String, drawableName: String) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    var browsingPack by remember { mutableStateOf<IconPackInfo?>(null) }
    val textColor = sheetTextColor(isDark)
    val mutedColor = sheetMutedColor(isDark)
    FrostedSheet(
        hazeState = hazeState,
        isDark = isDark,
        screenHeight = screenHeight,
        onDismiss = onDismiss,
        fullBleed = true,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
        ) {
            val pack = browsingPack
            if (pack == null) {
                Text(
                    text = "Change icon",
                    color = textColor,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Text(
                    text = app.label,
                    fontSize = 13.sp,
                    color = mutedColor,
                    modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                )
                IconChangeRow(
                    label = "Pick a photo",
                    textColor = textColor,
                    onClick = onPickPhoto,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Image,
                        contentDescription = null,
                        tint = textColor,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Text(
                    text = "Pick from a pack",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = mutedColor,
                    modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
                )
                if (packs.isEmpty()) {
                    Text(
                        text = "No icon packs installed.",
                        color = textColor,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                } else {
                    for (iconPack in packs) {
                        IconChangeRow(
                            label = iconPack.label,
                            textColor = textColor,
                            onClick = { browsingPack = iconPack },
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Image,
                                contentDescription = null,
                                tint = textColor,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                }
                if (hasOverride) {
                    IconChangeRow(
                        label = "Reset to default",
                        textColor = textColor,
                        onClick = onReset,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = null,
                            tint = textColor,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            } else {
                // One pack's searchable icon grid (D30 — "search
                // through that pack's icons and select one").
                PackIconGridContent(
                    pack = pack,
                    resolver = resolver,
                    textColor = textColor,
                    mutedColor = mutedColor,
                    screenHeight = screenHeight,
                    onPick = { drawable -> onPickPackIcon(pack.packageName, drawable) },
                    onBack = { browsingPack = null },
                )
            }
        }
    }
}

/** One pack's icon grid, with a search field and a back row. */
@Composable
private fun PackIconGridContent(
    pack: IconPackInfo,
    resolver: IconPackResolver,
    textColor: Color,
    mutedColor: Color,
    screenHeight: Dp,
    onPick: (String) -> Unit,
    onBack: () -> Unit,
) {
    var names by remember(pack) { mutableStateOf<List<String>?>(null) }
    var query by remember(pack) { mutableStateOf("") }
    LaunchedEffect(pack) {
        names = withContext(Dispatchers.IO) { resolver.packIconNames(pack.packageName) }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onBack)
            .padding(top = 4.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.ArrowBack,
            contentDescription = null,
            tint = textColor,
            modifier = Modifier.size(24.dp),
        )
        Spacer(modifier = Modifier.width(16.dp))
        Text(
            text = pack.label,
            color = textColor,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
    // P4.8 (D94): the search field keeps a transparent container
    // so the frost shows through — the M3 default surface would
    // be a solid patch on the frosted card.
    TextField(
        value = query,
        onValueChange = { query = it },
        placeholder = { Text(text = "Search icons…", fontSize = 14.sp) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        colors = TextFieldDefaults.colors(
            focusedTextColor = textColor,
            unfocusedTextColor = textColor,
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            disabledContainerColor = Color.Transparent,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
    )
    val loaded = names
    if (loaded == null) {
        Text(
            text = "Loading icons…",
            color = textColor,
            fontSize = 14.sp,
            modifier = Modifier.padding(vertical = 12.dp),
        )
    } else {
        val visible = if (query.isBlank()) loaded
        else loaded.filter { it.contains(query, ignoreCase = true) }
        if (visible.isEmpty()) {
            Text(
                text = if (loaded.isEmpty()) "This pack has no icons to pick."
                else "No icons match \"$query\".",
                color = textColor,
                fontSize = 14.sp,
                modifier = Modifier.padding(vertical = 12.dp),
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = screenHeight * 0.55f),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                items(visible, key = { it }) { name ->
                    val bitmap = remember(name) {
                        resolver.packDrawable(pack.packageName, name)?.toImageBitmap(96)
                    }
                    Column(
                        modifier = Modifier
                            .clickable { onPick(name) }
                            .padding(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (bitmap != null) {
                            Image(
                                bitmap = bitmap,
                                contentDescription = name,
                                modifier = Modifier.size(48.dp),
                            )
                        } else {
                            Text(text = "?", color = textColor, fontSize = 20.sp)
                        }
                        Text(
                            text = name,
                            color = textColor,
                            fontSize = 10.sp,
                            maxLines = 1,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

/** One tappable row in the change-icon sheet: a 24dp leading mark + label. */
@Composable
private fun IconChangeRow(
    label: String,
    textColor: Color,
    onClick: () -> Unit,
    leading: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Spacer(modifier = Modifier.width(16.dp))
        Text(
            text = label,
            fontSize = 16.sp,
            color = textColor,
        )
    }
}

/**
 * The per-slot icon change sheet (P5, D56): the same picker as the
 * per-app sheet, but the icon belongs to one rail or dock SLOT
 * ("talk", "centre", "empty", "soft1".."soft4", "rail0".."rail14")
 * instead of one app — it overrides that button's icon independently
 * of the drawer/home icon. [onPickPhoto] opens the system photo
 * picker (HomeScreen owns the launcher, with the slot as the target);
 * [onPickPackIcon] writes the "pack:..." slot override; [onReset]
 * clears the slot override (back to the per-app override, then the
 * pack chain). The photo is saved under the slot's own file name, so
 * a slot photo never collides with an app photo.
 */
@Composable
fun SlotChangeIconSheet(
    slotLabel: String,
    packs: List<IconPackInfo>,
    resolver: IconPackResolver,
    hasOverride: Boolean,
    hazeState: HazeState,
    isDark: Boolean,
    screenHeight: Dp,
    onPickPhoto: () -> Unit,
    onPickPackIcon: (packPackage: String, drawableName: String) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    var browsingPack by remember { mutableStateOf<IconPackInfo?>(null) }
    val textColor = sheetTextColor(isDark)
    val mutedColor = sheetMutedColor(isDark)
    FrostedSheet(
        hazeState = hazeState,
        isDark = isDark,
        screenHeight = screenHeight,
        onDismiss = onDismiss,
        fullBleed = true,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
        ) {
            val pack = browsingPack
            if (pack == null) {
                Text(
                    text = "Change icon",
                    color = textColor,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Text(
                    text = slotLabel,
                    fontSize = 13.sp,
                    color = mutedColor,
                    modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                )
                IconChangeRow(
                    label = "Pick a photo",
                    textColor = textColor,
                    onClick = onPickPhoto,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Image,
                        contentDescription = null,
                        tint = textColor,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Text(
                    text = "Pick from a pack",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = mutedColor,
                    modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
                )
                if (packs.isEmpty()) {
                    Text(
                        text = "No icon packs installed.",
                        color = textColor,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                } else {
                    for (iconPack in packs) {
                        IconChangeRow(
                            label = iconPack.label,
                            textColor = textColor,
                            onClick = { browsingPack = iconPack },
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Image,
                                contentDescription = null,
                                tint = textColor,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                }
                if (hasOverride) {
                    IconChangeRow(
                        label = "Reset to default",
                        textColor = textColor,
                        onClick = onReset,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = null,
                            tint = textColor,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            } else {
                // One pack's searchable icon grid — the same content
                // as the per-app sheet (D30).
                PackIconGridContent(
                    pack = pack,
                    resolver = resolver,
                    textColor = textColor,
                    mutedColor = mutedColor,
                    screenHeight = screenHeight,
                    onPick = { drawable -> onPickPackIcon(pack.packageName, drawable) },
                    onBack = { browsingPack = null },
                )
            }
        }
    }
}

/**
 * Save the picked photo as a SLOT's cropped-square icon file and
 * return its absolute path, or null when the photo could not be read
 * or written. Same shape as [saveCroppedPhoto], but the file name is
 * the slot ("rail0", "talk", ...) instead of the app id. P5.10
 * (D115): saved as PNG, like the per-app photo — JPEG would flatten
 * a transparent PNG to black.
 */
fun saveSlotPhoto(context: Context, slot: String, uri: Uri): String? {
    val bytes = runCatching {
        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
    }.onFailure {
        Log.w("Otto", "Slot photo pick unreadable: $it")
    }.getOrNull() ?: return null
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        ?: return null
    val side = minOf(bitmap.width, bitmap.height)
    val x = (bitmap.width - side) / 2
    val y = (bitmap.height - side) / 2
    val cropped = Bitmap.createBitmap(bitmap, x, y, side, side)
    val scaled = Bitmap.createScaledBitmap(cropped, 512, 512, true)
    val dir = File(context.filesDir, "icon-photos").apply { mkdirs() }
    val file = File(dir, "slot_" + slot.replace(Regex("[^A-Za-z0-9]"), "_") + ".png")
    val ok = runCatching {
        FileOutputStream(file).use { out ->
            // PNG, not JPEG: the quality value is ignored for PNG,
            // but the format keeps the alpha channel (D115).
            scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }.onFailure {
        Log.w("Otto", "Slot photo save failed: $it")
    }.isSuccess
    return if (ok) file.absolutePath else null
}
