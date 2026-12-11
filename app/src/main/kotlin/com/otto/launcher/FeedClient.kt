package com.otto.launcher

import amirz.aidlbridge.IBridge
import amirz.aidlbridge.IBridgeCallback
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import android.util.Log
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
 * directly: the debug build happens to be debuggable today, which
 * would let a direct bind work by accident, but the companion is the
 * supported path and the device test must prove the bridge, not the
 * accident.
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

    /** True while the bridge (or overlay) binder is held. */
    var connected by mutableStateOf(false)
        private set

    /**
     * P5.7: miniature feed — the feed page is a canvas-sized window,
     * not a full-screen overlay. P5.8: OFF by Robert's word
     * (2026-12-03) — the device re-test proved Google ignores
     * canvas-sized layout_params, and web research confirmed no
     * launcher has ever shown the real feed smaller than full-screen.
     * The miniature is CLOSED; P5.9 removed the branch code, and the
     * flag stays false as the experiment record. Do not re-propose it.
     */
    var miniatureFeed by mutableStateOf(false)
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

    /** P124 (F71): rebinds since the last disconnect (one session). */
    var rebindCount by mutableStateOf(0)
        private set

    /** P124 (F73): the pending bind/attach timeout, if any. */
    private var bridgeTimeoutJob: Job? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var overlay: ILauncherOverlay? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var activityRef: WeakReference<Activity>? = null
    private var bound = false
    private var enabled = false

    /** P5.7: the activity window attributes the canvas params are copied from. */

    /** Activity-state bits for setActivityState (api >= 4): 1 = started, 2 = resumed. */
    private var activityState = 0

    /** The overlay API version, from the Google service's metadata (default 1). */
    private val apiVersion: Int by lazy {
        val intent = Intent(ACTION_OVERLAY).setPackage(GOOGLE_PACKAGE).setData(overlayDataUri)
        val info = context.packageManager.resolveService(intent, PackageManager.GET_META_DATA)
        info?.serviceInfo?.metaData?.getInt("service.api.version", 1) ?: 1
    }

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
     * P5.9 (F4 + freeze fix): the bind flags the bridge passes to the
     * Google service: AUTO_CREATE | DEBUG_UNBIND | ABOVE_CLIENT — and
     * NOT NOT_FOREGROUND. NOT_FOREGROUND told the system not to raise
     * Google's process on the strength of this binding, so Google sat
     * at adj 915 (cached) while its overlay was the focused window and
     * the CachedAppOptimizer froze it mid-swipe (P5.8 log:
     * do_freezer_trap, ANR, kill for 'bg anr'). Dropping it keeps
     * Google at higher importance while bound — the battery trade-off
     * is that Google's process stays warm whenever the overlay is
     * bound.
     */
    private val clientFlags: Int
        get() = (if (enabled) 1 else 0) or Context.BIND_AUTO_CREATE or
            Context.BIND_DEBUG_UNBIND or Context.BIND_ABOVE_CLIENT

    /** The data URI that names Otto to the bridge and to Google. */
    private val overlayDataUri: Uri =
        Uri.parse("app://com.otto.launcher:${Process.myUid()}?v=7&cv=9")

    /** Bind the bridge (or report that none is installed). */
    fun connect() {
        enabled = true
        if (bound) return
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
            } else {
                // P124 (F73): the bind/attach timeout — if the
                // bridge does not deliver an overlay within
                // BRIDGE_TIMEOUT_MS, the trace and the diagnostics
                // page say "bridge not responding" instead of
                // sitting forever with connected == false.
                bridgeNotResponding = false
                bridgeTimeoutJob?.cancel()
                bridgeTimeoutJob = scope.launch {
                    delay(BRIDGE_TIMEOUT_MS)
                    if (!connected) {
                        bridgeNotResponding = true
                        FeedTraceStore.record("bridge not responding: no overlay ${BRIDGE_TIMEOUT_MS / 1000} s after connect — force-stop Otto Feed from Settings")
                    }
                }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "bind to ${resolved.packageName} failed", e)
            bound = false
        }
    }

    /** Unbind and drop the overlay. */
    fun disconnect() {
        FeedTraceStore.record("disconnect")
        enabled = false
        bridgeTimeoutJob?.cancel()
        bridgeTimeoutJob = null
        bridgeNotResponding = false
        rebindCount = 0
        if (bound) {
            try {
                context.unbindService(connection)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "unbind while not bound", e)
            }
            bound = false
        }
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
        // P124 (F70): ONLY here — the two manual buttons. rebind()
        // (automatic) must NOT set this flag.
        navigateHomeOnAttach = true
        disconnect()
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
     * P123 (§3.4): the wedge — a dead overlay Otto still thinks is
     * alive. Drop the overlay, clear bound, and re-bind from
     * connect() — a fresh binder — instead of calling
     * exchangeConfig() into the same dead one again. Log the wedge
     * to the trace so the diagnostics show it.
     */
    fun rebind() {
        rebindCount++
        FeedTraceStore.record("wedge: overlay dropped, re-binding (#$rebindCount) hasContent=$hasContent echo=$overlayScroll unreachable=$contentCheckUnreachable")
        setOverlay(null)
        bound = false
        connect()
    }

    fun onStart() {
        activityState = activityState or 1
        if (apiVersion >= 4) setActivityState()
    }

    fun onStop() {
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
        // P5.9: the miniature is CLOSED (branch removed) — the overlay
        // always takes the activity's full window attributes.
        layoutParams = activity.window.attributes
        exchangeConfig()
    }

    /** The activity's window is going away: detach the overlay. */
    fun onDetachedFromWindow() {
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
        Log.d(TAG, "startScroll")
        try {
            overlay?.startScroll()
        } catch (e: RemoteException) {
            Log.w(TAG, "startScroll failed", e)
        }
    }

    fun setScroll(progress: Float) {
        // P5.6: boundary-only logging — settle values, so the steady
        // state stays quiet.
        if (progress == 0f || progress == 1f) {
            Log.d(TAG, "onScroll($progress)")
        }
        try {
            overlay?.onScroll(progress)
        } catch (e: RemoteException) {
            Log.w(TAG, "onScroll failed", e)
        }
    }

    fun endScroll() {
        Log.d(TAG, "endScroll")
        try {
            overlay?.endScroll()
        } catch (e: RemoteException) {
            Log.w(TAG, "endScroll failed", e)
        }
        dumpState("after endScroll")
    }

    /** P5.6: debug state dump — discriminates binder-dead vs
     * window-mispositioned vs mirror race in the next bug report.
     * Log.d only; called at the scroll boundary. */
    fun dumpState(prefix: String) {
        Log.d(TAG, "$prefix: connected=$connected overlayAttached=$overlayAttached hasContent=$hasContent overlayScroll=$overlayScroll")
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
        FeedTraceStore.record(if (newOverlay != null) "overlay attached" else "overlay detached")
        if (newOverlay != null) {
            echoSeenSinceAttach = false
            contentCheckUnreachable = false
            bridgeTimeoutJob?.cancel()
            bridgeTimeoutJob = null
            bridgeNotResponding = false
            exchangeConfig()
        } else {
            hasContent = null
            overlayAttached = false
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
        val lp = layoutParams ?: return
        try {
            if (apiVersion < 3) {
                overlay.windowAttached(lp, overlayCallback, clientOptions)
            } else {
                val bundle = Bundle().apply {
                    putParcelable("layout_params", lp)
                    putParcelable("configuration", context.resources.configuration)
                    putInt("client_options", clientOptions)
                }
                overlay.windowAttached2(bundle, overlayCallback)
            }
            if (apiVersion >= 4) {
                overlay.setActivityState(activityState)
            } else if (activityState and 2 != 0) {
                overlay.onResume()
            } else {
                overlay.onPause()
            }
            // hasOverlayContent is a synchronous binder call: run it
            // off the main thread.
            // P123 (§3.2): a RemoteException here means the overlay is
            // unreachable — that is false, not null. Null shows
            // nothing (the blank page); false shows the failure note.
            scope.launch(Dispatchers.IO) {
                hasContent = runCatching { overlay.hasOverlayContent() }.onFailure {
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
        scope.launch(Dispatchers.IO) {
            // P123 (§3.2): a RemoteException here means the overlay is
            // unreachable — that is false, not null. Null shows
            // nothing (the blank page); false shows the failure note.
            hasContent = runCatching { overlay.hasOverlayContent() }.onFailure {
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

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            // P124 (F73, H2): the bind-level event — "bridge
            // connected" with no later "overlay attached" is the
            // bridge-connected-but-never-delivering case.
            FeedTraceStore.record("bridge connected: ${name.packageName}")
            try {
                if (service.interfaceDescriptor == IBridge.DESCRIPTOR) {
                    // A bridge: ask it to connect us to the Google overlay.
                    try {
                        IBridge.Stub.asInterface(service).bindService(bridgeCallback, clientFlags)
                    } catch (e: RemoteException) {
                        FeedTraceStore.record("bridge bindService failed: RemoteException")
                        Log.w(TAG, "bridge bindService failed", e)
                    }
                } else {
                    // The binder IS the overlay (a direct overlay service).
                    setOverlay(ILauncherOverlay.Stub.asInterface(service))
                }
            } catch (e: RemoteException) {
                Log.w(TAG, "could not read the service descriptor", e)
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            Log.w(TAG, "overlay service disconnected")
            // P5.9 (F1): clear bound so connect() can re-bind — the old
            // code left bound == true, connected == false forever.
            bound = false
            setOverlay(null)
        }
    }

    private val bridgeCallback = object : IBridgeCallback.Stub() {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            setOverlay(ILauncherOverlay.Stub.asInterface(service))
        }

        override fun onServiceDisconnected(name: ComponentName) {
            Log.w(TAG, "bridge overlay disconnected")
            // P5.9 (F1): clear bound so connect() can re-bind — the old
            // code left bound == true, connected == false forever.
            bound = false
            setOverlay(null)
        }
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
            // stream would flood the 20-event cap.
            if (progress == 0f || progress == 1f) {
                FeedTraceStore.record("echo $progress")
            }
        }

        override fun overlayStatusChanged(status: Int) {
            overlayAttached = status and 1 != 0
            FeedTraceStore.record("overlayAttached=$overlayAttached")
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
    }
}
