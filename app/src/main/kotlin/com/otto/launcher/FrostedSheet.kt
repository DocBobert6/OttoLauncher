package com.otto.launcher

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState

/**
 * The shared frosted bottom sheet (P4.8, D92/D94): every sheet in
 * the app — the home long-press menu, the dock/rail assignment
 * pickers, the default-app picker, the icon-pack picker and the
 * per-app icon change sheet — is this one component, in Otto's
 * frosted-glass kit, not the plain black ModalBottomSheet.
 *
 * INLINE, not a dialog: a ModalBottomSheet is a Dialog window,
 * and a Dialog window has no Haze source — the wallpaper the
 * home panels blur over lives in the activity window, so a
 * dialog sheet could never blur; it would be a flat tint, not
 * frosted glass. This shell composes in the activity window
 * (a full-screen transparent tap-catcher holding a
 * bottom-anchored frosted card), so the card blurs the live
 * wallpaper through the same HazeState as the dock, the drawer
 * and the popup. Inline has a second payoff (D93): a dialog
 * window does not inherit the activity's immersive flags, so
 * every ModalBottomSheet showed the nav bar while it was open —
 * with no dialog window left, no long-press can show the nav
 * bar through a foreign window.
 *
 * The card is the kit, not the popup's stronger frost: 16dp
 * blur, the kit fills + a 1dp kit border, 12dp corners all round.
 * P4.9: the card sits 12dp ABOVE the bottom edge, not flush with
 * it — flush, the card had no visible bottom edge and read as cut
 * off (combined checklist items 6 and 8: the home menu and the
 * assignment pickers both showed it on device). The inset + the
 * rounded bottom corners make the whole card visible, the same
 * 12dp gap the drawer keeps above the dock. NO dim scrim (the D87
 * principle — the content stays fully visible behind the
 * sheet; separation comes from the card's own frost + border).
 * The card caps at 75% of the screen height; list content
 * scrolls inside it (callers give their LazyColumn a
 * heightIn cap). Dismissal is tap-outside / Back / pick, like
 * the drawer popup — there is no drag-to-dismiss, so the drag
 * handle is a decorative 36x4dp bar, not a swipe affordance.
 *
 * P4.10 (items 4 + 5 — the sheet sizes to its content): the
 * content's bottom padding is 16dp, not 32dp — the 32dp pad left
 * a large empty band below the last row on every short sheet
 * (the home menu's two rows, the folder dialogs) and pushed each
 * sheet's top edge up over the drawer row behind it (the
 * drawer's B-section row half-cut behind a folder sheet). And
 * every scrolling list inside a sheet carries 16dp of bottom
 * contentPadding, so its last row scrolls fully into view
 * instead of being cut mid-row at the sheet's bottom edge
 * (the pickers' AutoMap row).
 *
 * P4.11 (D99): the full-bleed variant ([fullBleed] = true) for
 * the home menu sheet and the assignment picker sheets — the
 * card's sides bleed 12dp past the screen edge (no visible
 * left/right lines), it sits flush to the bottom (no bottom
 * corners, no bottom line), and only the top corners are rounded
 * (32dp, curving into the sides). The corner radius (32dp) is
 * larger than the 12dp bleed, so the curve shows inside the
 * screen and sweeps out past the edge — a 12dp radius completed
 * exactly at the screen edge and read as square (Robert's P4.13
 * device check). The bottom 1dp border stroke sits fully below the
 * screen edge, so no bottom line shows. Content keeps its side
 * padding (20dp from the card edge). Every other sheet keeps the
 * P4.9 floating-card shape unless Robert extends D99.
 *
 * P4.12 (D99 crash fix): the bleed is width + offset, NOT negative
 * padding — Compose's Modifier.padding() rejects negative values
 * ("Padding must be non-negative"), so the P4.11 negative padding
 * crashed every fullBleed sheet on open (three crash reports,
 * 2026-12-02). The card is 24dp wider than the screen, centred, and
 * offset 1dp down. Same D99 look, legal modifiers.
 *
 * P4.13 (D99 sides — the P4.12 device check): the bleed is
 * requiredWidth, NOT width. Modifier.width() coerces the requested
 * size into the parent's constraints, so the card rendered at exactly
 * screen width and the sheet's side borders sat at the screen edges
 * (Robert's screenshot: x≈2 and x≈910 on a 912px-wide screen) — the
 * bleed never happened. Modifier.requiredWidth() does not coerce, so
 * the card really is 24dp wider than the screen. Same D99 look, and
 * the width() form must never come back (gate 36 greps the required
 * form, and guards the old form's return).
 *
 * P4.14 (D99 corners — the P4.13 device check): the top corner
 * radius is 24dp, larger than the 12dp bleed, so the curve shows
 * inside the screen. A radius equal to the bleed completes exactly
 * at the screen edge and reads as square — the P4.13 corners
 * looked unrounded for exactly that reason. The bleed, the offset
 * and the content padding are unchanged.
 *
 * P4.15 (D99 corners — the P4.14 device check): the top corner
 * radius is 32dp (was 24dp). The 24dp curve showed, but Robert
 * wanted the corners more rounded, a little larger. The bleed, the
 * offset and the content padding are unchanged.
 *
 * [content] is the card's Column — header rows and lists, in
 * the caller's colours (the menu's mode colours, not the M3
 * defaults, so the labels read on the frost).
 */
