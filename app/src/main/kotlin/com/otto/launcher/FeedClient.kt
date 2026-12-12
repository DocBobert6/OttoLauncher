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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * P129: feed screen-size experiment modes (experiment 2). OFF is
 * the baseline; every other mode is diagnostics-only and in-memory
 * (never persisted, so a process restart always returns to OFF).
 * The P128 modes (legacy call, params matrix, host-window token)
 * were killed on device and are removed.
 */
enum class FeedResizeMode(val label: String) {
    OFF("0 Off (baseline)"),
    INSTRUMENT("1 Instrument only"),
    CONFIG_LIE("2 Configuration lie (canvas screen)"),
    WINDOW_SHRINK("3 Window shrink (canvas bounds)"),
    COMBINED("4 Combined config lie + window shrink"),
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
     * P129: resize-experiment master toggle, default OFF. OFF is
     * today's behaviour exactly (baseline params object, baseline
     * call path). In-memory only — never persisted.
     */
    var resizeExperimentOn by mutableStateOf(false)
        private set

    /** P129: current resize-experiment mode; OFF unless toggled on. */
    var resizeMode by mutableStateOf(FeedResizeMode.OFF)
        private set

    /** P129: last attach readout, visible in diagnostics (no logcat). */
    var lastResizeReadout by mutableStateOf("P129: no experiment attach yet")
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

    // P129 WINDOW_SHRINK / COMBINED: the activity window
    // attributes saved before the shrink, restored after the
    // attach returns and on mode off / onStop / exception, so
    // the launcher window is never stranded at canvas size.
    private var savedWindowAttrs: WindowManager.LayoutParams? = null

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
        // P129: never strand a shrunk activity window across stop.
        restoreWindow("onStop")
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
        restoreWindow("activity window detached")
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
     */
    private fun exchangeConfig() {
        val overlay = overlay ?: return
        val baseline = layoutParams ?: return
        val mode = resizeMode
        try {
            if (mode == FeedResizeMode.OFF) {
                // P129 OFF: baseline exactly — the activity's own
                // params object, the real configuration, the
                // original call path, no extra trace.
                attachOverlay(overlay, baseline, legacy = apiVersion < 3, mode = mode, configuration = null)
            } else {
                val rect = canvasRect()
                val legacy = apiVersion < 3
                val call = if (legacy) "windowAttached" else "windowAttached2"
                val bundleKeys = if (legacy) "none (legacy call, configuration not sent)" else "[layout_params, configuration, client_options]"
                val shrink = mode == FeedResizeMode.WINDOW_SHRINK || mode == FeedResizeMode.COMBINED
                try {
                    val configuration = if (mode == FeedResizeMode.CONFIG_LIE || mode == FeedResizeMode.COMBINED) {
                        doctoredConfiguration(rect)
                    } else {
                        null
                    }
                    // Baseline lp otherwise. For the shrink modes
                    // the attach gets a snapshot copy taken BEFORE
                    // the window shrinks, because the baseline
                    // object aliases the activity window attributes
                    // and would otherwise mutate with the shrink.
                    // INSTRUMENT and CONFIG_LIE attach the baseline
                    // object itself, geometry untouched.
                    val lp = if (shrink) {
                        WindowManager.LayoutParams().apply { copyFrom(baseline) }
                    } else {
                        baseline
                    }
                    val line = "P129 resize mode=$mode call=$call bundleKeys=$bundleKeys " +
                        "lp=${describeParams(lp)} canvas=$rect canvasSize=${rect.width()}x${rect.height()} " +
                        "configSent=${describeConfiguration(configuration ?: context.resources.configuration)} " +
                        "windowBefore=${describeWindowBounds()} " +
                        "clientOptions=$clientOptions api=$apiVersion"
                    FeedTraceStore.record(line)
                    lastResizeReadout = line
                    if (shrink) shrinkWindow(rect, mode)
                    try {
                        attachOverlay(overlay, lp, legacy = legacy, mode = mode, configuration = configuration)
                    } finally {
                        // Timing, flagged: the window is restored
                        // immediately after the attach call returns.
                        // If Google reads the host window bounds
                        // asynchronously after attach, the restore
                        // may kill the effect — the trace sequence
                        // (shrink, attach, restore) shows exactly
                        // what happened, in order.
                        if (shrink) restoreWindow("after attach returns", mode)
                    }
                } catch (e: Exception) {
                    // Never strand the user on an experiment:
                    // restore the window, then fall back to the
                    // baseline attach once, named.
                    restoreWindow("experiment exception", mode)
                    FeedTraceStore.record("P129 resize mode=$mode attach failed (${e.javaClass.simpleName}: ${e.message}) — baseline fallback attach")
                    lastResizeReadout = "P129 resize mode=$mode attach failed, baseline fallback used"
                    attachOverlay(overlay, baseline, legacy = apiVersion < 3, mode = FeedResizeMode.OFF, configuration = null)
                }
                FeedTraceStore.record(
                    "P129 resize mode=$mode attach returned echo=$overlayScroll " +
                        "overlayAttached=$overlayAttached hasContent=$hasContent exchanges=${configExchangeCount + 1} " +
                        "windowAfter=${describeWindowBounds()}",
                )
            }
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
        } catch (e: RemoteException) {
            FeedTraceStore.record("exchange failed: RemoteException")
            Log.w(TAG, "overlay exchange failed", e)
        }
    }

    /** P129: the one attach call, legacy (api < 3) or Bundle. */
    private fun attachOverlay(
        overlay: ILauncherOverlay,
        lp: WindowManager.LayoutParams,
        legacy: Boolean,
        mode: FeedResizeMode,
        configuration: Configuration?,
    ) {
        if (legacy) {
            overlay.windowAttached(lp, overlayCallback, clientOptions)
        } else {
            val bundle = Bundle().apply {
                putParcelable("layout_params", lp)
                putParcelable("configuration", configuration ?: context.resources.configuration)
                putInt("client_options", clientOptions)
            }
            if (mode != FeedResizeMode.OFF) {
                FeedTraceStore.record("P129 resize mode=$mode bundleKeys=${bundle.keySet()}")
            }
            overlay.windowAttached2(bundle, overlayCallback)
        }
    }

    /**
     * P129 CONFIG_LIE: a doctored copy of the real configuration
     * claiming the screen is canvas-sized. Fields changed, exact:
     * screenWidthDp and screenHeightDp from the canvas px at the
     * real density, smallestScreenWidthDp = the smaller of the
     * two, the screenLayout size bucket recomputed from that
     * smallest width. Judgment defaults, flagged:
     * windowConfiguration bounds are a hidden API and cannot be
     * set from an app, so that field is not lied about,
     * densityDpi is kept at the real value so dp-to-px stays
     * consistent with the real display, and orientation, font
     * scale and every other field are the real values — only the
     * claimed screen size lies.
     */
    private fun doctoredConfiguration(rect: Rect): Configuration {
        val real = context.resources.configuration
        val density = context.resources.displayMetrics.density
        val copy = Configuration(real)
        copy.screenWidthDp = Math.round(rect.width() / density)
        copy.screenHeightDp = Math.round(rect.height() / density)
        copy.smallestScreenWidthDp = minOf(copy.screenWidthDp, copy.screenHeightDp)
        val sizeBucket = when {
            copy.smallestScreenWidthDp >= 720 -> Configuration.SCREENLAYOUT_SIZE_XLARGE
            copy.smallestScreenWidthDp >= 600 -> Configuration.SCREENLAYOUT_SIZE_LARGE
            copy.smallestScreenWidthDp >= 320 -> Configuration.SCREENLAYOUT_SIZE_NORMAL
            else -> Configuration.SCREENLAYOUT_SIZE_SMALL
        }
        copy.screenLayout = (copy.screenLayout and Configuration.SCREENLAYOUT_SIZE_MASK.inv()) or sizeBucket
        FeedTraceStore.record(
            "P129 config lie real=${describeConfiguration(real)} sent=${describeConfiguration(copy)} " +
                "canvasPx=${rect.width()}x${rect.height()} density=$density densityDpiKept=${copy.densityDpi}",
        )
        return copy
    }

    /** P129: the configuration fields that carry the screen size. */
    private fun describeConfiguration(config: Configuration): String =
        "screenWidthDp=${config.screenWidthDp} screenHeightDp=${config.screenHeightDp} " +
            "smallestScreenWidthDp=${config.smallestScreenWidthDp} densityDpi=${config.densityDpi} " +
            "screenLayoutSize=${config.screenLayout and Configuration.SCREENLAYOUT_SIZE_MASK} " +
            "orientation=${config.orientation}"

    /** P129: activity window bounds readout for the trace. */
    private fun describeWindowBounds(): String {
        val activity = activityRef?.get() ?: return "no activity"
        val attrs = activity.window.attributes
        val decor = activity.window.decorView
        return "attrs(w=${attrs.width} h=${attrs.height} x=${attrs.x} y=${attrs.y} gravity=${attrs.gravity}) " +
            "decor(${decor.width}x${decor.height})"
    }

    /**
     * P129 WINDOW_SHRINK: resize the Otto activity window itself
     * to the canvas bounds for the duration of the attach call.
     * The original attributes are saved first and restored by
     * restoreWindow — after attach returns, on mode off, onStop
     * and on exception — so the window is never stranded small.
     */
    private fun shrinkWindow(rect: Rect, mode: FeedResizeMode) {
        val activity = activityRef?.get()
            ?: throw IllegalStateException("no activity for window shrink")
        if (savedWindowAttrs == null) {
            savedWindowAttrs = WindowManager.LayoutParams().apply {
                copyFrom(activity.window.attributes)
            }
        }
        val shrunk = WindowManager.LayoutParams().apply {
            copyFrom(activity.window.attributes)
            width = rect.width()
            height = rect.height()
            x = rect.left
            y = rect.top
            gravity = Gravity.TOP or Gravity.START
        }
        FeedTraceStore.record("P129 resize mode=$mode window shrink before=${describeWindowBounds()} canvas=$rect")
        activity.window.attributes = shrunk
        FeedTraceStore.record("P129 resize mode=$mode window shrink during=${describeWindowBounds()} canvas=$rect")
    }

    /** P129: restore the activity window saved by shrinkWindow. */
    private fun restoreWindow(reason: String, mode: FeedResizeMode = resizeMode) {
        val saved = savedWindowAttrs ?: return
        savedWindowAttrs = null
        val activity = activityRef?.get()
        if (activity == null) {
            FeedTraceStore.record("P129 resize mode=$mode window restore ($reason): no activity, saved attrs dropped")
            return
        }
        try {
            activity.window.attributes = saved
            FeedTraceStore.record("P129 resize mode=$mode window restored ($reason) after=${describeWindowBounds()}")
        } catch (e: Exception) {
            FeedTraceStore.record("P129 resize mode=$mode window restore failed ($reason, ${e.javaClass.simpleName}: ${e.message})")
        }
    }

    /**
     * P129 canvas rect, derived from HomeScreen's canvas padding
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

    /** P129: canvas rect as diagnostics text. */
    fun canvasRectText(): String {
        val rect = canvasRect()
        return "$rect (${rect.width()}x${rect.height()} px)"
    }

    /** P129 instrumentation: every LayoutParams field, one line. */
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
     * P129 master toggle. On selects INSTRUMENT if no mode is
     * chosen; off returns to OFF and restores the baseline.
     */
    fun setResizeExperiment(on: Boolean) {
        FeedTraceStore.record("P129 resize experiment toggle ${if (on) "ON" else "OFF"} (mode=$resizeMode)")
        if (!on) {
            resizeExperimentOn = false
            selectResizeMode(FeedResizeMode.OFF)
        } else {
            resizeExperimentOn = true
            if (resizeMode == FeedResizeMode.OFF) selectResizeMode(FeedResizeMode.INSTRUMENT)
        }
    }

    /**
     * P129 mode switch: restore any shrunk window, clean detach,
     * then reattach under the new mode. OFF restores the baseline
     * exactly. With no overlay held the mode simply applies at
     * the next attach.
     */
    fun selectResizeMode(mode: FeedResizeMode) {
        if (mode == resizeMode) return
        val old = resizeMode
        restoreWindow("mode switch $old -> $mode", old)
        resizeMode = mode
        resizeExperimentOn = mode != FeedResizeMode.OFF
        FeedTraceStore.record("P129 resize mode switch $old -> $mode canvas=${canvasRect()}")
        val current = overlay
        if (current == null) {
            FeedTraceStore.record("P129 resize mode=$mode no overlay held, applies at next attach")
            return
        }
        try {
            current.windowDetached(false)
            FeedTraceStore.record("P129 resize mode switch $old -> $mode detach returned echo=$overlayScroll overlayAttached=$overlayAttached")
        } catch (e: Exception) {
            FeedTraceStore.record("P129 resize mode switch $old -> $mode detach failed (${e.javaClass.simpleName}) — reattaching anyway")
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
                    FeedTraceStore.record("echo $progress (P129 resize mode=$resizeMode overlayAttached=$overlayAttached)")
                }
            }
        }

        override fun overlayStatusChanged(status: Int) {
            overlayAttached = status and 1 != 0
            if (resizeMode == FeedResizeMode.OFF) {
                FeedTraceStore.record("overlayAttached=$overlayAttached")
            } else {
                FeedTraceStore.record("overlayAttached=$overlayAttached (P129 resize mode=$resizeMode echo=$overlayScroll)")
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
    }
}
