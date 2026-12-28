package com.otto.launcher

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.otto.core.DrawerFolder
import dev.chrisbanes.haze.HazeState

/**
 * Drawer folders UI (P4.3, D47): the folder tile in the grid, the
 * long-press menu for a folder (Rename / Delete), and the name
 * dialog used both to create a folder and to rename one.
 */

/**
 * One folder in the drawer grid: the same cell as an app (icon
 * above, label below). P4.4 (D74 + D75): the box is the same matte
 * frosted-glass kit as the rest of Otto — the rail tiles' step
 * (clip, frost with the tile fill, 1dp border, 12dp corners, no
 * shadow) — and its preview shows the icons of the apps inside
 * the folder: up to four in a 2×2 mini-grid, one app alone
 * centred and larger, an empty folder falling back to the Folder
 * glyph. Tap opens the folder; long-press opens the folder menu.
 *
 * P4.3: the tile was a surfaceVariant box with a glyph — it
 * matched nothing else in Otto and showed nothing of its
 * contents.
 *
 * P4.5 (D82): the label takes the drawer's label colour
 * ([labelColor]) — it used to take the default text colour, which
 * is black in both modes, so on a dark drawer the folder label
 * was black while the app labels around it were white.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FolderTile(
    folder: DrawerFolder,
    memberIcons: List<ImageBitmap>,
    hazeState: HazeState,
    isDark: Boolean,
    iconSize: Dp,
    labelSize: Int,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
    labelColor: Color,
    reorderMode: Boolean = false,
    // P5 (D73): the font choice — the drawer folder labels.
    fontFamily: FontFamily = FontFamily.Default,
    // P5.19 (D44): this folder's unread count (0 = no dot) — the
    // sum of its members' counts, computed by the caller.
    badgeCount: Int = 0,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Top,
        modifier = Modifier
            .fillMaxWidth()
            // P4.11 (drag audit §6.1 + §8.10, Option A): same as
            // AppCell — no combinedClickable in reorder mode;
            // folder drags share the race, so both call sites
            // must be gated.
            .then(
                if (reorderMode) Modifier
                else Modifier.combinedClickable(onClick = onOpen, onLongClick = onLongPress),
            ),
    ) {
        // P5.19 (D44): the badge sits on the tile's top-end
        // corner, in Otto's frosted language — never red.
        Box {
            Box(
                modifier = Modifier
                    .size(iconSize)
                    .clip(RoundedCornerShape(12.dp))
                    .frost(hazeState, LocalOttoKit.current.tileFill)
                    .border(
                        width = 1.dp,
                        color = if (isDark) Frost.DarkBorder else Frost.LightBorder,
                        shape = RoundedCornerShape(12.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
            when {
                memberIcons.size == 1 -> {
                    Image(
                        bitmap = memberIcons[0],
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(iconSize * 0.6f),
                    )
                }
                memberIcons.isNotEmpty() -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(6.dp),
                    ) {
                        Row(modifier = Modifier.weight(1f)) {
                            Image(
                                bitmap = memberIcons[0],
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                            )
                            if (memberIcons.size > 1) {
                                Spacer(modifier = Modifier.width(2.dp))
                                Image(
                                    bitmap = memberIcons[1],
                                    contentDescription = null,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                )
                            }
                        }
                        if (memberIcons.size > 2) {
                            Spacer(modifier = Modifier.height(2.dp))
                            Row(modifier = Modifier.weight(1f)) {
                                Image(
                                    bitmap = memberIcons[2],
                                    contentDescription = null,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                )
                                if (memberIcons.size > 3) {
                                    Spacer(modifier = Modifier.width(2.dp))
                                    Image(
                                        bitmap = memberIcons[3],
                                        contentDescription = null,
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.weight(1f).fillMaxHeight(),
                                    )
                                } else {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
                else -> {
                    Icon(
                        imageVector = Icons.Filled.Folder,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(iconSize * 0.6f),
                    )
                }
            }
            BadgeDot(
                count = badgeCount,
                isDark = isDark,
                // P5.22 (item 2): straddle the tile's top-right
                // corner — half out, half in.
                modifier = Modifier.align(Alignment.TopEnd)
                    .offset(x = 9.dp, y = -9.dp),
            )
        }
        }
        // P5.21 (D136/D137): the shared label — see AppCell.
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
        ) {
            AppLabelText(
                text = folder.name,
                color = labelColor,
                fontFamily = fontFamily,
                fontSize = labelSize.sp,
            )
        }
    }
}

/**
 * The long-press menu for a folder tile: Rename, Delete, Pin/Unpin,
 * and Move for pinned folders. P4.6 (D84): a compact floating card
 * in the same shell as the app menu (FloatingMenuShell) — the form
 * of the Pixel-style reference photo, in Otto's matte frosted
 * glass — NOT the P4.5 solid-black bottom sheet. The caller
 * dismisses the menu in every action handler. [anchor] is the
 * pressed folder cell's root-space bounds (null centres the menu).
 */