@Composable
fun FrostedSheet(
    hazeState: HazeState,
    isDark: Boolean,
    screenHeight: Dp,
    onDismiss: () -> Unit,
    fullBleed: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    // P5.25 (D98): the fill comes from the resolved kit
    // (seed-tinted in Material You, today's constants in
    // Neutral); the border stays the neutral kit constant.
    val fill = LocalOttoKit.current.fill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val handleColor = if (isDark) Color(0xFFAAAAAA) else Color(0xFF666666)
    val shape = if (fullBleed) {
        RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)
    } else {
        RoundedCornerShape(12.dp)
    }
    BackHandler { onDismiss() }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // The tap-catcher: transparent (no dim scrim), a tap
        // outside the card dismisses.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onDismiss() },
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                // P4.9: 12dp above the bottom edge (see the KDoc) —
                // the card's bottom edge must be visible, not cut off.
                // P4.13 (D99 sides): the bleed is requiredWidth +
                // offset, NOT width + offset. Modifier.width()
                // coerces the requested size into the parent's
                // constraints, so the P4.12 card rendered at exactly
                // screen width and the sheet's side borders sat at
                // the screen edges (Robert's screenshot) — the bleed
                // never happened. Modifier.requiredWidth() does not
                // coerce, so the card really is 24dp wider than the
                // screen (12dp past each side, centred by the
                // BottomCenter alignment) and offset 1dp down, so
                // the 1dp bottom border stroke sits fully below the
                // screen edge. Same D99 look, legal modifiers.
                // maxWidth is the screen width (this
                // BoxWithConstraints fills the screen).
                .then(
                    if (fullBleed) {
                        Modifier
                            .requiredWidth(maxWidth + 24.dp)
                            .offset(y = 1.dp)
                    } else {
                        Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp)
                    },
                )
                .heightIn(max = screenHeight * 0.75f)
                .clip(shape)
                .frost(hazeState, fill)
                .border(1.dp, border, shape)
                // Taps on the card itself are consumed, so they
                // never fall through to the tap-catcher.
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {},
        ) {
            // The drag handle: decorative — dismissal is
            // tap-outside / Back / pick, never a swipe.
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .padding(top = 10.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(handleColor.copy(alpha = 0.5f)),
            )
            content()
        }
    }
}

/** The sheet's text colours — the menu's mode colours (D25/D84). */
internal fun sheetTextColor(isDark: Boolean): Color =
    if (isDark) Color(0xFFF5F5F5) else Color(0xFF1A1A1A)

// P4.9: the light muted grey was 0xFF666666 — the same washed-out
// subtitle grey as Settings (item 5): the pickers' subtitles sit on
// the same light frost, so they get the same D83 0xFF333333.
internal fun sheetMutedColor(isDark: Boolean): Color =
    if (isDark) Color(0xFFAAAAAA) else Color(0xFF333333)
