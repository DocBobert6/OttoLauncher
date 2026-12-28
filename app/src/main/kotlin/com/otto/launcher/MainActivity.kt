package com.otto.launcher

import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcelable
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.otto.core.ottoEcho
import com.otto.core.ottoVersion
import java.io.File
import kotlinx.coroutines.flow.MutableSharedFlow

class MainActivity : ComponentActivity() {
    // P5.9 (F7): Home-press requests — a SharedFlow with no replay,
    // so a configuration-change recomposition never replays a stale
    // request. Delivered by onNewIntent (launchMode is singleTask).
    private val goHomeRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    // P115 (D164): pin requests from the browser — Chrome's "Add to
    // Home screen" calls ShortcutManager.requestPinShortcut() and the
    // system sends ACTION_CONFIRM_PIN_SHORTCUT with a PinItemRequest
    // to the default launcher. replay = 1 (not 0 like goHomeRequests):
    // a cold-start request arrives with the launch intent in onCreate,
    // before HomeScreen has collected the flow, and must survive until
    // it does. Delivered by onNewIntent (singleTask) and onCreate.
    private val pinRequests =
        MutableSharedFlow<LauncherApps.PinItemRequest>(replay = 1, extraBufferCapacity = 1)

    // P133 (Otto for the car, build 1): which face launchHome
    // last put on screen — true for the car face, false for
    // the phone face, null while no home face is showing
    // (crash report or onboarding). A resume or Home press
    // that finds the display no longer matching the face
    // re-launches home on the right face (recheckCarFace).
    private var homeFaceCar: Boolean? = null

