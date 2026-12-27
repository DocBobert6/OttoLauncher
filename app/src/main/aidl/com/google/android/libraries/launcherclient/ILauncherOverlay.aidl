// ILauncherOverlay — the Google Discover overlay interface.
//
// Wire-protocol definition: Otto's copy keeps the same package, name
// and method shape as the public launcherclient definition
// (LawnchairLauncher/launcherclient, src/main/aidl/com/google/android/
// libraries/launcherclient/ILauncherOverlay.aidl), so the binder
// descriptor agrees with the Google app's overlay service. The
// launcherclient repo carries no LICENSE file (GitHub's license
// endpoint 404s), so this file is treated as a protocol definition
// only — the interface shape is dictated by the wire, and the logic
// that drives it (FeedClient.kt) is Otto's own. Nothing is copied
// from Lawnchair's launcher code.
package com.google.android.libraries.launcherclient;

import android.view.WindowManager.LayoutParams;
import com.google.android.libraries.launcherclient.ILauncherOverlayCallback;

interface ILauncherOverlay {

    oneway void startScroll();

    oneway void onScroll(in float progress);

    oneway void endScroll();

    oneway void windowAttached(in LayoutParams lp, in ILauncherOverlayCallback cb, in int flags);

    oneway void windowDetached(in boolean isChangingConfigurations);

    oneway void closeOverlay(in int flags);

    oneway void onPause();

    oneway void onResume();

    oneway void openOverlay(in int flags);

    oneway void requestVoiceDetection(in boolean start);

    String getVoiceSearchLanguage();

    boolean isVoiceDetectionRunning();

    boolean hasOverlayContent();

    oneway void windowAttached2(in Bundle bundle, in ILauncherOverlayCallback cb);

    oneway void unusedMethod();

    oneway void setActivityState(in int flags);

    boolean startSearch(in byte[] data, in Bundle bundle);

}
