@file:OptIn(ExperimentalHazeApi::class, ExperimentalFoundationApi::class)

package com.otto.launcher

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeState
import kotlin.math.roundToInt

/**
 * Dock (D1/D6/D13/D18, PLAN.md §5): bottom, flush, SEVEN buttons in
 * hardware order — Talk semicircle far left (phone glyph only, 20dp,
 * centred in the half-disc), two pill softkeys left of centre, centre
 * app-drawer button (80dp true circle, thin ring, classic 3×3 grid icon
 * 32dp, NO text, never "OK"), two pill softkeys right of centre,
 * empty-button semicircle far right (empty: dashed 20dp ring, no glyph,
 * no text).
 *
 * Semicircles 32×64dp: curve outward, flat side inward, flat-side corners
 * rounded 8dp. Each sits 10dp in from its screen edge, fully visible.
 * Softkey pills 44×18dp, stacked two-per-side with a 14dp gap, vertically
 * centred on the centre button.
 *
 * RESPONSIVE LAYOUT: computed from the real screen width with
 * BoxWithConstraints + space-between. Mockup sizes are fractions of the
 * mockup's 340px screen (Mockup.kt): semicircles 32×64, pills 44×18,
 * centre 80, 10dp side padding, 26dp bottom padding; the free space
 * spreads as 4 even gaps. P1 copied the mockup px as fixed dp, so on a
 * real phone (Pixel 10a: 411dp wide) every button rendered ~17% small
 * with gaps ~48% wide (P1 device checklist, 2026-12-01). P1.1 scales
 * every size by the real screen width, so the dock keeps the mockup's
 * proportions on any phone. The mockup's 340px/22px numbers are
 * proportions, NOT device numbers — never hardcoded here.
 *
 * Every button visibly dips when pressed (scale .92, .9 for pills) via
 * press state + animateFloatAsState. P2.5: the drop shadow is GONE — it
 * was the inset-shape cause (see FrostButton below); depth now comes from
 * the ring + border + the dip itself, not a shadow. No haptics yet —
 * those are P4 (HAPTICS.md).
 *
 * BEHAVIOUR in P3 (D11/D1/D13): Talk REALLY works — opens the Phone
 * app through the P3.3 default flow (D20: remembered choice, only
 * candidate, system default, or the picker — the dialer when it is the
 * only candidate, the P1 behaviour) — until it is reassigned, when it
 * opens what was picked instead. CENTRE opens the app drawer
 * (onDrawerToggle), likewise until reassigned (its picker offers the App
 * drawer as an explicit choice, so the drawer is never stranded). The
 * empty button and all four softkeys open the picker on first tap; once
 * set they open what was picked. Long-press ANY dock button opens the
 * picker for that button (D11). A set button shows what was picked: the
 * assigned app's icon (or the lock glyph for the Lock screen action).
 * No "Menu" label anywhere. No green anywhere.
 *
 * P3.1 (D6/D34/D35): the buttons render per DockDisplayMode — ICON as
 * above, LABEL (the assigned app's label inside the button; on the
 * semicircles a label longer than 6 characters falls back to its
 * initial), NO_ICON (just the frosted shape). The centre alone can be
 * set to no icon (D35). The mode is chosen globally in Settings (P4.1);
 * P3.1 builds the modes with ICON as the default. The softkey-pill
 * icon is scaled to the pill (12px + circle clip — P3.2; the P3 icon
 * at 14px read as a white chip pasted on top of the pill, P3.1's 10px
 * read too small on device) — the P3 icon at 14px read as a white chip
 * pasted on top of the pill (P3 device checklist).
 */
