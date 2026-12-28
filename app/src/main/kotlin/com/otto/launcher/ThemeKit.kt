package com.otto.launcher

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import me.tatarka.google.material.hct.Hct

/**
 * The resolved frost kit for the current theme (P5.25, D98,
 * Material You, model (d)) — ONE shared resolver, not per-file
 * tint math. Every frosted surface reads its fill from here
 * (via [LocalOttoKit]); no call site derives a tint of its own.
 *
 * - NEUTRAL family: byte-identical to today's constants — the kit
 *   is built straight from the [Frost] object, so Frost/Slate stay
 *   pure (Q5). No seed is read, no hue is applied.
 * - MATERIAL_YOU family: the seed hue tints the FILLS ONLY, at
 *   Otto's existing alphas. Borders, rings, hairlines and glyphs
 *   are NOT in this kit at all — they stay today's constants at
 *   every call site, in every family, by construction (there is
 *   nothing here a border could resolve from).
 *
 * The tint derivation (plan §5): the seed hue via
 * [Hct.fromInt], chroma and tone per strength — Standard is
 * saturation ≈ 75 in light mode (lightness ≈ 88) and ≈ 60 in
 * dark mode (lightness ≈ 20); Subtle 55 / 45, Bold 90 / 70.
 * The tones are HCT tones (L*); the chroma is Otto's deliberate
 * choice, stronger than the stock neutral palette (chroma ≈ 4–8),
 * which read as grey at Otto's alphas (round 1 proved it).
 * [Hct.from] clamps the chroma to what the hue/tone can carry.
 *
 * The accent spots (plan §5) live here too, as nullables: null
 * in the neutral family (no accent treatment there), the scheme's
 * roles in Material You. The page-indicator line (D72) is NOT
 * here — it stays on the neutral glyph path in every family.
 * The battery icon's fill is NOT here either — it is a status
 * colour, never seed-tinted (D138); only the battery bubble's
 * CONTAINER fill comes from this kit, like every other frost
 * fill.
 *
 * The solid surfaces (search pill, letter rail) are tinted here
 * as well, at their solid tones (search pill ≈ 88 / 20, letter
 * rail ≈ 90 / 18) — they are solid colours, not frost, but the
 * seed tint is applied to the solid colour itself.
 */
data class OttoKit(
    /** The standard frost fill (0.42 light / 0.40 dark). */
    val fill: Color,
    /** The rail strip fill (0.32). */
    val stripFill: Color,
    /** The tile fill (0.50 light / 0.46 dark); also the rename card. */
    val tileFill: Color,
    /** The menu / strong frost fill (0.60 light / 0.58 dark). */
    val menuFill: Color,
    /** The search pill's SOLID colour (full alpha). */
    val searchFill: Color,
    /** The letter rail's SOLID colour (0.85 light / 0.90 dark). */
    val sliderFill: Color,
    /** Material You only: the scheme's primary (current letter). */
    val accentPrimary: Color?,
    /** Material You only: the scheme's primaryContainer (selected
     * Settings row fill, dock pressed tint). */
    val accentPrimaryContainer: Color?,
) {
    companion object {
        /**
         * The neutral kit — built straight from the [Frost]
         * constants, so it is byte-identical to today's values.
         * The search pill and letter rail keep their solid
         * colours (Drawer.kt's literals, moved here so the
         * neutral family has one source of truth).
         */
        fun neutral(dark: Boolean): OttoKit = if (dark) {
            OttoKit(
                fill = Frost.DarkFill,
                stripFill = Frost.DarkStripFill,
                tileFill = Frost.DarkTileFill,
                menuFill = Frost.DarkMenuFill,
                searchFill = Color(0xFF121212),
                sliderFill = Color(0xFF121212).copy(alpha = 0.9f),
                accentPrimary = null,
                accentPrimaryContainer = null,
            )
        } else {
            OttoKit(
                fill = Frost.LightFill,
                stripFill = Frost.LightStripFill,
                tileFill = Frost.LightTileFill,
                menuFill = Frost.LightMenuFill,
                searchFill = Color(0xFFE6E4E0),
                sliderFill = Color.White.copy(alpha = 0.85f),
                accentPrimary = null,
                accentPrimaryContainer = null,
            )
        }
    }
}

