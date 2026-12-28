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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.remember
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeState

/**
 * The car dock (P133, Otto for the car build 1): the phone dock's
 * seven buttons in hardware order — Talk half-disc, softkeys
 * 1-2, centre drawer button, softkeys 3-4, empty half-disc —
 * seeded from the phone dock assignments (the same
 * assignment slots: talk, centre, empty, soft1..soft4).
 * There is no car-side storage in build 1; divergence and
 * long-press editing are build 2 (decisions 5 and 8), so no
 * button here long-presses and nothing here writes an
 * assignment.
 *
 * The car arrangement is one wide row, not the phone's stacked
 * softkey pairs: landscape width is what the car has, height
 * is what it lacks. Every target is car-sized (the row is
 * 108dp tall, the pills 76dp, the half-discs 68dp wide) and
 * the softkey pills carry their app's label next to the icon
 * so they read at a glance. The identity is Otto's: frosted
 * surfaces from the resolved kit (wallpaper-derived tint on
 * the fills only, D98), half-disc ends with the curve outward,
 * the centre true circle with its ring and 3x3 grid, softkey
 * pills, press dip, the dock haptic feels, badge numbers in
 * the glyph colour — never red, no green anywhere.
 *
 * Taps launch through the caller's launch path
 * (launchAssignmentTarget and friends, from the activity
 * context), so apps open on the car display. The centre
 * button opens the car drawer overlay unless it is reassigned,
 * exactly as on the phone. An unassigned softkey or empty
 * button opens the drawer too: editing is build 2, and a dead
 * button in the car helps no one.
 */
