@file:OptIn(ExperimentalHazeApi::class, ExperimentalFoundationApi::class)

package com.otto.launcher

import android.graphics.Typeface
import android.text.format.DateFormat
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeState
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * P5 (D73): the font choice as a Compose font family — the clock and
 * the app labels (clock, canvas, drawer) all read this one mapping.
 * P5.19 (D112, app-wide): CUSTOM resolves to the imported font
 * (CustomFontStore); a missing or malformed custom font falls back
 * to Default — never a crash, never a blank face.
 * P5.26 (Satoshi): DEFAULT is Otto's bundled default — Satoshi,
 * Regular 400 for body/labels, Medium 500 for clock/headings
 * (resolved by weight from the one family). SYSTEM is the device
 * font (FontFamily.Default). The Satoshi files are font resources
 * (res/font), downloaded from Fontshare at build time and verified
 * by SHA-256 — they are never committed to the repo (licence: no
 * redistribution). The family name stays "Satoshi"; there is no
 * "Satoshi" option (offering it as a selectable font is forbidden).
 */
val SatoshiFontFamily: FontFamily
    get() = FontFamily(
        Font(R.font.satoshi_regular, FontWeight.Normal),
        Font(R.font.satoshi_medium, FontWeight.Medium),
    )

fun fontFamilyFor(choice: FontChoice, customTypeface: Typeface? = null): FontFamily = when (choice) {
    FontChoice.DEFAULT -> SatoshiFontFamily
    FontChoice.SYSTEM -> FontFamily.Default
    FontChoice.SERIF -> FontFamily.Serif
    FontChoice.MONO -> FontFamily.Monospace
    FontChoice.CUSTOM -> if (customTypeface != null) FontFamily(customTypeface) else SatoshiFontFamily
}

/**
 * Clock (D8, PLAN.md §5): large digital time in the frosted box, date below
 * the time. Ticks every second, aligned to the wall-clock second.
 *
 * P4.1 wires the Settings choices (D8/D22) — the parameters below, all
 * from the Rust settings store via HomeScreen. Before P4.1 these were
 * system defaults only (flagged in the P1 report): 24h/12h from the
 * system setting, date shown, full format "Tuesday, 1 December", box
 * on. The defaults below preserve exactly that behaviour:
 * - timeFormat SYSTEM = DateFormat.is24HourFormat (24h or 12h),
 * - date SHOWN, full format,
 * - box background ON.
 *
 * Position ~62dp from the top, ~18dp from the left (set by the caller);
 * time 44sp light, date 13sp. The top was 48dp in P1 — nudged down in
 * P1.1 (fix 5) so the box clears the centred camera hole punch.
 */
