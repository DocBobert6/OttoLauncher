package com.otto.launcher

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState

/**
 * Long-press home menu (P4.1, D22, plan §5): long-pressing empty home
 * space (not on a button) opens this menu. It is the way back into
 * Settings when the rail is disabled — the rail's Settings tile is
 * gone then, so this menu is the only fallback, and it must work.
 *
 * SHELL ONLY in P4.1: the Settings entry. Add app / Add widget and
 * the Free placement / Snap to grid toggle land in P5 (D23) — this
 * sheet is where they go, as further rows below Settings.
 *
 * P4.8 (D92): the menu is a FrostedSheet now, not the plain black
 * ModalBottomSheet — the same frosted kit as the rest of Otto.
 * The nav bar stays hidden while it is open (D93): the sheet is
 * inline in the activity window, so no dialog window can show it.
 */
@Composable
fun HomeMenuSheet(
    hazeState: HazeState,
    isDark: Boolean,
    screenHeight: Dp,
    onSettings: () -> Unit,
    onDismiss: () -> Unit,
    // P5 (D23/D65): the canvas rows — Add app / Add widget, the
    // snap-to-grid toggle (snap is the default), and the layout lock
    // (D65: the long-press menu still opens while locked; Move and
    // Remove are disabled until unlocked).
    onAddApp: () -> Unit = {},
    onAddWidget: () -> Unit = {},
    snapToGrid: Boolean = true,
    onToggleSnap: () -> Unit = {},
    layoutLocked: Boolean = false,
    onToggleLock: () -> Unit = {},
) {
    val textColor = sheetTextColor(isDark)
    FrostedSheet(
        hazeState = hazeState,
        isDark = isDark,
        screenHeight = screenHeight,
        onDismiss = onDismiss,
        fullBleed = true,
    ) {
        // P4.14 (P4.13 item-1 finding 2): the bottom padding is
        // 32dp, not the 16dp the other sheets use. Measured on
        // Robert's screenshot the Settings row sat 16dp above the
        // card's bottom edge — but the card's bottom edge is 1dp
        // below the screen (D99 flush), so with no visible card
        // bottom to anchor it the row read as crowded against the
        // screen's bottom edge on this short two-row sheet
        // ("settings sits a little too low"). P4.14 lifted it to
        // 24dp; Robert's P4.14 check said the card was still just
        // a little shorter than he'd like, so P4.15 lifts it to
        // 32dp. The card stays flush (D99 untouched) and the
        // pickers keep their 16dp — they were "almost perfect".
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 32.dp),
        ) {
            Text(
                text = "Home",
                color = textColor,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        onDismiss()
                        onSettings()
                    }
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Filled.Settings,
                    contentDescription = null,
                    tint = textColor,
                )
                Spacer(modifier = Modifier.width(16.dp))
                Text(
                    text = "Settings",
                    color = textColor,
                    fontSize = 16.sp,
                )
            }
            // P5 (D23): add to the home canvas — an app (from the
            // picker, at the first free cell) or a widget (from the
            // system widget picker).
            HomeMenuRow(
                label = "Add app",
                textColor = textColor,
                onClick = {
                    onDismiss()
                    onAddApp()
                },
            )
            HomeMenuRow(
                label = "Add widget",
                textColor = textColor,
                onClick = {
                    onDismiss()
                    onAddWidget()
                },
            )
            // P5 (D23): snap-to-grid is the default; free placement
            // is the toggle's other side.
            HomeMenuRow(
                label = if (snapToGrid) "Snap to grid: on" else "Snap to grid: off",
                textColor = textColor,
                onClick = onToggleSnap,
            )
            // P5 (D65): lock the layout — Move and Remove are
            // disabled until unlocked, but the menus still open.
            HomeMenuRow(
                label = if (layoutLocked) "Lock layout: on" else "Lock layout: off",
                textColor = textColor,
                onClick = onToggleLock,
            )
        }
    }
}

/** One row in the home menu: a tappable label row, like the pickers' rows. */
@Composable
private fun HomeMenuRow(
    label: String,
    textColor: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 16.sp,
        )
    }
}