    // P5.9 (F7): with launchMode="singleTask" a Home press while Otto
    // is alive arrives here instead of stacking a new MainActivity.
    // The request goes to HomeScreen, which scrolls the pager home —
    // the Compose equivalent of AOSP's moveToDefaultScreen. Gated on
    // ACTION_MAIN so only a Home press / launcher-icon tap triggers
    // it.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // P133: a Home press can arrive on a different display
        // than the face on screen (the car connected or left
        // while Otto was alive) — land on the right face.
        recheckCarFace()
        if (intent.action == Intent.ACTION_MAIN) {
            goHomeRequests.tryEmit(Unit)
        }
        // P115 (D164): the pin request rides the same intent — the
        // extra is present only on a pin request. Untyped
        // getParcelableExtra + cast: minSdk 29, the API-33 typed
        // overload is not available.
        (intent.getParcelableExtra<Parcelable>(LauncherApps.EXTRA_PIN_ITEM_REQUEST)
            as? LauncherApps.PinItemRequest)?.let { pinRequests.tryEmit(it) }
    }
    // P2.5 fix 2: the status-bar icon colour follows the ACTUAL
    // background behind the status bar, not just the theme — see
    // applyStatusBarAppearance below. P2.4 made it follow the theme
    // only, so in light mode on a dark wallpaper the icons vanished
    // (dark-on-dark — only the battery "31" read, Robert's 7:24 PM
    // shots). The P1.1 background check (isBackgroundDark, top strip of
    // the wallpaper bitmap) is NOT restored: the bitmap it sampled is
    // null on Android 14+ (see HomeScreen loadWallpaperBitmap), so it
    // would answer from a null bitmap again. The background now comes
    // from WallpaperManager.getWallpaperColors
    // (isStatusBarBackgroundDark, below) — the system's own colour
    // analysis, no bitmap read, no permission. The activity recreates
    // on theme change (no configChanges in the manifest), so onCreate
    // re-reads the theme, and onResume re-applies it so a return from
    // another app cannot leave the icons in the wrong colour.
    private fun isDarkTheme(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    // P2.5 fix 2: re-apply the status-bar icons when the wallpaper
    // colours change (the user changed the system wallpaper while Otto
    // was running).
    private val wallpaperColorsListener =
        WallpaperManager.OnColorsChangedListener { _, _ ->
            applyStatusBarAppearance()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // P133 (Otto for the car, build 1): runtime orientation
        // replaces the manifest portrait lock — portrait on the
        // built-in display, landscape on a car display
        // (CarDisplay.kt). Set as early as possible, before any
        // setContent, so the first frame is already the right
        // way up; on the phone the window is already portrait,
        // so this changes nothing on screen (no rotation, no
        // flash, no recreate loop).
        applyOttoOrientation(this)
        // P115 (D164): a pin request can arrive with the launch intent
        // on a cold start (Otto was dead) — emit it on the same flow;
        // replay = 1 keeps it until HomeScreen collects it.
        (intent.getParcelableExtra<Parcelable>(LauncherApps.EXTRA_PIN_ITEM_REQUEST)
            as? LauncherApps.PinItemRequest)?.let { pinRequests.tryEmit(it) }
        enableEdgeToEdge()
        // P4.1 (HAPTICS.md §4): bind the haptics object once — the
        // application context only — so every dock button's play()
        // call has a vibrator to use.
        Haptics.bind(this)
        // P2.5 fix 2: status-bar icons follow the actual background
        // behind the status bar (see applyStatusBarAppearance) —
        // enableEdgeToEdge() on its own picks dark icons in light theme,
        // which are unreadable on a dark background, and light icons in
        // dark theme; the explicit apply keeps both modes readable.
        applyStatusBarAppearance()
        // P2.5 fix 2: re-apply when the wallpaper colours change (the
        // user changed the system wallpaper while Otto was running).
        WallpaperManager.getInstance(this).addOnColorsChangedListener(
            wallpaperColorsListener,
            Handler(Looper.getMainLooper()),
        )
        // P0.1: a crash file from a previous run is shown BEFORE any Rust
        // call — a startup crash would otherwise kill the app again before
        // the report could ever be seen or shared.
        // P5.19 (D112): the stored theme + font for the crash and
        // onboarding screens (both render before HomeScreen loads,
        // so they resolve the font here instead of through it).
        val storedSettings = SettingsStore(this).all()
        val storedFontFamily = fontFamilyFor(
            storedSettings.fontChoice,
            CustomFontStore(this).loadTypeface(),
        )
        val pending = CrashCapture.pendingFile(this)
        if (pending != null) {
            setContent {
                // P4.1 (D4): the crash screen uses the stored theme
                // (its Buttons would otherwise be the default
                // MaterialTheme purple).
                OttoTheme(themeMode = storedSettings.theme, themeFamily = storedSettings.themeFamily, strength = storedSettings.strength, fontFamily = storedFontFamily) {
                    CrashReportScreen(
                        file = pending,
                        onShare = { shareCrashReport(pending) },
                        onDismiss = {
                            CrashCapture.delete(pending)
                            launchHome()
                        },
                    )
                }
            }
            return
        }
        // P3.4 (D33) + P4.9 (D96): first-run onboarding — TWO steps
        // now, the default-launcher step first, then All files access
        // (the real Haze blur source), shown once. The default step
        // was missing entirely (audit shot 10: no such step anywhere
        // in the app) — a fresh user stayed on their old launcher
        // until they happened to press Home and pick Otto. Either
        // step is skipped when already satisfied (Otto already the
        // default, or the grant already held); if neither is
        // outstanding there is no onboarding at all. Any result from
        // the home chooser advances — the step must never trap the
        // user. Either button on the files step marks the onboarding
        // shown before leaving it: the grant button opens the All
        // files access page for Otto and home loads underneath, so a
        // return from Settings lands on the home screen — and
        // HomeScreen's ON_RESUME wallpaper reload picks the bitmap up
        // if the grant was given. The skip path proves the app works
        // without the grant (the current fallback stays).
        // P4.9 (item 8): the wallpaper shows through the onboarding —
        // the system draws it behind the translucent window (pre-grant
        // Otto cannot read the file on Android 14+, P2.5), so the
        // screen is not a black slab any more; HomeScreen restores the
        // window flags when it loads.
        val needsDefault = !isDefaultLauncher(this)
        val needsFiles = !isAllFilesAccessGranted(this)
        // P4.13 (D106): the lock step is needed when Otto's Lock screen
        // service is not connected — the user has never enabled it. It
        // is optional and skippable (the lock is opt-in), so it is the
        // last step, after the default and files steps, and it advances
        // on any result. isConnected is a public companion var on the
        // service (P4.12, D101).
        val needsLock = !OttoLockAccessibilityService.isConnected
        // P5.20 (D44/D50): the permissions step is needed when
        // either grant is missing — notification access for badges,
        // usage access for suggestions. Both are optional and
        // skippable; the step is the last one, after default/files/
        // lock, and is skipped when both are already granted.
        // P101 (D158): usage access is not asked while the
        // suggestions UI is hidden — the step is needed for
        // notification access alone.
        val needsPermissions = !hasNotificationAccess(this) || (SUGGESTIONS_VISIBLE && !hasUsageAccess(this))
        if (!isOnboardingShown(this) && (needsDefault || needsFiles || needsLock || needsPermissions)) {
            onWallpaperChanged(null)
            setContent {
                // P4.1 (D4): the onboarding screen uses the stored theme
                // for consistency (its own colours are explicit, so the
                // wrap changes nothing visually today).
                OttoTheme(themeMode = storedSettings.theme, themeFamily = storedSettings.themeFamily, strength = storedSettings.strength, fontFamily = storedFontFamily) {
                    val step = remember {
                        mutableStateOf(
                            if (needsDefault) 0 else if (needsFiles) 1 else if (needsLock) 2 else 3,
                        )
                    }
                    // P5.20 (D44/D50): bumps on every ON_RESUME while
                    // onboarding is showing, so the permissions step
                    // re-reads the grant states when Otto returns
                    // from a Settings page.
                    val resumeTick = remember { mutableStateOf(0) }
                    // P4.14 (D106 rework): which stage of the lock
                    // step is showing — 0 = the Accessibility
                    // attempt, 1 = restricted settings (the app-info
                    // page), 2 = the Accessibility toggle. Three
                    // stages because Otto is sideloaded: on Android
                    // 13+ the "Allow restricted settings" option only
                    // appears in App info AFTER the first blocked
                    // Accessibility attempt, so the attempt comes
                    // first (Robert's P4.13 device check).
                    val lockStage = remember { mutableStateOf(0) }
                    // P4.14 (D106 rework): set when a stage's button
                    // launches a Settings page; cleared when Otto
                    // returns to the foreground, which advances the
                    // stage. The P4.13 launcher-result callback never
                    // fired — the result does not come back from
                    // Settings' App-info page (Robert's video: two
                    // trips to App info, still stage 0 at 10 s) — so
                    // the advance rides on ON_RESUME instead. Any
                    // return advances, so the step still never traps
                    // the user. The flag starts false, so the first
                    // resume (and returns from the default/files
                    // steps) advance nothing.
                    val pendingLockReturn = remember { mutableStateOf(false) }
                    DisposableEffect(Unit) {
                        val observer = LifecycleEventObserver { _, event ->
                            if (event == Lifecycle.Event.ON_RESUME) {
                                resumeTick.value += 1
                            }
                            if (event == Lifecycle.Event.ON_RESUME && pendingLockReturn.value) {
                                pendingLockReturn.value = false
                                if (lockStage.value < 2) {
                                    lockStage.value += 1
                                } else if (needsPermissions) {
                                    step.value = 3
                                } else {
                                    markOnboardingShown(this@MainActivity)
                                    launchHome()
                                }
                            }
                        }
                        lifecycle.addObserver(observer)
                        onDispose { lifecycle.removeObserver(observer) }
                    }
                    fun advanceFromDefault() {
                        if (needsFiles) {
                            step.value = 1
                        } else if (needsLock) {
                            step.value = 2
                        } else if (needsPermissions) {
                            step.value = 3
                        } else {
                            markOnboardingShown(this)
                            launchHome()
                        }
                    }
                    fun advanceFromFiles() {
                        if (needsLock) {
                            step.value = 2
                        } else if (needsPermissions) {
                            step.value = 3
                        } else {
                            markOnboardingShown(this)
                            launchHome()
                        }
                    }
                    val defaultLauncher = rememberLauncherForActivityResult(
                        ActivityResultContracts.StartActivityForResult(),
                    ) { advanceFromDefault() }
                    OnboardingScreen(
                        step = step.value,
                        onRequestDefault = {
                            val intent = defaultLauncherIntent(this)
                            if (intent == null) {
                                advanceFromDefault()
                            } else {
                                runCatching { defaultLauncher.launch(intent) }
                                    .onFailure { advanceFromDefault() }
                            }
                        },
                        onSkipDefault = { advanceFromDefault() },
                        onGrant = {
                            openAllFilesAccessSettings(this)
                            advanceFromFiles()
                        },
                        onSkip = { advanceFromFiles() },
                        lockStage = lockStage.value,
                        onAllowRestricted = {
                            pendingLockReturn.value = true
                            runCatching { startActivity(appInfoSettingsIntent(this)) }
                                .onFailure { pendingLockReturn.value = false }
                        },
                        onEnableAccessibility = {
                            pendingLockReturn.value = true
                            runCatching { startActivity(accessibilitySettingsIntent(this)) }
                                .onFailure { pendingLockReturn.value = false }
                        },
                        onSkipLock = {
                            markOnboardingShown(this)
                            launchHome()
                        },
                        // P5.20 (D44/D50): the permissions step —
                        // notification access for badges, usage access
                        // for suggestions. The grants open the system
                        // pages; the step re-reads the states when
                        // Otto returns (resumeTick), and Continue
                        // finishes onboarding.
                        resumeTick = resumeTick.value,
                        onGrantNotification = { openNotificationAccessSettings(this) },
                        onGrantUsage = { openUsageAccessSettings(this) },
                        // P105 (in-app updater, Q5): the install
                        // permission as an option on the permissions
                        // step — it opens the unknown-sources page,
                        // like the other grants open their pages.
                        onGrantInstall = { openInstallUnknownSourcesSettings(this) },
                        onFinishPermissions = {
                            markOnboardingShown(this)
                            launchHome()
                        },
                        // P5.21 (D139): the status-bar choice — hidden
                        // by default; the toggle writes it straight to
                        // the store (inverted: hidden = not visible).
                        statusBarHidden = !storedSettings.statusBarVisible,
                        onStatusBarHiddenChange = { hidden -> SettingsStore(this).setStatusBarVisible(!hidden) },
                    )
                }
            }
            return
        }
        launchHome()
    }

    override fun onResume() {
        super.onResume()
        // P133: returning to Otto can mean returning on a
        // different display — re-check the face and the
        // orientation before anything else draws.
        recheckCarFace()
        // P1 (D10) + P4.1: the system bars follow their Settings
        // toggles; re-apply on resume so a return from another app
        // cannot leave them showing.
        applySystemBars()
        // P2.5 fix 2: re-read the theme AND the wallpaper background,
        // don't re-apply a stored value — the device may have switched
        // theme or wallpaper while Otto was paused.
        applyStatusBarAppearance()
    }

    override fun onDestroy() {
        runCatching {
            WallpaperManager.getInstance(this)
                .removeOnColorsChangedListener(wallpaperColorsListener)
        }
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applySystemBars()
    }

    /**
     * P1 (D10) + P4.1: the system bars follow their Settings toggles.
     * Navigation bars hidden completely (with
     * show-transient-bars-by-swipe behaviour — a swipe from the edge
     * brings them back briefly) when the toggle is on, shown when it
     * is off; the status bar visible by default, hidden when its
     * toggle is off. The settings are read fresh from the store on
     * every call, so a toggle takes effect at once (HomeScreen calls
     * this after a change) and a return from another app cannot leave
     * the bars in the wrong state.
     */
    private fun applySystemBars() {
        val settings = SettingsStore(this).all()
        WindowCompat.getInsetsController(window, window.decorView).apply {
            if (settings.navBarsHidden) {
                hide(WindowInsetsCompat.Type.navigationBars())
                systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                show(WindowInsetsCompat.Type.navigationBars())
            }
            if (settings.statusBarVisible) {
                show(WindowInsetsCompat.Type.statusBars())
            } else {
                hide(WindowInsetsCompat.Type.statusBars())
            }
        }
    }

    /**
     * P2.5 fix 2: status-bar icons follow the ACTUAL background behind
     * the status bar, not just the theme. P2.4 made them follow the
     * theme only, so in light mode on a dark wallpaper they vanished
     * (dark-on-dark — only the battery "31" read, Robert's 7:24 PM
     * shots). P2.7: the icons follow the wallpaper in BOTH themes.
     * P2.5's rule gave dark mode light icons always, on the assumption
     * that the system dims the wallpaper in dark mode — but Robert's
     * 9:05 PM shot (dark mode, plain white wallpaper) measures the
     * top strip pure 255, NOT dimmed, so the white icons vanished
     * there too (only the red battery read). Rule, from the background
     * the icons sit on (statusBarUsesLightIcons, below):
     * - Wallpaper known dark -> light icons, both themes.
     * - Wallpaper known light -> dark icons, both themes.
     * - Wallpaper unknown (live wallpaper, or the read failed) ->
     *   the theme default: dark theme light icons, light theme dark
     *   icons — exactly what P2.5 did when the colours were absent.
     * The wallpaper brightness comes from WallpaperManager
     * .getWallpaperColors (isStatusBarBackgroundDark, below) — the
     * system's own colour analysis of the wallpaper, no bitmap read,
     * no permission. This does NOT revive the P2.3 panel machinery:
     * the wallpaper-driven kit selection stays removed (gate 13); this
     * is only about the status-bar icons. The P1.1 top-strip bitmap
     * check is NOT restored — the bitmap it sampled is null on
     * Android 14+ (see HomeScreen loadWallpaperBitmap), so it would
     * answer from a null bitmap again.
     */
    private fun applyStatusBarAppearance() {
        // P4.1 (D4): the theme default follows the EFFECTIVE theme
        // (the Settings theme mode over the system theme), not the
        // system theme alone — a forced Light/Dark theme in Settings
        // drives the fallback exactly as the system theme did. The
        // wallpaper rule itself is unchanged (P2.7).
        WindowInsetsControllerCompat(window, window.decorView)
            .isAppearanceLightStatusBars = !statusBarUsesLightIcons(
                WallpaperManager.getInstance(this),
                effectiveDark(SettingsStore(this).all().theme, isDarkTheme()),
            )
    }

    /**
     * P1.1 fix 2: called from HomeScreen whenever the wallpaper bitmap
     * state changes. A null bitmap means no static wallpaper could be read
     * (a live wallpaper has no static bitmap) — let the system draw the
     * wallpaper behind the UI (FLAG_SHOW_WALLPAPER + translucent window)
     * instead of a black screen. P2.5: this touches the WINDOW flags
     * only — the status-bar appearance is set in
     * applyStatusBarAppearance (background-aware, see above) and is NOT
     * set here any more.
     */
    fun onWallpaperChanged(bitmap: ImageBitmap?) {
        if (bitmap == null) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            window.setBackgroundDrawable(
                ColorDrawable(android.graphics.Color.TRANSPARENT),
            )
            window.setFormat(PixelFormat.TRANSLUCENT)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            window.setFormat(PixelFormat.OPAQUE)
            window.setBackgroundDrawable(
                ColorDrawable(android.graphics.Color.BLACK),
            )
        }
    }

    /** P1 home path: one real UniFFI call at startup, then the real home. */
    private fun launchHome() {
        // P0 proof, kept in P1: one real UniFFI call at startup. If the Rust
        // bridge is broken this throws here and the app never reaches the
        // home screen. (UniFFI 0.29 generates ottoVersion/ottoEcho as
        // top-level functions in package com.otto.core — no OttoCore object.)
        val coreVersion = try {
            ottoVersion()
        } catch (e: Throwable) {
            Log.e("Otto", "OttoCore failed to load", e)
            throw e
        }
        val echo = ottoEcho("p1")
        // NOTE: the literal is "OttoCore version: ..." (no space). The P0
        // diagnostic line read "Otto" + " core ..." with a space — gate 7
        // in check-apk.sh fails the build if that literal ever survives in
        // the dex again.
        Log.i("Otto", "OttoCore version: $coreVersion (echo: $echo)")
        applySystemBars()
        // P133 (Otto for the car, build 1): the face follows
        // the display — the reduced car home on a car display
        // (CarHome.kt), the phone home exactly as before on
        // the built-in display. The orientation request is
        // re-applied here so the face and the orientation
        // always come from the same display read.
        val car = applyOttoOrientation(this)
        homeFaceCar = car
        setContent {
            if (car) {
                CarHomeScreen(
                    onWallpaperChanged = ::onWallpaperChanged,
                )
            } else {
                HomeScreen(
                    onWallpaperChanged = ::onWallpaperChanged,
                    onSystemBarsChanged = ::applySystemBars,
                    goHomeRequests = goHomeRequests,
                    pinRequests = pinRequests,
                )
            }
        }
    }

    /**
     * P133: land on the right face when the display changed
     * under a living Otto. The orientation is re-applied on
     * every check (a no-op write when it already matches —
     * see applyOttoOrientation); home re-launches only when
     * a home face is showing AND it no longer matches the
     * display, so a plain resume or Home press on the same
     * display never recreates the face. While the crash
     * report or onboarding is showing (homeFaceCar null)
     * nothing re-launches — those screens keep their own
     * path into launchHome, which branches on the display
     * when it gets there. A configuration change (the usual
     * display-move path) recreates the activity instead,
     * and onCreate applies the orientation and branches
     * afresh.
     */
    private fun recheckCarFace() {
        val car = applyOttoOrientation(this)
        val face = homeFaceCar ?: return
        if (face != car) {
            launchHome()
        }
    }

    private fun shareCrashReport(file: File) {
        val text = CrashCapture.read(file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Otto Launcher crash report")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(send, "Share crash report"))
    }
}