@Composable
fun ClockBox(
    hazeState: HazeState,
    isDark: Boolean,
    modifier: Modifier = Modifier,
    // P3.3 (D20): the time and the date are tappable, each opening its
    // own app — time → Clock, date → Calendar. They are separate taps
    // on the two texts, not one tap on the whole box, so a tap on the
    // box's empty padding does nothing.
    onTimeClick: () -> Unit = {},
    onDateClick: () -> Unit = {},
    // P5.19 (D131): long-press the clock to replace it with a widget.
    // A plain clickable() claims no long-press, so the column's
    // combinedClickable below is what fires — the time/date taps
    // above are untouched.
    onLongPress: () -> Unit = {},
    // P4.1 (D8/D22): the Settings choices — box background on/off,
    // 24h/12h (or follow the system), date on/off, and the date
    // format (full "Tuesday, 1 December", short "Tue, 1 Dec",
    // numeric "01/12/2026", US "Dec 1, 2026").
    boxOn: Boolean = true,
    timeFormat: ClockTimeFormat = ClockTimeFormat.SYSTEM,
    dateOn: Boolean = true,
    dateFormat: DateFormatChoice = DateFormatChoice.FULL,
    // P5 (D73): the font choice — the clock and the app labels.
    fontFamily: FontFamily = FontFamily.Default,
    // P111 (F52): the clock's vertical padding — 8.dp rail-off
    // (thinner card, same width), 12.dp rail-on (unchanged).
    // Animated on the shared 300 ms tween by HomeScreen.
    verticalPadding: Dp = 12.dp,
) {
    val context = LocalContext.current
    // P2.4: the frost kit follows the SYSTEM THEME, not the wallpaper —
    // in dark mode on a light wallpaper the box is dark frosted glass
    // (with the more see-through P2.4 dark fill, so it reads as glass,
    // not a slab), in light mode it is light. The P2.3 wallpaper-driven
    // selection is removed: it read a remembered state defaulting to
    // dark, so the box stayed dark in every mode and the app looked
    // stuck in dark mode. The whole kit (fill, border, glyph) follows
    // the fill — a light fill with a light glyph would be unreadable.
    // Same blur, same border language, same values: only which kit is
    // selected changes. P4.1: the selector is the EFFECTIVE theme
    // (Settings theme mode + system theme, via HomeScreen's isDark),
    // not the raw system theme — a forced Light/Dark theme drives the
    // kit exactly as the system theme did.
    // P5.25 (D98): the fill comes from the resolved kit
    // (seed-tinted in Material You, today's constants in
    // Neutral); the border and glyph stay the neutral kit
    // constants, in every family.
    val fill = LocalOttoKit.current.fill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val glyph = if (isDark) Frost.DarkGlyph else Frost.LightGlyph
    val is24Hour = when (timeFormat) {
        ClockTimeFormat.SYSTEM -> DateFormat.is24HourFormat(context)
        ClockTimeFormat.H24 -> true
        ClockTimeFormat.H12 -> false
    }

    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000L - (System.currentTimeMillis() % 1000L))
            now = LocalDateTime.now()
        }
    }
    val timeText = remember(now, is24Hour) {
        val pattern = if (is24Hour) "HH:mm" else "h:mm a"
        now.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
    }
    val datePattern = when (dateFormat) {
        DateFormatChoice.FULL -> "EEEE, d MMMM"
        DateFormatChoice.SHORT -> "EEE, d MMM"
        DateFormatChoice.NUMERIC -> "dd/MM/yyyy"
        DateFormatChoice.US -> "MMM d, yyyy"
    }
    val dateText = remember(now, datePattern) {
        now.format(DateTimeFormatter.ofPattern(datePattern, Locale.getDefault()))
    }

    val shape = RoundedCornerShape(12.dp)
    // P4.1 (D8): with the box background off, the frost + border go
    // away entirely — the time and date float on the wallpaper, no
    // box at all. The padding stays, so the text sits in the same place.
    val boxModifier = if (boxOn) {
        modifier
            // P2.5: NO .shadow() here — the clock box showed the same
            // inset-shape mechanism as the dock buttons, smaller: a
            // ~26px dark band at its top on a light wallpaper (4dp
            // elevation; Talk 6dp → ~33px, centre 8dp → ~51px). The
            // shadow darkens the backdrop under the translucent frost,
            // so it read as a dark band with a brighter inset below.
            // Removing the shadow removes it; depth comes from the
            // border + frost, not a shadow. Do NOT re-add a shadow under
            // a translucent frost (Dock.kt PressDip has the full root
            // cause). The mockup's 0 4px 16px shadow is not reproduced
            // on device for this reason.
            .clip(shape)
            .frost(hazeState, fill)
            .border(1.dp, border, shape)
    } else {
        modifier
    }
    Column(
        modifier = boxModifier
            // Mockup: padding 14px 20px 12px.
            .padding(horizontal = 20.dp, vertical = verticalPadding)
            // P5.19 (D131): the long-press lives on the whole box —
            // time and date keep their own taps (above).
            .combinedClickable(onClick = {}, onLongClick = onLongPress),
    ) {
        Text(
            text = timeText,
            color = glyph,
            fontSize = 44.sp,
            fontFamily = fontFamily,
            // P5.26 (Satoshi): the clock renders in Medium — the
            // plan's mapping (Regular looks thin over wallpaper
            // at display sizes). Was Light, which with a
            // two-weight family would resolve to Regular, not
            // Medium.
            fontWeight = FontWeight.Medium,
            letterSpacing = 1.sp,
            lineHeight = 44.sp,
            // P3.3 (D20): the time opens the Clock app.
            modifier = Modifier.clickable(onClick = onTimeClick),
        )
        if (dateOn) {
            Text(
                text = dateText,
                color = glyph.copy(alpha = 0.92f),
                fontSize = 13.sp,
                fontFamily = fontFamily,
                // P3.3 (D20): the date opens the Calendar app.
                modifier = Modifier.padding(top = 6.dp).clickable(onClick = onDateClick),
            )
        }
    }
}