@Composable
fun CarDockRow(
    hazeState: HazeState,
    isDark: Boolean,
    assignments: Map<String, String>,
    appById: Map<String, DrawerApp>,
    dockIcons: Map<String, ImageBitmap?>,
    displayMode: DockDisplayMode,
    centreNoIcon: Boolean,
    fontFamily: FontFamily,
    badgeCounts: Map<String, Int>,
    badgesOn: Boolean,
    onDrawerToggle: () -> Unit,
    onLaunchTarget: (String) -> Unit,
    onOpenPhoneDefault: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val kit = LocalOttoKit.current
    val fill = kit.fill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val ring = if (isDark) Frost.DarkRing else Frost.LightRing
    val ringStrong = if (isDark) Frost.DarkRingStrong else Frost.LightRingStrong
    val glyph = if (isDark) Frost.DarkGlyph else Frost.LightGlyph
    val emptyRing = if (isDark) Frost.DarkEmptyRing else Frost.LightEmptyRing

    Row(
        modifier = modifier.fillMaxWidth().height(108.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Talk — half-disc, curve outward (left), flat side inward.
        val talkTarget = assignments[AssignmentSlots.TALK]
        CarDockBadgeBox(
            target = talkTarget,
            badgeCounts = badgeCounts,
            badgesOn = badgesOn,
            isDark = isDark,
        ) {
            CarDockButton(
                hazeState = hazeState,
                fill = fill,
                border = border,
                ring = ring,
                shape = RoundedCornerShape(
                    topStart = 54.dp,
                    bottomStart = 54.dp,
                    topEnd = 12.dp,
                    bottomEnd = 12.dp,
                ),
                modifier = Modifier.size(width = 68.dp, height = 108.dp),
                pressTint = kit.accentPrimaryContainer,
                pressEffect = HapticEffect.TALK_PRESS,
                releaseEffect = HapticEffect.TALK_RELEASE,
                onClick = {
                    if (talkTarget != null) onLaunchTarget(talkTarget)
                    else onOpenPhoneDefault()
                },
            ) {
                CarDockEndContent(
                    target = talkTarget,
                    icon = carAssignedIcon(appById, talkTarget, dockIcons, AssignmentSlots.TALK),
                    defaultLabel = "Phone",
                    appById = appById,
                    displayMode = displayMode,
                    glyph = glyph,
                    emptyRing = emptyRing,
                    fontFamily = fontFamily,
                    isTalk = true,
                )
            }
        }

        CarSoftkey(
            hazeState, fill, border, ring, glyph, AssignmentSlots.soft(1),
            assignments, appById, dockIcons, displayMode, fontFamily,
            badgeCounts, badgesOn, isDark, kit.accentPrimaryContainer,
            onLaunchTarget, onDrawerToggle,
            modifier = Modifier.weight(1f),
        )
        CarSoftkey(
            hazeState, fill, border, ring, glyph, AssignmentSlots.soft(2),
            assignments, appById, dockIcons, displayMode, fontFamily,
            badgeCounts, badgesOn, isDark, kit.accentPrimaryContainer,
            onLaunchTarget, onDrawerToggle,
            modifier = Modifier.weight(1f),
        )

        // Centre — the app drawer button: a true circle with a
        // ring and the 3x3 grid, no text, never "OK". Reassigned,
        // it launches its target, as on the phone.
        val centreTarget = assignments[AssignmentSlots.CENTRE]
        CarDockBadgeBox(
            target = centreTarget,
            badgeCounts = badgeCounts,
            badgesOn = badgesOn,
            isDark = isDark,
        ) {
            CarDockButton(
                hazeState = hazeState,
                fill = fill,
                border = border,
                ring = ringStrong,
                ringWidth = 3.dp,
                shape = CircleShape,
                modifier = Modifier.size(108.dp),
                pressTint = kit.accentPrimaryContainer,
                pressEffect = HapticEffect.CENTRE_PRESS,
                releaseEffect = HapticEffect.CENTRE_RELEASE,
                onClick = {
                    if (centreTarget != null && centreTarget != AssignmentTargets.DRAWER) {
                        onLaunchTarget(centreTarget)
                    } else {
                        onDrawerToggle()
                    }
                },
            ) {
                val centreIcon = carAssignedIcon(
                    appById, centreTarget, dockIcons, AssignmentSlots.CENTRE,
                )
                when {
                    centreNoIcon -> { /* bare frosted circle (D35) */ }
                    displayMode == DockDisplayMode.NO_ICON -> { /* bare frosted shape */ }
                    displayMode == DockDisplayMode.LABEL -> {
                        val label = dockLabelForTarget(centreTarget, appById, "Apps")
                        if (label != null) {
                            CarDockLabel(label, glyph, fontFamily, 17)
                        }
                    }
                    centreIcon != null -> Image(
                        bitmap = centreIcon,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(46.dp),
                    )
                    centreTarget == AssignmentTargets.LOCK -> Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        tint = glyph,
                        modifier = Modifier.size(46.dp),
                    )
                    else -> CarGridIcon(glyph = glyph, canvasSize = 46.dp)
                }
            }
        }

        CarSoftkey(
            hazeState, fill, border, ring, glyph, AssignmentSlots.soft(3),
            assignments, appById, dockIcons, displayMode, fontFamily,
            badgeCounts, badgesOn, isDark, kit.accentPrimaryContainer,
            onLaunchTarget, onDrawerToggle,
            modifier = Modifier.weight(1f),
        )
        CarSoftkey(
            hazeState, fill, border, ring, glyph, AssignmentSlots.soft(4),
            assignments, appById, dockIcons, displayMode, fontFamily,
            badgeCounts, badgesOn, isDark, kit.accentPrimaryContainer,
            onLaunchTarget, onDrawerToggle,
            modifier = Modifier.weight(1f),
        )

        // Empty button — half-disc, curve outward (right). The
        // dashed ring while unset, as on the phone.
        val emptyTarget = assignments[AssignmentSlots.EMPTY]
        CarDockBadgeBox(
            target = emptyTarget,
            badgeCounts = badgeCounts,
            badgesOn = badgesOn,
            isDark = isDark,
        ) {
            CarDockButton(
                hazeState = hazeState,
                fill = fill,
                border = border,
                ring = ring,
                shape = RoundedCornerShape(
                    topStart = 12.dp,
                    bottomStart = 12.dp,
                    topEnd = 54.dp,
                    bottomEnd = 54.dp,
                ),
                modifier = Modifier.size(width = 68.dp, height = 108.dp),
                pressTint = kit.accentPrimaryContainer,
                pressEffect = HapticEffect.TALK_PRESS,
                releaseEffect = HapticEffect.TALK_RELEASE,
                onClick = {
                    if (emptyTarget != null) onLaunchTarget(emptyTarget)
                    else onDrawerToggle()
                },
            ) {
                CarDockEndContent(
                    target = emptyTarget,
                    icon = carAssignedIcon(appById, emptyTarget, dockIcons, AssignmentSlots.EMPTY),
                    defaultLabel = null,
                    appById = appById,
                    displayMode = displayMode,
                    glyph = glyph,
                    emptyRing = emptyRing,
                    fontFamily = fontFamily,
                    isTalk = false,
                )
            }
        }
    }
}

