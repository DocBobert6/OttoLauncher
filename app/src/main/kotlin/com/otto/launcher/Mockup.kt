package com.otto.launcher

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Mockup proportions (PLAN.md §5, mockup.html): the mockup screen is 340px
 * wide, and every mockup size is a fraction of that width. P1 sized the
 * dock and rail in fixed dp copied straight from mockup px, so on a real
 * phone (Pixel 10a: 411dp wide) everything rendered ~17% small with gaps
 * ~48% wide (P1 device checklist, 2026-12-01). Scale every mockup size by
 * the real screen width so the layout keeps the mockup's proportions on
 * any phone — never hardcode the mockup's 340px math as dp.
 */
object Mockup {
    /** Mockup screen width in px. */
    const val SCREEN_WIDTH = 340f
}

/** Scale factor: real screen width ÷ mockup screen width (340px). */
fun mockScale(maxWidth: Dp): Float = maxWidth.value / Mockup.SCREEN_WIDTH

/** A mockup pixel size, scaled to the real screen width. */
fun Float.mock(px: Int): Dp = (px * this).dp
