package com.otto.launcher

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.delay

/**
 * The -1 page (P5.1, D32/D59).
 *
 * When the companion is present and the overlay is connected, the
 * Google feed surface covers this page entirely — this placeholder
 * is empty and nothing of Otto shows through. The two states that
 * DO show Otto UI are the D59 prompt (no companion installed) and
 * the failure note (the overlay answered but has no content). Both
 * are plain Otto frost, not the feed — the feed itself will look
 * like Google's feed, not Otto's frosted glass, which is expected.
 */
@Composable
fun FeedPage(
    client: FeedClient,
    isDark: Boolean,
    hazeState: HazeState,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    // P125 (R6): never blank, never silent. The page reads
    // connected/overlayAttached, not only provider/hasContent:
    // a live-but-closed overlay (attached, echo 0.0, hasContent
    // true) used to render nothing at all. A short attach grace
    // keeps the note from flickering during a normal attach or
    // the Step 2 re-drive; after it, settled-on-feed always shows
    // the feed or this note with a working Restart.
    // P127 (F75): attached with an intermediate echo (0 < echo < 1)
    // was the remaining hole — the overlay mostly closed, the
    // page essentially empty, and blankRisk false so the note
    // never showed. Any sub-1 echo is blank risk now; the grace
    // still covers a normal opening transit.
    val blankRisk = client.provider != null &&
        (!client.connected || client.hasContent != true ||
            client.overlayScroll < 1f)
    var showFailure by remember { mutableStateOf(false) }
    LaunchedEffect(blankRisk) {
        if (blankRisk) {
            delay(ATTACH_GRACE_MS)
            showFailure = true
        } else {
            showFailure = false
        }
    }
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        when {
            client.provider == null -> FeedPrompt(
                googleAppPresent = client.googleAppPresent,
                isDark = isDark,
                hazeState = hazeState,
                onOpenDiscover = { openGoogleDiscover(context) },
            )
            // P123 (§3.2) + P125 (R6): never show nothing — see
            // blankRisk above. The failure note is the honest
            // state, with Restart feed one tap away.
            showFailure -> FeedUnavailable(
                isDark = isDark,
                hazeState = hazeState,
                bridgeNotResponding = client.bridgeNotResponding,
                onRestartFeed = { client.restartFeed() },
            )
            else -> Unit // the Google surface draws here
        }
    }
}

/**
 * The D59 fallback: if Otto Feed isn't installed, the -1 page shows
 * only an install prompt with the explanation. Otto never
 * auto-downloads the companion — the user installs it from the same
 * GitHub release as Otto.
 */
@Composable
private fun FeedPrompt(
    googleAppPresent: Boolean,
    isDark: Boolean,
    hazeState: HazeState,
    onOpenDiscover: () -> Unit,
) {
    // P5.10 (card audit #3): the D59 prompt is frosted glass like
    // every other Otto surface — .frost(hazeState, fill), not a flat
    // .background(fill) — and the text uses the sheet colour.
    val labelColor = sheetTextColor(isDark)
    val fill = if (isDark) Frost.DarkFill else Frost.LightFill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    Column(
        modifier = Modifier
            .padding(horizontal = 32.dp)
            .clip(RoundedCornerShape(16.dp))
            .frost(hazeState, fill)
            .border(1.dp, border, RoundedCornerShape(16.dp))
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "Google Discover",
            color = labelColor,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = if (googleAppPresent) {
                "The Discover feed needs Otto Feed, the small companion " +
                    "app that comes with Otto. It isn't installed. " +
                    "Install Otto Feed from the same GitHub release as " +
                    "Otto, then swipe back. Your phone will warn you " +
                    "that Otto Feed " +
                    "isn't from the Play Store; tap Install anyway. " +
                    "That's expected."
            } else {
                "The Google app isn't installed on this phone, so " +
                    "there's no Discover feed to show."
            },
            color = labelColor,
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
        )
        if (googleAppPresent) {
            Spacer(modifier = Modifier.height(16.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .frost(hazeState, fill)
                    .border(1.dp, border, RoundedCornerShape(12.dp))
                    .clickable { onOpenDiscover() }
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Open Google Discover",
                    color = labelColor,
                    fontSize = 15.sp,
                )
            }
        }
    }
}

/** The overlay answered but has no feed content to show — or never answered at all. */
@Composable
private fun FeedUnavailable(
    isDark: Boolean,
    hazeState: HazeState,
    bridgeNotResponding: Boolean = false,
    onRestartFeed: () -> Unit,
) {
    // P5.10 (card audit #3): same frost + sheet colour as the prompt.
    val labelColor = sheetTextColor(isDark)
    val fill = if (isDark) Frost.DarkFill else Frost.LightFill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    Column(
        modifier = Modifier
            .padding(horizontal = 32.dp)
            .clip(RoundedCornerShape(16.dp))
            .frost(hazeState, fill)
            .border(1.dp, border, RoundedCornerShape(16.dp))
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "The feed didn't load",
            color = labelColor,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = if (bridgeNotResponding) {
                // P124 (F73) + P125 (Step 5): Restart first; the
                // force-stop hint only for genuine bridge-not-
                // responding after the automatic retry also failed.
                "Tap Restart feed below. If the feed still doesn't " +
                    "load, Otto Feed isn't answering — try " +
                    "force-stopping Otto Feed from " +
                    "Settings, then tap Restart feed again. " +
                    "(Otto can't force-stop another app itself.)"
            } else {
                // P124 (F74): the copy points at Restart feed first —
                // the button is right there; force-stopping the
                // Google app is the fallback, not the first step.
                "Tap Restart feed below — if the feed still doesn't " +
                    "load, try force-stopping the Google app, or " +
                    "restarting your phone."
            },
            color = labelColor,
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
        )
        // P123 (§3.2): the fix is one tap away from where the
        // failure is seen — restart the feed without force-stopping
        // Otto (same as the diagnostics page button).
        Spacer(modifier = Modifier.height(16.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .frost(hazeState, fill)
                .border(1.dp, border, RoundedCornerShape(12.dp))
                .clickable { onRestartFeed() }
                .padding(horizontal = 20.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Restart feed",
                color = labelColor,
                fontSize = 15.sp,
            )
        }
    }
}

/** P125 (R6): attach grace before the failure note shows. */
private const val ATTACH_GRACE_MS = 2_000L

/** Open the Google app's own Discover screen (the feed's home). */
private fun openGoogleDiscover(context: Context) {
    val intent = context.packageManager
        .getLaunchIntentForPackage(FeedClient.GOOGLE_PACKAGE)
        ?: Intent(Intent.ACTION_MAIN).setPackage(FeedClient.GOOGLE_PACKAGE)
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    startAppWithOttoAnimation(context, intent)
}
