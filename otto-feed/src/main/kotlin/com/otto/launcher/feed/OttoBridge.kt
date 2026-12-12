package com.otto.launcher.feed

import amirz.aidlbridge.IBridge
import amirz.aidlbridge.IBridgeCallback
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import android.util.Log

/**
 * One half of the bridge: the [IBridge] stub Otto talks to.
 *
 * The chain is launcher -> Otto Feed -> Google app. The launcher asks
 * this bridge to connect ([bindService]); the bridge re-issues the
 * launcher's own overlay intent, re-addressed to the Google app
 * (`com.google.android.googlequicksearchbox`), and hands the Google
 * overlay binder back to the launcher wrapped in [OttoTransactProxy].
 * From the launcher's side the binder behaves exactly as if it had
 * bound the Google app directly — every transact is forwarded, raw,
 * to Google's binder.
 *
 * Why the detour works: the Google app serves its feed overlay only
 * to system apps and debuggable apps. Otto itself is a normal release
 * build, but Otto Feed is debuggable, and it is Otto Feed that binds
 * to Google — so Google accepts. That is the whole trick, and the
 * reason this APK can never be distributed through Google Play.
 *
 * Caller check: the launcher must identify itself as
 * `com.otto.launcher` in the bind intent's data URI
 * (`app://com.otto.launcher:<uid>`). Any other package is refused, so
 * an unrelated app cannot freeload on the debug bridge. What the
 * check lives in one place — [verifyCaller] — see its D58 comment.
 * In short: the package must be Otto's, the package must belong to
 * the calling UID, and the caller's signing certificate must equal
 * this app's own certificate (D58, the Vibes model, live since
 * P5.1).
 */