@Composable
fun Dock(
    hazeState: HazeState,
    onDrawerToggle: () -> Unit,
    isDark: Boolean,
    assignments: Map<String, String> = emptyMap(),
    appById: Map<String, DrawerApp> = emptyMap(),
    onRequestPick: (slot: String, label: String) -> Unit = { _, _ -> },
    onLaunchTarget: (String) -> Unit = {},
    // P101 (D157): long-press opens the shared floating popup for
    // the button (shortcuts / change app-action / change icon /
    // quick-pick) instead of the picker directly. The anchor is
    // the button's root-space bounds (null when not laid out yet,
    // and the popup centres then). The first TAP on an unassigned
    // button still opens the picker (D11) — only the long-press
    // changes.
    onDockLongPress: (slot: String, label: String, anchor: IntRect?) -> Unit = { _, _, _ -> },
    // P3.1 (D6/D34/D35): the dock display mode, global for the whole
    // dock — ICON by default. The mode is chosen in Settings (P4.1);
    // until then there is no UI to change it, so LABEL and NO_ICON are
    // built but unselectable (device-tested in P4.1's checklist).
    // centreNoIcon is D35: the centre button alone shows no icon,
    // independently of the others — also a Settings choice in P4.1.
    displayMode: DockDisplayMode = DockDisplayMode.ICON,
    centreNoIcon: Boolean = false,
    // P3.3 (D20): Talk opens the Phone app through the same default
    // flow as the clock and the date — remembered choice, only
    // candidate, system default, or the picker — when Talk has no
    // assignment. A set Talk still opens its assignment, as before.
    onOpenPhoneDefault: () -> Unit = {},
    // P4 (D31): the DOCK-surface icons for the assigned apps (resolved
    // by HomeScreen through the shared resolver — per-app override >
    // per-surface pack > default pack > system icon), keyed by slot.
    // Until a slot's resolution lands it falls back to the drawer's
    // icon, so a button is never blank.
    dockIcons: Map<String, ImageBitmap?> = emptyMap(),
    // P5.19 (D44): notification badges — counts per package + the
    // Settings toggle; a dock button's count comes from its app
    // target (Talk's default-Phone flow has no target, so an
    // unassigned Talk shows no badge).
    badgeCounts: Map<String, Int> = emptyMap(),
    badgesOn: Boolean = true,
    modifier: Modifier = Modifier,
) {
    // P2.4: the frost kit follows the SYSTEM THEME, not the wallpaper —
    // in dark mode on a light wallpaper the buttons are dark frosted
    // glass (with the more see-through P2.4 dark fills, so they read as
    // glass, not slabs), in light mode they are light. The P2.3
    // wallpaper-driven selection is removed: it read a remembered state
    // defaulting to dark, so the buttons stayed dark in every mode and
    // the app looked stuck in dark mode. The whole kit (fill, border,
    // ring, glyph, empty ring) follows the fill — a light fill with a
    // light glyph would be unreadable. Same blur, same border language,
    // same values: only which kit is selected changes. Capture the
    // colours OUTSIDE any Haze block (draw-time lambda).
    // P5.25 (D98): the fill comes from the resolved kit
    // (seed-tinted in Material You, today's constants in
    // Neutral); the border, rings, glyph and empty ring stay the
    // neutral kit constants, in every family. Capture the
    // colours OUTSIDE any Haze block (draw-time lambda).
    val kit = LocalOttoKit.current
    val fill = kit.fill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val ring = if (isDark) Frost.DarkRing else Frost.LightRing
    val ringStrong = if (isDark) Frost.DarkRingStrong else Frost.LightRingStrong
    val glyph = if (isDark) Frost.DarkGlyph else Frost.LightGlyph
    val emptyRing = if (isDark) Frost.DarkEmptyRing else Frost.LightEmptyRing

    // P101 (D157): each button's root-space bounds, keyed by slot —
    // the shared floating menu anchors to the long-pressed button.
    // A plain map, not state (Drawer.kt's cellBounds pattern): it
    // is written during layout and read only in the long-press
    // handlers, so it never triggers a recomposition.
    val dockAnchors = remember { mutableMapOf<String, IntRect>() }
    fun dockAnchorModifier(slot: String): Modifier = Modifier.onGloballyPositioned { coords ->
        val rect = coords.boundsInRoot()
        dockAnchors[slot] = IntRect(
            rect.left.roundToInt(), rect.top.roundToInt(),
            rect.right.roundToInt(), rect.bottom.roundToInt(),
        )
    }

    BoxWithConstraints(
        modifier = modifier.fillMaxWidth(),
    ) {
        // P1.1 fix 4: every mockup size scaled by the real screen width.
        val s = mockScale(maxWidth)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = s.mock(10),
                    end = s.mock(10),
                    bottom = s.mock(26),
                ),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Talk — semicircle, curve outward (left), flat side inward.
            // P3: opens the dialer until reassigned; a set Talk shows the
            // assigned app's icon (or the lock glyph) instead of the
            // phone glyph. Long-press opens the picker for Talk.
            val talkTarget = assignments[AssignmentSlots.TALK]
            val talkIcon = assignedAppIcon(appById, talkTarget, dockIcons, AssignmentSlots.TALK)
            // P5.19 (D44): the badge sits on the button's top-end
            // corner, in Otto's frosted language — never red.
            // P5.24: anchored to the ICON, not the button corner —
            // its left edge 2dp right of the icon's right edge,
            // vertically centred on the icon, lifted 2dp.
            Box(modifier = dockAnchorModifier(AssignmentSlots.TALK)) {
                FrostButton(
                    hazeState = hazeState,
                    fill = fill,
                    border = border,
                    ring = ring,
                    shape = RoundedCornerShape(
                        topStart = s.mock(32),
                        bottomStart = s.mock(32),
                        topEnd = s.mock(8),
                        bottomEnd = s.mock(8),
                    ),
                    modifier = Modifier.size(width = s.mock(32), height = s.mock(64)),
                    pressedScale = 0.92f,
                    pressTint = kit.accentPrimaryContainer,
                    contentDescription = "Talk — Phone",
                    onClick = {
                        if (talkTarget != null) {
                            onLaunchTarget(talkTarget)
                            return@FrostButton
                        }
                        // P3.3 (D20): Talk with no assignment opens the
                        // Phone app through the default flow — the dialer
                        // when it is the only candidate (the P1 behaviour),
                        // a remembered or system default when there is one,
                        // the picker when there is not. The old inline
                        // ACTION_DIAL resolve lived here; it now lives in
                        // DefaultApps.resolveDefaultOpen, shared with the
                        // clock and the date.
                        onOpenPhoneDefault()
                    },
                    onLongClick = { onDockLongPress(AssignmentSlots.TALK, "Talk", dockAnchors[AssignmentSlots.TALK]) },
                    // P4.1 (HAPTICS.md §3): Talk is the deepest in the dock —
                    // heavy click 0.70, release 0.50.
                    pressEffect = HapticEffect.TALK_PRESS,
                    releaseEffect = HapticEffect.TALK_RELEASE,
                ) {
                    // P3.1 (D6/D34): ICON shows the glyph or the assigned
                    // app's icon as before; LABEL shows the assigned app's
                    // label inside the half-disc ("Phone" while Talk is
                    // unset), falling back to its initial past 6 characters;
                    // NO_ICON shows just the frosted shape.
                    when (displayMode) {
                        DockDisplayMode.NO_ICON -> { /* bare frosted shape */ }
                        DockDisplayMode.LABEL -> {
                            val label = dockLabelForTarget(talkTarget, appById, "Phone")
                            if (label != null) {
                                DockLabel(
                                    text = semicircleLabel(label),
                                    glyph = glyph,
                                    scale = s,
                                    fontPx = 9,
                                )
                            }
                        }
                        DockDisplayMode.ICON -> when {
                            talkIcon != null -> Image(
                                bitmap = talkIcon,
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.size(s.mock(20)),
                            )
                            talkTarget == AssignmentTargets.LOCK -> Icon(
                                imageVector = Icons.Filled.Lock,
                                contentDescription = null,
                                tint = glyph,
                                modifier = Modifier.size(s.mock(20)),
                            )
                            else -> Icon(
                                imageVector = Icons.Filled.Call,
                                contentDescription = null,
                                tint = glyph,
                                modifier = Modifier.size(s.mock(20)),
                            )
                        }
                    }
            }
            if (badgesOn) {
                BadgeNumber(
                    count = talkTarget?.let { AssignmentTargets.appId(it) }?.let { badgeCountFor(badgeCounts, it) } ?: 0,
                    isDark = isDark,
                    // P5.27 (D149, the fix): the 8dp overlap put
                    // the WHOLE number on the icon — in dark mode
                    // a near-white number on a white icon is
                    // invisible, so Robert read it as "behind the
                    // icons". The overlap is 2dp now: the number
                    // sits on clear frost beside the icon, with
                    // only a 2dp tuck inside the icon's edge.
                    // P5.29 (D154): the number goes BELOW the icon
                    // instead of to the outer side. The half-disc is
                    // only 32dp wide, so there is no horizontal room
                    // to the side — the P5.28 2dp gap still overlapped
                    // the icon (Robert's P5.28 re-test). It is 64dp
                    // tall, so there is vertical room below the icon:
                    // BottomCenter, lifted 2dp, leaves ~6dp of clear
                    // frost between the icon and the number.
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .offset(y = -2.dp),
                )
            }
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(s.mock(14)),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Softkey(hazeState, fill, border, ring, AssignmentSlots.soft(1), "Softkey 1", assignments, appById, glyph, s, displayMode, onRequestPick, onLaunchTarget, onDockLongPress = onDockLongPress, dockIcons, isDark = isDark, badgeCounts = badgeCounts, badgesOn = badgesOn, badgeLeft = true)
                Softkey(hazeState, fill, border, ring, AssignmentSlots.soft(2), "Softkey 2", assignments, appById, glyph, s, displayMode, onRequestPick, onLaunchTarget, onDockLongPress = onDockLongPress, dockIcons, isDark = isDark, badgeCounts = badgeCounts, badgesOn = badgesOn, badgeLeft = true)
            }

            // Centre — app drawer button: a true circle, larger, with a
            // ring. Grid icon only, no text, never "OK". P2: opens the
            // drawer (onDrawerToggle) — and closes it again when open.
            // P3: reassignable like every dock button (long-press opens
            // the picker, which offers the App drawer as an explicit
            // choice so the drawer is never stranded); a reassigned
            // centre shows the assigned app's icon instead of the grid.
            val centreTarget = assignments[AssignmentSlots.CENTRE]
            val centreIcon = assignedAppIcon(appById, centreTarget, dockIcons, AssignmentSlots.CENTRE)
            // P5.19 (D44): the badge sits on the button's top-end
            // corner, in Otto's frosted language — never red.
            // P5.24: anchored to the ICON (see Talk above) — left
            // edge 2dp right of the icon's right edge, centred on
            // the icon, lifted 2dp.
            Box(modifier = dockAnchorModifier(AssignmentSlots.CENTRE)) {
                FrostButton(
                    hazeState = hazeState,
                    fill = fill,
                    border = border,
                    ring = ringStrong,
                    ringWidth = 3.dp,
                    shape = CircleShape,
                    modifier = Modifier.size(s.mock(80)),
                    pressedScale = 0.92f,
                    pressTint = kit.accentPrimaryContainer,
                    contentDescription = "App drawer",
                    onClick = {
                        if (centreTarget != null && centreTarget != AssignmentTargets.DRAWER) {
                            onLaunchTarget(centreTarget)
                        } else {
                            onDrawerToggle()
                        }
                    },
                    onLongClick = { onDockLongPress(AssignmentSlots.CENTRE, "App drawer", dockAnchors[AssignmentSlots.CENTRE]) },
                    // P4.1 (HAPTICS.md §3): Centre is the crisp click 0.66,
                    // release maxOf(0.66×0.50, 0.15) = 0.33 — distinct from
                    // Talk, sharper, slightly lighter.
                    pressEffect = HapticEffect.CENTRE_PRESS,
                    releaseEffect = HapticEffect.CENTRE_RELEASE,
                ) {
                    // P3.1 (D6/D34/D35): centreNoIcon (D35) clears the centre
                    // in EVERY mode — the bare frosted circle, independently
                    // of what the other buttons show (the mockup does the
                    // same: centre-icon off empties the centre in labels
                    // mode too). Otherwise LABEL shows the assigned app's
                    // label ("Apps" while unset) inside the circle; NO_ICON
                    // shows just the frosted shape; ICON keeps the grid
                    // glyph (or the assigned app's icon / lock glyph).
                    when {
                        centreNoIcon -> { /* bare frosted circle (D35) */ }
                        displayMode == DockDisplayMode.NO_ICON -> { /* bare frosted shape */ }
                        displayMode == DockDisplayMode.LABEL -> {
                            val label = dockLabelForTarget(centreTarget, appById, "Apps")
                            if (label != null) {
                                DockLabel(
                                    text = label,
                                    glyph = glyph,
                                    scale = s,
                                    fontPx = 11,
                                )
                            }
                        }
                        centreIcon != null -> Image(
                            bitmap = centreIcon,
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(s.mock(32)),
                        )
                        centreTarget == AssignmentTargets.LOCK -> Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = null,
                            tint = glyph,
                            modifier = Modifier.size(s.mock(32)),
                        )
                        else -> GridIcon(glyph = glyph, canvasSize = s.mock(32))
                    }
            }
            if (badgesOn) {
                BadgeNumber(
                    count = centreTarget?.let { AssignmentTargets.appId(it) }?.let { badgeCountFor(badgeCounts, it) } ?: 0,
                    isDark = isDark,
                    // P5.27 (D149): the centre keeps the right
                    // side — 2dp overlap now (was 8dp, which put
                    // the whole number on the icon; see Talk).
                    // P5.28 (D149): 2dp tuck -> 2dp gap (see Talk).
                    modifier = Modifier.align(Alignment.CenterStart)
                        .offset(x = s.mock(80) / 2 + s.mock(32) / 2 + 2.dp, y = -2.dp),
                )
            }
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(s.mock(14)),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Softkey(hazeState, fill, border, ring, AssignmentSlots.soft(3), "Softkey 3", assignments, appById, glyph, s, displayMode, onRequestPick, onLaunchTarget, onDockLongPress = onDockLongPress, dockIcons, isDark = isDark, badgeCounts = badgeCounts, badgesOn = badgesOn)
                Softkey(hazeState, fill, border, ring, AssignmentSlots.soft(4), "Softkey 4", assignments, appById, glyph, s, displayMode, onRequestPick, onLaunchTarget, onDockLongPress = onDockLongPress, dockIcons, isDark = isDark, badgeCounts = badgeCounts, badgesOn = badgesOn)
            }

            // Empty button — semicircle, curve outward (right), flat side
            // inward. Empty until set (P3 picker): dashed ring, no glyph.
            // P3: first tap opens the picker; once set it opens what was
            // picked and shows its icon (or the lock glyph). Long-press
            // opens the picker for the empty button.
            val emptyTarget = assignments[AssignmentSlots.EMPTY]
            val emptyIcon = assignedAppIcon(appById, emptyTarget, dockIcons, AssignmentSlots.EMPTY)
            // P5.19 (D44): the badge sits on the button's top-end
            // corner, in Otto's frosted language — never red.
            // P5.24: anchored to the ICON (see Talk above) — left
            // edge 2dp right of the icon's right edge, centred on
            // the icon, lifted 2dp.
            Box(modifier = dockAnchorModifier(AssignmentSlots.EMPTY)) {
                FrostButton(
                    hazeState = hazeState,
                    fill = fill,
                    border = border,
                    ring = ring,
                    shape = RoundedCornerShape(
                        topStart = s.mock(8),
                        bottomStart = s.mock(8),
                        topEnd = s.mock(32),
                        bottomEnd = s.mock(32),
                    ),
                    modifier = Modifier.size(width = s.mock(32), height = s.mock(64)),
                    pressedScale = 0.92f,
                    pressTint = kit.accentPrimaryContainer,
                    contentDescription = if (emptyTarget == null) "Empty — not set yet" else "Empty button",
                    onClick = {
                        if (emptyTarget != null) onLaunchTarget(emptyTarget)
                        else onRequestPick(AssignmentSlots.EMPTY, "Empty button")
                    },
                    onLongClick = { onDockLongPress(AssignmentSlots.EMPTY, "Empty button", dockAnchors[AssignmentSlots.EMPTY]) },
                    // P4.1 (HAPTICS.md §3): the Empty button's feel tells
                    // whether it is live — light tick 0.60 while unset, firm
                    // click 0.64 once set; release maxOf(press×0.50, 0.15).
                    pressEffect = if (emptyTarget != null) HapticEffect.EMPTY_PRESS_SET
                        else HapticEffect.EMPTY_PRESS_UNSET,
                    releaseEffect = if (emptyTarget != null) HapticEffect.EMPTY_RELEASE_SET
                        else HapticEffect.EMPTY_RELEASE_UNSET,
                ) {
                    // P3.1 (D6/D34): ICON shows the assigned app's icon (or
                    // the lock glyph) as before, and the dashed ring while
                    // unset; LABEL shows the assigned app's label inside the
                    // half-disc, initial past 6 characters — while unset it
                    // keeps the dashed ring, like the mockup; NO_ICON shows
                    // just the frosted shape, ring included.
                    when (displayMode) {
                        DockDisplayMode.NO_ICON -> { /* bare frosted shape */ }
                        DockDisplayMode.LABEL -> {
                            val label = dockLabelForTarget(emptyTarget, appById, null)
                            if (label != null) {
                                DockLabel(
                                    text = semicircleLabel(label),
                                    glyph = glyph,
                                    scale = s,
                                    fontPx = 9,
                                )
                            } else {
                                EmptyRing(color = emptyRing, canvasSize = s.mock(20))
                            }
                        }
                        DockDisplayMode.ICON -> when {
                            emptyIcon != null -> Image(
                                bitmap = emptyIcon,
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.size(s.mock(20)),
                            )
                            emptyTarget == AssignmentTargets.LOCK -> Icon(
                                imageVector = Icons.Filled.Lock,
                                contentDescription = null,
                                tint = glyph,
                                modifier = Modifier.size(s.mock(20)),
                            )
                            else -> EmptyRing(color = emptyRing, canvasSize = s.mock(20))
                        }
                    }
            }
            if (badgesOn) {
                BadgeNumber(
                    count = emptyTarget?.let { AssignmentTargets.appId(it) }?.let { badgeCountFor(badgeCounts, it) } ?: 0,
                    isDark = isDark,
                    // P5.29 (D154): the number goes BELOW the icon
                    // instead of to the outer side (see Talk — the
                    // half-disc is 32dp wide, 64dp tall, so there is
                    // room below the icon and none to the side).
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .offset(y = -2.dp),
                )
            }
            }
        }
    }
}

