package com.otto.launcher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/**
 * Lock-screen AccessibilityService (P4.12, D101): the Lock screen
 * action locks through this service first (GLOBAL_ACTION_LOCK_SCREEN),
 * which behaves like the power button and preserves biometric unlock
 * — DevicePolicyManager.lockNow() (the P3 path) forces a PIN/pattern
 * instead (AOSP: lockNow() calls requireStrongAuth
 * STRONG_AUTH_REQUIRED_AFTER_DPM_LOCK_NOW). The service does exactly
 * one thing: it holds no state, reads no window content (see
 * res/xml/accessibility_lock_service.xml: typeWindowStateChanged
 * only, canRetrieveWindowContent=false — and onAccessibilityEvent
 * ignores the event), and handles no events. It records
 * itself while the system has it bound, so tryLockScreen can tell
 * whether the service is usable without binding anything itself.
 *
 * Enabling (one-time, app-guided): the user enables it in Settings →
 * Accessibility → Otto Lock screen; tryLockScreen opens those
 * settings when neither the service nor Device Admin is set up.
 * Because Otto is sideloaded, Android 13+ requires "Allow restricted
 * settings" first (App info → ⋮ menu) before the toggle can be
 * switched on — the system points the user at that step.
 */
class OttoLockAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        private var instance: AccessibilityService? = null

        /** True while the system has this service bound. */
        @Volatile
        var isConnected: Boolean = false
            private set

        /**
         * Lock via the service. Returns false when the service is not
         * connected or the action did not run — the caller falls back
         * to DevicePolicyManager.lockNow().
         */
        fun lockScreen(): Boolean {
            val service = instance ?: return false
            return runCatching {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
            }.getOrDefault(false)
        }

        /**
         * P101 (D159): open the notification shade via the service.
         * Returns false when the service is not connected or the
         * action did not run — the caller opens the Accessibility
         * settings instead (the same just-in-time enable prompt as
         * Lock). There is no Device Admin fallback: the shade is an
         * accessibility action only.
         */
        fun showNotifications(): Boolean {
            val service = instance ?: return false
            return runCatching {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            }.getOrDefault(false)
        }
    }

    override fun onServiceConnected() {
        instance = this
        isConnected = true
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        isConnected = false
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Nothing to observe: this service only locks the screen.
    }

    override fun onInterrupt() {
        // Nothing to interrupt: the service holds no ongoing work.
    }
}
