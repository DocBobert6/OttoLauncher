package com.otto.launcher

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Point
import android.util.Log
import android.view.Display

/**
 * Otto for the car, build 1 (P133): car detection and runtime
 * orientation.
 *
 * Detection is automatic by display, with no coupling to any
 * car app (decision 7): Otto is on the car face when its window
 * sits on a NON-built-in display (displayId != 0, the default
 * display) whose bounds are wide (width > height). The built-in
 * display is always the phone, whatever its bounds — the phone
 * face never rotates. A non-built-in display with portrait
 * bounds is not treated as a car either; the wide-bounds half
 * of the rule is what keeps a portrait secondary display (a
 * mirrored phone-shaped surface) on the phone face.
 *
 * The bounds come from Display.getRealSize — deprecated in
 * API 30 in favour of WindowMetrics, but it exists since
 * API 17, so it is safe at Otto's minSdk 29 with no version
 * guard, and it answers for the display the activity is
 * actually on (windowManager.defaultDisplay is the activity's
 * display, the same read applyAutoFps already makes). A failed
 * read answers phone: the built-in behaviour is the safe
 * default, never a landscape phone.
 */
fun ottoIsCarDisplay(activity: Activity): Boolean {
    val display = runCatching { activity.windowManager.defaultDisplay }
        .getOrNull() ?: return false
    if (display.displayId == Display.DEFAULT_DISPLAY) return false
    val size = Point()
    @Suppress("DEPRECATION")
    val read = runCatching { display.getRealSize(size); true }
        .getOrDefault(false)
    if (!read) return false
    return size.x > size.y
}

/**
 * Runtime orientation (P133) — the manifest portrait lock is
 * gone, so the orientation is requested here instead: portrait
 * on the built-in display, landscape on the car display.
 * MainActivity calls this as early as possible in onCreate,
 * before setContent, and again on resume and on a Home press,
 * so moving between displays lands on the right face.
 *
 * The request is only written when it differs from the current
 * requested orientation. On the phone the window is already
 * portrait when this runs, so requesting portrait changes
 * nothing on screen — no rotation, no flash, no recreate loop.
 * The same holds in the car once landscape is requested: a
 * re-check on resume writes nothing. Returns true when the
 * car face applies, so the caller branches on the same read
 * that set the orientation.
 */
fun applyOttoOrientation(activity: Activity): Boolean {
    val car = ottoIsCarDisplay(activity)
    val want = if (car) {
        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
    } else {
        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }
    if (activity.requestedOrientation != want) {
        activity.requestedOrientation = want
        Log.i("Otto", "Otto orientation: ${if (car) "car landscape" else "phone portrait"}")
    }
    return car
}
