package com.otto.launcher

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Notification badges (D44, P5.19): unread counts in Otto's frosted
 * language — a frosted dot with the count in the kit glyph colour,
 * NEVER the stock red dot. One shared resolver serves every icon
 * surface (drawer, rail, dock, canvas).
 *
 * The counts live in [NotificationBadges]: the listener service
 * refreshes them from the system's active notifications whenever
 * one posts or clears, and HomeScreen collects the flow and threads
 * the map down to the four surfaces. No count is ever stored on
 * disk — the system is the source of truth, so a restart re-reads
 * it on connect.
 */
object NotificationBadges {
    private val _counts = MutableStateFlow<Map<String, Int>>(emptyMap())

    /** Unread notification count per package name. */
    val counts: StateFlow<Map<String, Int>> = _counts

    // P101 (D159): the notification pill's data — the two most
    // recently posted packages (by postTime, most recent first)
    // and the total unread count. Package names and counts only —
    // no notification content is kept, anywhere.
    private val _recent = MutableStateFlow<List<String>>(emptyList())

    /** The two packages behind the two most recent notifications. */
    val recent: StateFlow<List<String>> = _recent

    private val _total = MutableStateFlow(0)

    /** The total unread notification count (all packages). */
    val total: StateFlow<Int> = _total

    // P132 (F76): hidden notifications never badge. Group
    // summaries duplicate their children, foreground-service
    // notifications are plumbing (the Flow pill that survived a
    // clear shade), and importance NONE/MIN notifications are
    // not shown in the shade at all. Real ongoing notifications
    // at LOW importance or above (calls, navigation, media) and
    // every clearable notification still count. The ranking map
    // is read by the listener service (currentRanking) and
    // passed in; when it is absent, or a key misses in it, the
    // flag filters still apply and the notification is kept —
    // a ranking race must never hide a real notification.
    fun update(
        notifications: Array<StatusBarNotification>,
        rankingMap: NotificationListenerService.RankingMap?,
    ) {
        val map = HashMap<String, Int>()
        var total = 0
        val latest = HashMap<String, Long>()
        val ranking = NotificationListenerService.Ranking()
        for (sbn in notifications) {
            val pkg = sbn.packageName ?: continue
            val flags = sbn.notification?.flags ?: 0
            if (flags and Notification.FLAG_GROUP_SUMMARY != 0) continue
            if (flags and Notification.FLAG_FOREGROUND_SERVICE != 0) continue
            if (rankingMap != null && rankingMap.getRanking(sbn.key, ranking)) {
                val importance = ranking.importance
                if (importance == NotificationManager.IMPORTANCE_NONE ||
                    importance == NotificationManager.IMPORTANCE_MIN
                ) {
                    continue
                }
            }
            map[pkg] = (map[pkg] ?: 0) + 1
            total++
            val posted = sbn.postTime
            if (posted > (latest[pkg] ?: 0L)) latest[pkg] = posted
        }
        _counts.value = map
        _total.value = total
        _recent.value = latest.entries
            .sortedByDescending { it.value }
            .take(2)
            .map { it.key }
    }
}

/**
 * The listener service (D44): declared in the manifest with
 * BIND_NOTIFICATION_LISTENER_SERVICE; the user grants access in
 * Settings (notification access). It reads nothing but the active
 * notification list — no content is kept, only per-package counts.
 */
class OttoNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() {
        refresh()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        refresh()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        refresh()
    }

    override fun onNotificationRankingUpdate(
        rankingMap: NotificationListenerService.RankingMap?,
    ) {
        refresh()
    }

    private fun refresh() {
        // P132 (F76): currentRanking must be read here, in the
        // service; a failure to read it degrades to the flag
        // filters alone rather than skipping the refresh.
        val rankingMap = runCatching { currentRanking }.getOrNull()
        runCatching {
            NotificationBadges.update(activeNotifications ?: emptyArray(), rankingMap)
        }
    }
}

/** Whether the user granted Otto notification access (Settings grant). */
fun hasNotificationAccess(context: Context): Boolean =
    NotificationManagerCompat.getEnabledListenerPackages(context)
        .contains(context.packageName)

/**
 * The shared badge resolver: the unread count for one component id
 * ("package/class"). The package is the component before the slash.
 */
fun badgeCountFor(counts: Map<String, Int>, componentId: String): Int =
    counts[componentId.substringBefore('/')] ?: 0

/** A folder's badge is the sum of its members' counts. */
fun badgeCountForFolder(counts: Map<String, Int>, memberIds: List<String>): Int =
    memberIds.sumOf { badgeCountFor(counts, it) }

/**
 * The dock's badge (P5.22, item 2 — Robert's suggestion,
 * specifically for these notification counters): the dock just
 * gets the NUMBER, no shape. The frosted square looked awful on
 * the dock's pills and half-discs — a bare count in the kit glyph
 * colour, 11sp Bold, reads cleanly against the frost without
 * fighting the button's own shape. Nothing renders for a zero
 * count. P5.24: the call sites anchor it to the ICON, not the
 * button's top-end corner — its left edge 2dp right of the icon's
 * right edge, vertically centred on the icon, lifted 2dp — so it
 * hugs the icon's upper-right instead of sitting low in the corner.
 */
