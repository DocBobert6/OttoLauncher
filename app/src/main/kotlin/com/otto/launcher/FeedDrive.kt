package com.otto.launcher

import android.os.SystemClock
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The feed drive loop + the overlay-scroll mirror (P123 §6).
 *
 * Extracted out of HomeScreen FIRST, before any P123 wiring landed:
 * HomeScreen was at the 255-register dex ceiling, and the drive loop
 * + mirror LaunchedEffects are the largest feed-owned block in it.
 * Since then: P123 mirror re-sync guard + wedge re-bind, P124
 * conditional wedge + one settle chain + liveness, P125 attach-
 * while-settled scroll re-drive (R2) + wedge-spared re-drive,
 * P127 F75 mirror reconciliation (guard-swallowed swipe-home).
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

    // P124 (F71): the settle chain's Job — one chain at a time. A
    // new settle cancels the previous chain, so overlapping chains
    // from quick in/out swipes cannot fire pulse / re-attach /
    // wedge against each other's rebuilds.
    var settleChainJob by remember { mutableStateOf<Job?>(null) }

    // P5.1 (D32): drive the overlay from the pager — startScroll when
    // a swipe begins, onScroll(progress) as it moves, endScroll when
    // it settles. The overlay's own scroll comes back the other way
    // (below), so the two stay in step.
    // P5.6: no onScroll after endScroll — the canonical protocol is
    // startScroll -> onScroll* -> endScroll, and P5.5 sent one more
    // onScroll after every endScroll. The final progress is delivered
    // BEFORE endScroll, never after it.
    LaunchedEffect(pagerState) {
        var scrolling = false
        snapshotFlow { pagerState.isScrollInProgress to feedProgress.value }.collect { (inProgress, progress) ->
            if (inProgress && !scrolling) {
                scrolling = true
                feedClient.noteScrollDrive("gesture")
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
                    // P124 (F71): one chain at a time — a new settle
                    // cancels the previous chain.
                    settleChainJob?.cancel()
                    settleChainJob = scope.launch {
                        delay(200)
                        if (feedClient.connected && pagerState.currentPage == 0 &&
                            !pagerState.isScrollInProgress && feedProgress.value >= 1f &&
                            (feedClient.overlayScroll < 1f || !feedClient.overlayAttached)
                        ) {
                            FeedTraceStore.record("re-sync pulse: hasContent=${feedClient.hasContent} echo=${feedClient.overlayScroll} rebinds=${feedClient.rebindCount}")
                            lastResyncMs = SystemClock.uptimeMillis()
                            feedClient.noteScrollDrive("re-sync pulse")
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
                            lastResyncMs = SystemClock.uptimeMillis()
                            feedClient.resync()
                        }
                        wedgeCheck(feedClient, pagerState, feedProgress) {
                            lastResyncMs = SystemClock.uptimeMillis()
                        }
                    }
                }
            }
        }
    }

    // P125 (R2): attach-while-settled opens the feed. The overlay
    // starts closed after windowAttached2; if it attaches (or
    // re-attaches, or re-exchanges config) while the pager is
    // already settled on the feed page, no gesture is coming, so
    // Otto synthesizes the opening itself — the same startScroll /
    // setScroll(1f) / endScroll sequence as the re-sync pulse,
    // after exchangeConfig (configExchangeCount). One chain owner:
    // this cancels and replaces the settle chain, then runs the
    // same conditional wedge, so pulse, re-attach, and wedge never
    // fight. openOverlay(1) stays the named fallback only if the
    // echo does not converge on device — no extra timers stacked.
    LaunchedEffect(feedClient) {
        snapshotFlow {
            Triple(
                feedClient.connected,
                feedClient.overlayAttached,
                feedClient.configExchangeCount,
            )
        }.collect { (connected, attached, exchanges) ->
            if (connected && exchanges > 0 && pagerState.currentPage == 0 &&
                !pagerState.isScrollInProgress && feedProgress.value >= 1f &&
                (feedClient.overlayScroll < 1f || !attached)
            ) {
                FeedTraceStore.record("attach while settled: re-driving scroll open (R2) echo=${feedClient.overlayScroll} attached=$attached")
                lastResyncMs = SystemClock.uptimeMillis()
                feedClient.noteScrollDrive("attach re-drive")
                feedClient.startScroll()
                feedClient.setScroll(1f)
                feedClient.endScroll()
                settleChainJob?.cancel()
                settleChainJob = scope.launch {
                    wedgeCheck(feedClient, pagerState, feedProgress) {
                        lastResyncMs = SystemClock.uptimeMillis()
                    }
                }
            }
        }
    }

    // P124 (F70): a manual restart returns to the first home
    // screen. restartFeed() sets the flag; the fresh attach
    // (connected && hasContent == true) consumes it. Navigate only
    // from the feed page itself — any other page means the user
    // already swiped away (or never left home), so the flag clears
    // without yanking them. The diagnostics-page restart lands
    // here with the pager already on page 1 (a no-op); the
    // failure-note restart lands on page 0 and animates home.
    LaunchedEffect(feedClient) {
        snapshotFlow { feedClient.connected to feedClient.hasContent }.collect { (connected, hasContent) ->
            if (connected && hasContent == true && feedClient.consumeNavigateHomeOnAttach()) {
                if (pagerState.currentPage == 0 && !pagerState.isScrollInProgress) {
                    pagerState.animateScrollToPage(1)
                }
            }
        }
    }

    // P124 (F74): while the feed page is current, re-check content
    // every 5 s. A dead overlay that dies without a status or echo
    // change leaves hasContent stale-true and the page blank, so the
    // check runs on a clock, not on an event — and a failed check
    // reads false (failure note), never stale-true. "No echo for
    // 10 s" is a death signal: it re-checks content at once, and the
    // trace notes it once per silence (edge-triggered, so a static
    // feed does not spam the log).
    LaunchedEffect(feedClient) {
        var echoStaleNoted = false
        while (true) {
            delay(LIVENESS_INTERVAL_MS)
            if (pagerState.currentPage == 0 && feedClient.connected) {
                val echoAgeMs = SystemClock.uptimeMillis() - feedClient.lastEchoMs
                if (echoAgeMs > LIVENESS_NO_ECHO_MS) {
                    if (feedClient.hasContent == true && !echoStaleNoted) {
                        echoStaleNoted = true
                        FeedTraceStore.record("no echo for ${echoAgeMs}ms on feed page — re-checking content")
                    }
                } else {
                    echoStaleNoted = false
                }
                feedClient.refreshContent()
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
    // regardless.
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
    // P127 (F75): that last sentence was the hole. A genuine
    // swipe-home INSIDE a guard window (the pulse / re-attach /
    // R2 re-drive / wedge-spared re-drive all arm the 1500 ms
    // guard, and they fire while the user is sitting on the feed)
    // had its whole echo stream ignored, and the mirror is
    // edge-triggered on overlayScroll changes — the terminal
    // closed echo was never re-evaluated after the guard expired,
    // so the pager stayed settled on the feed page (chrome hidden)
    // with the overlay closed: a completely empty page, no dock,
    // no rail, until one more swipe dragged the pager home. The
    // re-attach/R2 traces at echo 0.0 were that disagreement
    // already present (both gate on currentPage == 0 &&
    // feedProgress >= 1f, so neither can fire settled at home),
    // not its cause. Three reconciliations, no new timer stack:
    // (1) an echo >= 1 ends the re-sync transient the guard exists
    // for, so it clears the guard — a sub-1 stream after the
    // overlay has reported fully open is a user swipe, not a
    // re-attach artefact; (2) a closed echo (0f) after the overlay
    // was open is definitive and mirrors at once, so a fast fling
    // whose stream conflates to one collected echo cannot strand
    // the pager either (a closed echo with no open echo before it
    // — the attach transient R2 is about to open — keeps the
    // two-echo rule); (3) a sub-1 echo swallowed by a guard after
    // the overlay was open schedules ONE recheck at that guard's
    // expiry (single job, replaced, never stacked): if the echo
    // is still sub-1 with the pager settled on the feed page, the
    // canvas reconciles home and the settle chain is cancelled so
    // no pending pulse / re-attach / wedge re-opens against the
    // user's swipe. If the echo returns to 1 first, the recheck
    // is cancelled and nothing moves.
    LaunchedEffect(feedClient) {
        // P5.9 (F8): consecutive fresh sub-1 echoes seen since the
        // last >= 1 echo (or since the mirror stopped being usable).
        var subOneEchoes = 0
        // P127 (F75): the overlay has reported fully open since the
        // last mirrored close — the discriminator between a user
        // swipe-home (open, then sub-1) and an attach/re-attach
        // transient (sub-1 with no open echo before it, which R2
        // is about to drive open and the mirror must not pre-empt).
        var echoWasOpen = false
        // P127 (F75): the single guard-expiry recheck job.
        var guardRecheckJob: Job? = null
        snapshotFlow { feedClient.overlayScroll }.collect { progress ->
            if (progress >= 1f) {
                subOneEchoes = 0
                echoWasOpen = true
                // P127 (F75): fully open ends the re-sync transient.
                lastResyncMs = 0L
                guardRecheckJob?.cancel()
                guardRecheckJob = null
                return@collect
            }
            // P5.9 (F8): freshness — lastEchoMs is uptime ms of the
            // last echo; 0 means no echo has ever arrived.
            val echoAgeMs = SystemClock.uptimeMillis() - feedClient.lastEchoMs
            if (echoAgeMs > 500) {
                subOneEchoes = 0
                // P127 (F75): a stale sub-1 echo after an open echo
                // is still a close delivered late, not a recollected
                // value (that case has echoWasOpen false) — reconcile
                // instead of swallowing the terminal state.
                if (echoWasOpen && feedOffset == 1 &&
                    pagerState.currentPage == 0 &&
                    !pagerState.isScrollInProgress &&
                    feedProgress.value >= 1f && feedClient.connected
                ) {
                    FeedTraceStore.record("mirror: stale closed echo on feed page — returning home (F75) echo=$progress")
                    echoWasOpen = false
                    settleChainJob?.cancel()
                    pagerState.animateScrollToPage(1)
                }
                return@collect
            }
            if (feedOffset == 1 && pagerState.currentPage == 0 &&
                !pagerState.isScrollInProgress
            ) {
                val nowMs = SystemClock.uptimeMillis()
                val inResyncGuard = SystemClock.uptimeMillis() - lastResyncMs < RESYNC_GUARD_MS
                val inSettleGuard = SystemClock.uptimeMillis() - lastFeedSettleMs < 200
                val resyncGuardLeftMs = RESYNC_GUARD_MS - (nowMs - lastResyncMs)
                val settleGuardLeftMs = 200L - (nowMs - lastFeedSettleMs)
                if (inResyncGuard || inSettleGuard) {
                    if (inResyncGuard) {
                        FeedTraceStore.record("mirror: ignoring echo $progress within re-sync guard")
                    }
                    // P127 (F75): never swallow a user close for
                    // good — recheck once at guard expiry.
                    if (echoWasOpen) {
                        guardRecheckJob?.cancel()
                        guardRecheckJob = scope.launch {
                            delay(maxOf(resyncGuardLeftMs, settleGuardLeftMs))
                            if (feedOffset == 1 && pagerState.currentPage == 0 &&
                                !pagerState.isScrollInProgress &&
                                feedProgress.value >= 1f && feedClient.connected &&
                                feedClient.overlayScroll < 1f && echoWasOpen
                            ) {
                                FeedTraceStore.record("mirror: echo settled closed on feed page after guard — returning home (F75) echo=${feedClient.overlayScroll}")
                                echoWasOpen = false
                                subOneEchoes = 0
                                settleChainJob?.cancel()
                                pagerState.animateScrollToPage(1)
                            }
                        }
                    }
                } else if (echoWasOpen && progress == 0f) {
                    // P127 (F75): open then fully closed is a user
                    // swipe-home even when conflation delivered a
                    // single collected echo.
                    subOneEchoes = 0
                    echoWasOpen = false
                    pagerState.animateScrollToPage(1)
                } else if (++subOneEchoes < 2) {
                    // First sub-1 echo: wait for a second.
                } else {
                    subOneEchoes = 0
                    echoWasOpen = false
                    pagerState.animateScrollToPage(1)
                }
            } else {
                subOneEchoes = 0
                // P127 (F75): a sub-1 echo while the pager is
                // scrolling or off the feed page ends this visit's
                // open state, so a stale echoWasOpen cannot
                // pre-empt the next attach's R2 open.
                echoWasOpen = false
            }
        }
    }
}

// P124 (F71) + P125 (R2): the conditional wedge, shared by the
// settle chain and the attach-while-settled chain (one chain
// owner: settleChainJob). The deadline is 5000 ms from the
// first echo (or 5000 ms of silence). It fires only when the
// overlay is unresponsive; a live-but-slow overlay is spared
// AND its scroll is re-driven open before the chain ends —
// sparing must never again mean hidden forever.
private suspend fun wedgeCheck(
    feedClient: FeedClient,
    pagerState: PagerState,
    feedProgress: State<Float>,
    onResync: () -> Unit,
) {
    var waitedMs = 0L
    while (!feedClient.echoSeenSinceAttach && waitedMs < WEDGE_DEADLINE_MS) {
        delay(250)
        waitedMs += 250
    }
    if (feedClient.echoSeenSinceAttach) {
        delay(WEDGE_DEADLINE_MS)
    }
    if (feedClient.connected && pagerState.currentPage == 0 &&
        !pagerState.isScrollInProgress && feedProgress.value >= 1f &&
        (feedClient.overlayScroll < 1f || !feedClient.overlayAttached)
    ) {
        if (feedClient.contentCheckUnreachable || !feedClient.echoSeenSinceAttach) {
            onResync()
            feedClient.rebind()
        } else {
            FeedTraceStore.record("wedge spared: overlay alive hasContent=${feedClient.hasContent} echo=${feedClient.overlayScroll} rebinds=${feedClient.rebindCount}")
            onResync()
            feedClient.noteScrollDrive("wedge-spared re-drive")
            feedClient.startScroll()
            feedClient.setScroll(1f)
            feedClient.endScroll()
            FeedTraceStore.record("wedge spared re-drive: scroll re-driven open (R2)")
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

/**
 * P124 (F71): the wedge deadline — 5000 ms from the first echo
 * (or 5000 ms of silence when no echo ever arrives).
 */
private const val WEDGE_DEADLINE_MS = 5000L

/**
 * P124 (F74): the liveness re-check interval while the feed page
 * is current, and the echo silence that counts as a death signal.
 */
private const val LIVENESS_INTERVAL_MS = 5000L
private const val LIVENESS_NO_ECHO_MS = 10_000L
