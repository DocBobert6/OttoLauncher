package com.otto.launcher

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Message
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.otto.core.DrawerFolder
import dev.chrisbanes.haze.HazeState

/**
 * Universal search rows (P122, D49 §5): file-level composables
 * only. App rows reuse the drawer's existing AppCell rendering
 * (Drawer.kt); every other row lives here. Nothing in this file
 * goes into HomeScreen.kt — the dex ceiling (251/255) is hard.
 */

/** A search section header, in the drawer's existing header style. */
@Composable
fun SearchSectionHeader(
    title: String,
    headerColor: Color,
    fontFamily: FontFamily = FontFamily.Default,
) {
    Text(
        text = title,
        color = headerColor,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        fontFamily = fontFamily,
        modifier = Modifier.padding(start = 6.dp, top = 12.dp, bottom = 6.dp),
    )
}

/** A contact row: letter-initial tile (never a photo), name, number. */
@Composable
fun ContactSearchRow(
    contact: SearchContact,
    labelColor: Color,
    mutedColor: Color,
    fontFamily: FontFamily = FontFamily.Default,
    onClick: () -> Unit,
    // P124 (F72): report the row's layout coordinates so the
    // caller can anchor the action popup under this row. Null
    // (the default) keeps the old call sites working.
    onPositioned: ((LayoutCoordinates) -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .onGloballyPositioned { onPositioned?.invoke(it) }
            .padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // P122 (D49 Q9): the letter initial, not the photo — photos
        // are blobs, and the lean-projection rule keeps the first
        // load fast.
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(labelColor.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = contact.displayName.trimStart().firstOrNull()?.uppercaseChar()?.toString() ?: "?",
                color = labelColor,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = fontFamily,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column {
            Text(
                text = contact.displayName,
                color = labelColor,
                fontSize = 15.sp,
                fontFamily = fontFamily,
            )
            if (contact.number.isNotBlank()) {
                Text(
                    text = contact.number,
                    color = mutedColor,
                    fontSize = 13.sp,
                    fontFamily = fontFamily,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

/** A web-shortcut row: the shortcut's icon (when cached) + label. */
@Composable
fun ShortcutSearchRow(
    app: DrawerApp,
    labelColor: Color,
    mutedColor: Color,
    fontFamily: FontFamily = FontFamily.Default,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (app.icon != null) {
            androidx.compose.foundation.Image(
                bitmap = app.icon,
                contentDescription = app.label,
                modifier = Modifier.size(40.dp),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(labelColor.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = null,
                    tint = labelColor,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column {
            Text(
                text = app.label,
                color = labelColor,
                fontSize = 15.sp,
                fontFamily = fontFamily,
            )
            Text(
                text = "Web shortcut",
                color = mutedColor,
                fontSize = 13.sp,
                fontFamily = fontFamily,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/** A folder row: folder glyph + name + member count. Tap opens the
 * folder, exactly as tapping a folder in the drawer does — no
 * inline expansion. */
@Composable
fun FolderSearchRow(
    folder: DrawerFolder,
    labelColor: Color,
    mutedColor: Color,
    fontFamily: FontFamily = FontFamily.Default,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(labelColor.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.Folder,
                contentDescription = null,
                tint = labelColor,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column {
            Text(
                text = folder.name,
                color = labelColor,
                fontSize = 15.sp,
                fontFamily = fontFamily,
            )
            Text(
                text = if (folder.apps.size == 1) "1 app" else "${folder.apps.size} apps",
                color = mutedColor,
                fontSize = 13.sp,
                fontFamily = fontFamily,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/** A settings row: the setting's title. Tap jumps to that row. */
@Composable
fun SettingSearchRow(
    entry: SettingSearchEntry,
    labelColor: Color,
    fontFamily: FontFamily = FontFamily.Default,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(start = 6.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = entry.label,
            color = labelColor,
            fontSize = 15.sp,
            fontFamily = fontFamily,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "›",
            color = labelColor,
            fontSize = 18.sp,
            fontFamily = fontFamily,
        )
    }
}

/** The calculator row: the expression and its answer. */
@Composable
fun CalculatorSearchRow(
    expression: String,
    result: String,
    labelColor: Color,
    mutedColor: Color,
    fontFamily: FontFamily = FontFamily.Default,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 6.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = expression,
            color = mutedColor,
            fontSize = 15.sp,
            fontFamily = fontFamily,
        )
        Text(
            text = " = $result",
            color = labelColor,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = fontFamily,
        )
    }
}

/** The web row, last: `Search the web for '<query>'`. Tap fires
 * ACTION_WEB_SEARCH — the user's default browser opens with the
 * query. No page is ever fetched or rendered inside Otto. */
@Composable
fun WebSearchRow(
    query: String,
    labelColor: Color,
    fontFamily: FontFamily = FontFamily.Default,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(start = 6.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.Search,
            contentDescription = null,
            tint = labelColor,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = "Search the web for '$query'",
            color = labelColor,
            fontSize = 15.sp,
            fontFamily = fontFamily,
        )
    }
}

/** The Contacts section's quiet line when the permission is not
 * granted. A tap re-asks; a permanent denial never loops — only a
 * tap asks again. */
@Composable
fun ContactsPermissionNoteRow(
    labelColor: Color,
    mutedColor: Color,
    fontFamily: FontFamily = FontFamily.Default,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(start = 6.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Contacts need permission — tap to allow",
            color = mutedColor,
            fontSize = 14.sp,
            fontFamily = fontFamily,
        )
    }
}

/**
 * The contact action popup (P124, F72): tap a contact, get call
 * and message — nothing dials at once. Call opens the dialer with
 * the number (ACTION_DIAL, never ACTION_CALL); message opens the
 * messaging app with the number (ACTION_SENDTO smsto:).
 *
 * P122 rendered this as a FrostedSheet bottom sheet; F72 proved
 * the sheet still opens at the bottom instead of under the row.
 * It is now the D157 anchored popup (FloatingMenuShell, cf.
 * HomeMenuPopup / ClockMenuPopup): it opens directly under the
 * tapped row and flips above it (or clamps into the viewport)
 * when the row is near the bottom — placeFloatingMenu decides.
 * Same content, same frost styling; the keyboard dismissal in
 * the Drawer tap handler stays.
 */
@Composable
fun ContactActionPopup(
    contact: SearchContact,
    anchor: IntRect?,
    hazeState: HazeState,
    isDark: Boolean,
    screenWidth: Dp,
    screenHeight: Dp,
    topInset: Dp,
    bottomInset: Dp,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val textColor = sheetTextColor(isDark)
    val mutedColor = sheetMutedColor(isDark)
    FloatingMenuShell(
        anchor = anchor,
        hazeState = hazeState,
        isDark = isDark,
        screenWidth = screenWidth,
        screenHeight = screenHeight,
        topInset = topInset,
        bottomInset = bottomInset,
        onDismiss = onDismiss,
    ) {
        Text(
            text = contact.displayName,
            color = textColor,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
        )
        if (contact.number.isNotBlank()) {
            Text(
                text = contact.number,
                color = mutedColor,
                fontSize = 14.sp,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 4.dp),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {
                        onDismiss()
                        val intent = Intent(Intent.ACTION_DIAL).apply {
                            data = Uri.parse("tel:${contact.number}")
                        }
                        runCatching { context.startActivity(intent) }
                    },
                )
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.Call,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(14.dp))
            Text(text = "Call", color = textColor, fontSize = 16.sp)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {
                        onDismiss()
                        val intent = Intent(Intent.ACTION_SENDTO).apply {
                            data = Uri.parse("smsto:${contact.number}")
                        }
                        runCatching { context.startActivity(intent) }
                    },
                )
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.Message,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(14.dp))
            Text(text = "Message", color = textColor, fontSize = 16.sp)
        }
    }
}
