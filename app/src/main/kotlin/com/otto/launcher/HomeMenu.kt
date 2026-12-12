package com.otto.launcher

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState

/**
 * Long-press home menu (P4.1, D22, plan §5): long-pressing empty home
 * space (not on a button) opens this menu. It is the way back into
 * Settings when the rail is disabled — the rail's Settings tile is
 * gone then, so this menu is the only fallback, and it must work.
 *
 * P106 (F27): the menu is a floating popup now (D157), not a
 * full-bleed card. It anchors to the press (root coordinates) and
 * always opens leftward, vertically centred on it, clamped inside
 * the screen — the same placement the other floating menus use, so
 * it never covers the rail strip. It reports its placed bounds like
 * the other popups, so the F17 overlap test still applies (it opens
 * left, so it should never cover the strip).
 *
 * P4.8 (D92): frosted kit, like the rest of Otto. The nav bar stays
 * hidden while it is open (D93): the popup is inline in the activity
 * window, so no dialog window can show it.
 *
 * P5 (D23/D65): the canvas rows — Add app / Add widget and the
 * layout lock (D65: the long-press menu still opens while locked;
 * Move and Remove are disabled until unlocked).
 * P103 (D161): the snap-to-grid toggle is GONE — snap is the only
 * way now, so there is nothing to toggle here.
 * P106 (F28): when the layout is locked the Add app / Add widget
 * rows hide — the lock row stays, so the menu is still the way back
 * out of a locked layout.
 */
@Composable
fun HomeMenuPopup(
    anchor: IntRect?,
    hazeState: HazeState,
    isDark: Boolean,
    screenWidth: Dp,
    screenHeight: Dp,
    topInset: Dp,
    bottomInset: Dp,
    onSettings: () -> Unit,
    onWallpaper: () -> Unit = {},
    onDismiss: () -> Unit,
    onAddApp: () -> Unit = {},
    onAddWidget: () -> Unit = {},
    layoutLocked: Boolean = false,
    onToggleLock: () -> Unit = {},
    onPlacedBounds: (IntRect) -> Unit = {},
) {
    val textColor = sheetTextColor(isDark)
    FloatingMenuShell(
        anchor = anchor,
        hazeState = hazeState,
        isDark = isDark,
        screenWidth = screenWidth,
        screenHeight = screenHeight,
        topInset = topInset,
        bottomInset = bottomInset,
        openLeftward = true,
        onDismiss = onDismiss,
        onPlacedBounds = onPlacedBounds,
    ) {
        Text(
            text = "Home",
            color = textColor,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
        )
        MenuRow(
            label = "Settings",
            textColor = textColor,
            onClick = {
                onDismiss()
                onSettings()
            },
        ) {
            Icon(
                imageVector = Icons.Filled.Settings,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(20.dp),
            )
        }
        // P117 (D60): the Wallpaper row sits directly under
        // Settings and OUTSIDE the layout-locked block — locking
        // hides only Add app / Add widget, and the menu is the only
        // way back into Settings when the rail is disabled.
        MenuRow(
            label = "Wallpaper",
            textColor = textColor,
            onClick = {
                onDismiss()
                onWallpaper()
            },
        ) {
            Spacer(modifier = Modifier.size(20.dp))
        }
        // P106 (F28): when the layout is locked the Add app / Add
        // widget rows hide — the lock row stays, so the menu is
        // still the way back out of a locked layout. The icon-less
        // rows carry a 20dp spacer as their leading mark, so every
        // label lines up with the Settings row's gear.
        if (!layoutLocked) {
            MenuRow(
                label = "Add app",
                textColor = textColor,
                onClick = {
                    onDismiss()
                    onAddApp()
                },
            ) {
                Spacer(modifier = Modifier.size(20.dp))
            }
            MenuRow(
                label = "Add widget",
                textColor = textColor,
                onClick = {
                    onDismiss()
                    onAddWidget()
                },
            ) {
                Spacer(modifier = Modifier.size(20.dp))
            }
        }
        MenuRow(
            label = if (layoutLocked) "Lock layout: on" else "Lock layout: off",
            textColor = textColor,
            onClick = onToggleLock,
        ) {
            Spacer(modifier = Modifier.size(20.dp))
        }
    }
}

/**
 * P107 (F38): the clock's long-press menu as a floating popup — the same
 * treatment F27 gave the home menu. Same rows as the old full-bleed card
 * (header + Replace with widget… / Restore clock); only the presentation
 * changes. Anchored to the clock's bounds (the clock's long-press carries
 * no press offset), openLeftward, never covering the rail.
 */
@Composable
fun ClockMenuPopup(
    anchor: IntRect?,
    hazeState: HazeState,
    isDark: Boolean,
    screenWidth: Dp,
    screenHeight: Dp,
    topInset: Dp,
    bottomInset: Dp,
    isReplacement: Boolean,
    onReplaceWithWidget: () -> Unit,
    onRestoreClock: () -> Unit,
    onDismiss: () -> Unit,
    onPlacedBounds: (IntRect) -> Unit = {},
) {
    val textColor = sheetTextColor(isDark)
    FloatingMenuShell(
        anchor = anchor,
        hazeState = hazeState,
        isDark = isDark,
        screenWidth = screenWidth,
        screenHeight = screenHeight,
        topInset = topInset,
        bottomInset = bottomInset,
        openLeftward = true,
        onDismiss = onDismiss,
        onPlacedBounds = onPlacedBounds,
    ) {
        Text(
            text = if (isReplacement) "Widget" else "Clock",
            color = textColor,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
        )
        MenuRow(
            label = if (isReplacement) "Restore clock" else "Replace with widget…",
            textColor = textColor,
            onClick = {
                onDismiss()
                if (isReplacement) onRestoreClock() else onReplaceWithWidget()
            },
        ) {
            Spacer(modifier = Modifier.size(20.dp))
        }
    }
}
