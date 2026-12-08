package com.otto.launcher

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

/**
 * P3.4 first-run onboarding (D33): one screen asking for All files
 * access, shown once on first run. Minimal on purpose — later screens
 * are added here as new onboarding needs land.
 *
 * P4.9 (D96): a FIRST step — "Set Otto as your home app" — joins it.
 * The onboarding never asked the user to set Otto as the default
 * launcher (audit shot 10: no such step anywhere in the app), so a
 * fresh user installed Otto, granted the files permission, and stayed
 * on their old launcher until they happened to press Home and pick
 * Otto themselves. Step 0 opens the system home chooser (RoleManager
 * ROLE_HOME); any result advances — the step must never trap the user
 * — and a skip goes to the files step. If Otto is already the default,
 * step 0 is skipped; if All files is already granted, step 1 is
 * skipped; if neither is outstanding there is no onboarding at all.
 *
 * P5.20 (D44/D50): a LAST step — "Badges and suggestions" (step 3).
 * Notification access (badges) and usage access (suggestions) were
 * only reachable from Settings grant rows, so a fresh user never saw
 * them (Robert's P5.19 re-test: "App doesn't ask for this
 * permission"). Step 3 explains both and offers each grant; a granted
 * permission shows as allowed, and Continue finishes. The step is
 * skipped when both are already granted.
 *
 * Why the files ask: Otto's frosted glass blurs the system wallpaper,
 * and on Android 14+ the only documented path to read the wallpaper
 * file is MANAGE_EXTERNAL_STORAGE (P2.5 — getWallpaperFile and
 * getDrawable both throw SecurityException without it, so the bitmap
 * is null and Haze blurs a transparent fallback). The grant is a
 * special-access permission, given in Settings — not a runtime dialog
 * — so the button below opens the All files access page for Otto. The
 * app works fully without the grant (the current fallback stays); the
 * skip path proves it. If the grant is already held when Otto first
 * opens (granted in system Settings beforehand), MainActivity skips
 * this screen entirely — there is nothing to ask.
 *
 * P4.9 (item 8): the screen is Otto's kit now, not deliberately plain.
 * The P3.4 screen was a solid black background, a flat opaque panel
 * and a solid white pill button (audit shot 10: "Needs UI fix as
 * well"). The window is transparent with FLAG_SHOW_WALLPAPER
 * (MainActivity sets it before showing onboarding), so the
 * system-drawn wallpaper shows through behind the panel — pre-grant
 * Otto cannot read the wallpaper file itself on Android 14+ (P2.5),
 * so there is no in-window bitmap for Haze and the panel is the kit's
 * translucent fill over the live wallpaper, the same fallback the
 * drawer uses pre-grant. The button is a frosted kit surface, not the
 * solid white pill. Copy, grant button and skip path are unchanged.
 *
 * P4.10 (item 8 — the P4.9 screen FAILS on device): the kit fill
 * over a bright wallpaper vanishes — Robert's shots show the red
 * flower straight through the panel, dark text unreadable, the
 * button a faint outline and the skip line nearly invisible. The
 * blur is structurally unavailable until All-files is granted at
 * step 1, so legibility comes from a scrim, not more blur: a
 * full-screen mode-coloured wash (white in light mode, black in
 * dark) flattens the wallpaper behind ALL the text — the panel,
 * the kit button and the skip line, which sits directly on the
 * wallpaper. The flower still shows through as a soft wash; the
 * detail that broke the text is gone. The panel keeps the kit
 * fill — the scrim does the work, not a heavier panel.
 *
 * Persistence is the same SharedPreferences pattern as the assignment
 * store (Assignments.kt): a boolean flag, first run only, never
 * re-shown once set — whether the user grants or skips. A skipped
 * user can still grant later in system Settings; P4.1 may add a
 * Settings entry for it, but this build does not.
 */
private const val ONBOARDING_PREFS = "otto_onboarding"
private const val KEY_ONBOARDING_SHOWN = "onboarding_shown"

fun isOnboardingShown(context: Context): Boolean =
    context.getSharedPreferences(ONBOARDING_PREFS, Context.MODE_PRIVATE)
        .getBoolean(KEY_ONBOARDING_SHOWN, false)