/** The assigned app's icon for a slot's [target] — or the slot's
 * resolved override icon (P5.10: an unassigned slot can still hold a
 * custom icon) — or null when the slot is unassigned with no override
 * or holds an action (lock/drawer have no app icon).
 *
 * P4 (D31): when [dockIcons] holds a resolved DOCK-surface icon for
 * [slot], that icon wins — per-app override > per-surface pack >
 * default pack > system icon, applied by HomeScreen through the shared
 * resolver. Until the resolution lands (or when it returns null — no
 * system icon at all) the drawer's icon stands in, so the button is
 * never blank. */
private fun assignedAppIcon(
    appById: Map<String, DrawerApp>,
    target: String?,
    dockIcons: Map<String, ImageBitmap?> = emptyMap(),
    slot: String? = null,
): ImageBitmap? {
    // P5.10 (item 8): the slot's resolved override icon wins FIRST —
    // the P5.9 code returned null here for an unassigned slot before
    // ever consulting dockIcons[slot], so a custom icon set on an
    // unassigned TALK/CENTRE slot never showed. HomeScreen resolves
    // the override for unassigned slots via resolveSlotOverride.
    if (slot != null) dockIcons[slot]?.let { return it }
    if (target == null || !AssignmentTargets.isApp(target)) return null
    val id = AssignmentTargets.appId(target) ?: return null
    // The app may have been uninstalled since it was picked — then there
    // is no icon, and the button falls back to its default glyph.
    return appById[id]?.icon
}