/** The content of a half-disc end (Talk or the empty button). */
@Composable
private fun CarDockEndContent(
    target: String?,
    icon: ImageBitmap?,
    defaultLabel: String?,
    appById: Map<String, DrawerApp>,
    displayMode: DockDisplayMode,
    glyph: Color,
    emptyRing: Color,
    fontFamily: FontFamily,
    isTalk: Boolean,
) {
    when (displayMode) {
        DockDisplayMode.NO_ICON -> { /* bare frosted shape */ }
        DockDisplayMode.LABEL -> {
            val label = dockLabelForTarget(target, appById, defaultLabel)
            if (label != null) {
                CarDockLabel(semicircleLabel(label), glyph, fontFamily, 15)
            } else if (!isTalk) {
                CarEmptyRing(color = emptyRing, canvasSize = 34.dp)
            }
        }
        DockDisplayMode.ICON -> when {
            icon != null -> Image(
                bitmap = icon,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(36.dp),
            )
            target == AssignmentTargets.LOCK -> Icon(
                imageVector = Icons.Filled.Lock,
                contentDescription = null,
                tint = glyph,
                modifier = Modifier.size(36.dp),
            )
            isTalk -> Icon(
                imageVector = Icons.Filled.Call,
                contentDescription = null,
                tint = glyph,
                modifier = Modifier.size(36.dp),
            )
            else -> CarEmptyRing(color = emptyRing, canvasSize = 34.dp)
        }
    }
}

