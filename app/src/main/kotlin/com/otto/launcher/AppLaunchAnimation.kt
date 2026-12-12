package com.otto.launcher

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/**
 * App-open animation (D132, P5.20–P5.23): the frost fade + scale.
 *
 * When Otto opens an app, the app window fades in while scaling
 * gently up from just under full size, with a soft ease — Otto's
 * own animation, not the system slide-in. One helper, every
 * app-launch site calls it — canvas, drawer, folder, rail, dock
 * (stored default / single candidate / system default / assigned
 * target) and the Google Discover open — so the animation is the
 * same everywhere and cannot drift per surface.
 *
 * P5.22 (D132 fix): the P5.20 implementation passed the animation
 * only as an ActivityOptions Bundle — and on Robert's phone the
 * system slide-in still showed instead of the frost fade + scale
 * (P5.21 re-test, video abe12ce1…). The helper code was correct in
 * form (the Bundle is built from the same anim resources and
 * passed to startActivity), so the Bundle is being dropped for
 * these launcher new-task launches. The fix is belt and braces:
 * the Bundle stays, AND the transition is applied a second time at
 * the Activity level immediately after startActivity — via
 * overrideActivityTransition (API 34+) or overridePendingTransition
 * below it — which is the framework's guaranteed mechanism for the
 * pending transition. If the Bundle works, the override agrees
 * with it; if the Bundle is dropped, the override still lands.
 *
 * P5.23 fix-1 (D132): the remote animation was tried first and
 * REMOVED before it ever shipped — RemoteAnimation is not in the public SDK.
 * (Verified against the android-36 android.jar: there is no
 * RemoteAnimationAdapter, no RemoteAnimationTarget, no
 * IRemoteAnimationRunner, and no ActivityOptions.makeRemoteAnimation
 * — only makeCustomAnimation is public.) The Bundle + Activity-level
 * override is restored as the best public mechanism.
 *
 * Honest limits: the return-to-home animation (home button /
 * swipe-up gesture) stays the system's — Otto cannot pass
 * animation options there, because the system starts Otto, not
 * the other way round. The splash screen is the system's and
 * still shows first, so this is the window transition. And for
 * cross-task launches (every Otto launch carries
 * FLAG_ACTIVITY_NEW_TASK) the system may ignore both the Bundle
 * and the caller-side override on this Android version — the
 * device re-test is the proof, and if the slide-in still shows,
 * the remaining options need Robert's word (there is no other
 * public mechanism). If the custom animation cannot be built or
 * the animated launch fails, it falls back to a plain launch — an
 * app must never fail to open because of an animation.
 */
fun startAppWithOttoAnimation(context: Context, intent: Intent): Boolean {
    val options = runCatching {
        ActivityOptions.makeCustomAnimation(
            context,
            R.anim.otto_app_open_enter,
            R.anim.otto_app_open_exit,
        ).toBundle()
    }.getOrNull()
    if (options == null) {
        val plain = runCatching { context.startActivity(intent); true }
            .onFailure { Log.w("Otto", "App launch failed for ${intent.component}: $it") }
            .getOrDefault(false)
        if (plain) applyOpenTransition(context)
        return plain
    }
    val animated = runCatching { context.startActivity(intent, options) }
    if (animated.isSuccess) {
        applyOpenTransition(context)
        return true
    }
    Log.w("Otto", "Animated launch failed for ${intent.component}, retrying plain: ${animated.exceptionOrNull()}")
    val plain = runCatching { context.startActivity(intent); true }
        .onFailure { Log.w("Otto", "App launch failed for ${intent.component}: $it") }
        .getOrDefault(false)
    if (plain) applyOpenTransition(context)
    return plain
}

/**
 * The Activity-level open transition (P5.22, D132 fix): called on
 * the launching Activity immediately after startActivity, so the
 * frost fade + scale is the pending transition even when the
 * ActivityOptions Bundle is dropped. API 34+ uses
 * overrideActivityTransition (the non-deprecated replacement);
 * below 34 it is overridePendingTransition. A non-Activity context
 * has no transition to override — the Bundle is all it gets.
 */
@Suppress("DEPRECATION")
private fun applyOpenTransition(context: Context) {
    val activity = context as? Activity ?: run {
        Log.w("Otto", "App-open transition: non-Activity context, Bundle only")
        return
    }
    runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            activity.overrideActivityTransition(
                Activity.OVERRIDE_TRANSITION_OPEN,
                R.anim.otto_app_open_enter,
                R.anim.otto_app_open_exit,
            )
        } else {
            activity.overridePendingTransition(
                R.anim.otto_app_open_enter,
                R.anim.otto_app_open_exit,
            )
        }
        Log.i("Otto", "App-open transition applied (fade + scale)")
    }.onFailure {
        Log.w("Otto", "App-open transition override failed: $it")
    }
}