/**
 * A pill softkey (D13): 44×18dp in mockup px, scaled (P1.1 fix 4).
 * P3: first tap opens the picker for the pill; once set it opens what
 * was picked (showing the assigned app's icon, or the lock glyph);
 * long-press always opens the picker. P5.20 (D134): an unassigned pill
 * shows a faint '+' instead of bare frosted glass — a bare pill reads
 * as an unfinished dock to a first-time user, and the '+' is the cue
 * that the slot takes an app.
 *
 * P3.1 (D6/D34): the content follows the display mode — ICON as above,
 * LABEL shows the assigned app's label inside the pill (initial past 6
 * characters, like the semicircles), NO_ICON shows just the frosted
 * shape.
 *
 * P3.1 pill-icon fix (P3 device checklist, item 1 — Robert, 2026-12-01):
 * the assigned icon was drawn at 14px mockup in the 18px pill (78% of
 * the pill's height), so the app icon's own opaque square background
 * read as an oversized white chip pasted ON TOP of the pill instead of
 * part of it. P3.1 took it to 10px mockup (~55% of the pill's height —
 * the Talk glyph is 31% of its button, the centre grid 40%) and
 * clipped it to a circle, so the square icon background cannot read
 * as a chip — but on device the 10px icon read too small (P3.1 device
 * checklist, item 1: "they're too small now"). P3.2 moves it to the
 * middle, 12px mockup (~67% of the pill's height). The lock glyph
 * follows the same size for parity. The exact size is a judgment call,
 * for Robert's device verdict.
 */
