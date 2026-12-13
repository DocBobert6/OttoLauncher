package com.otto.launcher

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState
import java.util.Date

/**
 * Suggestions trace diagnostics (P5.26, item 2): the last
 * suggestions trace, readable on the phone. Robert cannot do
 * logcats, so the same block the logcat trace carries — the mode,
 * whether the rankers diverge, per-app usage (last used, total
 * time, launch count), BOTH rankers' orders, the mode actually
 * applied, and the final row — is shown here, on its own page
 * under Home & drawer, following the Haptics sync diagnostics
 * pattern (D133). The logcat trace stays; this is the on-phone
 * copy. Nothing here is a setting — it is a readout, and it is
 * empty until the first ranking runs (suggestions on, drawer
 * opened, or the order changed).
 */
@Composable
fun SuggestionsTraceContent(
    hazeState: HazeState,
    isDark: Boolean,
    textColor: Color,
    mutedColor: Color,
) {
    val context = LocalContext.current
    val trace by SuggestionsTraceStore.last.collectAsState()
    Column {
        Text(
            text = "Suggestions trace",
            color = textColor,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = "The last ranking Otto computed: which mode ran, whether the two rankers disagree, how much each app was used, both rankers' orders, and the row that was shown.",
            color = mutedColor,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 2.dp),
        )
        Spacer(modifier = Modifier.height(12.dp))
        val t = trace
        if (t == null) {
            Text(
                text = "No trace yet. Turn suggestions on and open the drawer — or change the suggestions order — and the next ranking captures a trace here.",
                color = textColor,
                fontSize = 14.sp,
            )
        } else {
            Text(
                text = "Captured ${DateFormat.getTimeFormat(context).format(Date(t.capturedAtMs))}",
                color = mutedColor,
                fontSize = 13.sp,
            )
            Spacer(modifier = Modifier.height(8.dp))
            TraceLine(
                label = "Mode",
                value = when (t.mode) {
                    SuggestionsMode.MOST_USED -> "Most used"
                    SuggestionsMode.RECENTLY_USED -> "Recently used"
                },
                textColor = textColor,
            )
            TraceLine(
                label = "New apps first",
                value = if (t.newAppsFirst) "on" else "off",
                textColor = textColor,
            )
            TraceLine(
                label = "Rankers diverge",
                value = if (t.rankersDiverge) "yes" else "no",
                textColor = textColor,
            )
            TraceLine(
                label = "Top 5 diverge",
                value = if (t.top5Diverge) "yes" else "no",
                textColor = textColor,
            )
            Spacer(modifier = Modifier.height(12.dp))
            TraceSection(title = "Per-app usage", textColor = textColor)
            if (t.perApp.isEmpty()) {
                Text(
                    text = "No usage in the last 7 days.",
                    color = textColor,
                    fontSize = 14.sp,
                )
            } else {
                for (app in t.perApp) {
                    val lastUsed = if (app.lastUsedMs > 0) {
                        val hoursAgo = (t.capturedAtMs - app.lastUsedMs) / 3_600_000.0
                        "last used ${"%.1f".format(hoursAgo)}h ago"
                    } else {
                        "never used"
                    }
                    Text(
                        text = "${app.label} — $lastUsed, ${app.totalMs / 60_000} min total, ${app.launches} launches",
                        color = textColor,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            val labelFor: (String) -> String = { pkg ->
                t.perApp.firstOrNull { it.pkg == pkg }?.label ?: pkg
            }
            TraceSection(title = "Recently used order", textColor = textColor)
            TraceOrder(order = t.recentOrder, labelFor = labelFor, textColor = textColor)
            TraceSection(title = "Most used order", textColor = textColor)
            TraceOrder(order = t.mostUsedOrder, labelFor = labelFor, textColor = textColor)
            TraceSection(
                title = "Applied (${
                    when (t.mode) {
                        SuggestionsMode.MOST_USED -> "Most used"
                        SuggestionsMode.RECENTLY_USED -> "Recently used"
                    }
                })",
                textColor = textColor,
            )
            TraceOrder(order = t.appliedOrder, labelFor = labelFor, textColor = textColor)
            TraceSection(title = "Final row", textColor = textColor)
            TraceOrder(order = t.row, labelFor = labelFor, textColor = textColor)
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "A new app that has never been used appears at the front only while new-apps-first is on; once it has been opened it falls into its normal ranking (D148).",
                color = mutedColor,
                fontSize = 13.sp,
            )
        }
    }
}

@Composable
private fun TraceLine(label: String, value: String, textColor: Color) {
    Text(
        text = "$label: $value",
        color = textColor,
        fontSize = 14.sp,
        modifier = Modifier.padding(top = 2.dp),
    )
}

@Composable
private fun TraceSection(title: String, textColor: Color) {
    Text(
        text = title,
        color = textColor,
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
    )
}

@Composable
private fun TraceOrder(order: List<String>, labelFor: (String) -> String, textColor: Color) {
    Text(
        text = if (order.isEmpty()) "—" else order.joinToString(", ") { labelFor(it) },
        color = textColor,
        fontSize = 14.sp,
        modifier = Modifier.padding(bottom = 4.dp),
    )
}