/** One softkey pill: icon and label side by side, 76dp tall. */
@Composable
private fun CarSoftkey(
    hazeState: HazeState,
    fill: Color,
    border: Color,
    ring: Color,
    glyph: Color,
    slot: String,
    assignments: Map<String, String>,
    appById: Map<String, DrawerApp>,
    dockIcons: Map<String, ImageBitmap?>,
    displayMode: DockDisplayMode,
    fontFamily: FontFamily,
    badgeCounts: Map<String, Int>,
    badgesOn: Boolean,
    isDark: Boolean,
    pressTint: Color?,
    onLaunchTarget: (String) -> Unit,
    onDrawerToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val target = assignments[slot]
    val icon = carAssignedIcon(appById, target, dockIcons, slot)
    CarDockBadgeBox(
        target = target,
        badgeCounts = badgeCounts,
        badgesOn = badgesOn,
        isDark = isDark,
        modifier = modifier,
    ) {
        CarDockButton(
            hazeState = hazeState,
            fill = fill,
            border = border,
            ring = ring,
            shape = RoundedCornerShape(50),
            modifier = Modifier.fillMaxWidth().height(76.dp),
            pressTint = pressTint,
            pressEffect = HapticEffect.SOFTKEY_PRESS,
            releaseEffect = HapticEffect.SOFTKEY_RELEASE,
            onClick = {
                if (target != null) onLaunchTarget(target)
                else onDrawerToggle()
            },
        ) {
            if (target == null && icon == null) {
                // Unassigned: the faint '+' cue, as on the phone.
                // The tap opens the drawer in build 1 — setting
                // the button is build 2 editing.
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = null,
                    tint = glyph.copy(alpha = 0.45f),
                    modifier = Modifier.size(34.dp),
                )
            } else when (displayMode) {
                DockDisplayMode.NO_ICON -> { /* bare frosted shape */ }
                DockDisplayMode.LABEL -> {
                    val label = dockLabelForTarget(target, appById, null)
                    if (label != null) {
                        CarDockLabel(label, glyph, fontFamily, 17)
                    }
                }
                DockDisplayMode.ICON -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 18.dp),
                    ) {
                        when {
                            icon != null -> Image(
                                bitmap = icon,
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.size(40.dp).clip(CircleShape),
                            )
                            target == AssignmentTargets.LOCK -> Icon(
                                imageVector = Icons.Filled.Lock,
                                contentDescription = null,
                                tint = glyph,
                                modifier = Modifier.size(36.dp),
                            )
                            else -> Spacer(modifier = Modifier.width(0.dp))
                        }
                        val label = dockLabelForTarget(target, appById, null)
                        if (label != null) {
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = label,
                                color = glyph,
                                fontSize = 17.sp,
                                fontFamily = fontFamily,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * A dock button's badge wrapper: the number sits at the
 * button's top-end corner, outside the button's clip, in the
 * glyph colour (BadgeNumber — never red). The phone anchors
 * the number to the icon; the car buttons are big enough that
 * the corner reads cleanly and never covers the label.
 */
@Composable
private fun CarDockBadgeBox(
    target: String?,
    badgeCounts: Map<String, Int>,
    badgesOn: Boolean,
    isDark: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(modifier = modifier) {
        content()
        if (badgesOn) {
            BadgeNumber(
                count = target?.let { AssignmentTargets.appId(it) }
                    ?.let { badgeCountFor(badgeCounts, it) } ?: 0,
                isDark = isDark,
                modifier = Modifier.align(Alignment.TopEnd)
                    .offset(x = -8.dp, y = 6.dp),
            )
        }
    }
}

/**
 * The assigned app's icon for a car dock slot — the slot's
 * resolved DOCK-surface icon when the map holds one, else the
 * drawer list's icon, else null (the button falls back to its
 * glyph). The same precedence as the phone dock's private
 * assignedAppIcon, replicated here because that helper is
 * private to Dock.kt.
 */
private fun carAssignedIcon(
    appById: Map<String, DrawerApp>,
    target: String?,
    dockIcons: Map<String, ImageBitmap?>,
    slot: String,
): ImageBitmap? {
    dockIcons[slot]?.let { return it }
    if (target == null || !AssignmentTargets.isApp(target)) return null
    val id = AssignmentTargets.appId(target) ?: return null
    return appById[id]?.icon
}

/** A label inside a car dock button, one line, ellipsised. */
@Composable
private fun CarDockLabel(
    text: String,
    glyph: Color,
    fontFamily: FontFamily,
    fontSp: Int,
) {
    Text(
        text = text,
        color = glyph,
        fontSize = fontSp.sp,
        fontFamily = fontFamily,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = 8.dp),
    )
}

/**
 * One frosted car dock button: press dip, Haze blur + tint,
 * thin neutral ring outside the thin muted border, content
 * centred, the dock haptic feel on press and release. The
 * phone dock's FrostButton is private to Dock.kt, so the car
 * carries its own copy at car sizes — the same modifier order
 * (scale, clip, frost, pressed tint, borders, click) and NO
 * shadow under the translucent frost (the P2.5 inset-shape
 * root cause — depth comes from the ring, the border and the
 * dip). No long-press in build 1: editing is build 2.
 */
@Composable
private fun CarDockButton(
    hazeState: HazeState,
    fill: Color,
    border: Color,
    ring: Color,
    shape: Shape,
    modifier: Modifier,
    pressTint: Color?,
    pressEffect: HapticEffect,
    releaseEffect: HapticEffect,
    onClick: () -> Unit,
    ringWidth: Dp = 2.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = tween(durationMillis = 120),
        label = "carPressScale",
    )
    LaunchedEffect(source) {
        source.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> Haptics.play(pressEffect)
                is PressInteraction.Release -> Haptics.play(releaseEffect)
                is PressInteraction.Cancel -> {
                    // Cancelled (finger slid off) — no release tick.
                }
            }
        }
    }
    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .frost(hazeState, fill)
            .then(
                if (pressed && pressTint != null) {
                    Modifier.background(pressTint.copy(alpha = 0.30f), shape)
                } else {
                    Modifier
                },
            )
            .border(ringWidth, ring, shape)
            .border(1.dp, border, shape)
            .combinedClickable(
                interactionSource = source,
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/**
 * The classic 3x3 grid icon (nine circles), drawn — the phone
 * dock's GridIcon is private to Dock.kt, so the car draws the
 * same grid at car size. Named canvasSize, not size: inside
 * the Canvas draw scope, DrawScope.size would be shadowed.
 */
@Composable
private fun CarGridIcon(glyph: Color, canvasSize: Dp) {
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

/** The dashed ring of the unassigned empty button, car size. */
@Composable
private fun CarEmptyRing(color: Color, canvasSize: Dp) {
    Canvas(modifier = Modifier.size(canvasSize)) {
        val stroke = 3.dp.toPx()
        val radius = (size.minDimension - stroke) / 2f
        drawCircle(
            color = color,
            radius = radius,
            center = center,
            style = Stroke(
                width = stroke,
                pathEffect = PathEffect.dashPathEffect(
                    floatArrayOf(6.dp.toPx(), 4.dp.toPx()),
                    0f,
                ),
            ),
        )
    }
}
