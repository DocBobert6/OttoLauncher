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

    private val bridges = HashMap<Intent, OttoBridge>()

    override fun onBind(intent: Intent): IBinder? {
        val caller = intent.data
        if (caller == null) {
            Log.w(TAG, "bind with no data URI — refusing")
            return null
        }
        Log.i(TAG, "bind from $caller")
        return bridges.getOrPut(intent) {
            OttoBridge(applicationContext, intent, onNewConnection = {
                // A fresh connection supersedes any other caller.
                for ((key, other) in bridges) {
                    if (other !== it) {
                        Log.i(TAG, "disconnecting previous caller $key")
                        other.disconnect()
                    }
                }
            })
        }
    }

    override fun onUnbind(intent: Intent): Boolean {
        val caller = intent.data
        if (caller != null) {
            Log.i(TAG, "unbind from $caller")
            bridges.remove(intent)?.disconnect()
        }
        return super.onUnbind(intent)
    }

    companion object {
        private const val TAG = "OttoFeedService"
    }
}