@Composable
fun BadgeNumber(count: Int, isDark: Boolean, modifier: Modifier = Modifier) {
    if (count <= 0) return
    val glyph = if (isDark) Frost.DarkGlyph else Frost.LightGlyph
    Text(
        text = if (count > 99) "99+" else count.toString(),
        color = glyph,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        modifier = modifier,
    )
}
/**
 * The badge dot itself: a small frosted SQUARE with the count, in
 * the kit's fill/border/glyph — never red, never the stock dot.
 * P5.20 (D44 badge style, Robert's P5.19 re-test): the badge was a
 * wide rounded rectangle (CircleShape + 5dp horizontal padding —
 * a vertical pill in the screenshots). It is now a SHORTER
 * rounded-corner square — 18dp minimum on both sides, 6dp corners
 * — and the number is 11sp Bold so it stays easy to read at every
 * count, including two digits and 99+. Nothing renders for a zero
 * count.
 *
 * P5.25 (badge corner, PERFECTED — Robert's P5.24 re-test:
 * "Almost but not quite. Needs to be perfected."): the P5.24
 * shape passed the tile's radius as the top-end radius but kept
 * the other three corners at 6dp — and Compose/Skia CLAMPS a
 * RoundedCornerShape when adjacent radii exceed the box edge:
 * topEnd (~17dp) + topStart (6dp) = ~23dp > the badge's ~18dp
 * width, and topEnd + bottomEnd (6dp) > its ~19dp height, so the
 * rendered top-end radius was scaled DOWN to ~13dp, not the
 * tile's ~17dp. That was the "almost but not quite". The fix:
 * when the top-end radius is a tile-match radius (above the
 * uniform 6dp), the other three corners go to 0dp — then no edge
 * sum can exceed the box, so no scaling can occur, and the size
 * floor is raised to the radius itself, so the single radius
 * always fits the box (whatever the mock scale). The rendered
 * top-end radius is then EXACTLY the tile's radius, provably:
 * one non-zero radius R <= min(width, height) cannot be
 * clamped. The badge keeps its ~18dp size; its other corners
 * are square on the rail badge only (they sit inside the tile,
 * where the top-end corner IS the tile's corner). Canvas/drawer
 * badges keep the uniform 6dp on all four corners.
 *
 * P5.26 (item 1 — Robert's P5.25 re-test: "Much closer. Bottom
 * left corner of badge should be rounded and it's done."): the
 * bottom-left (bottomStart) corner was 0dp — square — while the
 * top-right now matches the tile. It goes to 6dp, the uniform
 * badge radius: the edge sums stay provably under the box
 * (topStart 0 + bottomStart 6 <= height; bottomStart 6 +
 * bottomEnd 0 <= width), so Skia still cannot clamp the
 * top-end radius, and the bottom-left now reads rounded like
 * the other small corners. Top-right and the rail are untouched.
 *
 * Placement: the dot is drawn at its parent Box's TopEnd corner,
 * flush, with NO offset of its own. Two placements exist, and they
 * are not interchangeable — the P5.22 straddle offset (9.dp out,
 * -9.dp up) was removed from the rail in P5.23 because it only
 * works where the parent Box is unclipped:
 * - Unclipped parent (canvas app icon, canvas folder, drawer
 *   AppCell, drawer-folders folder tile): the call site straddles
 *   the corner with `.offset(x = 9.dp, y = -9.dp)`, half over the
 *   icon, half over the wallpaper, so the dot reads as coming out
 *   of the corner.
 * - Clipped parent (the rail tile: its Box clips to the tile
 *   shape): the dot sits INSIDE an unclipped wrapper Box around
 *   the tile, aligned TopEnd with no offset — a straddle there
 *   pushes the dot half outside the tile, and the tile's own clip
 *   shears it, cutting the number away (Robert's P5.22 re-test:
 *   the rail number was not even visible).
 */
@Composable
fun BadgeDot(count: Int, isDark: Boolean, modifier: Modifier = Modifier, topEndRadius: Dp = 6.dp) {
    if (count <= 0) return
    val fill = LocalOttoKit.current.fill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val glyph = if (isDark) Frost.DarkGlyph else Frost.LightGlyph
    // P5.25 (badge corner, PERFECTED — see the KDoc above): a
    // tile-match radius (above the uniform 6dp) gets 0dp competing
    // corners, so Skia cannot scale the top-end radius down; the
    // uniform badge keeps 6dp on all four corners.
    // P5.26 (item 1): bottomStart is 6dp, not 0dp — the
    // bottom-left corner is rounded (Robert's P5.25 re-test);
    // the edge sums (0 + 6, 6 + 0) stay under the box, so the
    // top-end radius still cannot be clamped.
    val shape = if (topEndRadius > 6.dp) {
        RoundedCornerShape(topStart = 0.dp, topEnd = topEndRadius, bottomEnd = 0.dp, bottomStart = 6.dp)
    } else {
        RoundedCornerShape(topStart = 6.dp, topEnd = topEndRadius, bottomEnd = 6.dp, bottomStart = 6.dp)
    }
    Box(
        modifier = modifier
            .sizeIn(minWidth = maxOf(18.dp, topEndRadius), minHeight = maxOf(18.dp, topEndRadius))
            .clip(shape)
            .background(fill)
            .border(1.dp, border, shape)
            .padding(horizontal = 3.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (count > 99) "99+" else count.toString(),
            color = glyph,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}
