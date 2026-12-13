package com.otto.launcher

import android.app.admin.DeviceAdminReceiver

/**
 * Device admin receiver (P3 picker action "Lock screen"): the ONLY
 * admin power Otto asks for is force-lock (res/xml/device_admin.xml).
 * It exists so a dock or rail button can lock the screen; it does
 * nothing else, and the user can remove it in Settings at any time.
 */
class OttoDeviceAdminReceiver : DeviceAdminReceiver()
