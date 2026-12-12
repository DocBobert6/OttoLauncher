package com.otto.launcher.feed

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException

/**
 * A pass-through binder: every transact the launcher makes on the
 * Google overlay interface is forwarded, untouched, to the real
 * Google binder this proxy wraps.
 *
 * This is what lets the launcher talk to the Google app *through* the
 * debuggable bridge process while believing it holds Google's binder
 * directly — the proxy carries no state and interprets nothing, so the
 * overlay protocol (whatever version of it the installed Google app
 * speaks) passes through unchanged.
 */
class OttoTransactProxy(private val target: IBinder) : Binder() {

    @Throws(RemoteException::class)
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        return target.transact(code, data, reply, flags)
    }
}
