// ILauncherOverlayCallback — the overlay's callbacks to the launcher.
//
// Wire-protocol definition: same package, name and method shape as the
// public launcherclient definition (see ILauncherOverlay.aidl). The
// overlay reports its own scroll (a user gesture inside the feed) and
// its status (bit 0 = service connected) through these two calls.
package com.google.android.libraries.launcherclient;

interface ILauncherOverlayCallback {

    oneway void overlayScrollChanged(float progress);

    oneway void overlayStatusChanged(int status);

}
