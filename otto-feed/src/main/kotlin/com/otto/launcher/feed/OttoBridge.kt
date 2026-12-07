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
 * check is, and what it will become, lives in one place —
 * [verifyCaller] — see its D58 comment. In short: today it is a
 * package check only (any signature accepted); at P5.1 integration
 * it also verifies the caller's signing certificate against Otto's
 * own certificate (D58, the Vibes model).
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

    private val connections = HashSet<ServiceConnection>()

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
        val connection = object : ServiceConnection {
            private var connected = false

            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                if (connected) return
                connected = true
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
                Log.i(TAG, "Google overlay disconnected for $callerPackage")
                try {
                    callback.onServiceDisconnected(name)
                } catch (e: RemoteException) {
                    Log.w(TAG, "could not report disconnection to $callerPackage", e)
                }
            }
        }
        if (context.bindService(googleIntent, connection, flags)) {
            connections.add(connection)
        } else {
            Log.w(TAG, "bindService to the Google app failed for $callerPackage")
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
        if (connections.isEmpty()) return
        Log.i(TAG, "pruning ${connections.size} stale Google connections for $callerPackage")
        for (connection in connections) {
            try {
                context.unbindService(connection)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "unbind of stale connection failed", e)
            }
        }
        connections.clear()
    }

    /** Unbinds every Google connection this bridge holds. */
    fun disconnect() {
        Log.i(TAG, "disconnect $callerPackage (${connections.size} connections)")
        for (connection in connections) {
            try {
                context.unbindService(connection)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "unbind of stale connection failed", e)
            }
            connection.onServiceDisconnected(null)
        }
        connections.clear()
    }

    companion object {
        private const val TAG = "OttoBridge"
        const val OTTO_LAUNCHER_PACKAGE = "com.otto.launcher"
        const val GOOGLE_APP_PACKAGE = "com.google.android.googlequicksearchbox"
    }
}