/**
 * P2.5 fix 2: is the background behind the status bar dark? The
 * status-bar icons sit on the system wallpaper (drawn by the system
 * behind Otto's window), so the answer comes from the system's own
 * wallpaper-colour analysis — WallpaperManager.getWallpaperColors —
 * not from a bitmap Otto reads (Otto cannot read the wallpaper bitmap
 * on Android 14+; see HomeScreen loadWallpaperBitmap) and not from the
 * theme (P2.4's theme-only rule is what failed in light mode on a dark
 * wallpaper).
 *
 * - HINT_SUPPORTS_DARK_TEXT set -> the wallpaper is light enough for
 *   dark text, so it is light -> false.
 * - HINT_SUPPORTS_DARK_THEME set -> the wallpaper is dark enough for a
 *   dark theme, so it is dark -> true.
 * - Neither hint -> fall back to the primary colour's luminance with
 *   the P1.1 threshold (115/255).
 * - No colours at all (live wallpaper, or the read failed) -> null
 *   (unknown). P2.5 returned false here and let the theme decide;
 *   P2.7 returns null so the caller (statusBarUsesLightIcons, below)
 *   can tell "unknown" apart from "known light" — the theme default
 *   still applies for unknown, but a KNOWN light wallpaper now gives
 *   dark icons in dark mode too.
 *
 * This is a NEW top-level function (gate 14 asserts it is in the dex);
 * it must not be confused with the removed P2.3 isBackgroundDark
 * (gate 13 asserts THAT one stays absent).
 */