/**
 * The current kit, provided by [OttoTheme]. The default is the
 * neutral light kit — any surface rendered outside OttoTheme
 * (none today) falls back to today's light constants.
 */
val LocalOttoKit = compositionLocalOf { OttoKit.neutral(dark = false) }

/**
 * The ONE shared resolver: (family, dark, strength, seed) -> the
 * kit. [seedArgb] is the dynamic scheme's primary on API 31+, the
 * WallpaperManager primary colour below 31 (OttoTheme resolves
 * it); it is ignored entirely in the neutral family.
 * [schemePrimary] / [schemePrimaryContainer] are the resolved
 * scheme's roles, for the accent spots — they are only exposed
 * in the Material You family.
 */
fun resolveOttoKit(
    dark: Boolean,
    family: ThemeFamily,
    strength: ColourStrength,
    seedArgb: Int,
    schemePrimary: Color,
    schemePrimaryContainer: Color,
): OttoKit {
    if (family != ThemeFamily.MATERIAL_YOU) return OttoKit.neutral(dark)
    val hue = Hct.fromInt(seedArgb).hue
    // P5.26 (item 4 — Robert's P5.25 re-test: the light-mode
    // steps did nothing, the dark-mode steps were barely
    // visible): chroma alone cannot move the colour — Hct
    // clamps chroma to what the hue/tone can carry, and at
    // tone 88 red/blue hues cap below ALL THREE strength
    // chromas, so 55/75/90 produced byte-identical colours
    // (proven with a kotlinc test against the real tatarka
    // jar). The tone moves with the strength too, and the
    // values below are verified distinct across five hues
    // (red 15, green 150, blue 250, amber 45, purple 300).
    // Standard is unchanged (the P5.25 default); the
    // sliderFill tone below stays fixed (scope minimal).
    val chroma = when (strength) {
        ColourStrength.SUBTLE -> 50.0
        ColourStrength.STANDARD -> if (dark) 60.0 else 75.0
        ColourStrength.BOLD -> if (dark) 80.0 else 90.0
    }
    // P5.28 (item 1 — Robert's P5.27 re-test: Light Subtle
    // "contains basically none of the material you coloe"): the
    // P5.27 Subtle (tone 88 / chroma 40) caps red at chroma 16.8
    // and reads as near-white at 0.42 alpha. The light tones move
    // DOWN again — Subtle 80 (the old Standard's tone) with chroma
    // 50, Standard 76, Bold 68 — verified distinct across the same
    // five hues with the real tatarka jar (work-p528/hct-test-
    // p528.kt): Subtle red chroma 30.2 (the old Standard, already
    // proven to register on Robert's device), every step
    // byte-distinct. Dark is unchanged (Robert: dark looks good).
    val fillTone = when (strength) {
        ColourStrength.SUBTLE -> if (dark) 24.0 else 80.0
        ColourStrength.STANDARD -> if (dark) 20.0 else 76.0
        ColourStrength.BOLD -> if (dark) 16.0 else 68.0
    }
    fun tinted(tone: Double, alpha: Float): Color =
        Color(Hct.from(hue, chroma, tone).toInt()).copy(alpha = alpha)
    return OttoKit(
        fill = tinted(fillTone, if (dark) 0.40f else 0.42f),
        stripFill = tinted(fillTone, 0.32f),
        tileFill = tinted(fillTone, if (dark) 0.46f else 0.50f),
        menuFill = tinted(fillTone, if (dark) 0.58f else 0.60f),
        searchFill = tinted(fillTone, 1f),
        sliderFill = tinted(if (dark) 18.0 else 90.0, if (dark) 0.9f else 0.85f),
        accentPrimary = schemePrimary,
        accentPrimaryContainer = schemePrimaryContainer,
    )
}