@Composable
private fun Softkey(
    hazeState: HazeState,
    fill: Color,
    border: Color,
    ring: Color,
    slot: String,
    label: String,
    assignments: Map<String, String>,
    appById: Map<String, DrawerApp>,
    glyph: Color,
    scale: Float,
    displayMode: DockDisplayMode,
    onRequestPick: (slot: String, label: String) -> Unit,
    onLaunchTarget: (String) -> Unit,
    // P101 (D157): long-press opens the shared floating popup for
    // the pill, anchored to its own bounds (captured below).
    onDockLongPress: (slot: String, label: String, anchor: IntRect?) -> Unit = { _, _, _ -> },
    // P4 (D31): the DOCK-surface icons for the assigned apps — see
    // Dock's dockIcons param. A pill shows its DOCK-surface icon when
    // the map holds one, else the drawer's icon.
    dockIcons: Map<String, ImageBitmap?> = emptyMap(),
    // P5.19 (D44): notification badges on the pill.
    isDark: Boolean = false,
    badgeCounts: Map<String, Int> = emptyMap(),
    badgesOn: Boolean = true,
    // P5.26 (D149): which side the badge sits on — true for
    // soft1/soft2 (left of centre), false for soft3/soft4.
    badgeLeft: Boolean = false,
) {
    val target = assignments[slot]
    val icon = assignedAppIcon(appById, target, dockIcons, slot)
    // P5.19 (D44): the badge sits on the pill's top-end corner, in
    // Otto's frosted language — never red.
    // P5.27 (D149): anchored to the ICON on its outer side —
    // 2dp overlap now, lifted 2dp (was 8dp, which put the whole
    // number on the icon; see the Talk comment).
    // P101 (D157): the pill's root-space bounds for the shared
    // floating menu's anchor — captured on layout, read on
    // long-press.
    var pillBounds by remember { mutableStateOf<IntRect?>(null) }
    Box(modifier = Modifier.onGloballyPositioned { coords ->
        val rect = coords.boundsInRoot()
        pillBounds = IntRect(
            rect.left.roundToInt(), rect.top.roundToInt(),
            rect.right.roundToInt(), rect.bottom.roundToInt(),
        )
    }) {
        FrostButton(
            hazeState = hazeState,
            fill = fill,
            border = border,
            ring = ring,
            shape = RoundedCornerShape(50),
            modifier = Modifier.size(width = scale.mock(44), height = scale.mock(18)),
            pressedScale = 0.9f,
            pressTint = LocalOttoKit.current.accentPrimaryContainer,
            contentDescription = if (target == null) "$label — not set yet" else label,
            onClick = {
                if (target != null) onLaunchTarget(target)
                else onRequestPick(slot, label)
            },
            onLongClick = { onDockLongPress(slot, label, pillBounds) },
            // P4.1 (HAPTICS.md §3): small buttons, light and quick — light
            // tick 0.62, release 0.50.
            pressEffect = HapticEffect.SOFTKEY_PRESS,
            releaseEffect = HapticEffect.SOFTKEY_RELEASE,
        ) {
            // P5.20 (D134): an empty pill shows a faint '+' — a bare
            // frosted pill reads as an unfinished dock to a first-time
            // user, and the '+' is the cue that the slot takes an app
            // (tap opens the picker; onboarding step 0 teaches it).
            // A slot holding only a custom icon (P5.10) is not empty
            // — it shows its icon. The far-right dashed circle (the
            // Empty button) is NOT a pill and keeps its dashed ring —
            // untouched.
            if (target == null && icon == null) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = null,
                    tint = glyph.copy(alpha = 0.45f),
                    modifier = Modifier.size(scale.mock(12)),
                )
            } else when (displayMode) {
                DockDisplayMode.NO_ICON -> { /* bare frosted shape */ }
                DockDisplayMode.LABEL -> {
                    val pillLabel = dockLabelForTarget(target, appById, null)
                    if (pillLabel != null) {
                        DockLabel(
                            text = semicircleLabel(pillLabel),
                            glyph = glyph,
                            scale = scale,
                            fontPx = 8,
                        )
                    }
                    // Unassigned: no label — bare frosted glass.
                }
                DockDisplayMode.ICON -> when {
                    icon != null -> Image(
                        bitmap = icon,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(scale.mock(12)).clip(CircleShape),
                    )
                    target == AssignmentTargets.LOCK -> Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        tint = glyph,
                        modifier = Modifier.size(scale.mock(12)),
                    )
                    // Unassigned: no glyph, no text — bare frosted glass.
                }
            }
        }
        if (badgesOn) {
            BadgeNumber(
                count = target?.let { AssignmentTargets.appId(it) }?.let { badgeCountFor(badgeCounts, it) } ?: 0,
                isDark = isDark,
                // P5.28 (D149): 2dp tuck -> 2dp gap on the
                // softkeys too (see Talk) — clear frost between
                // the number and the icon.
                modifier = if (badgeLeft) {
                    Modifier.align(Alignment.CenterEnd)
                        .offset(x = -(scale.mock(44) / 2 + scale.mock(12) / 2 + 2.dp), y = -2.dp)
                } else {
                    Modifier.align(Alignment.CenterStart)
                        .offset(x = scale.mock(44) / 2 + scale.mock(12) / 2 + 2.dp, y = -2.dp)
                },
            )
        }
    }
}