fun isStatusBarBackgroundDark(wallpaperManager: WallpaperManager): Boolean? {
    val colors = runCatching {
        wallpaperManager.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
    }.getOrNull() ?: return null
    val hints = colors.colorHints
    if (hints and WallpaperColors.HINT_SUPPORTS_DARK_TEXT != 0) return false
    if (hints and WallpaperColors.HINT_SUPPORTS_DARK_THEME != 0) return true
    val argb = colors.primaryColor.toArgb()
    val luminance = 0.2126 * AndroidColor.red(argb) +
        0.7152 * AndroidColor.green(argb) +
        0.0722 * AndroidColor.blue(argb)
    return luminance < 115
}

/**
 * P2.7 fix: should the status bar use LIGHT icons? The icons follow
 * the wallpaper in BOTH themes (see applyStatusBarAppearance):
 * known dark wallpaper -> light icons; known light wallpaper ->
 * dark icons; unknown wallpaper -> the theme default (dark theme
 * light icons, light theme dark icons). This is a NEW top-level
 * function (gate 14 asserts it is in the dex — it is absent from
 * the P2.6 APK, where dark mode forced light icons regardless of
 * the wallpaper).
 */
fun statusBarUsesLightIcons(
    wallpaperManager: WallpaperManager,
    darkTheme: Boolean,
): Boolean = when (isStatusBarBackgroundDark(wallpaperManager)) {
    true -> true
    false -> false
    null -> darkTheme
}

