package com.otto.launcher

import android.content.Intent
import android.os.SystemClock
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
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
 * blank page and a guess. The store caps at 20 events; the oldest
 * evict first. Nothing here is a setting — it is a readout, and it
 * is empty until the first feed event is recorded.
 */
object FeedTraceStore {
    private val _events = MutableStateFlow<List<FeedTraceEvent>>(emptyList())
    val events: StateFlow<List<FeedTraceEvent>> = _events.asStateFlow()

    fun record(text: String) {
        _events.value = (_events.value + FeedTraceEvent(text)).takeLast(20)
    }

    /** The shareable trace: one "HH:mm:ss text" line per event. */
    fun traceText(): String =
        _events.value.joinToString("\n") { event ->
            "${TIME_FORMAT.format(Date(event.atMs))} ${event.text}"
        }

    private val TIME_FORMAT = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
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
            label = "Bridge",
            value = if (feedClient.bridgeNotResponding) {
                "not responding — force-stop Otto Feed from Settings"
            } else if (feedClient.connected) {
                "ok"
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
