package com.otto.launcher

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Haptics & sound sync diagnostics (D133, P5.20): test buttons in
 * Settings that prove the click and the vibrate are scheduled in
 * step — or show by how much they are not. P5.22: one button per
 * dock button (Talk / Centre / Empty / Softkey), and the test fires
 * the click even when the audio-click toggle is off (test only).
 *
 * Each press records three timestamps, all SystemClock.uptimeMillis
 * so they share one clock: the touch-down time (from the button's
 * press handler), the moment Otto ASKS for the click
 * (Haptics.play, just before ClickSounds.play), and the moment Otto
 * ASKS for the vibrate (just before vibrator.vibrate). The screen
 * shows the gaps live — press to click, press to vibrate, click to
 * vibrate — and the trace is shareable (logcat lines + a file +
 * the Share button).
 *
 * Honest limit, stated on the screen too: the trace measures call
 * times, not physics. There is no callback for when the motor
 * physically moves, and AudioTrack output latency is device-level,
 * so the trace proves the SCHEDULING is synced; how it feels is
 * the device verdict.
 */
data class HapticsSyncSample(
    val touchDownMs: Long,
    val clickMs: Long?,
    val vibrateMs: Long?,
    val effect: HapticEffect,
    /**
     * P5.23 (D133): the device audio output latency (ms) the
     * vibrate was delayed by — read from ClickSounds.latencyMs
     * (computed from the AudioManager frames-per-buffer /
     * sample-rate properties). 0 means no latency could be read
     * and no delay was added.
     */
    val audioLatencyMs: Int = 0,
) {
    val pressToClickMs: Long? get() = clickMs?.minus(touchDownMs)
    val pressToVibrateMs: Long? get() = vibrateMs?.minus(touchDownMs)
    val clickToVibrateMs: Long? get() =
        if (clickMs != null && vibrateMs != null) vibrateMs - clickMs else null

    fun toTraceLine(index: Int): String =
        "#$index ${effect.name} touch=$touchDownMs click=${clickMs ?: "-"} vibrate=${vibrateMs ?: "-"} " +
            "pressToClick=${pressToClickMs?.let { "${it}ms" } ?: "-"} " +
            "pressToVibrate=${pressToVibrateMs?.let { "${it}ms" } ?: "-"} " +
            "clickToVibrate=${clickToVibrateMs?.let { "${it}ms" } ?: "-"} " +
            "audioLatency=${audioLatencyMs}ms"
}

object HapticsSyncTrace {
    private const val TRACE_FILE = "otto-haptics-sync-trace.txt"
    private const val MAX_SAMPLES = 20

    private val _samples = MutableStateFlow<List<HapticsSyncSample>>(emptyList())
    val samples: StateFlow<List<HapticsSyncSample>> = _samples

    fun record(context: Context, sample: HapticsSyncSample) {
        // The in-memory list is newest-first (capped at 20); the
        // file is a chronological append, so its index counts up.
        val chronologicalIndex = _samples.value.size + 1
        _samples.value = (listOf(sample) + _samples.value).take(MAX_SAMPLES)
        Log.i("Otto", "HapticsSync: ${sample.toTraceLine(chronologicalIndex)}")
        // Best-effort file: a failure here must never break the trace.
        runCatching {
            File(context.filesDir, TRACE_FILE).appendText(sample.toTraceLine(chronologicalIndex) + "\n")
        }
    }

    fun traceText(): String {
        val lines = _samples.value.mapIndexed { i, s -> s.toTraceLine(i + 1) }
        return buildString {
            appendLine("Otto haptics & sound sync trace")
            appendLine("Call times only (uptimeMillis): touch-down, click fired, vibrate fired.")
            appendLine("This proves the scheduling is synced, not when the motor moves or the sound leaves the speaker.")
            if (lines.isEmpty()) appendLine("No presses yet.") else lines.forEach { appendLine(it) }
        }
    }
}