/**
 * P0.1 crash-report screen: shows the previous run's stack trace and lets
 * the user share it (plain text, any app) or dismiss it and try launching.
 * Deliberately plain — no theme work in P0.1, just readable.
 */
@Composable
private fun CrashReportScreen(
    file: File,
    onShare: () -> Unit,
    onDismiss: () -> Unit,
) {
    val report = CrashCapture.read(file)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .padding(16.dp),
    ) {
        Text(
            text = "Otto crashed last time",
            color = Color.White,
            fontSize = 20.sp,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "This is what went wrong. Share it so it can be fixed, or dismiss it and try launching again.",
            color = Color(0xFFBBBBBB),
            fontSize = 14.sp,
        )
        Spacer(modifier = Modifier.height(12.dp))
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color(0xFF1A1A1A))
                .padding(8.dp),
        ) {
            Text(
                text = report.ifEmpty { "(could not read the crash file)" },
                color = Color(0xFFDDDDDD),
                fontSize = 11.sp,
                // P5.19 (D112): the crash log inherits the theme font
                // now — no hardcoded Monospace in themed UI.
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(onClick = onShare, modifier = Modifier.weight(1f)) {
                Text("Share report")
            }
            Spacer(modifier = Modifier.padding(horizontal = 4.dp))
            Button(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                Text("Dismiss and launch")
            }
        }
    }
}
