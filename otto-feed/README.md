# Otto Feed

The debuggable companion APK that carries the real Google Discover feed
to Otto Launcher. Built 2026-12-02 from the P5.1 feed research.

## What it is

A tiny, headless proxy — no UI, no launcher icon, no permissions, no
internet access. It exists for one reason: the Google app
(`com.google.android.googlequicksearchbox`) only serves its Discover
feed overlay to system apps and debuggable apps. Otto itself is a
normal release build, so Otto cannot ask Google directly. Otto Feed
is built `debuggable = true`, and *it* is the app that binds to
Google — so Google accepts, and the feed surface is drawn into Otto's
-1 page.

The chain: Otto -> Otto Feed -> Google app -> feed surface in Otto's
window.

## How it works

One exported service, `OttoFeedService`, answering the launcher3
overlay action:

- Otto binds with action `com.android.launcher3.WINDOW_OVERLAY` and
  data `app://com.otto.launcher:<uid>`.
- The service hands Otto an `IBridge` stub (`OttoBridge`).
- Otto calls `IBridge.bindService(callback, flags)`. The bridge
  re-issues the same overlay intent, re-addressed to the Google app,
  with the data authority rewritten to Otto Feed's own package and
  uid, and returns Google's overlay binder to Otto wrapped in
  `OttoTransactProxy` — a pass-through that forwards every transact,
  untouched, to Google's binder. Otto then drives the overlay
  interface directly, exactly as if it had bound Google itself.

The `IBridge` / `IBridgeCallback` AIDL files are wire-protocol
definitions: they must keep the `amirz.aidlbridge` package, name and
method shape, because that descriptor is what the launcher and the
bridge agree on — and it is the same interface the generic AIDLBridge
APK exposes. That is deliberate: Otto's -1 page is proven first
against AIDLBridge (the staged proof), then Otto Feed drops in with
no change on the Otto side. The AIDL files declare the interface
only; all of the logic behind them is Otto's own code, written from
scratch. No Lawnfeed or AIDLBridge code was copied — both repos carry
no license (GitHub's license endpoint returns 404 for each), so they
were read to learn the mechanism and nothing was taken from them.

Feed-only: there is no At a Glance / Smartspace forwarding here. A
full bridge would conflict with the real Pixel Launcher on the
Pixel 10a; the feed-only bridge installs alongside it.

## Build and ship

- Module `:otto-feed`, built ONLY as the debug APK:
  `./gradlew :otto-feed:assembleDebug`. A release build of this
  module is not debuggable and would not work as a bridge — it must
  never be shipped as Otto Feed.
- CI builds it on every push to main, runs `scripts/check-feed-apk.sh`
  against it, and uploads it as the `otto-feed-debug-apk` artifact.
- Release: the APK rides as a second asset on the same GitHub release
  as Otto (e.g. `otto-feed-1.0.1.apk` next to the Otto APK), with its
  SHA-256 published in the release notes. It is sideloaded — it can
  never be on Google Play, because Play rejects debuggable apps, and
  Play Protect will warn on install ("Install anyway" is expected).

## Signature lock — D58, DECIDED (supersedes the earlier open question)

D58 (Robert, 2026-12-02): the feed companion DOES get a stable
signing key with a signature lock. One permanent key, kept in the
repo's CI secrets, will sign both Otto and Otto Feed, and the
launcher↔companion pair will verify each other's signature (the
Vibes model).

What that means for this build: the key itself is NOT created here
— it will be generated and put into CI secrets when P5.1 starts.
What IS built here is the wiring point: `OttoBridge.verifyCaller()`
is the single place where the caller's signature will be checked
against Otto's certificate at P5.1 integration (resolve the calling
package's signing certificate via PackageManager signingInfo for the
calling UID, require it to equal Otto's own certificate). Until
then, the bridge checks the caller's *package*
(`com.otto.launcher`) only and accepts any Otto build, whatever key
signed it — a certificate check today would refuse every build,
including Otto's own, because CI still signs each build with a fresh
debug certificate.

## What this build does NOT prove

The live feed cannot be tested on device until Otto has the swipe-left
-1 page — that is P5.1's Otto-side work, which comes after this
companion. This build proves the companion compiles, is debuggable,
declares no permissions, has no launcher entry, and exposes the
bridge service. The staged proof and device-test plan are part of P5.1.