@Composable
fun HapticsSyncDiagnosticsContent(
    hazeState: HazeState,
    isDark: Boolean,
    hapticsOn: Boolean,
    clickOn: Boolean,
    textColor: Color,
    mutedColor: Color,
) {
    val context = LocalContext.current
    val samples by HapticsSyncTrace.samples.collectAsState()
    val latest = samples.firstOrNull()
    val panelFill = if (isDark) Frost.DarkFill else Frost.LightFill
    val panelBorder = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val shape = RoundedCornerShape(12.dp)
    // P5.22 (D133 fix): which test button is pressed now (one per
    // dock button — see the row below). The empty button's feel
    // follows its assignment: set = click, unset = tick.
    var pressedEffect by remember { mutableStateOf<HapticEffect?>(null) }
    val emptySet = remember {
        runCatching { AssignmentStore(context).get(AssignmentSlots.EMPTY) != null }.getOrDefault(false)
    }

    Column {
        Text(
            text = "Haptics & sound sync",
            color = textColor,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = "Press a button. Otto records the touch-down time, the moment it asks for the click, and the moment it asks for the vibrate — and shows the gaps live.",
            color = mutedColor,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 2.dp),
        )
        Spacer(modifier = Modifier.height(12.dp))
        // P5.22 (D133 fix): one test button per dock button — Talk,
        // Centre, Empty, Softkey — not just the centre. Each plays
        // its own feel with the touch-down time, and the test fires
        // the click even when the audio-click toggle is off
        // (forceClick), so the trace always measures click to
        // vibrate. The toggle still silences clicks in normal use.
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            val testButtons = listOf(
                "Talk" to HapticEffect.TALK_PRESS,
                "Centre" to HapticEffect.CENTRE_PRESS,
                "Empty" to if (emptySet) HapticEffect.EMPTY_PRESS_SET else HapticEffect.EMPTY_PRESS_UNSET,
                "Softkey" to HapticEffect.SOFTKEY_PRESS,
            )
            for ((label, effect) in testButtons) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(shape)
                        .frost(hazeState, panelFill)
                        .border(1.dp, panelBorder, shape)
                        .pointerInput(effect) {
                            awaitPointerEventScope {
                                while (true) {
                                    val down = awaitFirstDown()
                                    pressedEffect = effect
                                    val touchMs = down.uptimeMillis
                                    val up = waitForUpOrCancellation()
                                    pressedEffect = null
                                    if (up != null) {
                                        Haptics.play(effect, touchDownMs = touchMs, forceClick = true)
                                    }
                                }
                            }
                        }
                        .padding(vertical = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (pressedEffect == effect) "Pressed…" else label,
                        color = textColor,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
        if (!hapticsOn) {
            Text(
                text = "Haptics are off — turn Haptics on above to test. Nothing is recorded while they are off.",
                color = mutedColor,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
        } else if (!clickOn) {
            Text(
                text = "Audio click is off in normal use — the test still fires the click (test only), so the trace measures click to vibrate.",
                color = mutedColor,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        if (latest != null) {
            Text(
                text = "Latest press (${latest.effect.name})",
                color = textColor,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "press → click: ${latest.pressToClickMs?.let { "$it ms" } ?: "— (click off)"}",
                color = textColor,
                fontSize = 14.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                text = "press → vibrate: ${latest.pressToVibrateMs?.let { "$it ms" } ?: "—"}",
                color = textColor,
                fontSize = 14.sp,
            )
            Text(
                text = "click → vibrate: ${latest.clickToVibrateMs?.let { "$it ms" } ?: "— (click off)"}",
                color = textColor,
                fontSize = 14.sp,
            )
            Text(
                text = "audio latency: ${latest.audioLatencyMs} ms (vibrate delayed by this much)",
                color = textColor,
                fontSize = 14.sp,
            )
            Text(
                text = "touch ${latest.touchDownMs} · click ${latest.clickMs ?: "—"} · vibrate ${latest.vibrateMs ?: "—"} (uptimeMillis)",
                color = mutedColor,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (samples.size > 1) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Earlier presses",
                    color = textColor,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                for ((i, s) in samples.drop(1).take(4).withIndex()) {
                    Text(
                        text = "#${i + 2} ${s.effect.name}: press → click ${s.pressToClickMs?.let { "$it ms" } ?: "—"} · press → vibrate ${s.pressToVibrateMs?.let { "$it ms" } ?: "—"} · click → vibrate ${s.clickToVibrateMs?.let { "$it ms" } ?: "—"}",
                        color = mutedColor,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        } else {
            Text(
                text = "No presses yet — press the button above.",
                color = mutedColor,
                fontSize = 13.sp,
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        TextButton(
            onClick = {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Otto haptics & sound sync trace")
                    putExtra(Intent.EXTRA_TEXT, HapticsSyncTrace.traceText())
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { context.startActivity(Intent.createChooser(send, "Share haptics sync trace")) }
            },
        ) {
            Text("Share trace", color = textColor, fontSize = 16.sp)
        }
        Text(
            text = "What this proves — and what it does not: the trace measures when Otto asks for the click and the vibrate (call times) plus the touch time. It does not measure when the motor physically moves (there is no callback for that) or when the sound leaves the speaker (AudioTrack output latency is device-level). P5.23: the vibrate is delayed by the audio latency shown above, so the haptic lands after the sound leaves the speaker — the trace proves the scheduling is synced; how it feels is the device verdict.",
            color = mutedColor,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}