class OttoBridge(
    private val context: Context,
    bindIntent: Intent,
    private val onNewConnection: (OttoBridge) -> Unit,
) : IBridge.Stub() {

    /** Package of the launcher this bridge serves, from the data URI. */
    val callerPackage: String

    /** The launcher's intent, re-addressed to the Google app. */
    private val googleIntent: Intent

    // P126 (Step 8.3): connections and bindGeneration are mutated
    // from binder threads (bindService, disconnect via
    // onNewConnection/onUnbind/onDestroy) and read from the main
    // thread (ServiceConnection callbacks). Every mutation and
    // iteration is confined under this lock; callbacks to Otto are
    // made outside it so a re-ask cannot deadlock against it.
    private val lock = Any()
    private val connections = HashSet<ServiceConnection>()

    // P126 (Step 8.2): generation token per bindService call. A
    // connection may forward connect/disconnect to Otto only while
    // its generation is still current; pruning, disconnect, and
    // each fresh bind supersede older generations, so a stale
    // session's manual disconnect can never kill a fresh attach.
    private var bindGeneration = 0

    init {
        val caller = bindIntent.data
            ?: throw IllegalArgumentException("OttoBridge needs a data URI naming the caller")
        // Authority is "<package>:<uid>"; the package is before the colon.
        val authority = caller.encodedAuthority ?: ""
        callerPackage = authority.substringBefore(":")
        googleIntent = bindIntent.cloneFilter().apply {
            setPackage(GOOGLE_APP_PACKAGE)
            // Google must see the bridge as the client, not the launcher:
            // rewrite the authority to this app's package and uid.
            val bridgeAuthority = "${context.packageName}:${Process.myUid()}"
            data = caller.buildUpon().encodedAuthority(bridgeAuthority).build()
        }
    }

    override fun bindService(callback: IBridgeCallback, flags: Int) {
        verifyCaller()
        Log.i(TAG, "connect request from $callerPackage")
        onNewConnection(this)
        // P5.9: prune stale Google connections first — a fresh bind
        // means a fresh Otto session (the old one died without
        // unbinding: force-stop, crash, update kill), because the
        // normal toggle path unbinds the bridge service first
        // (onUnbind removes the bridge and disconnects). Left in
        // place, every Google disconnect/reconnect fanned out into
        // one DeadObjectException per dead Otto callback (P5.8 log:
        // ~38 stale connections, 77 exceptions).
        pruneStaleConnections()
        val generation = synchronized(lock) { ++bindGeneration }
        val connection = object : ServiceConnection {
            @Volatile private var connected = false

            private fun isCurrent(): Boolean =
                synchronized(lock) { generation == bindGeneration }

            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                if (connected) return
                connected = true
                if (!isCurrent()) {
                    Log.i(TAG, "stale Google connection superseded for $callerPackage — not forwarding")
                    return
                }
                Log.i(TAG, "Google overlay connected for $callerPackage")
                try {
                    callback.onServiceConnected(name, OttoTransactProxy(service))
                } catch (e: RemoteException) {
                    Log.w(TAG, "could not report connection to $callerPackage", e)
                }
            }

            override fun onServiceDisconnected(name: ComponentName) {
                if (!connected) return
                connected = false
                if (!isCurrent()) {
                    Log.i(TAG, "stale Google disconnect superseded for $callerPackage — not forwarding")
                    return
                }
                Log.i(TAG, "Google overlay disconnected for $callerPackage")
                try {
                    callback.onServiceDisconnected(name)
                } catch (e: RemoteException) {
                    Log.w(TAG, "could not report disconnection to $callerPackage", e)
                }
            }
        }
        if (context.bindService(googleIntent, connection, flags)) {
            synchronized(lock) { connections.add(connection) }
        } else {
            // P126 (Step 8.1, R5): report the bind failure through
            // the existing callback — no AIDL change. Silence here
            // left Otto unable to tell a refused Google bind from
            // Google accepting and never delivering. The name
            // names the Google package so Otto's trace reads
            // correctly; Otto distinguishes this report from a
            // forwarded death by whether an overlay was attached.
            Log.w(TAG, "bindService to the Google app failed for $callerPackage — reporting to Otto")
            try {
                callback.onServiceDisconnected(ComponentName(GOOGLE_APP_PACKAGE, ""))
            } catch (e: RemoteException) {
                Log.w(TAG, "could not report bind failure to $callerPackage", e)
            }
        }
    }

    /**
     * The single caller-acceptance point for the bridge — the one place
     * P5.1 touches to wire the signature lock.
     *
     * D58 (decided 2026-12-02, Robert; wired in P5.1): Otto and Otto
     * Feed share ONE permanent signing key, kept in the repo's CI
     * secrets, and the pair verifies each other's signature (the
     * Vibes model). The key was generated when P5.1 started, so the
     * certificate check below is live: from P5.1 on, every Otto build
     * carries the same permanent certificate and the bridge accepts
     * only a caller signed with it. A caller on a fresh debug
     * certificate (any pre-P5.1 build) is refused here.
     */
    private fun verifyCaller() {
        if (callerPackage != OTTO_LAUNCHER_PACKAGE) {
            Log.w(TAG, "refusing bridge for non-Otto caller: $callerPackage")
            throw SecurityException("$callerPackage is not allowed to use Otto Feed")
        }
        // D58 (P5.1): the signature lock. The data URI names the
        // caller, but a URI can lie; the UID cannot — so the package
        // must belong to the calling UID, and its signing certificate
        // must equal this app's own certificate. Certificates are
        // compared as bytes: the same permanent key signs both APKs,
        // so equality is the exact check, with no hardcoded hash to
        // maintain. A caller signed with any other key (including a
        // fresh debug certificate) is refused.
        val uid = Binder.getCallingUid()
        val pm = context.packageManager
        val uidPackages = pm.getPackagesForUid(uid) ?: emptyArray()
        if (callerPackage !in uidPackages) {
            Log.w(TAG, "refusing bridge: $callerPackage does not belong to calling uid $uid")
            throw SecurityException("$callerPackage is not the calling app")
        }
        val callerCert = runCatching {
            val info = pm.getPackageInfo(callerPackage, PackageManager.GET_SIGNING_CERTIFICATES)
            info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
        }.getOrNull()
        val ownCert = runCatching {
            val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
        }.getOrNull()
        if (callerCert == null || ownCert == null || !callerCert.contentEquals(ownCert)) {
            Log.w(TAG, "refusing bridge: $callerPackage is not signed with the Otto key")
            throw SecurityException("$callerPackage is not signed with the Otto key")
        }
    }

    /**
     * P5.9: unbinds and drops every Google connection this bridge
     * holds, without reporting a disconnect to their (possibly dead)
     * callbacks — unbinding a live service does not fire
     * onServiceDisconnected, so this is quiet. Used when a fresh bind
     * supersedes the old sessions.
     */
    private fun pruneStaleConnections() {
        val stale = synchronized(lock) {
            // Supersede every older generation even when there is
            // nothing to unbind: a queued callback from a pruned
            // session must not forward after the fresh bind.
            bindGeneration++
            val snapshot = connections.toList()
            connections.clear()
            snapshot
        }
        if (stale.isEmpty()) return
        Log.i(TAG, "pruning ${stale.size} stale Google connections for $callerPackage")
        for (connection in stale) {
            try {
                context.unbindService(connection)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "unbind of stale connection failed", e)
            }
        }
    }

    /**
     * Unbinds every Google connection this bridge holds. P126
     * (Step 8.2): the generation bump comes first, so the manual
     * onServiceDisconnected below is generation-guarded and does
     * NOT forward — this bridge is being torn down (unbind,
     * superseded by a newer caller, service destroy), and
     * forwarding would let a stale session kill a fresh attach
     * in Otto. Otto learns of a real teardown through its own
     * bridge bind (binding-died / process death), not this path.
     */
    fun disconnect() {
        val held = synchronized(lock) {
            bindGeneration++
            val snapshot = connections.toList()
            connections.clear()
            snapshot
        }
        Log.i(TAG, "disconnect $callerPackage (${held.size} connections)")
        for (connection in held) {
            try {
                context.unbindService(connection)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "unbind of stale connection failed", e)
            }
            connection.onServiceDisconnected(null)
        }
    }

    companion object {
        private const val TAG = "OttoBridge"
        const val OTTO_LAUNCHER_PACKAGE = "com.otto.launcher"
        const val GOOGLE_APP_PACKAGE = "com.google.android.googlequicksearchbox"
    }
}
