package com.otto.launcher

import android.app.Application

/**
 * Registered in the manifest (android:name=".OttoApplication") so crash
 * capture is live before MainActivity — and before its UniFFI call.
 *
 * P0.1: the handler is installed in init{}, the first code of ours that
 * runs, so even a crash inside onCreate is captured. The class lives in
 * the main package (com.otto.launcher) and the manifest name must match it
 * exactly — a mismatch here is the Rosie S4.1 crash (manifest named a class
 * that did not exist, so the app died before anything drew). Gate 6 in
 * check-apk.sh asserts the manifest Application class resolves in the dex.
 */
class OttoApplication : Application() {
    init {
        CrashCapture.install(this)
    }
}
