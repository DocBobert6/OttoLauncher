package com.otto.launcher

import amirz.aidlbridge.IBridge
import amirz.aidlbridge.IBridgeCallback
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.google.android.libraries.launcherclient.ILauncherOverlay
import com.google.android.libraries.launcherclient.ILauncherOverlayCallback
import java.lang.ref.WeakReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * P130: feed held-shrink experiment modes (experiment 3). OFF is
 * the baseline; every other mode is diagnostics-only and in-memory
 * (never persisted, so a process restart always returns to OFF).
 * The P129 modes were killed on device and are removed; the one
 * open refinement they left — wait for the decor to actually
 * resize before attaching, and hold the shrink until the feed is
 * open — is HELD_SHRINK here.
 */
enum class FeedResizeMode(val label: String) {
    OFF("0 Off (baseline)"),
    INSTRUMENT("1 Instrument only"),
    HELD_SHRINK("2 Held shrink (canvas bounds, held until open)"),
}

/**
 * The Google Discover feed client (P5.1, D32).
 *
 * Otto's own implementation of the launcher side of the overlay
 * protocol, following the call pattern the public launcherclient
 * implementations use (Lawnchair's LauncherClient): bind the bridge,
 * hand it the activity's window attributes, and drive the overlay
 * with startScroll / onScroll(progress) / endScroll as the pager
 * moves. The overlay reports its own scroll back through
 * [ILauncherOverlayCallback], so a swipe inside the feed moves the
 * pager home again.
 *
 * The chain is Otto -> bridge -> Google app. The bridge is Otto Feed
 * first (the shipped path, D58 signature-locked: its certificate
 * must equal Otto's own) and the generic AIDLBridge second (the
 * staged proof — accepted by package only, exactly the stepping
 * stone the feed research planned). Otto never binds the Google app
 * directly: Otto's release build is not debuggable, and Google only
 * serves the overlay to a debuggable caller — that is Otto Feed,
 * the companion, and it is the supported path.
 *
 * The -1 page will look like Google's feed, not Otto's frosted
 * glass — that is expected, not a bug. Feed-only: no At a Glance or
 * Smartspace forwarding (a full bridge would conflict with the real
 * Pixel Launcher on the Pixel 10a).
 */
class FeedClient(private val context: Context) {

    /** Which companion is serving the feed, if any. */
    enum class Provider(val packageName: String) {
        OTTO_FEED("com.otto.launcher.feed"),
        AIDL_BRIDGE("amirz.aidlbridge"),
    }

    /** The provider resolved at the last connect, null when none is installed. */
    var provider by mutableStateOf<Provider?>(null)
        private set

    /** True while an overlay reference is held (setOverlay non-null). */
    var connected by mutableStateOf(false)
        private set

    /**
     * P125 (R1): true exactly while AMS holds a bind for
     * [connection]. It is cleared only after a real unbind (or a
     * binding-died/null-binding unbind). A forwarded Google death
     * does NOT clear it — the AMS bind to the bridge is still
     * registered then, and clearing it stranded every reconnect
     * (bindService with the same connection is swallowed by AOSP
     * while the previous bind lives).
     */
    var bound by mutableStateOf(false)
        private set

    /** True while the overlay reports itself attached (status bit 0). */
    var overlayAttached by mutableStateOf(false)
        private set

    /**
     * Whether the overlay actually has feed content. Null until the
     * check has run; false means the overlay answered but has nothing
     * to show — the page then shows the failure note, not a blank.
     */
    var hasContent by mutableStateOf<Boolean?>(null)
        private set

    /** True when the Google app (the feed's source) is installed. */
    var googleAppPresent by mutableStateOf(false)
        private set

    /**
     * The last scroll progress the overlay itself reported (1 = feed
     * fully shown). HomeScreen mirrors a drop below 1 into the pager,
     * so a swipe inside the feed slides Otto home.
     * P5.9 (F9): 0 until the first echo — the old 1f meant "no echo
     * yet" but read as "feed fully shown" to the re-sync pulse and
     * the mirror.
     */
    var overlayScroll by mutableStateOf(0f)
        private set

    /**
     * P5.9 (F8): uptime ms of the last overlay echo
     * (overlayScrollChanged). The mirror uses it for freshness — an
     * echo older than 500 ms is stale and must not mirror the pager
     * home. (P6: the wall-clock twin is gone with the feed trace
     * readout; this one stays — it is live feed logic, not trace.)
     */
    var lastEchoMs by mutableStateOf(0L)
        private set

    /**
     * P124 (F70): set ONLY inside restartFeed() — the two manual
     * buttons (diagnostics page, failure note). rebind() (automatic)
     * must NOT set it. FeedDrive consumes it on the fresh attach
     * (connected && hasContent == true) and navigates home once.
     */
    var navigateHomeOnAttach by mutableStateOf(false)
        private set

    /**
     * P124 (F71): whether the last hasOverlayContent check failed
     * because the overlay was unreachable (RemoteException). Set
     * false on every successful check. The wedge fires only when
     * this is true or no echo has arrived since the attach — a
     * live-but-slow overlay (hasContent true, echoes arriving)
     * is never torn down.
     */
    var contentCheckUnreachable by mutableStateOf(false)
        private set

    /**
     * P124 (F71): whether any overlay echo has arrived since the
     * last attach. An echo of 0.0 still counts — overlayScroll
     * alone cannot tell "echo 0.0 arrived" from "no echo ever
     * arrived", and the wedge's "no echo at all" test needs the
     * distinction.
     */
    var echoSeenSinceAttach by mutableStateOf(false)
        private set

    /**
     * P124 (F73): true once the bridge has not delivered an overlay
     * within BRIDGE_TIMEOUT_MS of connect(). The diagnostics page
     * and the failure note surface it; cleared on the next
     * connect() / attach.
     */
    var bridgeNotResponding by mutableStateOf(false)
        private set

    /** P124 (F71): wedge rebinds this process (disconnect keeps it). */
    var rebindCount by mutableStateOf(0)
        private set

    /**
     * P130: resize-experiment master toggle, default OFF. OFF is
     * today's behaviour exactly (baseline params object, baseline
     * call path). In-memory only — never persisted.
     */
    var resizeExperimentOn by mutableStateOf(false)
        private set

    /** P130: current resize-experiment mode; OFF unless toggled on. */
    var resizeMode by mutableStateOf(FeedResizeMode.OFF)
        private set

    /** P130: last attach readout, visible in diagnostics (no logcat). */
    var lastResizeReadout by mutableStateOf("P130: no experiment attach yet")
        private set

    /** P124 (F73): the pending bind/attach timeout, if any. */
    private var bridgeTimeoutJob: Job? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** P125 (R6): what last drove overlay scroll (gesture/pulse/attach/wedge-spared). */
    var lastScrollDriveSource by mutableStateOf("none since attach")
        private set

    /** P125 (R6): which recovery path last fired, named for the trace. */
    var lastRecoveryPath by mutableStateOf("none")
        private set

    /** P125 (R2): bumped after each successful exchangeConfig. */
    var configExchangeCount by mutableStateOf(0)
        private set

    /** Activity-state bits for setActivityState (api >= 4): 1 = started, 2 = resumed. */
    var activityState by mutableStateOf(0)
        private set

    private var overlay: ILauncherOverlay? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var activityRef: WeakReference<Activity>? = null
    private var enabled = false

    // P130 HELD_SHRINK: the activity window attributes saved
    // before the shrink, restored when the held sequence ends
    // (echo 1, hold timeout, mode off, onStop, detach,
    // disconnect, exception), so the launcher window is never
    // stranded at canvas size. The pre-shrink decor size is kept
    // alongside so the restore trace can say whether the decor
    // actually came back. The held job + generation guard the
    // async sequence: a superseding exchange or an external
    // cancel bumps the generation, and a stale sequence never
    // attaches and never restores a window a newer sequence owns.
    private var savedWindowAttrs: WindowManager.LayoutParams? = null
    private var preShrinkDecorWidth = 0
    private var preShrinkDecorHeight = 0
    private var heldShrinkJob: Job? = null
    private var heldShrinkGeneration = 0

