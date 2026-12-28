@file:OptIn(ExperimentalHazeApi::class)

package com.otto.launcher

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

/**
 * One UI kit (PLAN.md §5, mockup.html): the clock box, rail strip + tiles,
 * edge tab and dock buttons all share the same matte frosted glass — blur
 * 16dp, thin muted border, soft shadows + thin neutral ring. Only a small
 * tonal step separates a container from its controls (rail strip lighter
 * than its tiles). Values copied verbatim from mockup.html.
 *
 * Haze 1.2.0 is pinned in libs.versions.toml: the earliest release with the
 * hazeEffect API named in the P1 brief, from the Compose 1.7 era matching
 * our BOM (2024.10.01). Later 1.x moved to newer Compose and risks binary
 * incompatibility with the pinned BOM; Haze 2.x is a different API.
 *
 * P2.5: frosted surfaces draw NO drop shadow. The .shadow() under a
 * translucent frost was the inset-shape root cause (P2.4 device verdict,
 * item 3 — the shadow darkened the backdrop under the frost, so the
 * buttons read as a dark crescent with a brighter inset on a light
 * wallpaper; the band scaled with the elevation). FrostButton (Dock.kt)
 * and ClockBox had their shadows removed; the rail tiles (2dp) and
 * strip (4dp) kept theirs at the time — P2.7 removes those too (see
 * the P2.7 note below): on a light wallpaper the rail shadow reads as
 * a flat 242-grey rectangle. Depth on the
 * shadowless surfaces comes from the ring + border + the press-dip
 * scale, not a shadow — do NOT re-add a shadow under a translucent
 * frost. See Dock.kt PressDip for the full pinned cause.
 *
 * Two honest deviations from the mockup, both Haze limits:
 * - The mockup's saturate(1.15) has no Haze equivalent — blur 16dp + tint
 *   only.
 * - On Android 11 and below (API 30 and under) Haze draws the fallbackTint
 *   scrim instead of a blur. The fallback is the same frost colour, so the
 *   panels still read as frosted glass, just without the blur. Pixel 10a
 *   (API 36) gets the real blur.
 */
object Frost {
    val BlurRadius: Dp = 16.dp

    // Light mode (mockup: rgba(255,255,255,.42) fill, .45 border, .35 ring).
    // P2.6 DEPARTURE from the mockup: the light kit's EDGE is a soft grey
    // (black-alpha), not white. P2.5 removed the .shadow() from the dock
    // buttons and clock box to kill the inset shape — but the shadow was
    // the ONLY dark edge the light buttons had on a light wallpaper, so in
    // light mode on white the panels vanished entirely (measured on
    // Robert's shots: dock centre interior (255,255,255), identical to
    // the wallpaper; only the dark glyphs floated). The fill, border and
    // ring were all white-on-white. The FILLS stay exactly as they are;
    // only the edge changes: a grey hairline border + ring, drawn ON TOP
    // of the frost (never a shadow under it — gate 14 asserts
    // pressElevation stays absent). On a white wallpaper the edge is the
    // whole shape (border 0.20 renders ~204 grey on white, ring 0.22
    // ~199, strong 0.25 ~191); on a dark wallpaper the white fill carries
    // the panel and the grey edge is subtle there, which is acceptable —
    // the edge is never needed where the fill reads. The tonal step is
    // kept (muted < border < ring < strong). LightBorderMuted is declared
    // but unused today; it is converted with the rest so no white-alpha
    // edge survives in the light kit. LightEmptyRing was already
    // black-alpha (0.30) — the dashed empty ring was the one light-mode
    // edge still visible on white in P2.5, which is the evidence this
    // grey edge reads. No wallpaper-brightness reading drives this (gate
    // 13: the P2.3 machinery stays removed) — one static grey edge reads
    // on both light and dark wallpapers, so no signal is needed. The exact
    // alphas are a judgment call, for Robert's device verdict.
    // P2.7 DEPARTURE from the mockup: the light FILLS are grey-tinted,
    // not white. P2.6's grey edge defines small controls on a white
    // wallpaper, but a large panel with a white fill reads as an empty
    // outline with bare wallpaper inside — Robert's P2.6 shot: the clock
    // box and rail strip interiors measure (255,255,255), identical to
    // the wallpaper, while the grey border IS present on all four sides
    // of the clock box (204 grey). The fill base is now a soft grey
    // (LightFillTint 0xFFC8C8C8) at the same alphas, so the panels read
    // as light frosted glass on white (fill ~232, strip ~237, tile
    // ~228 on a 255 wallpaper) with the darker grey edge (border ~204)
    // still defining the shape. On a dark wallpaper the tinted fill
    // still reads as light frost (fill ~107 on a 40-grey wallpaper) —
    // the tint is subtle, not a slab. The tonal step is kept (strip
    // lightest, then fill, then tile — the order flips with the
    // backdrop, as any translucent fill does; the step itself is what
    // separates container from controls). The exact grey is a judgment
    // call, for Robert's device verdict. No wallpaper-brightness
    // reading drives this (gate 13) and no shadow is involved (gate 14).
    // P2.8: the P2.7 tint landed DARKER than predicted — Robert's P2.7
    // checklist (2026-12-01, all 6 items PASS): the panels read as
    // frosted glass, "maybe a little dark". Measured on his 9:24 PM
    // shot (light mode, plain white wallpaper): clock interior 219-223
    // (predicted 232), dock 219-220, rail strip/tiles 206-207
    // (predicted 237/228) — the simple composite overestimates the
    // render by 9-13 levels on the fill and 22-31 on the strip/tile
    // (the small panels carry extra darkening, most plausibly the blur
    // mixing in nearby dark glyphs/borders; the large clock/dock
    // interiors match a double application of the tint almost exactly,
    // 218.5 predicted vs 219 measured, which is the other candidate
    // mechanism). The tint is lightened to 0xFFEEEEEE (238): under BOTH
    // candidate mechanisms the clock/dock fill then renders in the
    // 235-245 band on white (simple-minus-gap 235, double-application
    // 244), while the strip/tile trail ~10-15 below the fill as before
    // (expected ~219-227 / ~224-234) — the strip cannot be lifted to
    // the band by the tint alone, its shortfall is structural, so the
    // fill is the surface the tint is tuned for. On a dark wallpaper
    // the lighter tint renders ~123 (simple composite on 40-grey),
    // still clearly light frost, not a slab. Alphas, grey edge and
    // everything else are UNCHANGED — only the tint colour moves.
    // Gate 17 asserts the new tint value in the dex (and the old value
    // absent); a revert to the P2.7 tint fails it.
    val LightFillTint = Color(0xFFEEEEEE)
    val LightFill = LightFillTint.copy(alpha = 0.42f)
    val LightStripFill = LightFillTint.copy(alpha = 0.32f)
    val LightTileFill = LightFillTint.copy(alpha = 0.50f)
    val LightEdge = Color.Black
    val LightBorder = LightEdge.copy(alpha = 0.20f)
    val LightBorderMuted = LightEdge.copy(alpha = 0.18f)
    val LightRing = LightEdge.copy(alpha = 0.22f)
    val LightRingStrong = LightEdge.copy(alpha = 0.25f)
    val LightGlyph = Color(0xFF222222)
    val LightEmptyRing = Color.Black.copy(alpha = 0.30f)