/**
 * Press-dip state: scale only, while pressed. No haptics (P4).
 *
 * P2.5: the shadow (and its press-elevation animation) is GONE. The
 * .shadow() on FrostButton was the inset-shape root cause (P2.4 device
 * verdict, item 3): the shadow is drawn UNDER the translucent frost, so
 * on a light wallpaper it darkened the backdrop — edge-weighted by
 * elevation, strong at the top/sides and absent in the lower-middle of
 * the big buttons — and the frost read as a dark crescent with a
 * brighter inset shape in the middle. The band height scaled with the
 * elevation (clock 4dp → ~26px top band, Talk 6dp → ~33px, centre 8dp
 * → ~51px, measured on the plain-white-wallpaper shots), the pills
 * (3dp) were small enough to be uniformly covered and showed no inset,
 * and the rail tiles (2dp) showed none either. Haze is exonerated: its
 * output is uniform on a uniform backdrop (backgroundColor + tint +
 * blur of white is white), so it cannot draw an inset shape; the button
 * contents draw no inner shape either (GridIcon is only the 9 dots,
 * Talk only the call icon, the empty button only the ring). Removing the
 * shadow removes the only dark shape under the frost, so the inset is
 * gone on every wallpaper in both modes. Depth now comes from the ring
 * + border + the scale dip, not a shadow — do NOT re-add a shadow under
 * a translucent frost. The "pressElevation" animation label is gone
 * with it (gate 14 asserts its absence from the dex).
 */