    // P125 (R1): the retained bridge, so a forwarded Google death
    // can re-ask it for a fresh Google bind without unbinding.
    private var bridge: IBridge? = null
    private var bridgeBinder: IBinder? = null

    // P125 (R1/R4): bounded recovery budgets, reset on attach.
    private var timeoutRetryUsed = false

    // P126 (R5): consecutive bridge-reported Google bind failures
    // (no overlay attached when the report arrived). Re-asks are
    // bounded by MAX_BIND_FAILURE_REASKS however the ask was
    // triggered — timeout retry, bridge death, package update all
    // funnel into the same report, so none can resurrect an
    // unbounded report/re-ask loop. Reset on overlay attach, on
    // manual restart / feed toggle (disconnect), and onStart.
    private var bindFailureCount = 0
    private var bindRetryUsed = false
    private var deadBindingRetryUsed = false
    private var packageReceiverRegistered = false

    // P125 (Step 7): generation guard for async hasContent writes.
    private var overlayGeneration = 0

    /**
     * P5.9 (F4): the client-options flags for windowAttached /
     * windowAttached2 — the three booleans (enableMinusOne |
     * enableHotword | enablePrewarming), as Lawnchair sends (7). This
     * used to be the same value as the bind flags below, which claimed
     * hotword plus an undefined bit 3 on the wire.
     */
    private val clientOptions: Int
        get() = 7

    /**
     * P125 (R3): the bind flags the bridge passes to the Google
     * service: BIND_AUTO_CREATE | BIND_IMPORTANT (65), the elevating
     * bind the reference launchers use. The old value (11:
     * AUTO_CREATE | DEBUG_UNBIND | ABOVE_CLIENT, with a dead enabled
     * bit masked by AUTO_CREATE) never raised Google's importance,
     * so Google went cached, froze, and was killed between swipes.
     * The battery trade-off is that Google's process stays warm
     * while Otto is foreground and the overlay is bound.
     */
    private val clientFlags: Int
        get() = Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT

    /** The data URI that names Otto to the bridge and to Google. */
    private val overlayDataUri: Uri =
        Uri.parse("app://com.otto.launcher:${Process.myUid()}?v=7&cv=9")

    /**
     * P125 (R4): the overlay API version, from the Google service's
     * metadata (default 1). Reloadable — a Google self-update can
     * change it, so it is re-read on connect and on package update
     * instead of cached for the client's lifetime.
     */
    var apiVersion by mutableStateOf(readApiVersion())
        private set

    private fun readApiVersion(): Int {
        val intent = Intent(ACTION_OVERLAY).setPackage(GOOGLE_PACKAGE).setData(overlayDataUri)
        val info = context.packageManager.resolveService(intent, PackageManager.GET_META_DATA)
        return info?.serviceInfo?.metaData?.getInt("service.api.version", 1) ?: 1
    }

    fun reloadApiVersion() {
        val fresh = readApiVersion()
        if (fresh != apiVersion) {
            FeedTraceStore.record("apiVersion reloaded: $apiVersion -> $fresh (R4)")
            apiVersion = fresh
        }
    }

    /** P125 (R6): honest bridge liveness — the retained binder itself. */
    fun bridgeBinderAlive(): Boolean = bridgeBinder?.pingBinder() == true

    /** P125 (R6): FeedDrive names each scroll drive for diagnostics. */
    fun noteScrollDrive(source: String) {
        lastScrollDriveSource = source
    }

    /** Bind the bridge (or report that none is installed). */
    fun connect() {
        enabled = true
        registerPackageReceiver()
        reloadApiVersion()
        if (bound) {
            // P125 (R1): already bound is not a silent no-op — if no
            // overlay is held, supervision must be armed so a
            // stranded state always escalates or says so.
            if (!connected) armBridgeTimeout()
            return
        }
        val resolved = resolveProvider()
        if (resolved == null) {
            provider = null
            googleAppPresent = checkGoogleApp()
            FeedTraceStore.record("connect: no companion installed")
            Log.i(TAG, "no feed companion installed")
            return
        }
        provider = resolved
        FeedTraceStore.record("connect: ${resolved.packageName}")
        val intent = Intent(ACTION_OVERLAY)
            .setPackage(resolved.packageName)
            .setData(overlayDataUri)
        try {
            bound = context.bindService(
                intent,
                connection,
                Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT,
            )
            if (!bound) {
                Log.w(TAG, "bind to ${resolved.packageName} refused")
                FeedTraceStore.record("bind refused: ${resolved.packageName}")
            }
            bridgeNotResponding = false
            armBridgeTimeout()
        } catch (e: SecurityException) {
            Log.w(TAG, "bind to ${resolved.packageName} failed", e)
            bound = false
            bridgeNotResponding = true
            navigateHomeOnAttach = false
            FeedTraceStore.record("connect failed: SecurityException binding ${resolved.packageName} (R1)")
        }
    }

    /**
     * P125 (R1): bind/attach supervision. One timeout earns one
     * full unbind+bind retry; a second timeout flags
     * bridgeNotResponding and stops — no loop, never silent.
     */
    private fun armBridgeTimeout() {
        if (bridgeTimeoutJob?.isActive == true) return
        bridgeTimeoutJob = scope.launch {
            delay(BRIDGE_TIMEOUT_MS)
            if (!connected && enabled) {
                if (bindFailureCount > MAX_BIND_FAILURE_REASKS) {
                    // P126 (R5): bind-failure give-up already
                    // flagged this; the timeout must not resurrect
                    // the re-ask loop. Manual Restart / onStart
                    // are the sanctioned resets.
                    bridgeNotResponding = true
                    navigateHomeOnAttach = false
                    FeedTraceStore.record("bridge timeout after bind-failure give-up — staying stopped until Restart feed or next start (R5)")
                } else if (!timeoutRetryUsed) {
                    timeoutRetryUsed = true
                    lastRecoveryPath = "timeout retry: unbind+bind (R1)"
                    FeedTraceStore.record("bridge timeout: no overlay ${BRIDGE_TIMEOUT_MS / 1000} s after connect, one unbind+bind retry (R1)")
                    bridgeTimeoutJob = null
                    unbindConnection()
                    connect()
                } else {
                    bridgeNotResponding = true
                    navigateHomeOnAttach = false
                    FeedTraceStore.record("bridge not responding: no overlay ${BRIDGE_TIMEOUT_MS / 1000} s after connect, retry already used — Restart feed first (R1)")
                }
            }
        }
    }