    // Dark mode (mockup: rgba(22,22,22,.5) fill, .16 border, .12/.15 ring).
    // P2.4: the dark fills are MORE SEE-THROUGH than the mockup — 0.8x the
    // mockup alphas — so that in dark mode on a light wallpaper the panels
    // read as frosted glass, not solid dark slabs (Robert's P2.2 device
    // check: shapes behind the dock, rail and clock buttons; P2.3's
    // wallpaper-driven fills failed on device). The tonal step is kept
    // (strip < fill < tile), and the light-mode kit is unchanged.
    // Trade-off, judged on Robert's device: the more transparent the dark
    // fills, the less contrast the near-white glyphs have against a light
    // wallpaper — 0.8x keeps large glyphs at ~3:1.
    val DarkFill = Color(0xFF161616).copy(alpha = 0.40f)
    val DarkStripFill = Color(0xFF161616).copy(alpha = 0.32f)
    val DarkTileFill = Color(0xFF161616).copy(alpha = 0.46f)
    val DarkBorder = Color.White.copy(alpha = 0.16f)
    val DarkRing = Color.White.copy(alpha = 0.12f)
    val DarkRingStrong = Color.White.copy(alpha = 0.15f)
    val DarkGlyph = Color(0xFFF5F5F5)
    val DarkEmptyRing = Color.White.copy(alpha = 0.40f)

    // P4.7 (D87): the drawer popup's stronger frost — more blur
    // (24dp) and a denser fill, so the menu reads as its own
    // surface above the drawer panel instead of blending into it
    // (the P4.6 menu at the kit's 16dp blur + 0.42/0.40 fill was
    // lost against the panel behind it, Robert's item-3 finding).
    // The border is a touch stronger too. Judgment values, for
    // Robert's device verdict on the P4.7 checklist.
    val MenuBlurRadius: Dp = 24.dp
    val LightMenuFill = LightFillTint.copy(alpha = 0.60f)
    val DarkMenuFill = Color(0xFF161616).copy(alpha = 0.58f)
    val LightMenuBorder = LightEdge.copy(alpha = 0.28f)
    val DarkMenuBorder = Color.White.copy(alpha = 0.24f)
}

/**
 * Applies the frosted-glass blur + tint for one panel, over whatever the
 * [HazeState] source captured behind it (the wallpaper, drawn first in the
 * same hierarchy — see HomeScreen).
 *
 * The hazeEffect block is a draw-time lambda and cannot read MaterialTheme
 * or isSystemInDarkTheme, so the caller captures the panel colour first
 * and passes it in as [fill].
 */
fun Modifier.frost(hazeState: HazeState, fill: Color): Modifier =
    hazeEffect(
        state = hazeState,
        style = HazeStyle(
            backgroundColor = fill,
            tint = HazeTint(fill),
            blurRadius = Frost.BlurRadius,
            noiseFactor = 0f,
            fallbackTint = HazeTint(fill),
        ),
    )

/**
 * P4.7 (D87): the stronger frost for the drawer popup — the same
 * HazeStyle as [frost], but 24dp of blur instead of the kit's
 * 16dp, so the menu's backdrop is visibly more blurred than the
 * drawer panel behind it. The caller pairs it with the denser
 * menu fills (LightMenuFill / DarkMenuFill), never the kit fills.
 */
fun Modifier.frostStrong(hazeState: HazeState, fill: Color): Modifier =
    hazeEffect(
        state = hazeState,
        style = HazeStyle(
            backgroundColor = fill,
            tint = HazeTint(fill),
            blurRadius = Frost.MenuBlurRadius,
            noiseFactor = 0f,
            fallbackTint = HazeTint(fill),
        ),
    )