@Composable
fun FolderMenu(
    folder: DrawerFolder,
    anchor: IntRect?,
    hazeState: HazeState,
    isDark: Boolean,
    screenWidth: Dp,
    screenHeight: Dp,
    topInset: Dp,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
    // P4.7 (D87): the drawer's bottom edge, from the screen
    // bottom — the dock height + the 12dp gap (HomeScreen).
    // The menu is clamped above it, so it never runs over the
    // dock.
    bottomInset: Dp = 0.dp,
    // P4.5 (D76 REVISED): pin the folder to the top of the drawer
    // (or unpin it). Null when the caller does not support pinning.
    onPin: (() -> Unit)? = null,
    isPinned: Boolean = false,
    // P4.6 (D85 REVISED — pinned-only): Move — begin the in-drawer
    // drag reorder within the pinned section. Null for unpinned
    // folders (the caller gates it on the pinned set).
    onMove: (() -> Unit)? = null,
    // P104 (F17): report the popup's placed rect so the caller can
    // test whether it covers the rail strip.
    onPlacedBounds: ((IntRect) -> Unit)? = null,
) {
    val textColor = if (isDark) Color(0xFFF5F5F5) else Color(0xFF1A1A1A)
    FloatingMenuShell(
        anchor = anchor,
        hazeState = hazeState,
        isDark = isDark,
        screenWidth = screenWidth,
        screenHeight = screenHeight,
        topInset = topInset,
        onDismiss = onDismiss,
        bottomInset = bottomInset,
        onPlacedBounds = onPlacedBounds,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Folder,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(40.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = folder.name,
                color = textColor,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        FolderMenuRow(
            label = "Rename",
            textColor = textColor,
            onClick = onRename,
        ) {
            Icon(
                imageVector = Icons.Filled.Edit,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(20.dp),
            )
        }
        FolderMenuRow(
            label = "Delete folder",
            textColor = textColor,
            onClick = onDelete,
        ) {
            Icon(
                imageVector = Icons.Filled.Delete,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(20.dp),
            )
        }
        // P4.5 (D76 REVISED): pin to the top of the drawer (or
        // unpin). Pinned folders sit in the pinned section,
        // folders first, then pinned apps.
        if (onPin != null) {
            FolderMenuRow(
                label = if (isPinned) "Unpin from top" else "Pin to top",
                textColor = textColor,
                onClick = onPin,
            ) {
                Icon(
                    imageVector = Icons.Filled.PushPin,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        // P4.6 (D85 REVISED): Move — only pinned folders show it.
        if (onMove != null) {
            FolderMenuRow(
                label = "Move",
                textColor = textColor,
                onClick = onMove,
            ) {
                Icon(
                    imageVector = Icons.Filled.DragHandle,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
    }
}

/** One tappable row in the folder menu: a 20dp leading mark + label. */
@Composable
private fun FolderMenuRow(
    label: String,
    textColor: Color,
    onClick: () -> Unit,
    leading: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = label,
            color = textColor,
            fontSize = 15.sp,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * The folder-name dialog: create (initial empty) or rename
 * (initial prefilled). Save is disabled on a blank name.
 *
 * P4.9 (audit shots 5–7): the folder dialogs are FrostedSheets
 * now, not stock black AlertDialogs — the same frosted kit as
 * every other sheet in the app. A FrostedSheet is inline in the
 * activity window, so there is no dialog window left in the app
 * at all — and with no dialog window, no dialog can show the nav
 * bar (D93's DialogSystemBars helper is deleted with the
 * dialogs). Tap-outside / Back dismisses, exactly like the old
 * dialog's onDismissRequest.
 */

/** The folder name dialog (P4.3, D47): create or rename a folder. */
@Composable
fun FolderNameDialog(
    title: String,
    initialName: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
    // P5.24 (D146): one-tap reset to the default (system) name —
    // only the app-rename call site passes it; the folder
    // create/rename call sites pass nothing and show no reset.
    onResetToDefault: (() -> Unit)? = null,
    // P4.9: the sheet's frost source and theme — the dialog is
    // inline in the activity window now, not a dialog window.
    hazeState: HazeState,
    isDark: Boolean,
    screenHeight: Dp,
) {
    var name by remember { mutableStateOf(initialName) }
    val textColor = sheetTextColor(isDark)
    val mutedColor = sheetMutedColor(isDark)
    // P5.3 (item 9): full-bleed, like the home menu and the
    // assignment pickers (D99) — the floating card did not match the
    // kit. The dialog is shared (create + rename, home + drawer),
    // so one restyle fixes both surfaces.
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
            Text(
                text = title,
                color = textColor,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = { if (name.isNotBlank()) onSave(name.trim()) },
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = textColor,
                    unfocusedTextColor = textColor,
                    focusedBorderColor = textColor,
                    unfocusedBorderColor = textColor.copy(alpha = 0.4f),
                    cursorColor = textColor,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                // P5.24 (D146): the one-tap reset sits on the LEFT,
                // ahead of Cancel — a weight spacer keeps Cancel /
                // Save pinned right. Folder create/rename pass no
                // reset, so their row is exactly as before.
                if (onResetToDefault != null) {
                    TextButton(onClick = onResetToDefault) {
                        Text(text = "Reset to default", color = mutedColor)
                    }
                    Spacer(modifier = Modifier.weight(1f))
                }
                TextButton(onClick = onDismiss) {
                    Text(text = "Cancel", color = mutedColor)
                }
                TextButton(
                    onClick = { onSave(name.trim()) },
                    enabled = name.isNotBlank(),
                ) {
                    Text(text = "Save", color = textColor)
                }
            }
        }
    }
}

/**
 * The delete-folder confirmation: the folder goes, its apps stay
 * in the drawer.
 */
@Composable
fun FolderDeleteDialog(
    folder: DrawerFolder,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
    // P4.9: the sheet's frost source and theme (see FolderNameDialog).
    hazeState: HazeState,
    isDark: Boolean,
    screenHeight: Dp,
) {
    val textColor = sheetTextColor(isDark)
    val mutedColor = sheetMutedColor(isDark)
    FrostedSheet(
        hazeState = hazeState,
        isDark = isDark,
        screenHeight = screenHeight,
        onDismiss = onDismiss,
        // P5.10 (card audit #8): full-bleed, so the dock hides under it.
        fullBleed = true,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
        ) {
            Text(
                text = "Delete folder \"${folder.name}\"?",
                color = textColor,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
            Text(
                text = "The folder is removed. Its apps stay in the drawer.",
                color = mutedColor,
                fontSize = 15.sp,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onDismiss) {
                    Text(text = "Cancel", color = mutedColor)
                }
                TextButton(onClick = onDelete) {
                    Text(text = "Delete", color = textColor)
                }
            }
        }
    }
}