fun markOnboardingShown(context: Context) {
    context.getSharedPreferences(ONBOARDING_PREFS, Context.MODE_PRIVATE)
        .edit().putBoolean(KEY_ONBOARDING_SHOWN, true).apply()
}

/**
 * Is All files access already granted? MANAGE_EXTERNAL_STORAGE exists
 * only on API 30+; below that the app cannot hold it, so the answer
 * is always false and the grant button falls back to the app's
 * Settings page instead.
 */
fun isAllFilesAccessGranted(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        Environment.isExternalStorageManager()

/**
 * Open the All files access page for Otto (API 30+). Below API 30
 * there is no such page, so the app's Settings page opens instead —
 * the user can still reach the permission from there on a device
 * that has it.
 */
fun openAllFilesAccessSettings(context: Context) {
    val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
            data = Uri.fromParts("package", context.packageName, null)
        }
    } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
        }
    }
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

/**
 * P5.20 (D44/D50): the system notification-access screen — where
 * Otto's listener is switched on — and the usage-access screen.
 * Both are special-access grants given in Settings, not runtime
 * dialogs, so these open the system pages; the onboarding step
 * and the Settings grant rows both use them.
 */
fun openNotificationAccessSettings(context: Context) {
    val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

fun openUsageAccessSettings(context: Context) {
    val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

/**
 * P4.9 (D96): is Otto already the default launcher? RoleManager
 * ROLE_HOME, API 29+ — the minSdk, so no version guard is needed
 * beyond the Q check for the RoleManager API itself.
 */
fun isDefaultLauncher(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        context.getSystemService(RoleManager::class.java)
            ?.isRoleHeld(RoleManager.ROLE_HOME) == true
    } else {
        false
    }

/**
 * P4.9 (D96): the system home-chooser intent for the default step.
 * Null when the role is unavailable (below API 29, or the
 * RoleManager is absent) — the caller advances past the step then.
 */
fun defaultLauncherIntent(context: Context): Intent? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        runCatching {
            context.getSystemService(RoleManager::class.java)
                ?.createRequestRoleIntent(RoleManager.ROLE_HOME)
        }.getOrNull()
    } else {
        null
    }

/**
 * P4.13 (D106): the app-info page for Otto — where the
 * restricted-settings toggle lives (App info → ⋮ menu → Allow
 * restricted settings). Returned as an intent, not launched here:
 * MainActivity launches it through the lock-step launcher, so the
 * return advances the step — no FLAG_ACTIVITY_NEW_TASK, because a
 * launcher result does not come back reliably from a new task.
 */
fun appInfoSettingsIntent(context: Context): Intent =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", context.packageName, null)
    }

/**
 * P4.13 (D106): the Accessibility settings page — where Otto's Lock
 * screen service is switched on. Returned as an intent for the
 * lock-step launcher (see above).
 */
fun accessibilitySettingsIntent(context: Context): Intent =
    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)

