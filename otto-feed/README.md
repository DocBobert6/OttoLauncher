# Otto Feed

The debuggable companion APK that carries the real Google Discover feed
to Otto Launcher.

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
APK exposes.

Feed-only: there is no At a Glance / Smartspace forwarding here. A
full bridge would conflict with the real Pixel Launcher on the
Pixel 10a; the feed-only bridge installs alongside it.
