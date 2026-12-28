// Otto Feed — the debuggable companion that carries the Google Discover
// feed to Otto. Feed-only: it never forwards At a Glance /
// Smartspace, so it stays installable alongside the real Pixel Launcher
// on the Pixel 10a.
//
// The whole trick is `isDebuggable = true` on the debug build type: the
// Google app only serves its feed overlay to system apps and debuggable
// apps. That flag is also why this APK can never be on Google Play — it
// is sideloaded from Otto's GitHub releases next to Otto itself.
//
// Signature lock (D58, decided 2026-12-02, wired in P5.1): one
// permanent key, kept in the repo's CI secrets, signs both Otto and Otto
// Feed, and the pair verifies each other's signature (the Vibes model).
// OttoBridge.verifyCaller() requires the caller's certificate to equal
// this app's own certificate, and FeedClient requires the same of the
// companion. The signing config below is the same one the app module
// uses, from the same CI env vars. The service still checks the
// *package* of the caller (com.otto.launcher) first, so an arbitrary
// app cannot freeload on the debug bridge.
//
// This module is built ONLY as the debug APK (`:otto-feed:assembleDebug`).
// A release build of this module is not debuggable and would not work
// as a bridge — it must never be shipped as Otto Feed.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.otto.launcher.feed"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.otto.launcher.feed"
        minSdk = 29
        targetSdk = 36
        versionCode = 4
        versionName = "1.0.3"
    }

    signingConfigs {
        // P5.1 (D58): the same permanent key as the app module — one
        // key signs both APKs. CI provides the keystore via env; without
        // the env vars the config is not created and the debug build
        // keeps the default debug keystore.
        if (System.getenv("OTTO_KEYSTORE_PATH") != null) {
            create("otto") {
                storeFile = file(System.getenv("OTTO_KEYSTORE_PATH")!!)
                storePassword = System.getenv("OTTO_STORE_PASSWORD")
                keyAlias = System.getenv("OTTO_KEY_ALIAS")
                keyPassword = System.getenv("OTTO_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            // THE flag. Without this the Google app refuses the overlay.
            isDebuggable = true
            isMinifyEnabled = false
            if (System.getenv("OTTO_KEYSTORE_PATH") != null) {
                signingConfig = signingConfigs.getByName("otto")
            }
        }
        release {
            // P126 (Step 8.4): this build type must NEVER ship as
            // Otto Feed — a release build is not debuggable, so
            // the Google app would refuse the overlay. Only the
            // debug APK above is built and released.
            isMinifyEnabled = false
            isShrinkResources = false
        }
    }

    buildFeatures {
        // AGP 8 defaults the AIDL build feature OFF (AGP 8.0 release
        // notes: android.defaults.buildfeatures.aidl = false). Without
        // this, no compileDebugAidl task exists, no IBridge stub is
        // generated, and Kotlin fails with "Unresolved reference
        // 'amirz'" — exactly the first CI run's failure (46881103203).
        aidl = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

// No dependencies at all: no Compose, no AndroidX, no network, no
// storage. The bridge is three small classes plus the AIDL stubs.
dependencies {
}
