package com.otto.launcher

import android.content.Intent
import android.os.SystemClock
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * One feed trace event: what happened, and when (wall time, so the
 * shared trace reads against the clock on the phone).
 */
data class FeedTraceEvent(val text: String, val atMs: Long = System.currentTimeMillis())

/**
 * The feed trace store (P123 §3.1): the last feed events, readable
 * on the phone. Model: SuggestionsTraceStore (P5.26) — a StateFlow
 * trace store + an on-phone page. Robert cannot do logcats, so the
 * feed's live state has to be visible in Settings instead of a
 * blank page and a guess. The store caps at 100 events (P125,
 * R6 — 20 evicted the discriminating events within seconds); the
 * oldest evict first. Nothing here is a setting — it is a readout,
 * and it is empty until the first feed event is recorded.
 */
object FeedTraceStore {
    private val _events = MutableStateFlow<List<FeedTraceEvent>>(emptyList())
    val events: StateFlow<List<FeedTraceEvent>> = _events.asStateFlow()

    fun record(text: String) {
        // P125 (R6): atomic — record() is called from main, binder,
        // and IO threads; a read-modify-write lost events.
        _events.update { (it + FeedTraceEvent(text)).takeLast(100) }
    }

    /** The shareable trace: one "HH:mm:ss text" line per event. */
    fun traceText(): String =
        _events.value.joinToString("\n") { event ->
            "${TIME_FORMAT.format(java.time.Instant.ofEpochMilli(event.atMs))} ${event.text}"
        }

    // P125 (R6): DateTimeFormatter is thread-safe; SimpleDateFormat
    // was not, and traceText can race record() callers' formatting.
    private val TIME_FORMAT: java.time.format.DateTimeFormatter =
        java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")
            .withZone(java.time.ZoneId.systemDefault())
}

/**
 * The feed diagnostics page (P123 §3.1): live feed state, the
 * recent event log, a Share trace button, and the Restart feed
 * button (disconnect + reconnect — what force-stopping Otto does,
 * without killing the app). A row near the feed toggle in Settings
 * opens this page.
 */
