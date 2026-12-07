package com.otto.launcher

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * P6 startup gate: MainActivity must launch and render the home
 * screen without crashing. This exists because green CI and
 * ordinary APK checks missed a launch death before (HowlingDog
 * v1.3.0: the main screen composable grew past 255 registers and
 * ART's verifier rejected the class at launch; CI green did NOT
 * catch it because Robolectric runs on the JVM, not ART — the
 * 255-register half is caught by the dex guard in check-apk.sh
 * gate 71, and this test catches everything else in the launch
 * path: unresolved references, a missing manifest component, a
 * crash in onCreate or in the first composition).
 *
 * The test runs WITH the Rust core present: MainActivity calls
 * ottoVersion() at startup (launchHome), so the host
 * libotto_core.so must be on JNA's library path — the Gradle Test
 * task sets jna.library.path to rust/target/release (built by
 * buildRustCore). Without it the bridge throws and the launch
 * fails first, on the harness rather than the app.
 *
 * Onboarding is pre-marked shown before the activity is created:
 * a fresh install would show onboarding instead, and the gate
 * would prove nothing about HomeScreen — the big composable the
 * gate exists to exercise.
 *
 * Pinned to emulated SDK 35: Robolectric's SDK 36 shadows are new
 * enough that the pin costs nothing (the launch path is what is
 * under test) and avoids a failure mode unrelated to the app.
 * Never remove this test or the dex guard to get a build green.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MainActivityStartupTest {

    private val composeRule = createAndroidComposeRule<MainActivity>()

    // Seed onboarding-shown BEFORE the activity rule creates the
    // activity, so onCreate goes straight to launchHome() and the
    // home screen composes. RuleChain runs the outer rule first.
    @get:Rule
    val chain: RuleChain = RuleChain
        .outerRule(TestRule { base, _ ->
            object : Statement() {
                override fun evaluate() {
                    markOnboardingShown(ApplicationProvider.getApplicationContext())
                    base.evaluate()
                }
            }
        })
        .around(composeRule)

    @Test
    fun activityLaunchesAndShowsHome() {
        val activity = composeRule.activity
        assertNotNull(activity)
        assertFalse(activity.isFinishing)
        composeRule.waitForIdle()
        // The home screen has TWO composition roots at launch: the
        // activity content root and the page-indicator Popup
        // (Canvas.kt — a Popup is a separate window with its own
        // root), so onRoot() fails here ("Expected at most 1 node
        // but found 2 nodes that satisfy (isRoot)"). Assert on the
        // activity's root instead: the first root is the activity
        // window. The Popup root only exists because the home
        // screen composed, so this still proves the launch path
        // end to end.
        composeRule.onAllNodes(isRoot()).onFirst().assertIsDisplayed()
    }
}