private class PressDip(
    val source: MutableInteractionSource,
    val scale: Float,
    // P5.25 (D98, accent spot): whether the finger is down now —
    // FrostButton tints the pressed button with the Material You
    // primaryContainer while pressed (null in Neutral: no tint).
    val pressed: Boolean,
)

@Composable
private fun rememberPressDip(pressedScale: Float): PressDip {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = tween(durationMillis = 120),
        label = "pressScale",
    )
    return PressDip(source, scale, pressed)
}

/**
 * One frosted dock button: press dip (scale), Haze blur + tint, thin
 * neutral ring outside the thin muted border, glyph content centred.
 * Modifier order matters: graphicsLayer scales the button, clip keeps
 * the blur inside the shape, borders draw on top.
 *
 * P2.5: NO .shadow() here — see PressDip above. The shadow darkened the
 * backdrop under the translucent frost and drew the inset shape on a
 * light wallpaper (P2.4 device verdict, item 3). "Stronger blur" and
 * "more opaque fills" are NOT the fix (both were premised on the
 * disproven wallpaper-bleed theory); removing the shadow is.
 *
 * P3: long-press reassigns the button (D11) — combinedClickable, not
 * clickable, so the same press-dip interaction source still drives the
 * dip on tap AND on long-press. A null onLongClick behaves exactly like
 * the old clickable.
 *
 * P4.1 (D17/D37/D38, HAPTICS.md): the button's feel. The press and
 * release effects are driven from the SAME interaction source as the
 * dip — PressInteraction.Press on down, PressInteraction.Release on a
 * full release, PressInteraction.Cancel when the gesture is cancelled
 * (the finger slides off). That is the precise mechanism: the release
 * tick fires only on a full release, never while sliding between
 * buttons (Poing alpha.27) — a press-state boolean cannot tell the
 * two apart, the interaction source can. No second gesture detector
 * is added, so the click/long-press behaviour is untouched. The
 * long-press double tick fires from the onLongClick wrapper, and a
 * press that ends in a long-press gets NO release tick (HAPTICS.md
 * §3). The toggle + system setting are checked inside Haptics.play,
 * so the button never vibrates directly.
 */
