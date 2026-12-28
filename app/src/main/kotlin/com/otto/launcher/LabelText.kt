package com.otto.launcher

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The ONE shared app-icon label (P5.21, D136/D137) — canvas, drawer
 * and folder tiles all render through here, so a label reads the
 * same everywhere.
 *
 * D137 revises D127's two-line branch (P5.16): names of 15+ characters
 * NO LONGER wrap to two lines. Every label is a single line that
 * shrinks to fit (down to 0.75x) and then truncates with an ellipsis
 * — never two lines, never wrapped.
 *
 * D136: the rendered Text carries a very light, faint shadow
 * (offset 1dp down, 2dp blur, 0.30 alpha) — Black on light labels,
 * White on dark ones, picked from the label colour's luminance. The
 * no-shadow-under-frost rule is about shadows under translucent
 * frost PANELS, not text — this does not conflict with it.
 * P5.22 (D136 fix): the offset and blur are REAL dp, converted
 * through LocalDensity — the P5.21 code passed raw pixels (1f/2f),
 * which on the Pixel 10a (~2.6x) was ~0.7dp of blur and invisible.
 *
 * D144 (P5.22): NO shrinking any more — the font size is the same
 * on every label (Robert changed his mind on the shrink-to-fit).
 * A long label truncates with an ellipsis at the full size instead
 * of shrinking. Single line, never wrap. The measurer is gone:
 * the Text truncates at the cell width on its own (maxLines = 1,
 * Ellipsis), and the cell containment holds because the label
 * never exceeds its own cell's width.
 *
 * P5.17 (letterSpacing, carried over from CanvasLabelText): the
 * letterSpacing is 0.5.sp, the same on every label now that
 * nothing shrinks.
 */
@Composable
fun AppLabelText(
    text: String,
    color: Color,
    fontFamily: FontFamily,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    // D144: no shrinking — every label renders at the full size,
    // and a long one truncates with an ellipsis (maxLines = 1).
    // D136: the faint shadow — Black on light labels, White on dark.
    // P5.22: real dp, not raw pixels — the P5.21 offset (0f, 1f)
    // and blur (2f) were pixels, ~0.7dp of blur on the Pixel 10a.
    val shadowColor = if (color.luminance() > 0.5f) {
        Color.Black.copy(alpha = 0.30f)
    } else {
        Color.White.copy(alpha = 0.30f)
    }
    Text(
        text = text,
        color = color,
        fontSize = fontSize,
        letterSpacing = 0.5.sp,
        fontFamily = fontFamily,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
        style = TextStyle(
            shadow = Shadow(
                color = shadowColor,
                offset = Offset(0f, with(density) { 1.dp.toPx() }),
                blurRadius = with(density) { 2.dp.toPx() },
            ),
        ),
        modifier = Modifier.fillMaxWidth().then(modifier),
    )
}