    /**
     * P125 (R1): the real unbind half, shared by disconnect(),
     * rebind(), and every recovery path. Only here (and the
     * binding-died unbind) does [bound] clear — after AMS no
     * longer holds the bind.
     */
    private fun unbindConnection() {
        if (bound) {
            try {
                context.unbindService(connection)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "unbind while not bound", e)
            }
            bound = false
        }
        bridge = null
        bridgeBinder = null
    }

    /** Unbind and drop the overlay. */
    fun disconnect() {
        FeedTraceStore.record("disconnect")
        // P130: never strand a held-shrunk window across a
        // disconnect (Restart feed comes through here too; the
        // fresh attach re-runs the held sequence if still on).
        cancelHeldShrink("disconnect")
        enabled = false
        unregisterPackageReceiver()
        bridgeTimeoutJob?.cancel()
        bridgeTimeoutJob = null
        bridgeNotResponding = false
        navigateHomeOnAttach = false
        timeoutRetryUsed = false
        bindRetryUsed = false
        deadBindingRetryUsed = false
        // P126 (R5): manual restart and the feed toggle both come
        // through here — a sanctioned bind-failure reset. No
        // automatic path calls disconnect() (the wedge and every
        // recovery use unbindConnection), so this cannot reopen
        // the loop.
        bindFailureCount = 0
        // P125 (Step 7): rebindCount is NOT reset here — the count
        // must survive the manual restart it is read after.
        unbindConnection()
        setOverlay(null)
        provider = null
    }

    /**
     * P123 (§3.1): restart the feed — disconnect + reconnect, doing
     * what force-stopping Otto does, without killing the app. The
     * diagnostics page button and the failure note both call this.
     */
    fun restartFeed() {
        FeedTraceStore.record("restart feed requested")
        lastRecoveryPath = "manual restart: unbind+bind"
        disconnect()
        // P124 (F70): ONLY here — the two manual buttons. The
        // automatic wedge path must NOT set this flag. Set after
        // disconnect() so disconnect cannot clear it.
        navigateHomeOnAttach = true
        connect()
    }

    /**
     * P124 (F70): consume the manual-restart flag — returns true
     * once per restartFeed(), then clears it. Called only from
     * FeedDrive, on the fresh attach.
     */
    fun consumeNavigateHomeOnAttach(): Boolean {
        val v = navigateHomeOnAttach
        navigateHomeOnAttach = false
        return v
    }

    /**
     * P123 (§3.4) + P125 (R1): the wedge — a dead overlay Otto
     * still thinks is alive. Drop the overlay, really unbind, and
     * re-bind from connect(). The old form only cleared the flag
     * and re-bound the same connection while AMS still held the
     * bind, so AOSP swallowed the re-delivery and the recovery
     * never reconnected while the bridge lived.
     */
    fun rebind() {
        rebindCount++
        FeedTraceStore.record("wedge: overlay dropped, re-binding (#$rebindCount) hasContent=$hasContent echo=$overlayScroll unreachable=$contentCheckUnreachable — unbind+bind recovery (R1)")
        lastRecoveryPath = "wedge rebind: unbind+bind (R1)"
        timeoutRetryUsed = false
        bindRetryUsed = false
        setOverlay(null)
        unbindConnection()
        connect()
    }

    fun onStart() {
        activityState = activityState or 1
        if (apiVersion >= 4) setActivityState()
        // P125 (R3/R4): reconnect on start — deaths and Google
        // updates that landed while Otto was stopped recover here,
        // the belt to the package receiver's braces.
        if (enabled && !connected) {
            // P126 (R5): onStart is a sanctioned bind-failure
            // reset. After a give-up the AMS bridge bind is still
            // held, so connect() alone would only re-arm the
            // timeout — re-ask the retained bridge directly.
            val gaveUpOnBindFailure = bindFailureCount > MAX_BIND_FAILURE_REASKS
            bindFailureCount = 0
            val retainedBridge = bridge
            if (gaveUpOnBindFailure && bound && retainedBridge != null) {
                FeedTraceStore.record("onStart: bind-failure count reset, re-asking bridge (R5)")
                lastRecoveryPath = "re-ask bridge on start after bind failure (R5)"
                bridgeNotResponding = false
                try {
                    retainedBridge.bindService(bridgeCallback, clientFlags)
                    armBridgeTimeout()
                } catch (e: RemoteException) {
                    FeedTraceStore.record("onStart re-ask failed: RemoteException, unbind+bind fallback (R5)")
                    unbindConnection()
                    connect()
                }
            } else {
                FeedTraceStore.record("onStart: feed enabled but not connected, reconnecting (R3/R4)")
                lastRecoveryPath = "reconnect on start (R3/R4)"
                connect()
            }
        }
    }

    fun onStop() {
        // P130: never strand a held-shrunk window across stop.
        cancelHeldShrink("onStop")
        // P125 (R3): the bind is held across stop — Otto is the
        // home app, and dropping/re-binding on every app open
        // would churn the bridge. Only the activity bit moves.
        activityState = activityState and 1.inv()
        if (apiVersion >= 4) setActivityState()
    }

    fun onResume() {
        activityState = activityState or 2
        if (overlay == null) return
        try {
            if (apiVersion >= 4) overlay?.setActivityState(activityState)
            else overlay?.onResume()
        } catch (e: RemoteException) {
            Log.w(TAG, "onResume failed", e)
        }
    }

    fun onPause() {
        activityState = activityState and 2.inv()
        if (overlay == null) return
        try {
            if (apiVersion >= 4) overlay?.setActivityState(activityState)
            else overlay?.onPause()
        } catch (e: RemoteException) {
            Log.w(TAG, "onPause failed", e)
        }
    }

    /** The activity's window is ready: hand the overlay its attributes. */
    fun onAttachedToWindow(activity: Activity) {
        activityRef = WeakReference(activity)
        // The overlay always takes the activity's full window attributes.
        layoutParams = activity.window.attributes
        exchangeConfig()
    }

    /** The activity's window is going away: detach the overlay. */
    fun onDetachedFromWindow() {
        cancelHeldShrink("activity window detached")
        try {
            overlay?.windowDetached(activityRef?.get()?.isChangingConfigurations ?: false)
        } catch (e: RemoteException) {
            Log.w(TAG, "windowDetached failed", e)
        }
        // P5.9 (F10): route the detach through setOverlay(null) so
        // connected/hasContent/overlayAttached go stale together with
        // the overlay instead of outliving it.
        setOverlay(null)
        layoutParams = null
        activityRef = null
    }

    fun startScroll() {
        try {
            overlay?.startScroll()
        } catch (e: RemoteException) {
            Log.w(TAG, "startScroll failed", e)
        }
    }

    fun setScroll(progress: Float) {
        try {
            overlay?.onScroll(progress)
        } catch (e: RemoteException) {
            Log.w(TAG, "onScroll failed", e)
        }
    }

    fun endScroll() {
        try {
            overlay?.endScroll()
        } catch (e: RemoteException) {
            Log.w(TAG, "endScroll failed", e)
        }
    }

    /**
     * Otto Feed first (D58: its certificate must equal Otto's own),
     * then the generic AIDLBridge for the staged proof. A bridge
     * whose certificate does not match is not a provider — the feed
     * simply stays unavailable and the page shows the prompt.
     */
    private fun resolveProvider(): Provider? {
        if (isBridgeInstalled(Provider.OTTO_FEED.packageName) &&
            bridgeCertMatches(Provider.OTTO_FEED.packageName)
        ) {
            return Provider.OTTO_FEED
        }
        if (isBridgeInstalled(Provider.AIDL_BRIDGE.packageName)) {
            return Provider.AIDL_BRIDGE
        }
        return null
    }

    private fun isBridgeInstalled(packageName: String): Boolean {
        val intent = Intent(ACTION_OVERLAY).setPackage(packageName).setData(overlayDataUri)
        return context.packageManager.resolveService(intent, 0) != null
    }

    private fun checkGoogleApp(): Boolean {
        val intent = Intent(ACTION_OVERLAY).setPackage(GOOGLE_PACKAGE).setData(overlayDataUri)
        return context.packageManager.resolveService(intent, PackageManager.GET_META_DATA) != null
    }

    /**
     * The D58 signature lock, Otto side (the Vibes model): the
     * companion must be signed with the same permanent key as Otto.
     * Certificates are compared as bytes — no hardcoded hash to
     * maintain, and the check is exact because the same key signs
     * both APKs.
     */
    private fun bridgeCertMatches(packageName: String): Boolean {
        val pm = context.packageManager
        val cert = runCatching {
            val info = pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
        }.getOrNull() ?: return false
        val own = runCatching {
            val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
        }.getOrNull() ?: return false
        return cert.contentEquals(own)
    }

    private fun setOverlay(newOverlay: ILauncherOverlay?) {
        overlay = newOverlay
        connected = newOverlay != null
        overlayGeneration++
        FeedTraceStore.record(if (newOverlay != null) "overlay attached" else "overlay detached")
        if (newOverlay != null) {
            echoSeenSinceAttach = false
            contentCheckUnreachable = false
            lastScrollDriveSource = "none since attach"
            timeoutRetryUsed = false
            bindRetryUsed = false
            deadBindingRetryUsed = false
            // P126 (R5): an attach proves the bind works — the
            // consecutive bind-failure count starts over.
            bindFailureCount = 0
            bridgeTimeoutJob?.cancel()
            bridgeTimeoutJob = null
            bridgeNotResponding = false
            exchangeConfig()
        } else {
            // P130: the overlay is gone — a held shrink waiting
            // on its echo has nothing to hold for; restore now.
            cancelHeldShrink("overlay detached")
            hasContent = null
            overlayAttached = false
            // P125 (Step 7): no stale echo outlives its overlay.
            overlayScroll = 0f
            lastEchoMs = 0L
            echoSeenSinceAttach = false
            contentCheckUnreachable = false
            lastScrollDriveSource = "none since attach"
        }
    }

    /**
     * Hand the overlay the window attributes (api < 3: windowAttached;
     * api >= 3: windowAttached2 with the layout params, the
     * configuration and the client options), then the activity state
     * (api >= 4: setActivityState, else onResume/onPause). Deferred
     * until both the overlay and the layout params are known.
     * P130: OFF attaches synchronously, baseline exactly.
     * INSTRUMENT attaches synchronously with the readout traced.
     * HELD_SHRINK runs async on the main scope — shrink, wait for
     * the decor to actually measure canvas-sized, attach the
     * baseline lp, hold until the feed is open or the hold times
     * out, then restore — because the P129 shrink attached at the
     * shrink instant, before the decor had relaid out, and
     * restored immediately after the attach returned.
     */
    private fun exchangeConfig() {
        val overlay = overlay ?: return
        val baseline = layoutParams ?: return
        val mode = resizeMode
        try {
            when (mode) {
                FeedResizeMode.OFF -> {
                    // P130 OFF: baseline exactly — the activity's
                    // own params object, the real configuration,
                    // the original call path, no extra trace.
                    attachOverlay(overlay, baseline, legacy = apiVersion < 3, mode = mode)
                    finishExchange(overlay)
                }
                FeedResizeMode.INSTRUMENT -> exchangeInstrument(overlay, baseline)
                FeedResizeMode.HELD_SHRINK -> startHeldShrink(overlay, baseline)
            }
        } catch (e: RemoteException) {
            FeedTraceStore.record("exchange failed: RemoteException")
            Log.w(TAG, "overlay exchange failed", e)
        }
    }

    /**
     * P130 INSTRUMENT: the baseline attach, geometry untouched,
     * with the full readout traced — call path, Bundle keys,
     * every lp field, canvas, configuration sent, window bounds.
     * A failure falls back to the baseline attach once, named.
     */
    private fun exchangeInstrument(
        overlay: ILauncherOverlay,
        baseline: WindowManager.LayoutParams,
    ) {
        val mode = FeedResizeMode.INSTRUMENT
        val rect = canvasRect()
        val legacy = apiVersion < 3
        val call = if (legacy) "windowAttached" else "windowAttached2"
        val bundleKeys = if (legacy) "none (legacy call, configuration not sent)" else "[layout_params, configuration, client_options]"
        try {
            val line = "P130 resize mode=$mode call=$call bundleKeys=$bundleKeys " +
                "lp=${describeParams(baseline)} canvas=$rect canvasSize=${rect.width()}x${rect.height()} " +
                "configSent=${describeConfiguration(context.resources.configuration)} " +
                "windowBefore=${describeWindowBounds()} " +
                "clientOptions=$clientOptions api=$apiVersion"
            FeedTraceStore.record(line)
            lastResizeReadout = line
            attachOverlay(overlay, baseline, legacy = legacy, mode = mode)
        } catch (e: Exception) {
            // Never strand the user on an experiment: fall back
            // to the baseline attach once, named.
            FeedTraceStore.record("P130 resize mode=$mode attach failed (${e.javaClass.simpleName}: ${e.message}) — baseline fallback attach")
            lastResizeReadout = "P130 resize mode=$mode attach failed, baseline fallback used"
            attachOverlay(overlay, baseline, legacy = apiVersion < 3, mode = FeedResizeMode.OFF)
        }
        FeedTraceStore.record(
            "P130 resize mode=$mode attach returned echo=$overlayScroll " +
                "overlayAttached=$overlayAttached hasContent=$hasContent exchanges=${configExchangeCount + 1} " +
                "windowAfter=${describeWindowBounds()}",
        )
        finishExchange(overlay)
    }

    /**
     * P130: the post-attach half every mode shares — activity
     * state, exchange count, the async hasContent check. For
     * HELD_SHRINK it runs right after the held attach, before
     * the hold, so the feed can open and echo while held.
     */
    private fun finishExchange(overlay: ILauncherOverlay) {
        if (apiVersion >= 4) {
            overlay.setActivityState(activityState)
        } else if (activityState and 2 != 0) {
            overlay.onResume()
        } else {
            overlay.onPause()
        }
        configExchangeCount++
        val generation = overlayGeneration
        scope.launch(Dispatchers.IO) {
            val result = runCatching { overlay.hasOverlayContent() }
            if (generation != overlayGeneration) return@launch
            hasContent = result.onFailure {
                contentCheckUnreachable = true
                FeedTraceStore.record("hasContent check failed: overlay unreachable")
            }.onSuccess {
                contentCheckUnreachable = false
            }.getOrElse { false }
        }
    }

    /**
     * P130 HELD_SHRINK entry: start the async held sequence on
     * the main scope (window attributes and decor reads are
     * main-thread work). A still-running sequence is superseded:
     * the generation bump stops it attaching or restoring, the
     * window stays held, and the saved attrs are kept — the new
     * sequence owns the restore.
     */
    private fun startHeldShrink(
        overlay: ILauncherOverlay,
        baseline: WindowManager.LayoutParams,
    ) {
        val generation = ++heldShrinkGeneration
        val previous = heldShrinkJob
        if (previous?.isActive == true) {
            FeedTraceStore.record("P130 held shrink superseded by a new exchange (generation $generation) — window stays held, saved attrs kept")
            previous.cancel()
        }
        heldShrinkJob = scope.launch { heldShrinkSequence(generation, overlay, baseline) }
    }

    /**
     * P130: cancel a running held sequence and restore the
     * window now — mode off or switch, onStop, activity detach,
     * disconnect (Restart), overlay detached. Silent when
     * nothing is held, so Off stays exactly baseline. The
     * generation bump makes the cancelled sequence's finally a
     * no-op: this restore is the one that counts.
     */
    private fun cancelHeldShrink(reason: String) {
        val job = heldShrinkJob
        if (job?.isActive != true && savedWindowAttrs == null) return
        heldShrinkGeneration++
        heldShrinkJob = null
        job?.cancel()
        FeedTraceStore.record("P130 held shrink cancelled ($reason) echo=$overlayScroll overlayAttached=$overlayAttached window=${describeWindowBounds()}")
        restoreWindow(reason, FeedResizeMode.HELD_SHRINK)
    }

    /**
     * P130 HELD_SHRINK, the discriminating sequence, every step
     * traced with decor size and elapsed ms:
     * 1. shrink the activity window to the existing canvas bounds;
     * 2. WAIT until the decor actually measures canvas-sized
     *    (bounded poll, HELD_DECOR_WAIT_MS) — if it never does,
     *    the trace says so explicitly and the attach still
     *    proceeds with the baseline lp, so the feed never blanks
     *    and the result discriminates either way;
     * 3. attach the baseline lp (a pre-shrink snapshot copy: the
     *    baseline object aliases the activity window attributes
     *    and would otherwise mutate with the shrink; the values
     *    sent are the baseline values, the real configuration,
     *    clientOptions unchanged);
     * 4. HOLD the shrink until the overlay is attached and the
     *    echo reaches 1, or HELD_HOLD_TIMEOUT_MS;
     * 5. restore the window and trace the decor after restore.
     * Never strand: restore on echo, on hold timeout, on
     * exception (with one baseline fallback attach if the held
     * attach never landed), and in the finally; external cancels
     * restore in cancelHeldShrink.
     */
    private suspend fun heldShrinkSequence(
        generation: Int,
        overlay: ILauncherOverlay,
        baseline: WindowManager.LayoutParams,
    ) {
        val mode = FeedResizeMode.HELD_SHRINK
        val startedMs = android.os.SystemClock.uptimeMillis()
        val rect = canvasRect()
        val legacy = apiVersion < 3
        val call = if (legacy) "windowAttached" else "windowAttached2"
        val bundleKeys = if (legacy) "none (legacy call, configuration not sent)" else "[layout_params, configuration, client_options]"
        // Baseline lp snapshot, taken before the shrink. If a
        // previous sequence already holds the window small, the
        // saved attrs are the true baseline — the layoutParams
        // object aliases the shrunk window attributes then.
        val lp = WindowManager.LayoutParams().apply { copyFrom(savedWindowAttrs ?: baseline) }
        var attached = false
        try {
            val line = "P130 resize mode=$mode call=$call bundleKeys=$bundleKeys " +
                "lp=${describeParams(lp)} canvas=$rect canvasSize=${rect.width()}x${rect.height()} " +
                "windowBefore=${describeWindowBounds()} decorBefore=${decorSizeText()} " +
                "clientOptions=$clientOptions api=$apiVersion t=+0ms uptime=$startedMs"
            FeedTraceStore.record(line)
            lastResizeReadout = line
            shrinkWindow(rect, mode)
            val decorReady = waitForCanvasDecor(rect, startedMs)
            if (generation != heldShrinkGeneration || resizeMode != mode || overlay !== this.overlay) {
                FeedTraceStore.record("P130 held shrink aborted before attach (superseded, mode changed, or overlay replaced) decor=${decorSizeText()} t=+${heldElapsedMs(startedMs)}ms")
                restoreWindow("held shrink aborted before attach", mode)
                return
            }
            if (!decorReady) {
                FeedTraceStore.record("P130 held shrink decor never resized to canvas within ${HELD_DECOR_WAIT_MS}ms — attach proceeds baseline lp, window still held decor=${decorSizeText()} canvas=$rect t=+${heldElapsedMs(startedMs)}ms")
            }
            FeedTraceStore.record("P130 held shrink attaching baseline lp decor=${decorSizeText()} canvas=$rect configSent=${describeConfiguration(context.resources.configuration)} t=+${heldElapsedMs(startedMs)}ms")
            attachOverlay(overlay, lp, legacy = legacy, mode = mode)
            attached = true
            FeedTraceStore.record(
                "P130 resize mode=$mode attach returned echo=$overlayScroll " +
                    "overlayAttached=$overlayAttached hasContent=$hasContent exchanges=${configExchangeCount + 1} " +
                    "windowAfter=${describeWindowBounds()} decor=${decorSizeText()} t=+${heldElapsedMs(startedMs)}ms",
            )
            try {
                finishExchange(overlay)
            } catch (e: RemoteException) {
                FeedTraceStore.record("P130 held shrink finish failed: RemoteException after attach — holding anyway decor=${decorSizeText()} t=+${heldElapsedMs(startedMs)}ms")
            }
            val echoReached = holdUntilOpenOrTimeout(startedMs)
            restoreWindow(
                if (echoReached) "held shrink echo 1" else "held shrink hold timeout",
                mode,
            )
            traceDecorAfterRestore(startedMs)
            lastResizeReadout = "P130 held shrink decorReady=$decorReady echoReached=$echoReached decorAfterRestore=${decorSizeText()} canvas=$rect"
            FeedTraceStore.record("P130 held shrink done decorReady=$decorReady echoReached=$echoReached decor=${decorSizeText()} echo=$overlayScroll overlayAttached=$overlayAttached t=+${heldElapsedMs(startedMs)}ms")
        } catch (e: CancellationException) {
            // External cancel or supersede already restored (or a
            // newer sequence owns the window). Never fall back.
            throw e
        } catch (e: Exception) {
            // Never strand the user on an experiment: restore the
            // window, then one baseline fallback attach if the
            // held attach never landed, named.
            restoreWindow("experiment exception", mode)
            FeedTraceStore.record("P130 resize mode=$mode held sequence failed (${e.javaClass.simpleName}: ${e.message}) attached=$attached — window restored, baseline fallback attach if needed decor=${decorSizeText()} t=+${heldElapsedMs(startedMs)}ms")
            lastResizeReadout = "P130 resize mode=$mode held sequence failed, window restored"
            if (!attached && generation == heldShrinkGeneration && overlay === this.overlay) {
                try {
                    attachOverlay(overlay, lp, legacy = apiVersion < 3, mode = FeedResizeMode.OFF)
                    finishExchange(overlay)
                } catch (fallback: RemoteException) {
                    FeedTraceStore.record("P130 held shrink baseline fallback failed: RemoteException")
                }
            }
        } finally {
            if (generation == heldShrinkGeneration) {
                // Never strand: any path that still holds saved
                // attrs restores here. The normal paths already
                // restored, so this is a silent no-op then.
                restoreWindow("held sequence ended", mode)
                heldShrinkJob = null
            }
        }
    }

    /** P130: elapsed ms since the held sequence started. */
    private fun heldElapsedMs(startedMs: Long): Long =
        android.os.SystemClock.uptimeMillis() - startedMs

    /** P130: the decor size as trace text. */
    private fun decorSizeText(): String {
        val decor = activityRef?.get()?.window?.decorView ?: return "no activity"
        return "${decor.width}x${decor.height}"
    }

    /**
     * P130: canvas-sized means the decor measures the canvas
     * size within HELD_CANVAS_TOLERANCE_PX on both axes. The
     * exact decor size is traced at every step either way, so a
     * near miss still discriminates.
     */
    private fun isCanvasSized(rect: Rect): Boolean {
        val decor = activityRef?.get()?.window?.decorView ?: return false
        val dw = decor.width - rect.width()
        val dh = decor.height - rect.height()
        return dw >= -HELD_CANVAS_TOLERANCE_PX && dw <= HELD_CANVAS_TOLERANCE_PX &&
            dh >= -HELD_CANVAS_TOLERANCE_PX && dh <= HELD_CANVAS_TOLERANCE_PX
    }

    /**
     * P130: bounded poll until the decor actually measures
     * canvas-sized. Traces the wait start, every decor size
     * change, the canvas-sized arrival, and the timeout — the
     * timeout line says explicitly that the decor never
     * resized, which is itself a discriminating result.
     */
    private suspend fun waitForCanvasDecor(rect: Rect, startedMs: Long): Boolean {
        val waitStartedMs = android.os.SystemClock.uptimeMillis()
        val deadlineMs = waitStartedMs + HELD_DECOR_WAIT_MS
        var lastDecor = decorSizeText()
        FeedTraceStore.record("P130 held shrink decor wait start decor=$lastDecor canvas=$rect canvasSize=${rect.width()}x${rect.height()} tolerance=${HELD_CANVAS_TOLERANCE_PX}px timeout=${HELD_DECOR_WAIT_MS}ms t=+${heldElapsedMs(startedMs)}ms")
        while (true) {
            if (isCanvasSized(rect)) {
                FeedTraceStore.record("P130 held shrink decor canvas-sized decor=${decorSizeText()} canvas=$rect waitMs=${android.os.SystemClock.uptimeMillis() - waitStartedMs} t=+${heldElapsedMs(startedMs)}ms")
                return true
            }
            val nowMs = android.os.SystemClock.uptimeMillis()
            if (nowMs >= deadlineMs) {
                FeedTraceStore.record("P130 held shrink decor wait timeout: decor never resized to canvas decor=${decorSizeText()} canvas=$rect waitMs=${nowMs - waitStartedMs} t=+${heldElapsedMs(startedMs)}ms")
                return false
            }
            delay(minOf(HELD_DECOR_POLL_MS, deadlineMs - nowMs))
            val decor = decorSizeText()
            if (decor != lastDecor) {
                FeedTraceStore.record("P130 held shrink decor changed decor=$decor canvas=$rect t=+${heldElapsedMs(startedMs)}ms")
                lastDecor = decor
            }
        }
    }

    /**
     * P130: hold the shrink until the overlay is attached and
     * the echo reaches 1 (feed fully open), or the bounded hold
     * timeout. Traces the hold start, a one-second heartbeat
     * with echo, attached and decor, and how the hold ended.
     */
    private suspend fun holdUntilOpenOrTimeout(startedMs: Long): Boolean {
        val holdStartedMs = android.os.SystemClock.uptimeMillis()
        val deadlineMs = holdStartedMs + HELD_HOLD_TIMEOUT_MS
        var nextHeartbeatMs = holdStartedMs + 1000L
        FeedTraceStore.record("P130 held shrink hold start echo=$overlayScroll overlayAttached=$overlayAttached decor=${decorSizeText()} timeout=${HELD_HOLD_TIMEOUT_MS}ms t=+${heldElapsedMs(startedMs)}ms")
        while (true) {
            if (overlayAttached && overlayScroll >= 1f) {
                FeedTraceStore.record("P130 held shrink hold condition met: overlay attached and echo 1 echo=$overlayScroll overlayAttached=$overlayAttached decor=${decorSizeText()} holdMs=${android.os.SystemClock.uptimeMillis() - holdStartedMs} t=+${heldElapsedMs(startedMs)}ms")
                return true
            }
            val nowMs = android.os.SystemClock.uptimeMillis()
            if (nowMs >= deadlineMs) {
                FeedTraceStore.record("P130 held shrink hold timeout: echo never reached 1 while held echo=$overlayScroll overlayAttached=$overlayAttached decor=${decorSizeText()} holdMs=${nowMs - holdStartedMs} t=+${heldElapsedMs(startedMs)}ms")
                return false
            }
            if (nowMs >= nextHeartbeatMs) {
                FeedTraceStore.record("P130 held shrink hold waiting echo=$overlayScroll overlayAttached=$overlayAttached decor=${decorSizeText()} t=+${heldElapsedMs(startedMs)}ms")
                nextHeartbeatMs = nowMs + 1000L
            }
            delay(minOf(HELD_HOLD_POLL_MS, deadlineMs - nowMs))
        }
    }

    /**
     * P130: after the restore, bounded-poll the decor and trace
     * whether it actually came back to the pre-shrink size. The
     * saved attrs are already put back either way; a decor that
     * lags the restore is named, not hidden.
     */
    private suspend fun traceDecorAfterRestore(startedMs: Long) {
        val checkStartedMs = android.os.SystemClock.uptimeMillis()
        val deadlineMs = checkStartedMs + HELD_RESTORE_CHECK_MS
        FeedTraceStore.record("P130 held shrink decor after restore check start decor=${decorSizeText()} preShrinkDecor=${preShrinkDecorWidth}x${preShrinkDecorHeight} t=+${heldElapsedMs(startedMs)}ms")
        while (true) {
            val decor = activityRef?.get()?.window?.decorView
            if (decor != null && preShrinkDecorWidth > 0 &&
                decor.width == preShrinkDecorWidth && decor.height == preShrinkDecorHeight
            ) {
                FeedTraceStore.record("P130 held shrink decor after restore returned decor=${decorSizeText()} preShrinkDecor=${preShrinkDecorWidth}x${preShrinkDecorHeight} t=+${heldElapsedMs(startedMs)}ms")
                return
            }
            val nowMs = android.os.SystemClock.uptimeMillis()
            if (nowMs >= deadlineMs) {
                FeedTraceStore.record("P130 held shrink decor after restore still decor=${decorSizeText()} preShrinkDecor=${preShrinkDecorWidth}x${preShrinkDecorHeight} (attrs already restored) t=+${heldElapsedMs(startedMs)}ms")
                return
            }
            delay(minOf(HELD_HOLD_POLL_MS, deadlineMs - nowMs))
        }
    }

    /** P130: the one attach call, legacy (api < 3) or Bundle. */
    private fun attachOverlay(
        overlay: ILauncherOverlay,
        lp: WindowManager.LayoutParams,
        legacy: Boolean,
        mode: FeedResizeMode,
    ) {
        if (legacy) {
            overlay.windowAttached(lp, overlayCallback, clientOptions)
        } else {
            val bundle = Bundle().apply {
                putParcelable("layout_params", lp)
                putParcelable("configuration", context.resources.configuration)
                putInt("client_options", clientOptions)
            }
            if (mode != FeedResizeMode.OFF) {
                FeedTraceStore.record("P130 resize mode=$mode bundleKeys=${bundle.keySet()}")
            }
            overlay.windowAttached2(bundle, overlayCallback)
        }
    }

    /** P130: the configuration fields that carry the screen size. */
    private fun describeConfiguration(config: Configuration): String =
        "screenWidthDp=${config.screenWidthDp} screenHeightDp=${config.screenHeightDp} " +
            "smallestScreenWidthDp=${config.smallestScreenWidthDp} densityDpi=${config.densityDpi} " +
            "screenLayoutSize=${config.screenLayout and Configuration.SCREENLAYOUT_SIZE_MASK} " +
            "orientation=${config.orientation}"

    /** P130: activity window bounds readout for the trace. */
    private fun describeWindowBounds(): String {
        val activity = activityRef?.get() ?: return "no activity"
        val attrs = activity.window.attributes
        val decor = activity.window.decorView
        return "attrs(w=${attrs.width} h=${attrs.height} x=${attrs.x} y=${attrs.y} gravity=${attrs.gravity}) " +
            "decor(${decor.width}x${decor.height})"
    }

    /**
     * P130 HELD_SHRINK: resize the Otto activity window itself
     * to the canvas bounds and hold it there. The original
     * attributes and decor size are saved first (once — a
     * superseding sequence keeps the first save) and restored
     * by restoreWindow when the hold ends, on mode off, onStop,
     * detach, disconnect and exception, so the window is never
     * stranded small.
     */
    private fun shrinkWindow(rect: Rect, mode: FeedResizeMode) {
        val activity = activityRef?.get()
            ?: throw IllegalStateException("no activity for window shrink")
        if (savedWindowAttrs == null) {
            savedWindowAttrs = WindowManager.LayoutParams().apply {
                copyFrom(activity.window.attributes)
            }
            preShrinkDecorWidth = activity.window.decorView.width
            preShrinkDecorHeight = activity.window.decorView.height
        }
        val shrunk = WindowManager.LayoutParams().apply {
            copyFrom(activity.window.attributes)
            width = rect.width()
            height = rect.height()
            x = rect.left
            y = rect.top
            gravity = Gravity.TOP or Gravity.START
        }
        FeedTraceStore.record("P130 resize mode=$mode window shrink before=${describeWindowBounds()} canvas=$rect uptime=${android.os.SystemClock.uptimeMillis()}")
        activity.window.attributes = shrunk
        FeedTraceStore.record("P130 resize mode=$mode window shrink during=${describeWindowBounds()} canvas=$rect uptime=${android.os.SystemClock.uptimeMillis()}")
    }

    /** P130: restore the activity window saved by shrinkWindow. */
    private fun restoreWindow(reason: String, mode: FeedResizeMode = resizeMode) {
        val saved = savedWindowAttrs ?: return
        savedWindowAttrs = null
        val activity = activityRef?.get()
        if (activity == null) {
            FeedTraceStore.record("P130 resize mode=$mode window restore ($reason): no activity, saved attrs dropped decor=${decorSizeText()}")
            return
        }
        try {
            activity.window.attributes = saved
            FeedTraceStore.record("P130 resize mode=$mode window restored ($reason) after=${describeWindowBounds()} decor=${decorSizeText()} uptime=${android.os.SystemClock.uptimeMillis()}")
        } catch (e: Exception) {
            FeedTraceStore.record("P130 resize mode=$mode window restore failed ($reason, ${e.javaClass.simpleName}: ${e.message}) decor=${decorSizeText()}")
        }
    }

    /**
     * P130 canvas rect, derived from HomeScreen's canvas padding
     * fractions (the existing layout constants): start
     * maxWidth*0.0625, top maxHeight*0.202 (clock visible), end
     * maxWidth*0.256 (rail visible), bottom maxHeight*0.195.
     * Judgment default, flagged: clock-visible + rail-visible
     * fractions against the display size — the experiment does
     * not read live clock/rail settings or autohide state.
     */
    fun canvasRect(): Rect {
        val metrics = context.resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels
        return Rect(
            (w * 0.0625f).toInt(),
            (h * 0.202f).toInt(),
            w - (w * 0.256f).toInt(),
            h - (h * 0.195f).toInt(),
        )
    }

    /** P130: canvas rect as diagnostics text. */
    fun canvasRectText(): String {
        val rect = canvasRect()
        return "$rect (${rect.width()}x${rect.height()} px)"
    }

    /** P130 instrumentation: every LayoutParams field, one line. */
    private fun describeParams(lp: WindowManager.LayoutParams): String =
        "w=${lp.width} h=${lp.height} x=${lp.x} y=${lp.y} " +
            "gravity=${lp.gravity} type=${lp.type} flags=0x${lp.flags.toString(16)} " +
            "format=${lp.format} alpha=${lp.alpha} dimAmount=${lp.dimAmount} " +
            "screenBrightness=${lp.screenBrightness} buttonBrightness=${lp.buttonBrightness} " +
            "softInputMode=${lp.softInputMode} windowAnimations=${lp.windowAnimations} " +
            "horizontalMargin=${lp.horizontalMargin} verticalMargin=${lp.verticalMargin} " +
            "horizontalWeight=${lp.horizontalWeight} verticalWeight=${lp.verticalWeight} " +
            "packageName=${lp.packageName} layoutInDisplayCutoutMode=${lp.layoutInDisplayCutoutMode} " +
            "token=${lp.token?.let { System.identityHashCode(it).toString() + "/" + it.javaClass.name } ?: "null"}"

    /**
     * P130 master toggle. On selects INSTRUMENT if no mode is
     * chosen; off returns to OFF and restores the baseline.
     */
    fun setResizeExperiment(on: Boolean) {
        FeedTraceStore.record("P130 resize experiment toggle ${if (on) "ON" else "OFF"} (mode=$resizeMode)")
        if (!on) {
            resizeExperimentOn = false
            selectResizeMode(FeedResizeMode.OFF)
        } else {
            resizeExperimentOn = true
            if (resizeMode == FeedResizeMode.OFF) selectResizeMode(FeedResizeMode.INSTRUMENT)
        }
    }

    /**
     * P130 mode switch: cancel any held shrink and restore the
     * window, clean detach,
     * then reattach under the new mode. OFF restores the baseline
     * exactly. With no overlay held the mode simply applies at
     * the next attach.
     */
    fun selectResizeMode(mode: FeedResizeMode) {
        if (mode == resizeMode) return
        val old = resizeMode
        cancelHeldShrink("mode switch $old -> $mode")
        resizeMode = mode
        resizeExperimentOn = mode != FeedResizeMode.OFF
        FeedTraceStore.record("P130 resize mode switch $old -> $mode canvas=${canvasRect()}")
        val current = overlay
        if (current == null) {
            FeedTraceStore.record("P130 resize mode=$mode no overlay held, applies at next attach")
            return
        }
        try {
            current.windowDetached(false)
            FeedTraceStore.record("P130 resize mode switch $old -> $mode detach returned echo=$overlayScroll overlayAttached=$overlayAttached")
        } catch (e: Exception) {
            FeedTraceStore.record("P130 resize mode switch $old -> $mode detach failed (${e.javaClass.simpleName}) — reattaching anyway")
        }
        exchangeConfig()
    }

    /**
     * P5.9 (F5 / held step 5): re-attach — re-run exchangeConfig() so
     * Google re-creates its window from the stored layout params.
     * Called from the feed settle path when the echo still hasn't
     * converged after the re-sync pulse's second grace. No-op when
     * there is no overlay or no layout params (exchangeConfig guards
     * both).
     */
    fun resync() {
        FeedTraceStore.record("re-attach (resync): hasContent=$hasContent echo=$overlayScroll rebinds=$rebindCount")
        exchangeConfig()
    }

    /**
     * P5.9 (F3): re-read whether the overlay has content, so the
     * failure note (FeedPage) can appear when the overlay dies after
     * a good first exchange instead of showing a blank. Same async
     * check as exchangeConfig; no-op when there is no overlay.
     */
    fun refreshContent() {
        val overlay = overlay ?: return
        val generation = overlayGeneration
        scope.launch(Dispatchers.IO) {
            // P123 (§3.2): a RemoteException here means the overlay is
            // unreachable — that is false, not null. Null shows
            // nothing (the blank page); false shows the failure note.
            // P125 (Step 7): generation-guarded, as in exchangeConfig.
            val result = runCatching { overlay.hasOverlayContent() }
            if (generation != overlayGeneration) return@launch
            hasContent = result.onFailure {
                contentCheckUnreachable = true
                FeedTraceStore.record("refreshContent failed: overlay unreachable")
            }.onSuccess {
                contentCheckUnreachable = false
            }.getOrElse { false }
        }
    }

    private fun setActivityState() {
        try {
            overlay?.setActivityState(activityState)
        } catch (e: RemoteException) {
            Log.w(TAG, "setActivityState failed", e)
        }
    }

    /**
     * P125 (R1): ask the retained bridge for a Google bind. A
     * RemoteException earns one unbind+bind retry, then flags —
     * never silent bound=true forever.
     */
    private fun askBridge(service: IBinder) {
        bridgeBinder = service
        val retainedBridge = IBridge.Stub.asInterface(service)
        bridge = retainedBridge
        try {
            retainedBridge.bindService(bridgeCallback, clientFlags)
        } catch (e: RemoteException) {
            FeedTraceStore.record("bridge bindService failed: RemoteException")
            Log.w(TAG, "bridge bindService failed", e)
            if (!bindRetryUsed && enabled) {
                bindRetryUsed = true
                lastRecoveryPath = "bridge bindService retry: unbind+bind (R1)"
                FeedTraceStore.record("bridge bindService failed: one unbind+bind retry (R1)")
                unbindConnection()
                connect()
            } else {
                bridgeNotResponding = true
                navigateHomeOnAttach = false
                FeedTraceStore.record("bridge bindService failed again after retry — Restart feed first (R1)")
            }
        }
    }

    /**
     * P125 (R1/R3): Google died and the bridge forwarded it. The
     * AMS bind to the bridge is still held ([bound] stays true);
     * re-ask the retained bridge binder for a fresh Google bind.
     * Only a null binder or a RemoteException falls back to a
     * full unbind+bind.
     */
    private fun recoverAfterForwardedDeath() {
        setOverlay(null)
        if (!enabled) return
        val retainedBridge = bridge
        if (retainedBridge == null) {
            lastRecoveryPath = "google death, no bridge binder: unbind+bind (R1)"
            FeedTraceStore.record("google overlay died (forwarded): no retained bridge binder, unbind+bind fallback (R1/R3)")
            unbindConnection()
            connect()
            return
        }
        lastRecoveryPath = "re-ask bridge after google death (R1/R3)"
        FeedTraceStore.record("google overlay died (forwarded): AMS bridge bind still held, re-asking bridge (R1/R3)")
        try {
            retainedBridge.bindService(bridgeCallback, clientFlags)
            timeoutRetryUsed = false
            armBridgeTimeout()
        } catch (e: RemoteException) {
            FeedTraceStore.record("re-ask bridge failed: RemoteException, unbind+bind fallback (R1)")
            lastRecoveryPath = "re-ask failed: unbind+bind (R1)"
            unbindConnection()
            connect()
        }
    }

    /**
     * P126 (R5): the bridge reported that its bind to the Google
     * app returned false (Step 8.1) — or Google died before any
     * overlay attached. Either way there is no overlay to lose:
     * re-ask the retained bridge, bounded. After
     * MAX_BIND_FAILURE_REASKS re-asks the next report flags
     * bridgeNotResponding and stops until manual Restart /
     * onStart. No tight loop, ever: every trigger (this re-ask,
     * timeout retry, bridge death, package update) funnels into
     * the same consecutive count.
     */
    private fun recoverAfterBindFailure(name: ComponentName) {
        if (!enabled) return
        bindFailureCount++
        if (bindFailureCount > MAX_BIND_FAILURE_REASKS) {
            bridgeNotResponding = true
            navigateHomeOnAttach = false
            bridgeTimeoutJob?.cancel()
            bridgeTimeoutJob = null
            lastRecoveryPath = "bind failure reported: giving up after $MAX_BIND_FAILURE_REASKS re-asks (R5)"
            FeedTraceStore.record("bridge reported google bind failure (no overlay attached) #$bindFailureCount from ${name.packageName} — giving up after $MAX_BIND_FAILURE_REASKS re-asks, Restart feed first (R5)")
            return
        }
        lastRecoveryPath = "bind failure reported: re-ask bridge (R5)"
        FeedTraceStore.record("bridge reported google bind failure (no overlay attached) #$bindFailureCount from ${name.packageName} — re-asking (R5)")
        val retainedBridge = bridge
        if (retainedBridge == null) {
            FeedTraceStore.record("bind failure with no retained bridge binder, unbind+bind fallback (R5)")
            unbindConnection()
            connect()
            return
        }
        try {
            retainedBridge.bindService(bridgeCallback, clientFlags)
            // Supervision stays armed from the original ask; the
            // timeout budget is NOT reset here, and its handler
            // refuses to resurrect after a give-up.
            armBridgeTimeout()
        } catch (e: RemoteException) {
            FeedTraceStore.record("re-ask after bind failure failed: RemoteException, unbind+bind fallback (R5)")
            unbindConnection()
            connect()
        }
    }

    /** P125 (R4): dead-binding recovery, once per attach episode. */
    private fun recoverDeadBinding(kind: String, name: ComponentName) {
        FeedTraceStore.record("$kind: ${name.packageName} — unbind and reconnect once (R4)")
        setOverlay(null)
        unbindConnection()
        if (enabled && !deadBindingRetryUsed) {
            deadBindingRetryUsed = true
            lastRecoveryPath = "$kind: unbind+bind (R4)"
            connect()
        } else if (enabled) {
            bridgeNotResponding = true
            navigateHomeOnAttach = false
            FeedTraceStore.record("$kind again after reconnect — Restart feed first (R4)")
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            // P124 (F73, H2): the bind-level event — "bridge
            // connected" with no later "overlay attached" is the
            // bridge-connected-but-never-delivering case.
            FeedTraceStore.record("bridge connected: ${name.packageName}")
            reloadApiVersion()
            try {
                if (service.interfaceDescriptor == IBridge.DESCRIPTOR) {
                    askBridge(service)
                } else {
                    // The binder IS the overlay (a direct overlay service).
                    bridge = null
                    bridgeBinder = service
                    setOverlay(ILauncherOverlay.Stub.asInterface(service))
                }
            } catch (e: RemoteException) {
                Log.w(TAG, "could not read the service descriptor", e)
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            Log.w(TAG, "overlay service disconnected")
            // P125 (R1): the bridge process died. The model is
            // unbind-before-rebind: drop the AMS bind, then bind
            // fresh, so bound always means AMS holds the bind.
            FeedTraceStore.record("bridge process died: unbind before rebind (R1/R3)")
            setOverlay(null)
            unbindConnection()
            if (enabled) {
                lastRecoveryPath = "bridge death: unbind+bind (R1/R3)"
                timeoutRetryUsed = false
                connect()
            }
        }

        override fun onBindingDied(name: ComponentName) {
            // P125 (R4): e.g. the hosting app updated — this
            // binding will never deliver again until unbind+rebind.
            recoverDeadBinding("binding died", name)
        }

        override fun onNullBinding(name: ComponentName) {
            recoverDeadBinding("null binding", name)
        }
    }

    private val bridgeCallback = object : IBridgeCallback.Stub() {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            setOverlay(ILauncherOverlay.Stub.asInterface(service))
        }

        override fun onServiceDisconnected(name: ComponentName) {
            Log.w(TAG, "bridge overlay disconnected")
            // P126 (R5): read the distinction BEFORE
            // setOverlay(null) clears it. An overlay attached
            // means a genuine forwarded Google death (P125 R1:
            // bound stays true, the bridge is re-asked; clearing
            // bound was the strand). No overlay attached means
            // the bridge's Google bind itself failed (Step 8.1)
            // or Google died before delivering — bounded
            // re-ask, named as such in the trace.
            val hadOverlay = connected
            if (hadOverlay) {
                recoverAfterForwardedDeath()
            } else {
                recoverAfterBindFailure(name)
            }
        }
    }

    /**
     * P125 (R4): Google self-update receiver. Runtime-registered
     * while the feed is enabled, unregistered on disconnect, so
     * there is no manifest entry, no new permission, and no leak
     * or duplicate (guarded by packageReceiverRegistered).
     * RECEIVER_NOT_EXPORTED still receives the system's own
     * package broadcasts (the HomeScreen package receiver's
     * proven posture).
     */
    private val googlePackageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.data?.schemeSpecificPart != GOOGLE_PACKAGE) return
            if (intent.action == Intent.ACTION_PACKAGE_ADDED &&
                intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
            ) {
                return // PACKAGE_REPLACED follows; handle it once.
            }
            FeedTraceStore.record("google package updated: reload apiVersion, unbind+bind (R4)")
            reloadApiVersion()
            if (!enabled) return
            lastRecoveryPath = "google package update: unbind+bind (R4)"
            timeoutRetryUsed = false
            setOverlay(null)
            unbindConnection()
            connect()
        }
    }

    private fun registerPackageReceiver() {
        if (packageReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(
            context,
            googlePackageReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        packageReceiverRegistered = true
    }

    private fun unregisterPackageReceiver() {
        if (!packageReceiverRegistered) return
        try {
            context.unregisterReceiver(googlePackageReceiver)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "package receiver already unregistered", e)
        }
        packageReceiverRegistered = false
    }

    private val overlayCallback = object : ILauncherOverlayCallback.Stub() {
        override fun overlayScrollChanged(progress: Float) {
            overlayScroll = progress
            // P124 (F71): any echo counts, including 0.0 — the
            // wedge's "no echo at all" test reads this, not the
            // scroll value.
            echoSeenSinceAttach = true
            lastEchoMs = android.os.SystemClock.uptimeMillis()
            // P123 (§3.1): boundary echoes only — a full swipe's
            // stream would flood the trace cap.
            if (progress == 0f || progress == 1f) {
                if (resizeMode == FeedResizeMode.OFF) {
                    FeedTraceStore.record("echo $progress")
                } else {
                    FeedTraceStore.record("echo $progress (P130 resize mode=$resizeMode overlayAttached=$overlayAttached)")
                }
            }
        }

        override fun overlayStatusChanged(status: Int) {
            overlayAttached = status and 1 != 0
            if (resizeMode == FeedResizeMode.OFF) {
                FeedTraceStore.record("overlayAttached=$overlayAttached")
            } else {
                FeedTraceStore.record("overlayAttached=$overlayAttached (P130 resize mode=$resizeMode echo=$overlayScroll)")
            }
        }
    }

    companion object {
        private const val TAG = "FeedClient"
        const val ACTION_OVERLAY = "com.android.launcher3.WINDOW_OVERLAY"
        const val GOOGLE_PACKAGE = "com.google.android.googlequicksearchbox"
        /**
         * P124 (F73): how long connect() waits for the bridge to
         * deliver an overlay before recording "bridge not
         * responding". A service bind is fast when the bridge is
         * alive; ten seconds leaves room for a cold bridge
         * process without sitting forever.
         */
        private const val BRIDGE_TIMEOUT_MS = 10_000L

        /**
         * P126 (R5): how many times a bridge-reported Google
         * bind failure earns a re-ask before Otto flags
         * bridgeNotResponding and stops until manual Restart /
         * onStart. Three re-asks (four asks in all) rides out a
         * transient refusal without ever looping.
         */
        private const val MAX_BIND_FAILURE_REASKS = 3

        /**
         * P130 HELD_SHRINK bounds, judgment defaults flagged:
         * the decor gets two seconds to actually measure
         * canvas-sized after the shrink (polled every frame-ish
         * 16 ms, within 2 px on both axes) before the attach
         * proceeds anyway, named in the trace. The shrink is
         * then held until the overlay is attached and the echo
         * reaches 1, at most ten seconds — long enough to leave
         * diagnostics and swipe to the feed, bounded so the
         * launcher is never stranded small. The decor after
         * restore is checked for one second.
         */
        private const val HELD_DECOR_WAIT_MS = 2000L
        private const val HELD_DECOR_POLL_MS = 16L
        private const val HELD_CANVAS_TOLERANCE_PX = 2
        private const val HELD_HOLD_TIMEOUT_MS = 10000L
        private const val HELD_HOLD_POLL_MS = 50L
        private const val HELD_RESTORE_CHECK_MS = 1000L
    }
}