@Composable
private fun FrostButton(
    hazeState: HazeState,
    fill: Color,
    border: Color,
    ring: Color,
    shape: Shape,
    modifier: Modifier,
    pressedScale: Float,
    contentDescription: String,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    ringWidth: Dp = 2.dp,
    // P5.25 (D98, accent spot): the Material You primaryContainer
    // tint while pressed, or null (Neutral) for no tint. A fill
    // tint, not a border — low alpha, over the frost + dip.
    pressTint: Color? = null,
    // P4.1 (HAPTICS.md §3): this button's press and release effects,
    // or null for a button with no feel. The caller picks them from
    // the map — Talk/Centre/Empty/Softkey each have their own.
    pressEffect: HapticEffect? = null,
    releaseEffect: HapticEffect? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val press = rememberPressDip(pressedScale)
    // P4.1: whether the current press ended in a long-press — a
    // long-press gets the double tick and no release tick.
    var longPressed by remember { mutableStateOf(false) }
    val latestPress by rememberUpdatedState(pressEffect)
    val latestRelease by rememberUpdatedState(releaseEffect)
    LaunchedEffect(press.source) {
        press.source.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> {
                    longPressed = false
                    latestPress?.let { Haptics.play(it) }
                }
                is PressInteraction.Release -> {
                    if (!longPressed) latestRelease?.let { Haptics.play(it) }
                }
                is PressInteraction.Cancel -> {
                    // Cancelled (finger slid off) — no release tick.
                }
            }
        }
    }
    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = press.scale
                scaleY = press.scale
            }
            .clip(shape)
            .frost(hazeState, fill)
            // P5.25 (D98, accent spot): the pressed tint draws over
            // the frost (under the borders), only while pressed and
            // only in Material You (pressTint null in Neutral).
            // Low alpha (0.30) over the frost + dip. The dip itself
            // (scale) is unchanged.
            .then(
                if (press.pressed && pressTint != null) {
                    Modifier.background(pressTint.copy(alpha = 0.30f), shape)
                } else {
                    Modifier
                },
            )
            .border(ringWidth, ring, shape)
            .border(1.dp, border, shape)
            .combinedClickable(
                interactionSource = press.source,
                indication = null,
                onClick = onClick,
                // P4.1: the long-press double tick (D37 — a dock
                // action) fires here, and marks the press so the
                // release tick above stays silent for it.
                onLongClick = if (onLongClick == null) null else {
                    {
                        longPressed = true
                        Haptics.playLongPress()
                        onLongClick()
                    }
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/**
 * A label inside a dock button (P3.1, LABEL mode, D6): the assigned
 * app's label, centred, one line, ellipsised if it ever overflows the
 * button. Font sizes follow the mockup (9px on the semicircles, 11px
 * on the centre, 8px on the pills — mockup px, scaled by Mockup.kt),
 * in the button's glyph colour so the label reads on either kit.
 */
@Composable
private fun DockLabel(text: String, glyph: Color, scale: Float, fontPx: Int) {
    Text(
        text = text,
        color = glyph,
        fontSize = scale.mock(fontPx).value.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
    )
}

/**
 * Classic 3×3 grid icon (mockup: nine circles, r=2.1 in a 24 viewBox).
 * Drawn, not an icon font — the grid must be exact, never a label.
 * [canvasSize] is the mockup-scaled canvas size (P1.1 fix 4: 32px
 * mockup). Named canvasSize, not size: inside the Canvas draw scope,
 * DrawScope.size would be shadowed by a parameter named size.
 */
@Composable
private fun GridIcon(glyph: Color, canvasSize: Dp) {
    Canvas(modifier = Modifier.size(canvasSize)) {
        val r = 2.1f / 24f * size.width
        val centers = listOf(5f, 12f, 19f).map { it / 24f * size.width }
        for (cx in centers) {
            for (cy in centers) {
                drawCircle(color = glyph, radius = r, center = Offset(cx, cy))
            }
        }
    }
}

/** Dashed 20dp ring for the unassigned empty button (mockup .empty-ring). */
@Composable
private fun EmptyRing(color: Color, canvasSize: Dp) {
    Canvas(modifier = Modifier.size(canvasSize)) {
        val stroke = 2.dp.toPx()
        val radius = (size.minDimension - stroke) / 2f
        drawCircle(
            color = color,
            radius = radius,
            center = center,
            style = Stroke(
                width = stroke,
                pathEffect = PathEffect.dashPathEffect(
                    floatArrayOf(4.dp.toPx(), 3.dp.toPx()),
                    0f,
                ),
            ),
        )
    }
}
