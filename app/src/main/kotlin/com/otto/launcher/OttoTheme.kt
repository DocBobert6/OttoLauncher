package com.otto.launcher

import android.app.WallpaperManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import me.tatarka.google.material.dynamiccolor.DynamicColor
import me.tatarka.google.material.hct.Hct
import me.tatarka.google.material.dynamiccolor.MaterialDynamicColors
import me.tatarka.google.material.scheme.SchemeTonalSpot

/**
 * Themes (P4.1, D4, plan §3/§7): neutral light, true-black dark, and
 * the accent follows the phone's system colour (Material You /
 * dynamic colour). No fixed accent, no green anywhere — Otto never
 * picks a colour of its own; the accent is the system's.
 *
 * - Light: the dynamic light scheme on Android 12+ (derived from the
 *   wallpaper/system, neutral bases); below 12 a neutral grey scheme
 *   (§3: "on devices without dynamic colour it falls back to a neutral
 *   grey").
 * - Dark: the dynamic dark scheme with the surfaces driven to true
 *   black for P-OLED (§3: true black #000000 so pixels are off; raised
 *   surfaces #0A0A0A / #121212, near-black, avoiding black-smearing).
 *   The dynamic accent (primary/secondary/tertiary) is kept untouched
 *   — only the surfaces go black.
 *
 * The frost kit (Frost.kt) does NOT read MaterialTheme — it takes an
 * explicit isDark (HomeScreen passes the EFFECTIVE dark below), so a
 * forced Light/Dark theme drives the dock, rail, clock and drawer
 * kits exactly as the system theme did before.
 *
 * P5.25 (D98, Material You, model (d)): a second dimension — the
 * theme FAMILY (ThemeFamily NEUTRAL / MATERIAL_YOU) alongside the
 * mode. NEUTRAL resolves exactly today's schemes and the kit stays
 * the fixed Frost constants (ThemeKit.neutral). MATERIAL_YOU keeps
 * the dynamic scheme on API 31+ (and builds one from the wallpaper
 * seed via SchemeTonalSpot below 31), and the seed tints the frost
 * FILLS ONLY (ThemeKit.resolveOttoKit) — borders, rings, hairlines
 * and glyphs never tint. The dark pure-black background/surface
 * overrides are kept in both families.
 */

/** Is the app effectively dark under [mode] (FOLLOW = the system theme)? */
fun effectiveDark(mode: ThemeMode, systemDark: Boolean): Boolean = when (mode) {
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
    ThemeMode.FOLLOW -> systemDark
}

/**
 * The wallpaper-derived seed (API 27+, Otto's minSdk is 29), or
 * null when the system has none to give — a live wallpaper, or
 * the read failed. WallpaperManager.getWallpaperColors(FLAG_SYSTEM) needs no
 * permission; it is the same source the status-bar rule already
 * reads. Never throws — a missing seed must never break the theme.
 */
private fun wallpaperSeedArgb(context: Context): Int? = runCatching {
    WallpaperManager.getInstance(context).getWallpaperColors(WallpaperManager.FLAG_SYSTEM)?.primaryColor?.toArgb()
}.getOrNull()

/**
 * A Material You scheme from a wallpaper seed (P5.25, D98) — the
 * below-31 fallback, where the system palette does not exist.
 * The seed runs through SchemeTonalSpot (the standard variant:
 * the seed hue dominates as primary) and every role is read off
 * it with MaterialDynamicColors, one call per role (the
 * library's own mechanism — see material-you/RESEARCH.md §1b).
 * The surface-container roles keep the Material3 defaults; the
 * dark true-black overrides below cover them.
 */
