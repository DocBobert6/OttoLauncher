#!/usr/bin/env bash
# Otto Feed gates, run in CI after :otto-feed:assembleDebug.
# Usage: check-feed-apk.sh <apk-path>
# Fails loudly on any missing proof:
#   1. Package is com.otto.launcher.feed, version 1.0.3 (code 4).
#      (Was 1.0/code 1 until the P5.1 item-1 <queries> fix bumped it; 1.0.1/code 2 until the P5.9 bridge pruning bumped it; 1.0.2/code 3 until the P126 bind-failure reporting bumped it.)
#   2. The APK is debuggable — the whole trick: the Google app only
#      serves its feed overlay to system apps and debuggable apps.
#      Checked in the built manifest (aapt2 xmltree), not the source.
#      Discrimination: this gate MUST fail on a release build of the
#      module (not debuggable) and pass on the debug build.
#   3. NO permissions at all — no uses-permission in the built manifest.
#      Discrimination: fails on any build that declares one (e.g. a
#      copy-paste of the app manifest), passes on the feed build.
#   4. NO launcher entry — no launchable activity in badging and no
#      CATEGORY_LAUNCHER in the manifest. Otto Feed must never appear
#      in the drawer. Discrimination: fails on the Otto app APK.
#   5. The bridge service is declared: OttoFeedService, exported, with
#      the com.android.launcher3.WINDOW_OVERLAY action and an app-scheme
#      data element. Discrimination: fails on an APK without the service.
#   6. The bridge code is in the dex: OttoFeedService, OttoBridge and
#      OttoTransactProxy classes, the IBridge descriptor string, and
#      the caller-package gate literal com.otto.launcher.
#      Discrimination: fails on an APK built without the bridge.
#   7. No native libraries — the feed bridge is pure Kotlin/Java, so
#      the APK must contain no .so at all. Discrimination: fails on the
#      Otto app APK (Rust + JNA .so files).
set -euo pipefail

APK="${1:?usage: check-feed-apk.sh <apk-path>}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

fail() { echo "FAIL: $*" >&2; exit 1; }

AAPT2="$(ls "$ANDROID_HOME"/build-tools/*/aapt2 2>/dev/null | sort -V | tail -1)"
[ -n "$AAPT2" ] || fail "aapt2 not found under \$ANDROID_HOME/build-tools"
APKSIGNER="$(ls "$ANDROID_HOME"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -1)"
[ -n "$APKSIGNER" ] || fail "apksigner not found under \$ANDROID_HOME/build-tools"

BADGING="$("$AAPT2" dump badging "$APK" 2>/dev/null)"
"$AAPT2" dump xmltree "$APK" --file AndroidManifest.xml >"$WORK/manifest.xml" 2>/dev/null \
  || fail "aapt2 could not dump AndroidManifest.xml from the APK"

echo "== 1. Package + version =="
echo "$BADGING" | grep "package: name='com.otto.launcher.feed'" > /dev/null \
  || fail "package is not com.otto.launcher.feed: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='4'" > /dev/null \
  || fail "versionCode is not 4: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionName='1.0.3'" > /dev/null \
  || fail "versionName is not 1.0.3: $(echo "$BADGING" | head -1)"
echo "ok: com.otto.launcher.feed 1.0.3 (code 4)"

echo "== 2. Debuggable in the built manifest =="
# Two independent signals. (a) aapt2 badging prints an
# `application-debuggable` line for a debuggable app and omits it
# otherwise. (b) The xmltree renders the flag on the application
# element as `android:debuggable(0x0101000f)=true`.
# LESSON (Otto Feed CI run 46883200080): do NOT grep for the raw
# boolean value 0xffffffff — aapt2 renders booleans as `=true`, so
# that pattern never matches and the gate fails on a genuinely
# debuggable APK.
echo "$BADGING" | grep '^application-debuggable$' > /dev/null \
  || fail "no application-debuggable line in aapt2 badging — the APK is not debuggable, so the Google app would refuse the overlay"
grep -E 'android:debuggable.*=true' "$WORK/manifest.xml" > /dev/null \
  || fail "android:debuggable is not true in the built manifest — the Google app would refuse the overlay"
echo "ok: debuggable=true (badging + built manifest)"

echo "== 3. No permissions =="
# Badging lists every declared permission; the feed build must list none.
if echo "$BADGING" | grep 'uses-permission:' > /dev/null; then
  echo "$BADGING" | grep 'uses-permission:'
  fail "Otto Feed declares permissions — it must declare none"
fi
if grep 'uses-permission' "$WORK/manifest.xml" > /dev/null; then
  fail "uses-permission present in the built manifest"
fi
echo "ok: no permissions declared"

echo "== 4. No launcher entry =="
if echo "$BADGING" | grep 'launchable-activity:' > /dev/null; then
  fail "Otto Feed has a launchable activity — it must have no UI and no drawer icon"
fi
if grep 'android.intent.category.LAUNCHER' "$WORK/manifest.xml" > /dev/null; then
  fail "CATEGORY_LAUNCHER present in the built manifest — Otto Feed must never appear in the drawer"
fi
echo "ok: no launchable activity, no LAUNCHER category"

echo "== 5. Bridge service declared =="
grep 'OttoFeedService' "$WORK/manifest.xml" > /dev/null \
  || fail "OttoFeedService missing from the built manifest"
grep 'com.android.launcher3.WINDOW_OVERLAY' "$WORK/manifest.xml" > /dev/null \
  || fail "WINDOW_OVERLAY action missing from the built manifest — Otto could not bind the bridge"