/** A button in Otto's kit: frosted surface + kit border, never a solid pill. */
@Composable
private fun KitButton(
    hazeState: HazeState,
    fill: Color,
    border: Color,
    textColor: Color,
    text: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .frost(hazeState, fill)
            .border(1.dp, border, shape)
            .clickable(enabled = enabled) { onClick() }
            .padding(vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
fun OnboardingScreen(
    step: Int,
    onRequestDefault: () -> Unit,
    onSkipDefault: () -> Unit,
    onGrant: () -> Unit,
    onSkip: () -> Unit,
    // P4.13 (D106): the lock-setup step (step 2). P4.14 rework: it
    // is THREE stages, in the order Android requires — the
    // App-info "Allow restricted settings" option only appears
    // AFTER the first blocked Accessibility attempt (Robert's
    // P4.13 device check + three independent setup guides), so
    // the Accessibility attempt comes first. [lockStage] 0 = the
    // Accessibility attempt, 1 = restricted settings, 2 = the
    // Accessibility toggle.
    lockStage: Int = 0,
    onAllowRestricted: () -> Unit = {},
    onEnableAccessibility: () -> Unit = {},
    onSkipLock: () -> Unit = {},
    // P5.20 (D44/D50): the permissions step (step 3) — notification
    // access for badges, usage access for suggestions. resumeTick
    // bumps whenever Otto returns to the foreground, so a grant made
    // in Settings shows as allowed without leaving the step.
    resumeTick: Int = 0,
    onGrantNotification: () -> Unit = {},
    onGrantUsage: () -> Unit = {},
    // P105 (in-app updater, Q5): the install permission as an
    // option on this step — it rides along when step 3 shows,
    // never forces step 3, and never auto-finishes onboarding
    // (the P5.22 auto-finish below covers notification / usage
    // only).
    onGrantInstall: () -> Unit = {},
    onFinishPermissions: () -> Unit = {},
    // P5.21 (D139): the status-bar choice — hidden by default; the
    // toggle in step 0 writes it straight to the store.
    statusBarHidden: Boolean = true,
    onStatusBarHiddenChange: (Boolean) -> Unit = {},
) {
    val isDark = isSystemInDarkTheme()
    val hazeState = remember { HazeState() }
    val panelFill = if (isDark) Frost.DarkFill else Frost.LightFill
    val panelBorder = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val textColor = if (isDark) Frost.DarkGlyph else Frost.LightGlyph
    val mutedTextColor = if (isDark) Color(0xFFBBBBBB) else Color(0xFF555555)
    // P5.20 (D44/D50): the permissions step's live grant states.
    val context = LocalContext.current
    val notifGranted = remember(resumeTick) { hasNotificationAccess(context) }
    val usageGranted = remember(resumeTick) { hasUsageAccess(context) }
    // P105 (in-app updater, Q5): the install permission's live
    // grant state — same resumeTick refresh as the others.
    val installGranted = remember(resumeTick) { canInstallPackages(context) }
    // P5.22 (item 2, onboarding auto-finish): when a grant is NEWLY
    // made — the user returns from Settings with notification or
    // usage access allowed that was not allowed when onboarding
    // opened — onboarding finishes on its own instead of waiting
    // for a manual Continue press. A grant that was already allowed
    // before onboarding does NOT auto-finish (the user may still
    // want the other one, or to read the step). Both grants share
    // step 3 and the one Continue button, so the same mechanism
    // covers both, as the brief asks. P101 (D158): while the
    // suggestions UI is hidden, a usage grant does NOT auto-finish
    // — the step never asks for it.
    val initialNotifGranted = remember { notifGranted }
    val initialUsageGranted = remember { usageGranted }
    LaunchedEffect(notifGranted, usageGranted) {
        if (step == 3 && ((notifGranted && !initialNotifGranted) ||
                (SUGGESTIONS_VISIBLE && usageGranted && !initialUsageGranted))) {
            onFinishPermissions()
        }
    }
    // P5.21 (D139): the step-0 status-bar toggle — local state so it
    // responds at once, initialised from the stored choice.
    var hideBar by remember { mutableStateOf(statusBarHidden) }

    // P4.10 (item 8): the scrim — a full-screen mode-coloured wash
    // that flattens the live wallpaper behind all the text. Without
    // it the kit's translucent panel vanishes over a bright
    // wallpaper and the dark text is unreadable (Robert's P4.9
    // shots); the blur cannot help pre-grant, so the scrim does.
    val scrimColor = if (isDark) Color.Black.copy(alpha = 0.60f)
        else Color.White.copy(alpha = 0.60f)

    // Transparent: the system-drawn wallpaper shows through (see the
    // KDoc above — pre-grant there is no in-window bitmap for Haze,
    // so the panel is the kit's translucent fill over the live
    // wallpaper). The hazeSource is kept so the panel blurs any
    // in-window content behind it if there ever is any.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .hazeSource(hazeState),
    ) {
        // The scrim sits behind everything on the screen.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(scrimColor),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val shape = RoundedCornerShape(12.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .frost(hazeState, panelFill)
                    .border(1.dp, panelBorder, shape)
                    .padding(24.dp),
            ) {
                Text(
                    text = "Otto Launcher",
                    color = textColor,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(modifier = Modifier.height(16.dp))
                if (step == 0) {
                    Text(
                        text = "Set Otto as your home app",
                        color = textColor,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Otto is a launcher — it replaces your home screen. Set it as your home app and your clock, dock and rail are Otto from here on. You can switch back any time in system Settings.",
                        color = textColor,
                        fontSize = 15.sp,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "You can skip this and set it later — press Home and pick Otto when Android asks.",
                        color = mutedTextColor,
                        fontSize = 14.sp,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Your dock starts with empty pill slots — tap a + to assign an app to it.",
                        color = mutedTextColor,
                        fontSize = 14.sp,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Hide the status bar",
                            color = textColor,
                            fontSize = 15.sp,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(
                            checked = hideBar,
                            onCheckedChange = {
                                hideBar = it
                                onStatusBarHiddenChange(it)
                            },
                        )
                    }
                } else if (step == 1) {
                    Text(
                        text = "One permission, for the blur",
                        color = textColor,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Otto's frosted glass blurs your wallpaper. On Android 14 and newer, reading the wallpaper file needs All files access — without it Otto still works, but the panels are plain translucent fills instead of a real blur.",
                        color = textColor,
                        fontSize = 15.sp,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "You can grant it later in Settings, or skip it now — the app works either way.",
                        color = mutedTextColor,
                        fontSize = 14.sp,
                    )
                } else if (step == 3) {
                    // P5.20 (D44/D50): the permissions step — badges
                    // and suggestions, each with its own grant. Both
                    // are optional and skippable; either can be
                    // granted later in Settings (the grant rows are
                    // there), and the app works without them.
                    // P101 (D158): while the suggestions UI is
                    // hidden, the step is notification-only — the
                    // usage sentence and grant button are behind
                    // SUGGESTIONS_VISIBLE and return with it.
                    Text(
                        text = if (SUGGESTIONS_VISIBLE) "Badges and suggestions" else "Badges",
                        color = textColor,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = if (SUGGESTIONS_VISIBLE) "Two optional extras, each with its own permission. Notification access lets Otto show unread counts on your app icons. Usage access lets Otto put your most-used apps at the top of the drawer. Both stay on your phone — Otto reads nothing else, and either can be turned off in Settings." else "One optional extra. Notification access lets Otto show unread counts on your app icons. It stays on your phone — Otto reads nothing else, and it can be turned off in Settings.",
                        color = textColor,
                        fontSize = 15.sp,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = if (SUGGESTIONS_VISIBLE) "You can grant either, both, or neither — the app works either way." else "You can grant it or skip it — the app works either way.",
                        color = mutedTextColor,
                        fontSize = 14.sp,
                    )
                    // P105 (in-app updater, Q5): the install
                    // permission is an option here too — it lets
                    // Otto install updates it downloads, instead
                    // of sending you to GitHub. Optional, like
                    // the rest of this step.
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Installing updates needs one more permission — Otto can install an update it downloads. It is optional too.",
                        color = mutedTextColor,
                        fontSize = 14.sp,
                    )
                } else {
                    // P4.14 (D106 rework): the lock-setup step —
                    // three stages in one step, in the order Android
                    // requires. Stage 0 is the Accessibility attempt
                    // (tapping Otto there is refused — that refusal
                    // is what makes the toggle appear); stage 1 is
                    // the restricted-settings toggle in App info;
                    // stage 2 is the Accessibility toggle itself,
                    // which switches Otto's Lock screen service on.
                    // Any stage can be skipped.
                    if (lockStage == 0) {
                        Text(
                            text = "First, try switching Otto on",
                            color = textColor,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Otto can lock your phone from a dock button — tap it and the screen locks, and your fingerprint still unlocks it afterwards. Open Accessibility settings and tap Otto Launcher under Downloaded apps. Android will refuse — that is expected, and it is the point: that first refused try is what makes the 'Allow restricted settings' option appear for Otto.",
                            color = textColor,
                            fontSize = 15.sp,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "You can skip this and set it up later — the Lock screen action will ask you then.",
                            color = mutedTextColor,
                            fontSize = 14.sp,
                        )
                    } else if (lockStage == 1) {
                        Text(
                            text = "Allow restricted settings",
                            color = textColor,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Now open Otto's App info, tap the three-dot menu at the top right, and choose 'Allow restricted settings'. Confirm with your fingerprint or PIN if Android asks.",
                            color = textColor,
                            fontSize = 15.sp,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "You can skip this and set it up later — the Lock screen action will ask you then.",
                            color = mutedTextColor,
                            fontSize = 14.sp,
                        )
                    } else {
                        Text(
                            text = "Switch Otto on",
                            color = textColor,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Restricted settings are allowed now. Go back to Accessibility and switch Otto on — its Lock screen service only locks the screen. It needs full device control to do that, but it reads nothing and watches nothing.",
                            color = textColor,
                            fontSize = 15.sp,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "You can skip this and set it up later — the Lock screen action will ask you then.",
                            color = mutedTextColor,
                            fontSize = 14.sp,
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(24.dp))
            if (step == 0) {
                KitButton(
                    hazeState = hazeState,
                    fill = panelFill,
                    border = panelBorder,
                    textColor = textColor,
                    text = "Set Otto as your home app",
                    onClick = onRequestDefault,
                )
                Spacer(modifier = Modifier.height(8.dp))
                TextButton(onClick = onSkipDefault) {
                    Text("Not now", color = textColor, fontSize = 16.sp)
                }
            } else if (step == 1) {
                KitButton(
                    hazeState = hazeState,
                    fill = panelFill,
                    border = panelBorder,
                    textColor = textColor,
                    text = "Allow all files access",
                    onClick = onGrant,
                )
                Spacer(modifier = Modifier.height(8.dp))
                TextButton(onClick = onSkip) {
                    Text("Skip for now", color = textColor, fontSize = 16.sp)
                }
            } else if (step == 3) {
                // P5.20 (D44/D50): the permissions step's buttons —
                // one grant each. A granted permission shows as
                // allowed (disabled); Continue finishes onboarding.
                KitButton(
                    hazeState = hazeState,
                    fill = panelFill,
                    border = panelBorder,
                    textColor = textColor,
                    text = if (notifGranted) "Notification access allowed" else "Allow notification access",
                    enabled = !notifGranted,
                    onClick = onGrantNotification,
                )
                Spacer(modifier = Modifier.height(8.dp))
                // P101 (D158): the usage grant button is hidden
                // while the suggestions UI is hidden.
                if (SUGGESTIONS_VISIBLE) {
                    KitButton(
                        hazeState = hazeState,
                        fill = panelFill,
                        border = panelBorder,
                        textColor = textColor,
                        text = if (usageGranted) "Usage access allowed" else "Allow usage access",
                        enabled = !usageGranted,
                        onClick = onGrantUsage,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
                // P105 (in-app updater, Q5): the install
                // permission button — granted shows as allowed
                // (disabled), like the others on this step.
                KitButton(
                    hazeState = hazeState,
                    fill = panelFill,
                    border = panelBorder,
                    textColor = textColor,
                    text = if (installGranted) "Installing updates allowed" else "Allow installing updates",
                    enabled = !installGranted,
                    onClick = onGrantInstall,
                )
                Spacer(modifier = Modifier.height(8.dp))
                TextButton(onClick = onFinishPermissions) {
                    Text("Continue", color = textColor, fontSize = 16.sp)
                }
            } else {
                // P4.14 (D106 rework): the lock step's buttons follow
                // its stage — Accessibility first (the attempt that
                // makes the toggle appear), then App info (the toggle
                // itself), then Accessibility again (the switch).
                // MainActivity advances when Otto returns to the
                // foreground, not on a launcher result — the result
                // never came back from Settings' App-info page
                // (P4.13 device check). Skip always finishes
                // onboarding.
                if (lockStage == 0) {
                    KitButton(
                        hazeState = hazeState,
                        fill = panelFill,
                        border = panelBorder,
                        textColor = textColor,
                        text = "Open Accessibility settings",
                        onClick = onEnableAccessibility,
                    )
                } else if (lockStage == 1) {
                    KitButton(
                        hazeState = hazeState,
                        fill = panelFill,
                        border = panelBorder,
                        textColor = textColor,
                        text = "Open Otto's App info",
                        onClick = onAllowRestricted,
                    )
                } else {
                    KitButton(
                        hazeState = hazeState,
                        fill = panelFill,
                        border = panelBorder,
                        textColor = textColor,
                        text = "Open Accessibility settings",
                        onClick = onEnableAccessibility,
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                TextButton(onClick = onSkipLock) {
                    Text("Skip for now", color = textColor, fontSize = 16.sp)
                }
            }
        }
    }
}