private fun schemeFromSeed(seedArgb: Int, dark: Boolean): ColorScheme {
    val spot = SchemeTonalSpot(Hct.fromInt(seedArgb), dark, 0.0)
    val dc = MaterialDynamicColors()
    fun argb(role: DynamicColor): Color = Color(role.getArgb(spot))
    val primary = argb(dc.primary())
    val onPrimary = argb(dc.onPrimary())
    val primaryContainer = argb(dc.primaryContainer())
    val onPrimaryContainer = argb(dc.onPrimaryContainer())
    val secondary = argb(dc.secondary())
    val onSecondary = argb(dc.onSecondary())
    val secondaryContainer = argb(dc.secondaryContainer())
    val onSecondaryContainer = argb(dc.onSecondaryContainer())
    val tertiary = argb(dc.tertiary())
    val onTertiary = argb(dc.onTertiary())
    val tertiaryContainer = argb(dc.tertiaryContainer())
    val onTertiaryContainer = argb(dc.onTertiaryContainer())
    val background = argb(dc.background())
    val onBackground = argb(dc.onBackground())
    val surface = argb(dc.surface())
    val onSurface = argb(dc.onSurface())
    val surfaceVariant = argb(dc.surfaceVariant())
    val onSurfaceVariant = argb(dc.onSurfaceVariant())
    val error = argb(dc.error())
    val onError = argb(dc.onError())
    val outline = argb(dc.outline())
    val outlineVariant = argb(dc.outlineVariant())
    return if (dark) {
        darkColorScheme(
            primary = primary, onPrimary = onPrimary,
            primaryContainer = primaryContainer, onPrimaryContainer = onPrimaryContainer,
            secondary = secondary, onSecondary = onSecondary,
            secondaryContainer = secondaryContainer, onSecondaryContainer = onSecondaryContainer,
            tertiary = tertiary, onTertiary = onTertiary,
            tertiaryContainer = tertiaryContainer, onTertiaryContainer = onTertiaryContainer,
            background = background, onBackground = onBackground,
            surface = surface, onSurface = onSurface,
            surfaceVariant = surfaceVariant, onSurfaceVariant = onSurfaceVariant,
            error = error, onError = onError,
            outline = outline, outlineVariant = outlineVariant,
        )
    } else {
        lightColorScheme(
            primary = primary, onPrimary = onPrimary,
            primaryContainer = primaryContainer, onPrimaryContainer = onPrimaryContainer,
            secondary = secondary, onSecondary = onSecondary,
            secondaryContainer = secondaryContainer, onSecondaryContainer = onSecondaryContainer,
            tertiary = tertiary, onTertiary = onTertiary,
            tertiaryContainer = tertiaryContainer, onTertiaryContainer = onTertiaryContainer,
            background = background, onBackground = onBackground,
            surface = surface, onSurface = onSurface,
            surfaceVariant = surfaceVariant, onSurfaceVariant = onSurfaceVariant,
            error = error, onError = onError,
            outline = outline, outlineVariant = outlineVariant,
        )
    }
}

private fun lightScheme(context: Context, family: ThemeFamily): ColorScheme =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        dynamicLightColorScheme(context)
    } else if (family == ThemeFamily.MATERIAL_YOU) {
        // Below 31 the system palette does not exist — the scheme
        // comes from the wallpaper seed through SchemeTonalSpot
        // (a grey seed when the wallpaper gives none, e.g. a live
        // wallpaper). Untested on device (Robert's Pixel 10a is
        // API 36) — implemented anyway, per the plan.
        schemeFromSeed(wallpaperSeedArgb(context) ?: 0xFF616161.toInt(), dark = false)
    } else {
        // Neutral grey fallback (§3) — no dynamic colour below Android 12.
        lightColorScheme(
            primary = Color(0xFF616161),
            secondary = Color(0xFF757575),
            tertiary = Color(0xFF8A8A8A),
            background = Color(0xFFF5F4F1),
            surface = Color(0xFFF5F4F1),
            surfaceVariant = Color(0xFFE6E4E0),
        )
    }

private fun darkScheme(context: Context, family: ThemeFamily): ColorScheme {
    val base = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        dynamicDarkColorScheme(context)
    } else if (family == ThemeFamily.MATERIAL_YOU) {
        schemeFromSeed(wallpaperSeedArgb(context) ?: 0xFF9E9E9E.toInt(), dark = true)
    } else {
        darkColorScheme(
            primary = Color(0xFF9E9E9E),
            secondary = Color(0xFF8A8A8A),
            tertiary = Color(0xFF757575),
        )
    }
    // True black for P-OLED (§3): the background and the lowest
    // surfaces are pure black; raised surfaces are near-black
    // (#0A0A0A / #121212). The dynamic accent stays as the system
    // derived it — only the surfaces go black.
    return base.copy(
        background = Color.Black,
        surface = Color.Black,
        surfaceVariant = Color(0xFF0A0A0A),
        surfaceContainerLowest = Color.Black,
        surfaceContainerLow = Color(0xFF0A0A0A),
        surfaceContainer = Color(0xFF121212),
        surfaceContainerHigh = Color(0xFF121212),
        surfaceContainerHighest = Color(0xFF1A1A1A),
    )
}