@Composable
fun FeedDiagnosticsContent(
    feedClient: FeedClient,
    hazeState: HazeState,
    isDark: Boolean,
    textColor: Color,
    mutedColor: Color,
) {
    val context = LocalContext.current
    val events by FeedTraceStore.events.collectAsState()
    Column {
        Text(
            text = "Feed diagnostics",
            color = textColor,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = "The live state of the Google Discover feed: which companion serves it, whether the overlay is attached and has content, the last scroll echo, and the recent events. Restart feed disconnects and reconnects it.",
            color = mutedColor,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 2.dp),
        )
        Spacer(modifier = Modifier.height(12.dp))
        FeedStateLine(
            label = "Provider",
            value = feedClient.provider?.packageName ?: "none",
            textColor = textColor,
        )
        FeedStateLine(
            label = "Connected",
            value = if (feedClient.connected) "yes" else "no",
            textColor = textColor,
        )
        FeedStateLine(
            label = "Overlay attached",
            value = if (feedClient.overlayAttached) "yes" else "no",
            textColor = textColor,
        )
        FeedStateLine(
            label = "Has content",
            value = when (feedClient.hasContent) {
                true -> "yes"
                false -> "no"
                null -> "not checked yet"
            },
            textColor = textColor,
        )
        FeedStateLine(
            label = "Overlay scroll",
            value = feedClient.overlayScroll.toString(),
            textColor = textColor,
        )
        FeedStateLine(
            label = "Last echo",
            value = if (feedClient.lastEchoMs == 0L) {
                "never"
            } else {
                "${SystemClock.uptimeMillis() - feedClient.lastEchoMs} ms ago"
            },
            textColor = textColor,
        )
        FeedStateLine(
            label = "Bound (AMS)",
            value = if (feedClient.bound) "yes" else "no",
            textColor = textColor,
        )
        FeedStateLine(
            label = "API version",
            value = feedClient.apiVersion.toString(),
            textColor = textColor,
        )
        FeedStateLine(
            label = "Activity state",
            value = feedClient.activityState.toString(),
            textColor = textColor,
        )
        FeedStateLine(
            label = "Echo since attach",
            value = if (feedClient.echoSeenSinceAttach) "yes" else "no",
            textColor = textColor,
        )
        FeedStateLine(
            label = "Content check unreachable",
            value = if (feedClient.contentCheckUnreachable) "yes" else "no",
            textColor = textColor,
        )
        FeedStateLine(
            label = "Last scroll drive",
            value = feedClient.lastScrollDriveSource,
            textColor = textColor,
        )
        FeedStateLine(
            label = "Last recovery",
            value = feedClient.lastRecoveryPath,
            textColor = textColor,
        )
        FeedStateLine(
            label = "Bridge",
            value = if (feedClient.bridgeNotResponding) {
                "not responding — force-stop Otto Feed from Settings"
            } else if (feedClient.bridgeBinderAlive()) {
                "ok (binder alive)"
            } else if (feedClient.connected) {
                "overlay held, bridge binder not pingable"
            } else {
                "waiting for overlay"
            },
            textColor = textColor,
        )
        FeedStateLine(
            label = "Rebinds",
            value = feedClient.rebindCount.toString(),
            textColor = textColor,
        )
        Spacer(modifier = Modifier.height(12.dp))
        FeedResizeExperimentSection(
            feedClient = feedClient,
            textColor = textColor,
            mutedColor = mutedColor,
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "Recent events",
            color = textColor,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
        if (events.isEmpty()) {
            Text(
                text = "No events yet. Swipe left to the feed — or restart it — and the next events capture here.",
                color = textColor,
                fontSize = 14.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        } else {
            for (event in events.asReversed()) {
                Text(
                    text = "${DateFormat.getTimeFormat(context).format(Date(event.atMs))} — ${event.text}",
                    color = textColor,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
        Button(onClick = {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Otto Launcher feed trace")
                putExtra(Intent.EXTRA_TEXT, FeedTraceStore.traceText())
            }
            context.startActivity(Intent.createChooser(send, "Share feed trace"))
        }) {
            Text(text = "Share trace")
        }
        Spacer(modifier = Modifier.height(8.dp))
        Button(onClick = { feedClient.restartFeed() }) {
            Text(text = "Restart feed")
        }
    }
}

@Composable
private fun FeedStateLine(label: String, value: String, textColor: Color) {
    Text(
        text = "$label: $value",
        color = textColor,
        fontSize = 14.sp,
        modifier = Modifier.padding(top = 2.dp),
    )
}

/**
 * P130: feed held-shrink experiment controls. The toggle is
 * default OFF (= today's full-screen feed exactly); the mode
 * selector flips one lever at a time on device. The readout is
 * the requested attach geometry — Google's actual overlay frame
 * is not readable from Otto, so the screenshot plus this readout
 * plus the trace are the evidence. File-level composable so the
 * diagnostics page method stays small.
 */
@Composable
private fun FeedResizeExperimentSection(
    feedClient: FeedClient,
    textColor: Color,
    mutedColor: Color,
) {
    Text(
        text = "Feed sizing experiment (P130)",
        color = textColor,
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
    )
    Text(
        text = "Experimental feed sizing modes, off by default. Off is today's full-screen feed exactly. One mode at a time: pick a mode, swipe to the feed promptly, screenshot, then share the trace. Turning the toggle off always restores the baseline; Restart feed still works. Held shrink keeps the Otto window canvas-sized until the feed is fully open (at most 10 seconds), so the launcher will look squeezed and may flicker while it holds.",
        color = mutedColor,
        fontSize = 13.sp,
        modifier = Modifier.padding(top = 2.dp),
    )
    Row(modifier = Modifier.padding(top = 8.dp)) {
        Text(
            text = "Sizing experiment",
            color = textColor,
            fontSize = 14.sp,
            modifier = Modifier.padding(end = 12.dp, top = 12.dp),
        )
        Switch(
            checked = feedClient.resizeExperimentOn,
            onCheckedChange = { feedClient.setResizeExperiment(it) },
        )
    }
    FeedStateLine(
        label = "Resize mode",
        value = feedClient.resizeMode.label,
        textColor = textColor,
    )
    FeedStateLine(
        label = "Canvas rect",
        value = feedClient.canvasRectText(),
        textColor = textColor,
    )
    FeedStateLine(
        label = "Overlay bounds readout (requested)",
        value = feedClient.lastResizeReadout,
        textColor = textColor,
    )
    FeedStateLine(
        label = "Overlay echo / attached",
        value = "${feedClient.overlayScroll} / ${feedClient.overlayAttached}",
        textColor = textColor,
    )
    for (mode in FeedResizeMode.entries) {
        TextButton(onClick = { feedClient.selectResizeMode(mode) }) {
            Text(
                text = (if (mode == feedClient.resizeMode) "● " else "○ ") + mode.label,
                color = textColor,
                fontSize = 14.sp,
            )
        }
    }
}