grep 'android:scheme' "$WORK/manifest.xml" > /dev/null \
  || fail "no data scheme in the built manifest — the bridge bind needs the app: scheme"
echo "ok: OttoFeedService + WINDOW_OVERLAY + app scheme in the manifest"

echo "== 6. Bridge code in the dex =="
unzip -o -q "$APK" 'classes*.dex' -d "$WORK"
for sym in OttoFeedService OttoBridge OttoTransactProxy; do
  FOUND=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$sym" > /dev/null; then FOUND="$dex"; break; fi
  done
  [ -n "$FOUND" ] || fail "no classes*.dex references $sym — the bridge is not in the APK"
  echo "ok: $(basename "$FOUND") references $sym"
done
# The AIDL descriptor the launcher and bridge agree on.
FOUND_DESC=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep 'amirz.aidlbridge.IBridge' > /dev/null; then FOUND_DESC="$dex"; break; fi
done
[ -n "$FOUND_DESC" ] || fail "no classes*.dex references amirz.aidlbridge.IBridge — the bridge wire protocol is not in the APK"
echo "ok: $(basename "$FOUND_DESC") references amirz.aidlbridge.IBridge"
# The caller-package gate literal (gate 8, below, is the P5.1
# signature-lock certificate check).
FOUND_GATE=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep 'com.otto.launcher' > /dev/null; then FOUND_GATE="$dex"; break; fi
done
[ -n "$FOUND_GATE" ] || fail "no classes*.dex references com.otto.launcher — the caller-package gate is not in the APK"
echo "ok: $(basename "$FOUND_GATE") references com.otto.launcher"

echo "== 7. No native libraries =="
unzip -l "$APK" > "$WORK/zip-list.txt"
if grep '\.so$' "$WORK/zip-list.txt" > /dev/null; then
  grep '\.so$' "$WORK/zip-list.txt"
  fail "Otto Feed contains native libraries — the bridge is pure Kotlin/Java and must ship none"
fi
echo "ok: no .so entries in the APK"

echo "== 8. Signature lock (D58, P5.1): the bridge checks the caller's certificate =="
# Gate 8: the certificate check must be IN the feed APK (the dex
# references the signing-info APIs) and in the source (the UID
# ownership check + the byte comparison against the bridge's own
# certificate). Discrimination: every part MUST fail on the pre-P5.1
# feed APK/source and pass on P5.1.
FOUND_SIGNING=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'getApkContentsSigners' > /dev/null; then FOUND_SIGNING="$dex"; break; fi
done
[ -n "$FOUND_SIGNING" ] || fail "no classes*.dex references getApkContentsSigners — the certificate check (D58) is not in the feed APK"
grep -F 'getCallingUid' "$ROOT/otto-feed/src/main/kotlin/com/otto/launcher/feed/OttoBridge.kt" > /dev/null \
  || fail "OttoBridge.kt has no getCallingUid — the bridge (D58) trusts the data URI instead of the UID"
grep -F 'apkContentsSigners' "$ROOT/otto-feed/src/main/kotlin/com/otto/launcher/feed/OttoBridge.kt" > /dev/null \
  || fail "OttoBridge.kt has no apkContentsSigners — the bridge (D58) never checks the caller's certificate"
echo "ok: the certificate check is in the feed APK (getApkContentsSigners + getCallingUid + apkContentsSigners)"

echo "== 9. Feed APK signed with the permanent Otto key (D58, P5.1) =="
# Gate 9: the companion must carry the SAME permanent certificate as
# Otto (one key signs both). OTTO_CERT_SHA256 comes from the workflow
# (keytool on the keystore, lowercase, no colons); the feed APK's
# signer fingerprint must equal it exactly. When the variable is unset
# the gate fails loudly — a local run must export it, the workflow
# always sets it.
[ -n "$OTTO_CERT_SHA256" ] || fail "OTTO_CERT_SHA256 is not set — the permanent-key check (D58) cannot run; export it from the keystore"
FEED_CERT_SHA256=$("$APKSIGNER" verify --print-certs "$APK" 2>/dev/null | grep 'SHA-256 digest' | head -1 | awk '{print $NF}' | tr 'A-Z' 'a-z')
[ "$FEED_CERT_SHA256" = "$OTTO_CERT_SHA256" ] || fail "the feed APK is not signed with the permanent Otto key (D58): signer $FEED_CERT_SHA256, expected $OTTO_CERT_SHA256"
echo "ok: the feed APK is signed with the permanent Otto key (D58, cert $FEED_CERT_SHA256)"

echo "== 10. Package visibility: <queries> declares the Google app (P5.1 item-1 fix) =="
# Gate 10: the blank-feed root cause. Without a <queries> block the
# bridge cannot see the Google app on Android 11+ and its bind to
# Google's overlay service fails with "not found" (bug report
# 2026-12-03 12:14:27, AppsFilter BLOCKED). The built manifest must
# carry the queries element with the Google package and the overlay
# intent. Discrimination: fails on the 1.0 APK (no queries at all).
grep 'E: queries' "$WORK/manifest.xml" > /dev/null \
  || fail "no <queries> element in the built manifest — the bridge cannot see the Google app on Android 11+"
grep 'com.google.android.googlequicksearchbox' "$WORK/manifest.xml" > /dev/null \
  || fail "the Google app package is not in the built manifest's <queries> — the bridge bind would fail with 'not found'"
echo "ok: <queries> declares the Google app (com.google.android.googlequicksearchbox)"

echo "ALL OTTO FEED GATES PASSED"