fun ottoColorScheme(context: Context, dark: Boolean, family: ThemeFamily = ThemeFamily.NEUTRAL): ColorScheme =
    if (dark) darkScheme(context, family) else lightScheme(context, family)

/**
 * Otto's theme wrapper: the MaterialTheme for the home screen, the
 * Settings page and the pre-home screens. A settings change
 * re-composes the scheme (HomeScreen owns the settings state), so
 * switching Light/Dark/Follow system takes effect at once.
 * P5.19 (D112, app-wide): the font lives here too — the resolved
 * family becomes the typography's default, so EVERY Text that does
 * not set its own fontFamily inherits it (Settings, menus, sheets,
 * Done pill, rail, dock, drawer). The explicit fontFamily params
 * (canvas labels, clock) pass the same resolved family and agree.
 */
/**
 * P5.19 (D112): the theme-level font. Material3 1.3.0's Typography
 * has NO defaultFontFamily parameter (verified against the 1.3.0
 * sources jar), so the family is applied by copying every default
 * text style with the resolved family — sizes, weights and spacing
 * stay exactly as the tokens define them.
 */
private fun typographyWithFont(fontFamily: FontFamily): Typography {
    val base = Typography()
    fun TextStyle.withFamily() = copy(fontFamily = fontFamily)
    return base.copy(
        displayLarge = base.displayLarge.withFamily(),
        displayMedium = base.displayMedium.withFamily(),
        displaySmall = base.displaySmall.withFamily(),
        headlineLarge = base.headlineLarge.withFamily(),
        headlineMedium = base.headlineMedium.withFamily(),
        headlineSmall = base.headlineSmall.withFamily(),
        titleLarge = base.titleLarge.withFamily(),
        titleMedium = base.titleMedium.withFamily(),
        titleSmall = base.titleSmall.withFamily(),
        bodyLarge = base.bodyLarge.withFamily(),
        bodyMedium = base.bodyMedium.withFamily(),
        bodySmall = base.bodySmall.withFamily(),
        labelLarge = base.labelLarge.withFamily(),
        labelMedium = base.labelMedium.withFamily(),
        labelSmall = base.labelSmall.withFamily(),
    )
}

@Composable
fun OttoTheme(
    themeMode: ThemeMode = ThemeMode.FOLLOW,
    themeFamily: ThemeFamily = ThemeFamily.NEUTRAL,
    strength: ColourStrength = ColourStrength.STANDARD,
    // P5.25 (D98, plan §6 step 6): the wallpaper version — it
    // bumps on every ON_RESUME wallpaper reload (HomeScreen's
    // rememberWallpaperBitmap), so a wallpaper change re-resolves
    // the scheme AND the kit without a restart. Live-wallpaper
    // scheme resolution is unproven on device (the system is
    // supposed to derive the palette from the live wallpaper, but
    // Robert uses a static wallpaper, so it is unverified).
    themeVersion: Int = 0,
    fontFamily: FontFamily = FontFamily.Default,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val systemDark = isSystemInDarkTheme()
    val dark = effectiveDark(themeMode, systemDark)
    val scheme = remember(themeMode, themeFamily, dark, themeVersion) {
        ottoColorScheme(context, dark, themeFamily)
    }
    // P5.25 (D98): the frost kit, resolved once per theme change
    // from the same scheme — the seed is the dynamic scheme's
    // primary on API 31+, the WallpaperManager primary colour
    // below 31 (where the scheme itself was built from it).
    // The neutral family ignores the seed entirely (ThemeKit).
    val kit = remember(scheme, themeFamily, strength, themeVersion) {
        val seedArgb = if (themeFamily == ThemeFamily.MATERIAL_YOU) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                scheme.primary.toArgb()
            } else {
                wallpaperSeedArgb(context) ?: scheme.primary.toArgb()
            }
        } else {
            0
        }
        resolveOttoKit(dark, themeFamily, strength, seedArgb, scheme.primary, scheme.primaryContainer)
    }
    val typography = remember(fontFamily) { typographyWithFont(fontFamily) }
    CompositionLocalProvider(LocalOttoKit provides kit) {
        MaterialTheme(colorScheme = scheme, typography = typography, content = content)
    }
}
