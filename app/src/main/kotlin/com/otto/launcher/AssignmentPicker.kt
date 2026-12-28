package com.otto.launcher

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState

/**
 * The assignment picker (P3, D11/D1/D13): a bottom sheet listing what a
 * dock or rail button can open — the Lock screen action, the App drawer
 * (centre slot only), then every launchable app, alphabetical (the list
 * arrives already sorted by the Rust core, plan §8). Picking writes the
 * choice to the Rust assignment store (AssignmentStore) and the button
 * opens it from then on. "Reset to default" clears the slot back to its
 * built-in default (Talk = dialer, centre = drawer, rail = the D3 five,
 * empty/softkeys = unset). No Settings-only path — long-press (or first
 * tap on an unset button) is the way in, per D11.
 *
 * [apps] is null while the drawer app list is still loading — the sheet
 * then shows a loading line instead of an empty list, so a slow load is
 * never mistaken for "no apps".
 *
 * P4.8 (D94): the sheet is a FrostedSheet now, not the plain black
 * ModalBottomSheet (Robert's audit shot 9: every assignment screen
 * was wrong). The nav bar stays hidden while it is open (D93):
 * the sheet is inline in the activity window, so no dialog window
 * can show it.
 */
@Composable
fun AssignmentPickerSheet(
    slotLabel: String,
    apps: List<DrawerApp>?,
    currentTarget: String?,
    showDrawerAction: Boolean,
    hazeState: HazeState,
    isDark: Boolean,
    screenHeight: Dp,
    onPick: (String) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
    // P5 (D56): change this slot's icon — for an assigned slot, and
    // P5.10 (item 8): for an unassigned TALK/CENTRE slot too (the
    // P5.9 code only offered it inside the currentTarget block, so
    // an unassigned slot could never get a custom icon).
    onChangeIcon: (() -> Unit)? = null,
    // P5.3 (item 12): apps already on the rail, in target form
    // ("app:package/class") — left out of the list, so the same app
    // can never be set on two rail slots. Rail slots only; the dock
    // keeps its current behaviour.
    excludeTargets: Set<String> = emptySet(),
) {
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
            Text(
                text = "Choose for $slotLabel",
                color = textColor,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                text = "Pick an app or action — it will be remembered.",
                fontSize = 13.sp,
                color = mutedColor,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
            if (currentTarget != null) {
                PickerRow(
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
            // P5 (D56): this slot's icon, set independently of the
            // drawer/home icon. P5.10 (item 8): offered whenever the
            // sheet offers it (onChangeIcon != null) — for an assigned
            // slot AND for an unassigned TALK/CENTRE slot, not only
            // inside the currentTarget block.
            if (onChangeIcon != null) {
                PickerRow(
                    label = "Change icon",
                    textColor = textColor,
                    onClick = onChangeIcon,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Image,
                        contentDescription = null,
                        tint = textColor,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            if (showDrawerAction) {
                PickerRow(
                    label = "App drawer",
                    textColor = textColor,
                    onClick = { onPick(AssignmentTargets.DRAWER) },
                ) {
                    Icon(
                        imageVector = Icons.Filled.Apps,
                        contentDescription = null,
                        tint = textColor,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            PickerRow(
                label = "Lock screen",
                textColor = textColor,
                onClick = { onPick(AssignmentTargets.LOCK) },
            ) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(24.dp),
                )
            }
            Text(
                text = "Apps",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = mutedColor,
                modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
            )
            if (apps == null) {
                Text(
                    text = "Loading apps…",
                    color = textColor,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = screenHeight * 0.6f),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    items(apps, key = { it.id }) { app ->
                        if (AssignmentTargets.app(app.id) in excludeTargets) return@items
                        PickerRow(
                            label = app.label,
                            textColor = textColor,
                            onClick = { onPick(AssignmentTargets.app(app.id)) },
                        ) {
                            PickerAppIcon(app)
                        }
                    }
                }
            }
        }
    }
}

/**
 * The rail add-apps picker (P3.2, D15/D36): a bottom sheet listing
 * every launchable app to append to the rail as a new tile. Picking
 * writes the choice to the first free rail slot (rail5..rail14) in the
 * Rust assignment store; the rail re-composes with the new tile at
 * once. Apps already on the rail are left out of the list, so the same
 * app can never appear twice. When the rail already holds 15 apps the
 * sheet says so and offers nothing to pick — the cap is enforced here,
 * not by silently dropping the pick.
 *
 * [apps] is null while the drawer app list is still loading — the sheet
 * then shows a loading line instead of an empty list, so a slow load is
 * never mistaken for "no apps".
 *
 * P4.8 (D94): FrostedSheet, like the assignment picker above.
 */
@Composable
fun RailAddPickerSheet(
    apps: List<DrawerApp>?,
    isFull: Boolean,
    alreadyOnRail: Set<String>,
    hazeState: HazeState,
    isDark: Boolean,
    screenHeight: Dp,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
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
            Text(
                text = "Add to rail",
                color = textColor,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (isFull) {
                // D36: the rail holds at most 15 apps — the picker
                // stops accepting more, in words, rather than
                // offering a pick it would have to drop.
                Text(
                    text = "Rail is full — 15 apps max",
                    color = textColor,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(top = 12.dp, bottom = 12.dp),
                )
            } else {
                Text(
                    text = "Pick an app to add to the rail.",
                    fontSize = 13.sp,
                    color = mutedColor,
                    modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                )
                if (apps == null) {
                    Text(
                        text = "Loading apps…",
                        color = textColor,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = screenHeight * 0.6f),
                        contentPadding = PaddingValues(bottom = 16.dp),
                    ) {
                        items(apps, key = { it.id }) { app ->
                            if (AssignmentTargets.app(app.id) in alreadyOnRail) return@items
                            PickerRow(
                                label = app.label,
                                textColor = textColor,
                                onClick = { onPick(AssignmentTargets.app(app.id)) },
                            ) {
                                PickerAppIcon(app)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * The default-app picker (P3.3, D20): a bottom sheet listing the apps
 * that can answer one tappable default — Clock, Calendar or Phone —
 * when no remembered choice and no system default exists. Picking
 * stores the choice in the kind's slot in the Rust assignment store
 * (the same store as the P3 dock/rail picks) and launches it, so the
 * next tap opens it straight away. No Lock/Drawer rows and no reset
 * here — this sheet only ever picks an app, and the defaults are
 * re-set from Settings in P4.1.
 *
 * P4.8 (D94): FrostedSheet, like the assignment picker above.
 */
@Composable
fun DefaultAppPickerSheet(
    kind: DefaultAppKind,
    apps: List<DrawerApp>,
    hazeState: HazeState,
    isDark: Boolean,
    screenHeight: Dp,
    onPick: (DrawerApp) -> Unit,
    onDismiss: () -> Unit,
) {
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
            Text(
                text = kind.sheetTitle,
                color = textColor,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                text = "Pick an app — it will be remembered.",
                fontSize = 13.sp,
                color = mutedColor,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
            if (apps.isEmpty()) {
                Text(
                    text = "No app found.",
                    color = textColor,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = screenHeight * 0.6f),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    items(apps, key = { it.id }) { app ->
                        PickerRow(
                            label = app.label,
                            textColor = textColor,
                            onClick = { onPick(app) },
                        ) {
                            PickerAppIcon(app)
                        }
                    }
                }
            }
        }
    }
}

/** The 32dp leading app icon in a picker row (shared by the sheets). */
@Composable
private fun PickerAppIcon(app: DrawerApp) {
    if (app.icon != null) {
        Image(
            bitmap = app.icon,
            contentDescription = null,
            modifier = Modifier.size(32.dp),
        )
    } else {
        // No icon decoded — a plain initial tile. (The drawer never
        // shows letter tiles; this is a picker list row, not a home
        // icon, and only for apps whose icon failed to load.)
        androidx.compose.foundation.layout.Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(Color(0xFF5B7A99)),
        ) {
            Text(
                text = app.label.firstOrNull()?.toString() ?: "?",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
        }
    }
}

/** One tappable row in the picker: a 32dp leading mark + label. */
@Composable
private fun PickerRow(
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
        Text(text = label, color = textColor, fontSize = 16.sp)
    }
}
