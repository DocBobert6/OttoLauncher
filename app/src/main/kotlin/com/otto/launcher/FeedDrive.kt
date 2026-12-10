package com.otto.launcher

import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The feed drive loop + the overlay-scroll mirror (P123 §6).
 *
 * Extracted out of HomeScreen FIRST, before any P123 wiring landed:
 * HomeScreen was at the 255-register dex ceiling (the 255-register
 * method was HomeScreenKt.HomeScreen$lambda$788), and the drive loop
 * + mirror LaunchedEffects are the largest feed-owned block in it.
 * The code below is the HomeScreen block moved verbatim (P5.1 drive,
 * P5.6 settle guard + re-sync pulse, P5.9 F1/F3/F5/F8), with two P123
 * additions: the mirror re-sync guard (§3.3) and the wedge re-bind
 * (§3.4). Behaviour is otherwise unchanged.
 *
 * feedProgress arrives as the derived State itself (not the Float),
 * so the drive loop's snapshotFlow keeps tracking it — a plain
 * Float capture would only re-emit when isScrollInProgress changes
 * and the swipe would stop driving the overlay mid-gesture.
 */
@Composable
fun FeedDrive(
    feedClient: FeedClient,
    pagerState: PagerState,
    feedProgress: State<Float>,
    feedOffset: Int,
    scope: CoroutineScope,
) {
    // P5.6: last time Otto itself settled on the feed page (uptime ms) —
    // the mirror echo guard below ignores Google's echoes for 200 ms
    // after it.
    var lastFeedSettleMs by remember { mutableStateOf(0L) }

    // P123 (§3.3): last time Otto itself re-synced the overlay (the
    // re-sync pulse, the re-attach, or the wedge re-bind — uptime ms).
    // The mirror ignores Google's echoes for RESYNC_GUARD_MS after
    // it, so a re-attach's echo stream cannot yank the pager home.
    var lastResyncMs by remember { mutableStateOf(0L) }

    // P5.1 (D32): drive the overlay from the pager — startScroll when
    // a swipe begins, onScroll(progress) as it moves, endScroll when
    // it settles. The overlay's own scroll comes back the other way
    // (below), so the two stay in step.
    // P5.6: no onScroll after endScroll — the canonical protocol is
    // startScroll -> onScroll* -> endScroll, and P5.5 sent one more
    // onScroll after every endScroll. The final progress is delivered
    // BEFORE endScroll, never after it.
    // P5.9: the miniature is CLOSED (branch removed) — this is the
    // full-screen drive only.
    LaunchedEffect(pagerState) {
        var scrolling = false
        snapshotFlow { pagerState.isScrollInProgress to feedProgress.value }.collect { (inProgress, progress) ->
            if (inProgress && !scrolling) {
                scrolling = true
                feedClient.startScroll()
            }
            if (inProgress) {
                feedClient.setScroll(progress)
            }
            if (!inProgress && scrolling) {
                scrolling = false
                // P5.6: final value before endScroll (see above).
                feedClient.setScroll(progress)
                feedClient.endScroll()
                Log.d("FeedScroll", "settled progress=$progress")
                feedClient.dumpState("after endScroll")
                if (progress >= 1f) {
                    lastFeedSettleMs = SystemClock.uptimeMillis()
                    // P5.9 (F1, held step 6): the bridge may have died
                    // since the last visit — reconnect when landing on
                    // the feed with no overlay. connect() is a no-op
                    // when already bound.
                    if (!feedClient.connected) {
                        feedClient.connect()
                    }
                    // P5.9 (F3): re-read whether the overlay has
                    // content, so the failure note can appear if the
                    // overlay died after a good first exchange.
                    feedClient.refreshContent()
                    // P5.6: re-sync pulse (audit step 3) — after a short
                    // grace for Google's echo, re-assert the window if
                    // it reports not settled or not attached.
                    scope.launch {
                        delay(200)
                        if (feedClient.connected && pagerState.currentPage == 0 &&
                            !pagerState.isScrollInProgress && feedProgress.value >= 1f &&
                            (feedClient.overlayScroll < 1f || !feedClient.overlayAttached)
                        ) {
                            Log.d("FeedScroll", "re-sync pulse: overlayScroll=${feedClient.overlayScroll} overlayAttached=${feedClient.overlayAttached}")
                            lastResyncMs = SystemClock.uptimeMillis()
                            feedClient.startScroll()
                            feedClient.setScroll(1f)
                            feedClient.endScroll()
                        }
                        // P5.9 (F5 / held step 5): if the echo still
                        // hasn't converged after a second grace,
                        // re-attach — re-run exchangeConfig() so Google
                        // re-creates its window from the stored layout
                        // params. The pulse stays the first attempt so
                        // the experiment stays discriminating.
                        delay(800)
                        if (feedClient.connected && pagerState.currentPage == 0 &&
                            !pagerState.isScrollInProgress && feedProgress.value >= 1f &&
                            (feedClient.overlayScroll < 1f || !feedClient.overlayAttached)
                        ) {
                            Log.d("FeedScroll", "re-attach: echo still not converged overlayScroll=${feedClient.overlayScroll} overlayAttached=${feedClient.overlayAttached}")
                            lastResyncMs = SystemClock.uptimeMillis()
                            feedClient.resync()
                        }
                        // P123 (§3.4): the wedge — if the echo STILL
                        // has not converged after the re-attach, the
                        // overlay is dead at the Google level while
                        // Otto still thinks it is alive, and every
                        // further re-attach goes into the same dead
                        // binder. Drop the overlay and re-bind from
                        // connect() — a fresh binder — instead of
                        // calling exchangeConfig() into the dead one
                        // again. rebind() logs the wedge to the trace.
                        delay(800)
                        if (feedClient.connected && pagerState.currentPage == 0 &&
                            !pagerState.isScrollInProgress && feedProgress.value >= 1f &&
                            (feedClient.overlayScroll < 1f || !feedClient.overlayAttached)
                        ) {
                            Log.d("FeedScroll", "wedge: echo still not converged after re-attach overlayScroll=${feedClient.overlayScroll} overlayAttached=${feedClient.overlayAttached}")
                            lastResyncMs = SystemClock.uptimeMillis()
                            feedClient.rebind()
                        }
                    }
                }
            }
        }
    }

    // P5.1 (D32): the overlay's own scroll comes back — a swipe
    // inside the feed reports a progress below 1, and the pager
    // animates home to match. Ignored while Otto is itself scrolling
    // (its own animation drives the overlay then), and only while the
    // feed page exists.
    // P5.6: mirror echo guard (audit §3) — Google echoes the progress
    // back, and a late echo can arrive after Otto already settled on
    // the feed page; ignore echoes for 200 ms after Otto's own
    // settle-to-feed so the pager is never yanked home unprompted.
    // P5.9 (F8): hardened — an echo is mirrored only when it is FRESH
    // (arrived within the last 500 ms; a value re-collected after an
    // effect restart can be minutes stale) and only after TWO
    // consecutive sub-1 echoes (a single spurious echo, like the 0.26
    // in the P5.6 bug report, cannot yank the pager). A genuine swipe
    // home inside the feed produces a stream of echoes, so the second
    // arrives within milliseconds; Back always moves the pager home
    // regardless. The miniature branch is gone (P5.9: closed).
    // P123 (§3.3): the mirror is armed while Otto's own re-sync
    // provokes echoes — the pulse (+200 ms) and the re-attach
    // (+1000 ms) run AFTER the 200 ms settle guard expires, so a
    // re-attach's echo stream read as a user swipe-home and yanked
    // the pager to home, over and over (the Dec-10 bounce). Echoes
    // are now also ignored for RESYNC_GUARD_MS after Otto's own
    // re-sync pulse / re-attach / wedge re-bind. Harden, do NOT
    // delete the mirror — a genuine swipe-home inside the feed
    // must still work, and it does: it arrives outside any guard
    // window as a stream of fresh sub-1 echoes.
    LaunchedEffect(feedClient) {
        // P5.9 (F8): consecutive fresh sub-1 echoes seen since the
        // last >= 1 echo (or since the mirror stopped being usable).
        var subOneEchoes = 0
        snapshotFlow { feedClient.overlayScroll }.collect { progress ->
            if (progress >= 1f) {
                subOneEchoes = 0
                return@collect
            }
            // P5.9 (F8): freshness — lastEchoMs is uptime ms of the
            // last echo; 0 means no echo has ever arrived.
            val echoAgeMs = SystemClock.uptimeMillis() - feedClient.lastEchoMs
            if (echoAgeMs > 500) {
                subOneEchoes = 0
                return@collect
            }
            if (feedOffset == 1 && pagerState.currentPage == 0 &&
                !pagerState.isScrollInProgress
            ) {
                if (SystemClock.uptimeMillis() - lastResyncMs < RESYNC_GUARD_MS) {
                    Log.d("FeedMirror", "ignoring echo $progress within re-sync guard window")
                    FeedTraceStore.record("mirror: ignoring echo $progress within re-sync guard")
                } else if (SystemClock.uptimeMillis() - lastFeedSettleMs < 200) {
                    Log.d("FeedMirror", "ignoring echo $progress within guard window")
                } else if (++subOneEchoes < 2) {
                    Log.d("FeedMirror", "first sub-1 echo $progress — waiting for a second before mirroring")
                } else {
                    subOneEchoes = 0
                    pagerState.animateScrollToPage(1)
                }
            } else {
                subOneEchoes = 0
            }
        }
    }
}

/**
 * P123 (§3.3): how long the mirror ignores the overlay's echoes
 * after Otto's own re-sync pulse, re-attach, or wedge re-bind.
 * The pulse fires at +200 ms and the re-attach at +1000 ms after
 * the settle, and a re-attach's echo stream lasts while Google
 * re-settles its surface — 1500 ms covers the stream without
 * swallowing a genuine swipe-home, which arrives as a fresh
 * stream outside any guard window.
 */
private const val RESYNC_GUARD_MS = 1500L
