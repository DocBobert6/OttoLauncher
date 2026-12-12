package com.otto.launcher.feed

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log

/**
 * The Otto Feed bridge service.
 *
 * Otto binds here with the launcher3 WINDOW_OVERLAY action and a data
 * URI naming itself (`app://com.otto.launcher:<uid>`). Each distinct
 * bind intent gets its own [OttoBridge], keyed by that intent, so the
 * bridge knows which launcher it is serving; a bind with no data URI
 * is refused (null) because there is no caller to serve.
 *
 * Only one launcher is ever served at a time: when a new caller asks
 * the bridge to connect, any bridge serving a different caller is torn
 * down first. Otto is the only caller by design (the package check in
 * [OttoBridge]), so in practice this just keeps a stale Otto process
 * from holding the Google overlay open after a reinstall.
 */
class OttoFeedService : Service() {

    // P126 (Step 8.3): bridges is mutated from binder threads
    // (onNewConnection, via OttoBridge.bindService) and the main
    // thread (onBind/onUnbind/onDestroy). Every mutation and
    // iteration is confined under this lock; disconnects run
    // outside it.
    private val lock = Any()
    private val bridges = HashMap<Intent, OttoBridge>()

    override fun onBind(intent: Intent): IBinder? {
        val caller = intent.data
        if (caller == null) {
            Log.w(TAG, "bind with no data URI — refusing")
            return null
        }
        Log.i(TAG, "bind from $caller")
        return synchronized(lock) {
            bridges.getOrPut(intent) {
                OttoBridge(applicationContext, intent, onNewConnection = { current ->
                    supersedeOtherBridges(current)
                })
            }
        }
    }

    /**
     * A fresh connection supersedes any other caller. P126
     * (Step 8.3): superseded bridges are REMOVED from the map,
     * not merely disconnected — leaving them in leaked a bridge
     * per stale session and kept their Google binds in the
     * iteration set forever.
     */
    private fun supersedeOtherBridges(current: OttoBridge) {
        val stale = synchronized(lock) {
            val others = bridges.values.filter { it !== current }
            bridges.entries.removeAll { it.value !== current }
            others
        }
        for (other in stale) {
            Log.i(TAG, "disconnecting previous caller ${other.callerPackage}")
            other.disconnect()
        }
    }

    override fun onUnbind(intent: Intent): Boolean {
        val caller = intent.data
        if (caller != null) {
            Log.i(TAG, "unbind from $caller")
            val removed = synchronized(lock) { bridges.remove(intent) }
            removed?.disconnect()
        }
        return super.onUnbind(intent)
    }

    /** P126 (Step 8.3): tear every bridge down with the service. */
    override fun onDestroy() {
        val held = synchronized(lock) {
            val snapshot = bridges.values.toList()
            bridges.clear()
            snapshot
        }
        Log.i(TAG, "destroy: disconnecting ${held.size} bridges")
        for (bridge in held) {
            bridge.disconnect()
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "OttoFeedService"
    }
}
