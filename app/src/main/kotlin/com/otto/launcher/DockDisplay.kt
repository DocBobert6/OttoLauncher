package com.otto.launcher

/**
 * Dock display modes (P3.1, D6/D34/D35, PLAN.md §7): how a dock button
 * shows what it is set to. The mode is GLOBAL — one mode for the whole
 * dock, chosen in Settings (P4.1). P3.1 implements all three modes with
 * ICON as the default; there is no UI to change the mode until P4.1, so
 * the label and no-icon modes are built but unselectable in P3.1 — they
 * are device-tested in P4.1's checklist, not P3.1's (Robert's word:
 * "Remember to test then").
 *
 * - ICON: the assigned app's icon inside the button shape (the default).
 *   Talk, when set to Phone, keeps the handset glyph and the centre
 *   button keeps the grid glyph (decided Robert 2026-12-01 — the
 *   glyphs stay; the dialer app's icon varies by phone and would look
 *   inconsistent clipped into the semicircle, and the centre has no app
 *   to show anyway).
 * - LABEL: the button shows the assigned app's label only, inside the
 *   button — never below it, so the circle never stretches.
 * - NO_ICON (D34): just the frosted button shape — no icon, no label.
 *
 * D35: the centre button alone can be set to no icon, independently of
 * the others — Dock takes a separate centreNoIcon flag for that.
 */
enum class DockDisplayMode {
    ICON,
    LABEL,
    NO_ICON,
}

/**
 * The display label for a slot's [target] (P3.1, LABEL mode): the
 * assigned app's label, or the short label of an action target
 * ("Lock", "Apps"), or [defaultLabel] when the slot is unassigned
 * (Talk defaults to "Phone", the centre to "Apps"; the empty button
 * and the softkeys have no default label — null there means the button
 * shows nothing of its own in label mode). Null when the app was
 * uninstalled since it was picked and there is no default to fall
 * back to.
 */
fun dockLabelForTarget(
    target: String?,
    appById: Map<String, DrawerApp>,
    defaultLabel: String?,
): String? {
    return when {
        target == null -> defaultLabel
        AssignmentTargets.isApp(target) -> {
            val id = AssignmentTargets.appId(target)
            appById[id]?.label ?: defaultLabel
        }
        target == AssignmentTargets.LOCK -> "Lock"
        target == AssignmentTargets.DRAWER -> "Apps"
        else -> defaultLabel
    }
}

/**
 * D6: on the 32px semicircles a label longer than 6 characters falls
 * back to its initial — the full name doesn't fit in the half-disc.
 * The same rule is used for the 44px softkey pills (a judgment call:
 * the pill is only 44px wide and 18px tall, so a full label cannot
 * fit legibly there either; the centre's 80px circle shows the full
 * label, ellipsised if it ever overflows).
 */
fun semicircleLabel(label: String): String =
    if (label.length > 6) label.first().toString() else label
