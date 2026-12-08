#!/usr/bin/env bash
# P1 gates, run in CI after assembleRelease. Usage: check-apk.sh <apk-path>
# Fails loudly on any missing proof:
#   1. Manifest declares VIBRATE (HAPTICS.md §4 — Arcadia F1).
#   2. Rust .so present for arm64-v8a and x86_64.
#   2b. JNA dispatch .so present for arm64-v8a and x86_64 (P0.1 — the P0
#       launch crash: JNA was the plain jar, so no libjnidispatch.so was in
#       the APK at all. The gate must FAIL on the P0 APK, PASS on P0.1+.)
#   3. Each .so entry sits at a 16 KB-aligned offset inside the APK (so it
#      can be mmap'd directly) — checked from zipalign's per-entry output.
#      NOTE: `zipalign -c 16384` on the whole APK is NOT the requirement and
#      always fails: dex files and resources are only 4-byte aligned by
#      design. The Play 16 KB rule is about native libs only.
#   4. UniFFI evidence: the .so exports the otto_version FFI symbol, and
#      some classes*.dex references the generated ottoVersion method.
#      NOTE: the build is multidex (classes.dex … classes5.dex), so the
#      reference may live in any dex file — check them all, not just the first.
#   5. The .so's LOAD segments are 16 KB aligned (readelf).
#   6. The manifest's Application class (if any) resolves in the dex
#      (P0.1 — the Rosie S4.1 crash: manifest named a class that did not
#      exist, so the app died before anything drew).
#   7. The P0 diagnostic line is ABSENT (P1): no classes*.dex may contain
#      the literal "Otto core" (with space). P0/P0.1 showed
#      "Otto core <version>" on screen and logged "Otto core version: ...";
#      P1 removes the line and renames the log literal to
#      "OttoCore version: ..." (no space). Discrimination: this gate MUST
#      fail on the P0.1 APK and pass on the P1 APK.
#   8. CATEGORY_LAUNCHER is present in the built APK's manifest (P1.1):
#      P1 shipped HOME without LAUNCHER, so Otto had no drawer icon and
#      could not be opened without being set as the default home (P1
#      device checklist, 2026-12-01). Checked with aapt2 on the APK itself,
#      not the source — the built manifest is what Android reads.
#      Discrimination: this gate MUST fail on the P1 APK and pass on P1.1.
#   9. P2 drawer wired (Rust sort/search + MAIN+LAUNCHER query).
#   10. P2.1 drawer rework: some classes*.dex references
#      currentSectionLetter (the always-visible slider's inline
#      current-letter mark — a function that exists only in P2.1, never in
#      P2), and aapt2 badging reports the current version (0.1.0-p4.13,
#      code 32). Discrimination: this gate MUST fail on the P2 APK and pass
#      on P2.1+ (the version half fails on any older build).
#   11. P2.4 drawer rework: some classes*.dex references
#      drawerLabelColor (D25 REVISED — the drawer labels follow the
#      SYSTEM THEME, not the wallpaper brightness; a function that exists
#      only in P2.4, never in P2.3, which had wallpaperLabelColor).
#      Discrimination: this gate MUST fail on the P2.3 APK and pass on
#      P2.4. (Was gate 11's wallpaperLabelColor in P2.2/P2.3 — renamed
#      with the rule change; the gate's purpose, proving the label
#      mechanism, is unchanged.)
#   12. SUPERSEDED in P2.4: the P2.3 gate required loadDrawerWallpaperDark
#      present in the dex. Fix 1 REMOVES that function (and the whole
#      wallpaper-driven selector) — keeping the assertion would fail the
#      build by design. Its place is taken by gate 13, which asserts the
#      removal.
#   13. P2.4 theme fix: NO classes*.dex may reference the removed
#      wallpaper-driven selector — loadDrawerWallpaperDark,
#      wallpaperLuminance, or isBackgroundDark. Discrimination: this gate
#      MUST fail on the P2.3 APK (all three present) and pass on P2.4
#      (all three absent — dead code defaulting to dark is how the app
#      got stuck in dark mode, so absence is the proof it is gone).
#   14. P2.5 (three fixes, one gate, three parts):
#      (a) Inset shape REMOVED: the .shadow() on the frosted dock buttons
#          (and the clock box) is gone — the shadow darkened the backdrop
#          under the translucent frost, edge-weighted by elevation, so
#          the buttons read as a dark crescent with a brighter inset on
#          a light wallpaper. The press-elevation animation went with
#          it, so its label "pressElevation" MUST be ABSENT from the dex.
#          Discrimination: fails on the P2.4 APK (present in
#          classes4.dex), passes on P2.5.
#      (b) Status-bar background check: isStatusBarBackgroundDark (the
#          WallpaperColors-based background rule) MUST be present in
#          some classes*.dex. Discrimination: fails on the P2.4 APK
#          (no such function), passes on P2.5. It must not be confused
#          with the removed P2.3 isBackgroundDark (gate 13 asserts THAT
#          one stays absent).
#      (c) Wallpaper dimming: MANAGE_EXTERNAL_STORAGE MUST be declared in
#          the built APK's manifest — the only way to read the real
#          wallpaper file on Android 14+, without which both wallpaper
#          reads throw SecurityException and the system draws the
#          wallpaper, dimmed 0.4 in dark mode. Discrimination: fails on
#          the P2.4 APK (only VIBRATE declared), passes on P2.5.
#   15. P2.6 light-kit grey edge (white-wallpaper legibility): the
#       light-mode border/ring went from white-alpha to black-alpha
#       (Frost.LightEdge) so the frosted panels read as shapes on a
#       light/white wallpaper in light mode. P2.5 removed the .shadow()
#       that was the inset shape's root cause — but the shadow was the
#       only dark edge the light buttons had on white, so the panels
#       vanished entirely (dock centre interior measured (255,255,255),
#       identical to the wallpaper). The grey edge is drawn ON TOP of the
#       frost (a border/ring modifier), never a shadow under it — gate 14
#       still asserts pressElevation stays absent, and gate 13 still
#       asserts no wallpaper-driven selection. Discrimination: fails on
#       the P2.5 APK (no LightEdge), passes on P2.6.
#   16. P2.7 light-fill grey tint + rail shadow removal
#       (white-wallpaper legibility): (a) the light-mode fills are
#       grey-tinted (Frost.LightFillTint) so large panels (clock box,
#       rail strip) read as frosted glass on a light/white wallpaper in
#       light mode — P2.6's grey edge defines small controls, but a
#       large panel with a white fill reads as an empty outline with
#       bare wallpaper inside (interiors measured (255,255,255) on
#       Robert's P2.6 shot). (b) the rail shadows are gone — Rail.kt
#       must contain no .shadow() call: the strip (4dp) and tile (2dp)
#       shadows darkened the backdrop under the translucent frost to a
#       flat 242-grey rectangle on white, while the shadowless
#       dock/clock interiors measure 255. Discrimination: (a) fails on
#       the P2.6 APK (no LightFillTint), passes on P2.7; (b) fails on
#       the P2.6 source (two .shadow() calls in Rail.kt), passes on
#       P2.7 (none).
#   17. P2.8 lightened fill tint (white-wallpaper legibility): the P2.7
#       tint (0xFFC8C8C8) rendered darker than predicted on device
#       (clock 219-223 vs 232 predicted, rail 206-207 vs 228-237) —
#       Robert: "maybe a little dark". The tint is lightened to
#       0xFFEEEEEE. The tint value is a long constant in the dex
#       (Color takes a Long), so its 4 low bytes appear verbatim in
#       classes*.dex: the old tint's bytes (c8 c8 c8 ff) appear exactly
#       once in the P2.7 dex (classes4.dex) and the new tint's bytes
#       (ee ee ee ff) appear nowhere there. Discrimination: fails on
#       the P2.7 APK (new bytes absent, old bytes present), passes on
#       P2.8. The 4-byte patterns contain no NUL bytes, so grep -a
#       matches them (plain grep, no -q, per the P0 pipefail lesson).
#       A source check on the LightFillTint declaration backs it up.
#   18. P3 assignments + launcher icon (D11/D1/D13/D39):
#       (a) Assignment store: some classes*.dex references
#           ottoAssignmentSet, ottoAssignmentGet and ottoAssignmentAll
#           (the Rust store's UniFFI surface — set/get/all). If none of
#           these is referenced, the picker writes to nothing and the
#           assignments are not wired.
#       (b) Launcher icon: the adaptive icon exists (mipmap/ic_launcher
#           + ic_launcher_round in the resource table), its three layers
#           exist (ic_launcher_foreground, ic_launcher_background,
#           ic_launcher_monochrome), the built manifest wires
#           android:icon and android:roundIcon, and the adaptive-icon
#           XML itself carries foreground + background + monochrome.
#           A source check backs it up: the foreground vector draws the
#           split circle — two half-disc arcs (radius 26, flat sides at
#           x=50 and x=58, 8dp gap, 6.5dp rounded flat-side corners).
#       (c) Version: aapt2 badging reports versionName 0.1.0-p4.6 and
#           versionCode 24.
#       Discrimination: every part MUST fail on the P2.8 APK (no
#       assignment symbols, no ic_launcher resources, no icon attribute
#       in the manifest, version 0.1.0-p2.8/code 13) and pass on P3.
#   19. P3.1 dock display modes + pill-icon fix (D6/D34/D35):
#       (a) Display-mode implementation: some classes*.dex references
#           DockDisplayMode (the mode enum), dockLabelForTarget (the
#           label resolver) and semicircleLabel (the >6-characters
#           initial fallback). If none of these is referenced, the
#           modes are not built and P4.1's Settings switch would have
#           nothing to drive.
#       (b) Pill-icon fix: Dock.kt's Softkey draws the assigned icon
#           with a CircleShape clip at a mock-scaled size — the P3 icon
#           at scale.mock(14) with no clip read as an oversized white
#           chip pasted on top of the 18px pill (P3 device checklist,
#           item 1). The exact size moved in P3.2 (10px read too small
#           on device) and is asserted by gate 20(b), not here.
#       (c) Version: aapt2 badging reports versionName 0.1.0-p4.6 and
#           versionCode 24.
#       Discrimination: every part MUST fail on the P3 APK/source (no
#       display-mode symbols, 14px pill icon without the clip, version
#       0.1.0-p3/code 14) and pass on P3.1.
#   20. P3.2 rail picker + pill-icon size + icon refinement (D15/D36/D39):
#       (a) Rail picker: some classes*.dex references RailAddPickerSheet
#           (the ▼ add-apps picker) and the string "Rail is full" (the
#           D36 cap message shown when the rail already holds 15 apps).
#           If neither is referenced, the picker is not built and the
#           ▼ would open nothing.
#       (b) Pill-icon size: Dock.kt's Softkey draws the assigned icon
#           at scale.mock(12) with a CircleShape clip, and scale.mock(10)
#           is gone from Dock.kt — the P3.1 size (10px) read too small
#           on device (P3.1 device checklist, item 1), the P3 size
#           (14px) read as a white chip; 12px is the middle value.
#       (c) Version: aapt2 badging reports versionName 0.1.0-p4.6 and
#           versionCode 24.
#       (d) Launcher-icon refinement: the foreground gap narrowed from
#           12dp (flat sides x=48/x=60) to 8dp (x=50/x=58) with the old
#           arcs gone; the monochrome geometry matches; the foreground
#           halves carry the soft grey edge (1.5dp stroke, 0.22 alpha);
#           the background is the soft dark slate #3C4043, not the
#           flat charcoal #1E1E20.
#       Discrimination: every part MUST fail on the P3.1 APK/source (no
#       RailAddPickerSheet, no "Rail is full" string, 10px pill icon,
#       12dp icon gap with no stroke and a #1E1E20 background, version
#       0.1.0-p3.1/code 15) and pass on P3.2.
#   21. P3.3 tappable clock/date/phone + icon refinement (D20/D39):
#       (a) Tappable defaults: some classes*.dex references
#           DefaultAppPickerSheet (the chooser shown when no
#           remembered choice and no system default exists),
#           resolveDefaultOpen (the remembered → only-candidate →
#           system-default → picker flow) and DefaultAppKind (the
#           three kinds), and the slot-name literals "defaultClock",
#           "defaultCalendar" and "defaultPhone" (the Rust store's
#           slots, so P4.1's Settings UI reads the same keys). If none
#           of these is referenced, the tappable defaults are not
#           built and the clock, date and Talk do nothing.
#       (b) Icon refinement: the foreground halves carry the 6.5dp
#           rounded flat-side corners (the "A 6.5,6.5" arcs) and the
#           old square-corner arcs are gone from the foreground and
#           the monochrome; the monochrome geometry matches the
#           foreground; the background is the light frost grey
#           #9BA0A3, not the P3.2 dark slate #3C4043; the mark stays
#           centred (flat sides x=50/x=58, corner arcs' endpoints
#           symmetric about y=54 — no viewport shift; the P3.2 card
#           offset was the host card's layout, measured, not the
#           vectors).
#       (c) Version: aapt2 badging reports versionName 0.1.0-p4.6 and
#           versionCode 24.
#       Discrimination: every part MUST fail on the P3.2 APK/source
#           (no default-app symbols, no default* slot literals,
#           square-corner arcs, #3C4043 background, version
#           0.1.0-p3.2/code 16) and pass on P3.3.
#   22. P3.4 first-run onboarding (D33):
#       (a) Onboarding implementation: some classes*.dex references
#           OnboardingScreen (the one screen), openAllFilesAccessSettings
#           (the deep link to the All files access page for Otto) and
#           isOnboardingShown (the first-run flag — the screen shows
#           once). If none of these is referenced, the onboarding is
#           not built and the grant can never be asked for in-app.
#       (b) The All-files-access settings intent: the action string
#           "android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION"
#           must be in the dex (the Settings constant is inlined at
#           compile time), and the first-run flag key "onboarding_shown"
#           must be there too.
#       (c) Source wiring: MainActivity.kt must reference
#           OnboardingScreen — the composable existing in the dex is
#           not proof it is ever displayed.
#       (d) Version: aapt2 badging reports versionName 0.1.0-p4.6 and
#           versionCode 24.
#       Discrimination: every part MUST fail on the P3.3 APK/source
#           (no onboarding symbols, no settings-action literal, no
#           flag key, MainActivity shows home straight away, version
#           0.1.0-p3.3/code 17) and pass on P3.4.
#   23. P4 icon-pack engine (D28/D31):
#       (a) Resolver + appfilter parsing in the dex: some classes*.dex
#           references IconPackResolver (the shared resolver),
#           resolveIcon / resolveIconBitmap (the D31 entry points),
#           parseAppFilter (the appfilter.xml parser), IconOverrideStore
#           (the per-app override store, D30) and ottoIconOverrideAll
#           (its Rust UniFFI surface). If none of these is referenced,
#           the engine is not built and no pack can ever apply.
#       (b) Pack discovery literals: the ADW themes action string
#           "org.adw.launcher.THEMES" and the appfilter resource name
#           "appfilter" must be in the dex, and the per-surface slot
#           literal "iconPackDefault" must be there too — otherwise the
#           resolver never queries a pack or never reads a selection.
#       (c) The manifest <queries> entry for icon-pack discovery: the
#           built APK's manifest must carry "org.adw.launcher.THEMES"
#           — without it Android 11+ package visibility hides every
#           pack (the Rosie S4.1 lesson, same as the drawer entry in
#           gate 9). Checked with aapt2 on the APK itself.
#       (d) Source wiring: IconPack.kt defines the three surfaces
#           (enum class IconSurface { DOCK, DRAWER, RAIL }) and
#           HomeScreen passes the resolver into the drawer load and
#           the rail defaults — the engine existing in the dex is not
#           proof it is ever used.
#       (e) Version: aapt2 badging reports versionName 0.1.0-p4.6 and
#           versionCode 24.
#       Discrimination: every part MUST fail on the P3.4 APK/source
#           (no resolver symbols, no themes action, no queries entry,
#           no IconSurface, version 0.1.0-p3.4/code 18) and pass on P4.
#   24. P4.1 Settings + themes + haptics (D4/D8/D10/D16/D17/D19/D20/D21/D22/D37/D38):
#       (a) Settings screen + settings store in the dex: some classes*.dex
#           references SettingsScreen (the page), SettingsStore (the typed
#           store wrapper) and ottoSettingsSet / ottoSettingsGet /
#           ottoSettingsAll (the Rust store's UniFFI surface). If none of
#           these is referenced, the Settings page is not built and no
#           choice can ever stick.
#       (b) Haptics in the dex: some classes*.dex references
#           com/otto/launcher/Haptics (the one object), HapticEffect
#           (the map) and playLongPress (the double tick). If none of
#           these is referenced, the dock has no feel at all. (The bare
#           name "Haptics" is NOT used: it also matches Compose's
#           shouldPerformHaptics, which is in every build — the
#           qualified descriptor is the discriminating form.)
#       (c) Settings-store literals: the SharedPreferences name
#           "otto_settings" and the "railAutoHide" key (D16) must be in
#           the dex — otherwise the store is not wired and the rail has
#           no autohide setting to read. (The centreNoIcon key is NOT
#           used: it already exists in P4 as a Dock parameter name.)
#       (d) Source wiring: HomeScreen passes the Settings choices into
#           the clock (settings.clockVisible), the rail
#           (settings.railAutoHide) and the dock (settings.dockDisplay);
#           MainActivity applies the system bars (applySystemBars) and
#           the status-bar fallback follows the effective theme
#           (effectiveDark); the dimming tint is drawn on the wallpaper
#           (ColorFilter.tint in HomeScreen.kt); the rail's Settings tile
#           opens the SYSTEM Settings app (Settings.ACTION_SETTINGS in
#           AppResolve.kt, no onOpenSettings in Rail.kt — P4.3 reversed
#           P4.1's wiring per the batch checklist: Otto Settings is
#           reached from the long-press home menu only); the long-press
#           home menu is wired (HomeMenuSheet in HomeScreen).
#           The screen existing in the dex is not proof it is ever used.
#       (e) Version: aapt2 badging reports versionName 0.1.0-p4.6 and
#           versionCode 24.
#       Discrimination: every part MUST fail on the P4 APK/source
#           (no Settings screen, no Haptics object, no settings store,
#           no settings wiring, version 0.1.0-p4/code 19) and pass on P4.1
#           — EXCEPT the rail-tile check, which P4.3 reversed: it fails
#           on P4.1 (onOpenSettings present) and passes on P4.3.
#   25. P4.2 Icons in Settings + drawer long-press menu
#       (D29/D31/D30/D40/D41/D43):
#       (a) The P4.2 UI in the dex: some classes*.dex references
#           DrawerAppMenuSheet (the long-press menu), ChangeIconSheet
#           (the per-app icon change sheet), IconPackPickerSheet (the
#           pack picker), HiddenAppsStore (the hidden-apps store
#           wrapper) and ottoHiddenAppsHide / ottoHiddenAppsUnhide /
#           ottoHiddenAppsAll (its Rust UniFFI surface). If none of
#           these is referenced, the P4.2 UI is not built and the menu
#           never opens.
#       (b) The P4.2 literals: the hidden-apps store name
#           "otto_hidden_apps", the per-surface default label
#           "Use default pack", the menu entry "Hide app" and the
#           uninstall intent action "android.intent.action.DELETE"
#           must be in the dex — otherwise the store is not wired,
#           the surface pickers have no default, the menu has no
#           Hide entry and Uninstall never fires.
#           (android.settings.APPLICATION_DETAILS_SETTINGS is NOT
#           used: P4.1's Onboarding already inlines it as the
#           below-API-30 fallback, so it cannot discriminate.)
#       (c) Source wiring: HomeScreen renders the menu and the
#           change-icon sheet (DrawerAppMenuSheet, ChangeIconSheet),
#           refreshes the pack caches and bumps the reload trigger
#           (refreshPacks(), packVersion) after a pack write; Drawer.kt
#           long-presses into the menu (onLongPressApp); SettingsScreen
#           has the Hidden apps list and the pack picker
#           (Hidden apps, IconPackPickerSheet); lib.rs holds the
#           hidden-apps store (otto_hidden_apps_hide). The sheets
#           existing in the dex is not proof they are ever shown.
#       (d) Version: aapt2 badging reports versionName 0.1.0-p4.6 and
#           versionCode 24.
#       Discrimination: every part MUST fail on the P4.1 APK/source
#           (no menu sheet, no change-icon sheet, no pack picker, no
#           hidden-apps store, no Hide entry, no DELETE action, no
#           packVersion, version 0.1.0-p4.1/code 20) and pass on P4.2.
#       All gate-25 symbols/literals were verified ABSENT from the
#       real P4.1 dex before the build (2026-12-02).
#   26. P4.3 Drawer folders (D47), drawer grid sizes (D52) and the
#       four batch-checklist fixes (D3/D20/D37/D38/D41):
#       (a) The folder UI + Rust UniFFI surface in the dex.
#       (b) The folder store name, the grid-size setting key and
#           the four grid sizes (exact match, strings -n 3).
#       (c) SUPERSEDED in P4.4 (D77): the ToneGenerator assertion
#           is gone by design (the beep is replaced by lifelike
#           clicks — gate 27(c)); only the playSoundEffect
#           absence survives here.
#       (d) REQUEST_DELETE_PACKAGES in the manifest.
#       (e) Source wiring: folders shown and moved, grid size to
#           the drawer, rail tile to system Settings, Calendar
#           candidates from the category intent — and, P4.4
#           (D78), Otto's own uninstall confirmation ABSENT.
#       (f) Version: aapt2 badging reports versionName 0.1.0-p4.6
#           and versionCode 24.
#       Discrimination: (a)/(b)/(d)/(f) MUST fail on the P4.2
#           APK/source and pass on P4.3; (c)'s playSoundEffect
#           absence fails on P4.2 and passes on P4.3+; (e)'s D78
#           absence check fails on the P4.3 source and passes on
#           P4.4.
#   27. P4.4 Checklist fixes (D74/D75/D76/D71 REVISED/D77/D78):
#       (a) The P4.4 UI + Rust UniFFI surface in the dex: the
#           drawer-order store wrapper, the reorder sheet, the
#           click-sound engine and the pin-folders setting key.
#       (b) Literals: the drawer-order store name and the
#           "Move apps" sheet title (plain substring grep — NOT
#           grep -x, which failed on the real P4.4 build because
#           dex strings merge with their neighbours; and NOT the
#           bare "Move" — a bare "Move" string already lives in
#           the P4.3 dex, from a library, so it cannot
#           discriminate; "Move apps" is P4.4-only, verified
#           against the P4.3 dex).
#       (c) The lifelike-click sound path present (ClickSounds +
#           LONG_TICK by plain substring and LONG_CLICK line-start
#           anchored — the two names need different forms: a dex
#           string's length byte is TAB for 9 chars (merges into
#           the previous `strings` line) and NEWLINE for 10 chars
#           (starts its own line), so the anchor can never match
#           LONG_TICK, while a plain substring for LONG_CLICK
#           would also match Android's ACTION_LONG_CLICK, which
#           is in every build) AND the ToneGenerator beep path
#           ABSENT from every dex, with playSoundEffect still
#           absent.
#       (d) Otto's uninstall confirmation dialog absent (dex
#           literal + source).
#       (e) Source wiring: folder preview icons + frost kit, pin
#           folders toggle + custom order into the drawer, the
#           reorder sheet rendered, Move in the menu, ClickSounds
#           in Haptics, the drawer-order store in lib.rs.
#       (f) Version: aapt2 badging reports versionName 0.1.0-p4.6
#           and versionCode 24.
#       Discrimination: every part MUST fail on the P4.3
#           APK/source (no order store, no reorder sheet, no
#           click sounds, ToneGenerator present, dialog literal
#           present, no pin key, version 0.1.0-p4.3/code 22) and
#           pass on P4.4. All gate-27 symbols/literals were
#           verified ABSENT from the real P4.3 dex before the
#           build (2026-12-02).
#   28. P4.5 Checklist fixes (D79/D76 REVISED/D71 REVISED AGAIN/D80/D81/D82):
#       (a) The P4.5 UI + Rust UniFFI surface in the dex: the
#           pinned-items store wrapper.
#       (b) Literals: "Pin to top" / "Unpin from top" / the pinned
#           store name (plain substring grep — never grep -x on
#           dex strings; and plain `strings` never emits 3-char
#           literals, so a short literal needs `strings -n 3` or
#           a raw byte search).
#       (c) The deleted things ABSENT from the dex: the "Move apps"
#           sheet title, DrawerReorderSheet, DrawerReorderItem,
#           pinFoldersToTop.
#       (d) Source wiring: black section letters in light mode
#           (D79) + white like the app labels in dark mode (D82),
#           the folder label on the label colour (D82), Pin/Unpin
#           in both long-press menus, the pinned store in lib.rs,
#           the global pin toggle ABSENT, the thumbtack glyph +
#           folders-first-then-apps pinned order, the Move sheet
#           ABSENT + the in-drawer drag wiring, the lowered click
#           volume (D80) + the haptic/sound alignment wiring
#           (D81).
#       (e) Version: aapt2 badging reports versionName 0.1.0-p4.6
#           and versionCode 24.
#       Discrimination: every part MUST fail on the P4.4
#           APK/source and pass on P4.5. All gate-28 symbols,
#           literals and source lines were verified ABSENT from
#           the real P4.4 dex/tree before the build (2026-12-02).
#   29. P4.6 fix build (crash fix + D83/D84/D85 REVISED/D86):
#       (a) The crash fix in the dex: the header key carries its
#           flat position ("hdr:<letter>@<index>"), so the literal
#           "hdr:" is in some classes*.dex; the wiggle and the
#           floating-menu shell are new symbols too.
#       (b) Source: the grid keys headers by position
#           (itemsIndexed), the rest is always alphabetical, Move
#           is pinned-only in HomeScreen and at pickup, no
#           flat-list mode, no Reset entry, the popup is a floating
#           frosted menu (no bottom sheet), Done is on the label
#           colour, the wiggle + reliable pickup are wired.
#       (c) Version: aapt2 badging reports versionName 0.1.0-p4.6
#           and versionCode 25.
#       Discrimination: every part MUST fail on the P4.5
#           APK/source and pass on P4.6. All gate-29 symbols,
#           literals and source lines were verified ABSENT from
#           the real P4.5 dex/tree before the build (2026-12-02).
#       P4.6 also renames the two menu composables
#       (DrawerAppMenuSheet -> DrawerAppMenu, FolderMenuSheet ->
#       FolderMenu) — gates 25(a)/25(c)/27(a) were updated to the
#       new names, since the old symbols leave the dex.
#   30. P4.7 drawer fixes (D87/D88/D89/D90):
#       (a) The new symbols in the dex: frostStrong (the popup's
#           stronger frost) and playDragLatch (the latch tick) —
#           neither exists in P4.6.
#       (b) Source: the popup is smaller (260dp max width),
#           stronger-frosted (frostStrong + the denser menu fills
#           + a stronger border), placed directionally (below
#           first, above when below does not fit) and clamped
#           inside the drawer (bottomInset — the dock + gap), with
#           NO dim scrim; the AppCell Column fills its cell (D88)
#           and the folder tile still does; only pinned cells
#           wiggle (D89); the latch fires on finger-down
#           (awaitFirstDown, no detectDragGestures) with its own
#           tick (playDragLatch, PRIMITIVE_TICK 0.40f, haptic-only
#           — no ClickSound, no dock feel reused).
#       (c) Version: aapt2 badging reports versionName 0.1.0-p4.10
#           and versionCode 26.
#   31. P4.8 fix build (D91/D92/D93/D94):
#       (a) The new symbols in the dex: MASTER_GAIN at 0.15 and the
#           FrostedSheet composable — neither exists in P4.7.
#       (b) Source: the click gain is 0.15 (D91, audio only); Settings
#           is frosted-glass category pages (D92); no sheet in the
#           app is a dialog window any more (D93 — every
#           ModalBottomSheet converted to the inline FrostedSheet);
#           the assignment pickers, pack picker and per-app icon
#           change sheet are FrostedSheets (D94).
#       (c) Version: aapt2 badging reports versionName 0.1.0-p4.8
#           and versionCode 27.
#       Discrimination: every part MUST fail on the P4.7
#           APK/source and pass on P4.8.
#   32. P4.9 fix build (D90/D95/D96 + sheet edge + subtitle contrast
#       + Hidden apps page + folder dialogs + onboarding):
#       (a) The new string in the dex: the default-launcher step
#           title "Set Otto as your home app" (D96).
#       (b) Source: the drag detector reads the down unconsumed
#           (D90); the clicks are sharper at the same faint volume
#           (D95, TALK_PRESS + LONG_TICK retuned, MASTER_GAIN
#           stays 0.15); onboarding requests the home role (D96);
#           every FrostedSheet shows its bottom edge (12dp inset +
#           all-round corners); light-mode subtitles are the D83
#           grey; Hidden apps is its own page with icons; the folder
#           dialogs are FrostedSheets; onboarding is the frosted kit
#           over the live wallpaper.
#       (c) Version: aapt2 badging reports versionName 0.1.0-p4.9
#           and versionCode 28.
#       Discrimination: every part MUST fail on the P4.8
#           APK/source and pass on P4.9.
#   33. P4.10 fix build (D97 + popup flash + finite drag + picker
#       last row + sheet sizing + header washout + onboarding
#       scrim):
#       (a) The new fields in the dex (dexdump on the ClickSound
#           class): the five per-button release tones
#           TALK_RELEASE / CENTRE_RELEASE / EMPTY_RELEASE_SET /
#           EMPTY_RELEASE_UNSET / SOFTKEY_RELEASE (D97) — and the
#           shared RELEASE field is gone; plus the popup fade
#           labels "menuAlpha" / "menuScale" (item 1) as dex
#           strings. None exists in P4.9.
#       (b) Source: the popup fades in over 150 ms (item 1); the
#           dragged item follows the finger (item 2 —
#           dragCellCenter + localBoundingBoxOf + the
#           graphicsLayer translation); the shared RELEASE is gone
#           from ClickSounds.kt and all five release entries are
#           per-button (D97); the sheet content bottom padding is
#           16dp, not 32dp, in all eight sheet contents and the
#           picker lists carry 16dp of bottom contentPadding
#           (items 4 + 5); SettingsSection takes the caller's
#           colour and no header resolves from the accent (item 6);
#           onboarding has the full-screen scrim (item 7).
#       (c) Version: aapt2 badging reports versionName 0.1.0-p4.10
#           and versionCode 29.
#       Discrimination: every part MUST fail on the P4.9
#           APK/source (verified 2026-12-02) and pass on P4.10.
#   34. P4.11 fix build (drag Option A + D99 + D100):
#       (a) The new symbols in the dex, scoped to the app's own
#           classes via dexdump: DrawerKt references zIndex (the
#           dragged-cell boost) and RailKt references
#           isScrollInProgress (the rail observes scroll state);
#           plus the "OttoDrag" debug-log string. Plain `strings`
#           cannot prove the first two: both names already occur
#           in the P4.10 dex from the Compose libraries.
#       (b) Source: AppCell + FolderTile install no
#           combinedClickable in reorder mode (gated on
#           !reorderMode, wired from both grid call sites); the
#           dragged cell has a zIndex boost; the slop log is
#           behind BuildConfig.DEBUG; the home menu + all three
#           assignment pickers are full-bleed bottom panels
#           (D99) and no other sheet is; the rail re-hides after
#           5000 ms of idleness only, observing scroll state and
#           touch activity (D100), and the 4000 ms timer is gone.
#       (c) Version: aapt2 badging reports versionName 0.1.0-p4.11
#           and versionCode 30.
#       Discrimination: every part MUST fail on the P4.10
#           APK/source (verified 2026-12-02) and pass on P4.11.
#   35. P4.12 fix build (D99 crash fix + drag smoothness +
#       install/uninstall refresh + D101 + D102/D103):
#       (a) The new symbol in the dex, by plain `strings`: the
#           OttoLockAccessibilityService class (D101) — the name
#           occurs nowhere in the P4.11 dex.
#       (b) Source: FrostedSheet.kt contains NO negative padding
#           literal (the P4.11 crash guard) and the bleed is
#           requiredWidth + offset; the dragged cell's centre comes from the
#           grid's layoutInfo (visibleItemsInfo) with no
#           onGloballyPositioned feedback write; the package-change
#           receiver (ACTION_PACKAGE_ADDED/REMOVED/REPLACED, data
#           scheme "package") and the drawer load keys on
#           packVersion + packageVersion; the Lock screen
#           AccessibilityService (manifest entry + config,
#           GLOBAL_ACTION_LOCK_SCREEN, tryLockScreen tries it
#           first and opens Accessibility settings when neither
#           it nor Device Admin is set up); the rail + (count-
#           derived: gone at 15 apps) and the scroll pill (only
#           when more than 5 apps) with the edge fades.
#       (c) Version: aapt2 badging reports versionName 0.1.0-p4.12
#           and versionCode 31.
#       Discrimination: every part MUST fail on the P4.11
#           APK/source (verified 2026-12-03) and pass on P4.12.
#   36. P4.13 fix build (D99 sides + D100 revised + D104 pill +
#       D105 dock hide + D106 onboarding lock step):
#       (a) No new symbol in the dex — the checks are source
#           greps, each targeting the specific new symbol (a
#           shared API would not discriminate: plain
#           `layoutInfo.visibleItemsInfo` already occurs in the
#           old build, and `ACTION_APPLICATION_DETAILS_SETTINGS`
#           already occurs as the API<30 fallback in
#           openAllFilesAccessSettings).
#       (b) Source: FrostedSheet.kt bleeds with requiredWidth
#           (not width, which coerces into the parent's
#           constraints — the P4.12 device check: the sides were
#           still visible); Rail.kt re-hides after 5000 ms; the
#           scroll pill is 14x24dp with a fixed 3x6dp thumb inset
#           3dp from the inside edges and the pill/+ pair shifts
#           right so the gap is centred on the icons' centre
#           (D104); HomeScreen.kt hides the dock while any
#           full-bleed sheet is open (D105); MainActivity +
#           OnboardingScreen gain the optional, skippable
#           lock-setup step (D106) — restricted settings, then
#           Accessibility settings, advancing on any result.
#       (c) Version: aapt2 badging reports versionName 0.1.0-p4.13
#           and versionCode 32.
#       Discrimination: every part MUST fail on the P4.12
#           APK/source (verified 2026-12-03) and pass on P4.13.
set -euo pipefail

APK="${1:?usage: check-apk.sh <apk-path>}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

fail() { echo "FAIL: $*" >&2; exit 1; }

echo "== 1. VIBRATE in manifest =="
grep -q 'android.permission.VIBRATE' "$ROOT/app/src/main/AndroidManifest.xml" \
  || fail "VIBRATE permission not declared in AndroidManifest.xml"
echo "ok: VIBRATE declared"

echo "== 2. Rust .so present per ABI =="
for abi in arm64-v8a x86_64; do
  # NOTE: plain `grep` (no -q) — with `pipefail`, `grep -q` exits early on a
  # match, unzip then dies on SIGPIPE, and the pipeline spuriously fails.
  unzip -l "$APK" | grep "lib/$abi/libotto_core.so" > /dev/null \
    || fail "lib/$abi/libotto_core.so missing from APK"
  echo "ok: lib/$abi/libotto_core.so"
done

echo "== 2b. JNA dispatch .so present per ABI (P0.1) =="
for abi in arm64-v8a x86_64; do
  unzip -l "$APK" | grep "lib/$abi/libjnidispatch.so" > /dev/null \
    || fail "lib/$abi/libjnidispatch.so missing from APK — JNA must be the @aar, not the plain jar"
  echo "ok: lib/$abi/libjnidispatch.so"
done

echo "== 3. Native libs 16 KB aligned inside the APK =="
ZIPALIGN="$(ls "$ANDROID_HOME"/build-tools/*/zipalign 2>/dev/null | sort -V | tail -1)"
[ -n "$ZIPALIGN" ] || fail "zipalign not found under \$ANDROID_HOME/build-tools"
# Whole-APK check exits non-zero on dex/resources (4-byte aligned by design);
# ignore its exit code and judge only the .so lines.
"$ZIPALIGN" -c -v 16384 "$APK" >"$WORK/zipalign.log" 2>&1 || true
SO_LINES="$(grep '\.so ' "$WORK/zipalign.log" || true)"
[ -n "$SO_LINES" ] || fail "no .so entries in zipalign output"
BAD_SO="$(echo "$SO_LINES" | grep -v '(OK)' || true)"
[ -z "$BAD_SO" ] || { echo "$SO_LINES"; fail "misaligned .so in APK: $BAD_SO"; }
echo "$SO_LINES" | sed 's/^/  /'
echo "ok: all .so entries 16 KB aligned in the APK"

echo "== 4. UniFFI evidence =="
unzip -o -q "$APK" 'lib/arm64-v8a/libotto_core.so' 'classes*.dex' -d "$WORK"
SO="$WORK/lib/arm64-v8a/libotto_core.so"
# Exported FFI symbol for the version function (UniFFI scaffolding).
if command -v llvm-readelf >/dev/null; then READELF=llvm-readelf; else READELF=readelf; fi
"$READELF" -sW --dyn-syms "$SO" 2>/dev/null | grep 'otto_version' > /dev/null \
  || fail "no otto_version symbol in libotto_core.so"
echo "ok: libotto_core.so exports an otto_version FFI symbol"
FOUND_DEX=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep 'ottoVersion' > /dev/null; then FOUND_DEX="$dex"; break; fi
done
[ -n "$FOUND_DEX" ] || fail "no classes*.dex references ottoVersion"
echo "ok: $(basename "$FOUND_DEX") references ottoVersion"

echo "== 5. .so LOAD segments 16 KB aligned =="
LOAD_ALIGNS="$("$READELF" -lW "$SO" | awk '/^  LOAD/ {print $NF}')"
[ -n "$LOAD_ALIGNS" ] || fail "no LOAD segments found"
BAD="$(echo "$LOAD_ALIGNS" | grep -v '^0x4000$' || true)"
[ -z "$BAD" ] || fail "LOAD segment alignment not 0x4000: $BAD"
echo "ok: all LOAD segments aligned to 0x4000 (16 KB)"

echo "== 6. Manifest Application class resolves in dex (P0.1) =="
APP_NAME="$(sed -n '/<application/,/>/p' "$ROOT/app/src/main/AndroidManifest.xml" \
  | grep -o 'android:name="[^"]*"' | head -1 | cut -d'"' -f2 || true)"
if [ -z "$APP_NAME" ]; then
  echo "ok: no custom Application class in manifest (default)"
else
  case "$APP_NAME" in
    .*) APP_PATH="com/otto/launcher/${APP_NAME#.}" ;;
    *)  APP_PATH="$(echo "$APP_NAME" | tr '.' '/')" ;;
  esac
  DESCRIPTOR="L${APP_PATH};"
  FOUND_APP=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$DESCRIPTOR" > /dev/null; then FOUND_APP="$dex"; break; fi
  done
  [ -n "$FOUND_APP" ] || fail "manifest Application class $APP_NAME ($DESCRIPTOR) not found in any classes*.dex"
  echo "ok: $APP_NAME resolves in $(basename "$FOUND_APP")"
fi

echo "== 7. P0 diagnostic line absent (P1) =="
# The P0/P0.1 home showed "Otto core <version>" on screen and logged
# "Otto core version: ...". P1 removes the diagnostic line and renames the
# log literal to "OttoCore version: ..." (no space). Any surviving
# "Otto core" (with space) in the dex means the diagnostic is still shipped.
BAD_DEX=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'Otto core' > /dev/null; then BAD_DEX="$dex"; break; fi
done
[ -z "$BAD_DEX" ] || fail "P0 diagnostic literal 'Otto core' still present in $(basename "$BAD_DEX")"
echo "ok: no 'Otto core' literal in any classes*.dex"

echo "== 8. CATEGORY_LAUNCHER in the built APK manifest (P1.1) =="
AAPT2="$(ls "$ANDROID_HOME"/build-tools/*/aapt2 2>/dev/null | sort -V | tail -1)"
[ -n "$AAPT2" ] || fail "aapt2 not found under \$ANDROID_HOME/build-tools"
APKSIGNER="$(ls "$ANDROID_HOME"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -1)"
[ -n "$APKSIGNER" ] || fail "apksigner not found under \$ANDROID_HOME/build-tools"
"$AAPT2" dump xmltree "$APK" --file AndroidManifest.xml >"$WORK/manifest.xml" 2>/dev/null \
  || fail "aapt2 could not dump AndroidManifest.xml from the APK"
grep 'android.intent.category.LAUNCHER' "$WORK/manifest.xml" > /dev/null \
  || fail "CATEGORY_LAUNCHER missing from the APK manifest — Otto cannot be opened without being set as default home"
echo "ok: CATEGORY_LAUNCHER present in the APK manifest"

echo "== 9. P2 drawer wired (Rust sort/search + MAIN+LAUNCHER query) =="
# The drawer sorts and ranks through the Rust core (plan §8). If no dex
# references the new UniFFI functions, the drawer is not wired.
FOUND_SORT=""
FOUND_SEARCH=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep 'ottoSortApps' > /dev/null; then FOUND_SORT="$dex"; fi
  if strings "$dex" | grep 'ottoSearchApps' > /dev/null; then FOUND_SEARCH="$dex"; fi
done
[ -n "$FOUND_SORT" ] || fail "no classes*.dex references ottoSortApps — drawer sort not wired"
[ -n "$FOUND_SEARCH" ] || fail "no classes*.dex references ottoSearchApps — drawer search not wired"
echo "ok: $(basename "$FOUND_SORT") references ottoSortApps, $(basename "$FOUND_SEARCH") references ottoSearchApps"
# The drawer queries MAIN+LAUNCHER activities; without the <queries> entry
# Android 11+ package visibility hides every app (Rosie S4.1 lesson).
# The APK manifest carries exactly one other LAUNCHER category — the
# activity's own intent-filter (gate 8) — so a second occurrence proves
# the queries entry is present.
LAUNCHER_COUNT="$(grep -c 'android.intent.category.LAUNCHER' "$WORK/manifest.xml" || true)"
[ "$LAUNCHER_COUNT" -ge 2 ] \
  || fail "MAIN+LAUNCHER <queries> entry missing from the APK manifest — the drawer would see almost no apps (found $LAUNCHER_COUNT LAUNCHER categories, expected at least 2)"
echo "ok: MAIN+LAUNCHER <queries> entry present in the APK manifest ($LAUNCHER_COUNT LAUNCHER categories)"

echo "== 10. P2.1 drawer rework (always-visible slider + current-letter mark) =="
# The P2.1 slider is always visible and marks the section in view inline
# (bold + high-contrast); the marking lives in currentSectionLetter, a
# function that exists only in P2.1. P2 hid the slider until scroll and
# had no current-letter concept at all.
FOUND_CURRENT=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep 'currentSectionLetter' > /dev/null; then FOUND_CURRENT="$dex"; break; fi
done
[ -n "$FOUND_CURRENT" ] || fail "no classes*.dex references currentSectionLetter — P2.1 slider rework not in the APK"
echo "ok: $(basename "$FOUND_CURRENT") references currentSectionLetter"
# Version: the shipped APK must be the P4.5 build, not a stale P4.4.
# NOTE: no `| head -1` on the aapt2 pipeline — with pipefail, head
# exiting early SIGPIPEs aapt2 and the gate dies with 141 (the P0
# grep -q lesson). Consume the full badging output first, then grep it
# (plain grep, no -q, consumes all input). The `head -1` below only
# reads the already-captured $BADGING variable, never a live pipe.
BADGING="$("$AAPT2" dump badging "$APK" 2>/dev/null)"
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 11. P2.4 drawer rework (theme-driven labels, D25 REVISED) =="
# D25 REVISED: the drawer labels follow the SYSTEM THEME, not the
# wallpaper brightness, via drawerLabelColor — a function that exists
# only in P2.4, never in P2.3 (which had wallpaperLabelColor).
FOUND_LABEL=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep 'drawerLabelColor' > /dev/null; then FOUND_LABEL="$dex"; break; fi
done
[ -n "$FOUND_LABEL" ] || fail "no classes*.dex references drawerLabelColor — P2.4 label rework not in the APK"
echo "ok: $(basename "$FOUND_LABEL") references drawerLabelColor"

echo "== 12. SUPERSEDED in P2.4 (see header) — no assertion here =="
echo "ok: gate 12 superseded by gate 13 (loadDrawerWallpaperDark removal)"

echo "== 13. P2.4 theme fix (wallpaper-driven selector REMOVED) =="
# P2.4 fix 1: the whole wallpaper-driven selector is gone — the kit is
# driven by the system theme now. If ANY of these three names survives
# in the dex, the removal is incomplete and the app can still answer
# "dark" from a stale/null bitmap (the stuck-in-dark-mode root cause).
# Discrimination: this gate MUST fail on the P2.3 APK (all three present)
# and pass on P2.4 (all three absent). NOTE: plain `grep` (no -q) —
# with pipefail, `grep -q` exits early on a match, `strings` then dies
# on SIGPIPE, and the pipeline spuriously fails (the P0 lesson).
for dead in loadDrawerWallpaperDark wallpaperLuminance isBackgroundDark; do
  FOUND_DEAD=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$dead" > /dev/null; then FOUND_DEAD="$dex"; break; fi
  done
  [ -z "$FOUND_DEAD" ] || fail "classes*.dex still references $dead ($(basename "$FOUND_DEAD")) — P2.4 removal incomplete"
  echo "ok: $dead absent from the dex"
done

echo "== 14. P2.5 (inset shape + status bar + wallpaper dim) =="
# (a) Inset shape: the press-elevation animation (and its label
# "pressElevation") went away with the .shadow() on FrostButton and
# ClockBox. If it survives in the dex, the shadow removal is
# incomplete and the inset shape can still be drawn. Discrimination:
# fails on the P2.4 APK (present in classes4.dex), passes on P2.5.
# NOTE: plain `grep` (no -q) — with pipefail, `grep -q` exits early
# on a match, `strings` then dies on SIGPIPE, and the pipeline
# spuriously fails (the P0 lesson).
FOUND_ELEV=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep 'pressElevation' > /dev/null; then FOUND_ELEV="$dex"; break; fi
done
[ -z "$FOUND_ELEV" ] || fail "classes*.dex still references pressElevation ($(basename "$FOUND_ELEV")) — the dock-button shadow removal is incomplete, the inset shape can still be drawn"
echo "ok: pressElevation absent from the dex (dock-button + clock shadow gone)"

# (b) Status-bar background check: isStatusBarBackgroundDark (the
# WallpaperColors-based rule) must be present. Discrimination: fails
# on the P2.4 APK (no such function), passes on P2.5.
FOUND_SB=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep 'isStatusBarBackgroundDark' > /dev/null; then FOUND_SB="$dex"; break; fi
done
[ -n "$FOUND_SB" ] || fail "no classes*.dex references isStatusBarBackgroundDark — P2.5 status-bar background check not in the APK"
echo "ok: $(basename "$FOUND_SB") references isStatusBarBackgroundDark"

# (c) Wallpaper dimming: MANAGE_EXTERNAL_STORAGE must be declared in
# the built APK's manifest — the only way to read the real wallpaper
# file on Android 14+. Discrimination: fails on the P2.4 APK (only
# VIBRATE declared), passes on P2.5.
grep 'android.permission.MANAGE_EXTERNAL_STORAGE' "$WORK/manifest.xml" > /dev/null \
  || fail "MANAGE_EXTERNAL_STORAGE missing from the APK manifest — the wallpaper file cannot be read on Android 14+, so the system draws the wallpaper dimmed in dark mode"
echo "ok: MANAGE_EXTERNAL_STORAGE declared in the APK manifest"

# (d) P2.7: status-bar icons follow the wallpaper in BOTH themes.
# statusBarUsesLightIcons (the both-modes decision) must be present.
# P2.5's rule forced light icons in dark mode regardless of the
# wallpaper; Robert's 9:05 PM shot (dark mode, plain white wallpaper)
# measures the top strip pure 255, so the white icons vanished there.
# Discrimination: fails on the P2.6 APK (no such function), passes
# on P2.7.
FOUND_SB2=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep 'statusBarUsesLightIcons' > /dev/null; then FOUND_SB2="$dex"; break; fi
done
[ -n "$FOUND_SB2" ] || fail "no classes*.dex references statusBarUsesLightIcons — P2.7 both-modes status-bar rule not in the APK"
echo "ok: $(basename "$FOUND_SB2") references statusBarUsesLightIcons"

echo "== 15. P2.6 light-kit grey edge (white-wallpaper legibility) =="
# P2.6: the light-mode border/ring went from white-alpha to black-alpha
# (Frost.LightEdge) so the frosted panels read as shapes on a light/white
# wallpaper in light mode. P2.5 removed the .shadow() that was the inset
# shape's root cause — but the shadow was the only dark edge the light
# buttons had on white, so the panels vanished entirely (dock centre
# interior measured (255,255,255), identical to the wallpaper). The grey
# edge is drawn ON TOP of the frost (a border/ring modifier), never a
# shadow under it — gate 14 still asserts pressElevation stays absent.
# Discrimination: fails on the P2.5 APK (no LightEdge), passes on P2.6.
# NOTE: plain `grep` (no -q) — with pipefail, `grep -q` exits early on a
# match, `strings` then dies on SIGPIPE, and the pipeline spuriously
# fails (the P0 lesson).
FOUND_EDGE=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep 'LightEdge' > /dev/null; then FOUND_EDGE="$dex"; break; fi
done
[ -n "$FOUND_EDGE" ] || fail "no classes*.dex references LightEdge — P2.6 grey edge not in the APK"
echo "ok: $(basename "$FOUND_EDGE") references LightEdge"

echo "== 16. P2.7 light-fill grey tint + rail shadow removal =="
# (a) Light-fill tint: Frost.LightFillTint must be referenced in the dex.
# P2.6's grey edge defines small controls, but a large panel with a
# white fill reads as an empty outline with bare wallpaper inside
# (clock-box and rail-strip interiors measured (255,255,255) on
# Robert's P2.6 shot). Discrimination: fails on the P2.6 APK (no
# LightFillTint), passes on P2.7. NOTE: plain `grep` (no -q) — with
# pipefail, `grep -q` exits early on a match, `strings` then dies on
# SIGPIPE, and the pipeline spuriously fails (the P0 lesson).
FOUND_TINT=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep 'LightFillTint' > /dev/null; then FOUND_TINT="$dex"; break; fi
done
[ -n "$FOUND_TINT" ] || fail "no classes*.dex references LightFillTint — P2.7 grey-tinted fill not in the APK"
echo "ok: $(basename "$FOUND_TINT") references LightFillTint"

# (b) Rail shadows removed: Rail.kt must contain no .shadow() call.
# P2.5 removed the shadow from the dock buttons and the clock box but
# left the rail's in; on a light wallpaper the rail shadow darkens the
# backdrop under the translucent frost to a flat 242-grey rectangle
# (Robert's P2.6 shot), while the shadowless dock/clock interiors
# measure 255. Discrimination: fails on the P2.6 source (two .shadow()
# calls in Rail.kt), passes on P2.7 (none). This is a SOURCE check, not
# a dex check — the script runs from the repo tree (see gate 1, which
# also greps a source file).
if grep '\.shadow(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null; then
  fail "Rail.kt still calls .shadow() — P2.7 rail shadow removal incomplete"
fi
echo "ok: Rail.kt contains no .shadow() call (rail shadows removed)"

echo "== 17. P2.8 lightened fill tint (white-wallpaper legibility) =="
# (a) Dex byte check: the tint value is a long constant (Color takes a
# Long), so its 4 low bytes appear verbatim in classes*.dex. The new
# tint 0xFFEEEEEE must be present and the old tint 0xFFC8C8C8 must be
# gone — a revert to the P2.7 tint fails both halves. Verified on the
# real P2.7 dex before pushing: old bytes (c8 c8 c8 ff) exactly once
# (classes4.dex), new bytes (ee ee ee ff) nowhere. NOTE: plain `grep`
# (no -q) — with pipefail, `grep -q` exits early on a match and the
# pipeline spuriously fails (the P0 lesson); -a forces text mode on
# the binary dex.
FOUND_NEW_TINT=""
for dex in "$WORK"/classes*.dex; do
  if grep -a $'\xee\xee\xee\xff' "$dex" > /dev/null; then FOUND_NEW_TINT="$dex"; break; fi
done
[ -n "$FOUND_NEW_TINT" ] || fail "no classes*.dex contains the P2.8 tint bytes (ee ee ee ff) — the lightened tint is not in the APK"
echo "ok: $(basename "$FOUND_NEW_TINT") contains the P2.8 tint bytes (0xFFEEEEEE)"
FOUND_OLD_TINT=""
for dex in "$WORK"/classes*.dex; do
  if grep -a $'\xc8\xc8\xc8\xff' "$dex" > /dev/null; then FOUND_OLD_TINT="$dex"; break; fi
done
[ -z "$FOUND_OLD_TINT" ] || fail "classes*.dex still contains the P2.7 tint bytes (c8 c8 c8 ff) in $(basename "$FOUND_OLD_TINT") — the tint was not lightened"
echo "ok: P2.7 tint bytes (0xFFC8C8C8) absent from the dex"

# (b) Source check: the LightFillTint declaration itself must carry
# the new value (mirrors gate 16(b)'s source check on Rail.kt). The
# old value still appears in Frost.kt's P2.8 comment as history, so
# only the declaration line is asserted, never the bare hex value.
grep 'val LightFillTint = Color(0xFFEEEEEE)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Frost.kt" > /dev/null \
  || fail "Frost.kt does not declare LightFillTint = Color(0xFFEEEEEE)"
echo "ok: Frost.kt declares LightFillTint = Color(0xFFEEEEEE)"

echo "== 18. P3 assignments + launcher icon (D11/D1/D13/D39) =="
# (a) Assignment store: the Rust store's UniFFI surface (set/get/all)
# must be referenced in the dex — otherwise the picker writes to
# nothing and no assignment can ever stick. Discrimination: fails on
# the P2.8 APK (none of these functions exist there), passes on P3.
# NOTE: plain `grep` (no -q) — with pipefail, `grep -q` exits early
# on a match, `strings` then dies on SIGPIPE, and the pipeline
# spuriously fails (the P0 lesson).
for fn in ottoAssignmentSet ottoAssignmentGet ottoAssignmentAll; do
  FOUND_ASSIGN=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$fn" > /dev/null; then FOUND_ASSIGN="$dex"; break; fi
  done
  [ -n "$FOUND_ASSIGN" ] || fail "no classes*.dex references $fn — the P3 assignment store is not wired"
  echo "ok: $(basename "$FOUND_ASSIGN") references $fn"
done

# (b) Launcher icon: the adaptive icon + its three layers must exist
# in the resource table, the manifest must wire android:icon and
# android:roundIcon, and the adaptive-icon XML itself must carry
# foreground + background + monochrome. Discrimination: fails on the
# P2.8 APK (no ic_launcher resources at all, no icon attribute in
# the manifest), passes on P3.
"$AAPT2" dump resources "$APK" >"$WORK/resources.txt" 2>/dev/null \
  || fail "aapt2 could not dump resources from the APK"
for res in ic_launcher_foreground ic_launcher_background ic_launcher_monochrome; do
  grep "$res" "$WORK/resources.txt" > /dev/null \
    || fail "resource $res missing from the APK — the split-circle icon layers are not shipped"
  echo "ok: resource $res present in the APK"
done
grep 'mipmap/ic_launcher' "$WORK/resources.txt" > /dev/null \
  || fail "mipmap/ic_launcher missing from the APK — the adaptive icon itself is not shipped"
echo "ok: mipmap/ic_launcher present in the APK"
grep 'mipmap/ic_launcher_round' "$WORK/resources.txt" > /dev/null \
  || fail "mipmap/ic_launcher_round missing from the APK"
echo "ok: mipmap/ic_launcher_round present in the APK"
grep 'android:icon' "$WORK/manifest.xml" > /dev/null \
  || fail "android:icon missing from the APK manifest — the icon is not wired as the launcher icon"
echo "ok: android:icon present in the APK manifest"
grep 'android:roundIcon' "$WORK/manifest.xml" > /dev/null \
  || fail "android:roundIcon missing from the APK manifest"
echo "ok: android:roundIcon present in the APK manifest"
# The adaptive-icon XML itself: its stored path comes from the
# badging (the `application:` line's icon='...'), NOT from the zip
# listing. Release builds obfuscate resource file names — AGP
# shortens every res/ entry (proven: Notscape Mariner's release
# APK, built with R8 OFF like Otto, stores its icon as res/BW.xml
# and every other res file as a 2-3 char name; the logical names
# in the resource table are untouched) — so a zip-listing grep for
# 'ic_launcher.xml' finds nothing on a release APK while the icon
# itself is fine (P103 push 2 CI failed exactly here: the resource
# table still had mipmap/ic_launcher, only the zip path was gone).
# The badging gives the actual stored path in both variants.
ICON_XML_PATH="$(echo "$BADGING" | grep '^application:' | sed -n "s/.* icon='\([^']*\)'.*/\1/p")"
[ -n "$ICON_XML_PATH" ] || fail "badging has no application icon — the launcher icon is not wired"
"$AAPT2" dump xmltree "$APK" --file "$ICON_XML_PATH" > "$WORK/icon.xml" 2>/dev/null \
  || fail "aapt2 could not dump $ICON_XML_PATH from the APK"
for layer in foreground background monochrome; do
  grep "$layer" "$WORK/icon.xml" > /dev/null \
    || fail "adaptive icon $ICON_XML_PATH has no $layer layer"
  echo "ok: adaptive icon carries a $layer layer"
done
# Source check: the foreground vector draws the split circle — two
# half-disc arcs (radius 26, flat sides at x=50 and x=58, 8dp gap,
# 6.5dp rounded flat-side corners — P3.3, D18's 8px dock corners
# scaled 26/32). The main arcs now run between the corner tangent
# points, not the square corners.
# (Mirrors gate 16(b)/17(b): the declaration, not the bare value.)
grep 'A 26,26 0 0 1 41.33,29.49' "$ROOT/app/src/main/res/drawable/ic_launcher_foreground.xml" > /dev/null \
  || fail "ic_launcher_foreground.xml does not draw the left half-disc (main arc to the top corner)"
grep 'A 26,26 0 0 1 66.67,78.51' "$ROOT/app/src/main/res/drawable/ic_launcher_foreground.xml" > /dev/null \
  || fail "ic_launcher_foreground.xml does not draw the right half-disc (main arc to the bottom corner)"
echo "ok: foreground vector draws the split circle (two half-discs, 8dp gap, rounded corners)"

# (c) Version: the shipped APK must be the P4.5 build (same BADGING
# captured in gate 10 — re-grepped here so gate 18 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 19. P3.1 dock display modes + pill-icon fix (D6/D34/D35) =="
# (a) Display-mode implementation: the DockDisplayMode enum and the
# label helpers must be referenced in the dex — otherwise the modes
# are not built at all and P4.1's Settings switch would have nothing
# to drive. Discrimination: fails on the P3 APK (no such symbols),
# passes on P3.1.
# NOTE: plain `grep` (no -q) — with pipefail, `grep -q` exits early
# on a match, `strings` then dies on SIGPIPE, and the pipeline
# spuriously fails (the P0 lesson).
for sym in DockDisplayMode dockLabelForTarget semicircleLabel; do
  FOUND_MODE=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$sym" > /dev/null; then FOUND_MODE="$dex"; break; fi
  done
  [ -n "$FOUND_MODE" ] || fail "no classes*.dex references $sym — the P3.1 dock display mode is not in the APK"
  echo "ok: $(basename "$FOUND_MODE") references $sym"
done

# (b) Pill-icon fix: the softkey icon must be drawn with a CircleShape
# clip at a mock-scaled size (P3 device checklist, item 1 — the 14px
# icon read as a white chip pasted on top of the 18px pill). The exact
# size is asserted by gate 20(b) now that it moved in P3.2, so this
# gate asserts the clip, not the value. Discrimination: fails on the
# P3 source (scale.mock(14), no clip), passes on P3.1+.
# P6 (D155 reverted): the P5.30 cutout replaced this clip; the revert
# restores it — the P5.29 form below is the P6 form again.
grep -E 'Modifier\.size\(scale\.mock\([0-9]+\)\)\.clip\(CircleShape\)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt Softkey does not draw the pill icon with a CircleShape clip — the P3.1 pill-icon fix is not in the source"
echo "ok: Dock.kt draws the pill icon with a CircleShape clip"

# (c) Version: the shipped APK must be the P4.5 build (same BADGING
# captured in gate 10 — re-grepped here so gate 19 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 20. P3.2 rail picker + pill-icon size + icon refinement (D15/D36/D39) =="
# (a) Rail picker: the add-apps sheet and the D36 cap message must be
# in the dex — otherwise the ▼ opens nothing and the 15-app cap is not
# built. Discrimination: fails on the P3.1 APK (no such symbols),
# passes on P3.2.
# NOTE: plain `grep` (no -q) — with pipefail, `grep -q` exits early
# on a match, `strings` then dies on SIGPIPE, and the pipeline
# spuriously fails (the P0 lesson).
for sym in RailAddPickerSheet; do
  FOUND_PICKER=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$sym" > /dev/null; then FOUND_PICKER="$dex"; break; fi
  done
  [ -n "$FOUND_PICKER" ] || fail "no classes*.dex references $sym — the P3.2 rail picker is not in the APK"
  echo "ok: $(basename "$FOUND_PICKER") references $sym"
done
# The cap message is a string literal in the dex (not a symbol), so it
# is grepped as a string, same pattern as the tint bytes in gate 17.
FOUND_FULL=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep "Rail is full" > /dev/null; then FOUND_FULL="$dex"; break; fi
done
[ -n "$FOUND_FULL" ] || fail "no classes*.dex contains the \"Rail is full\" cap message — the D36 cap is not in the APK"
echo "ok: $(basename "$FOUND_FULL") contains the \"Rail is full\" cap message"

# (b) Pill-icon size: the softkey icon must be drawn at the new middle
# size with the circle clip, and the old 10px size must be gone from
# Dock.kt. Source check, mirroring gate 16(b)/17(b). Discrimination:
# fails on the P3.1 source (scale.mock(10)), passes on P3.2.
# P6 (D155 reverted): the P5.30 cutout form (size = scale.mock(12),
# no clip) is gone; the P5.29 clip form below is the P6 form again.
grep 'Modifier.size(scale.mock(12)).clip(CircleShape)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt Softkey does not draw the pill icon at scale.mock(12) with a CircleShape clip — the P3.2 pill-icon size is not in the source"
echo "ok: Dock.kt draws the pill icon at scale.mock(12) with a CircleShape clip"
if grep 'scale.mock(10)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null; then
  fail "Dock.kt still draws at scale.mock(10) — the P3.1 pill-icon size was not fully replaced"
fi
echo "ok: Dock.kt has no scale.mock(10) left"

# (c) Version: the shipped APK must be the P4.5 build (same BADGING
# captured in gate 10 — re-grepped here so gate 20 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

# (d) Launcher-icon refinement (P3.2, Robert's call; geometry and
# background moved again in P3.3): the foreground gap is 8dp (flat
# sides x=50/x=58) with the flat-side corners rounded 6.5dp (P3.3 —
# D18's 8px dock corners scaled 26/32), so the main arcs run between
# the corner tangent points; the old 12dp arcs must be gone from the
# foreground; the monochrome geometry matches the foreground; the
# foreground halves carry the soft grey edge (1.5dp stroke, black at
# 0.22 alpha — the dock's LightRing value); the background is the
# light frost grey #9BA0A3 (P3.3), not P3.2's dark slate #3C4043 and
# not P3.1's flat charcoal #1E1E20. Source checks, mirroring gate
# 16(b)/17(b). Discrimination: fails on the P3.1 source (12dp arcs,
# no stroke, #1E1E20 background) and on the P3.2 source (square
# corners, #3C4043 background), passes on P3.3.
grep 'A 26,26 0 0 1 41.33,29.49' "$ROOT/app/src/main/res/drawable/ic_launcher_foreground.xml" > /dev/null \
  || fail "ic_launcher_foreground.xml does not draw the left half-disc (main arc to the top corner)"
grep 'A 26,26 0 0 1 66.67,78.51' "$ROOT/app/src/main/res/drawable/ic_launcher_foreground.xml" > /dev/null \
  || fail "ic_launcher_foreground.xml does not draw the right half-disc (main arc to the bottom corner)"
echo "ok: foreground gap is 8dp with rounded corners (flat sides x=50/x=58)"
if grep 'A 26,26 0 0 0 48,80' "$ROOT/app/src/main/res/drawable/ic_launcher_foreground.xml" > /dev/null; then
  fail "ic_launcher_foreground.xml still draws the old 12dp gap (left flat side x=48)"
fi
if grep 'A 26,26 0 0 1 60,80' "$ROOT/app/src/main/res/drawable/ic_launcher_foreground.xml" > /dev/null; then
  fail "ic_launcher_foreground.xml still draws the old 12dp gap (right flat side x=60)"
fi
echo "ok: old 12dp gap gone from the foreground"
grep 'A 26,26 0 0 1 41.33,29.49' "$ROOT/app/src/main/res/drawable/ic_launcher_monochrome.xml" > /dev/null \
  || fail "ic_launcher_monochrome.xml does not match the foreground geometry (left half-disc)"
grep 'A 26,26 0 0 1 66.67,78.51' "$ROOT/app/src/main/res/drawable/ic_launcher_monochrome.xml" > /dev/null \
  || fail "ic_launcher_monochrome.xml does not match the foreground geometry (right half-disc)"
echo "ok: monochrome geometry matches the foreground (8dp gap, rounded corners)"
grep 'android:strokeWidth="1.5"' "$ROOT/app/src/main/res/drawable/ic_launcher_foreground.xml" > /dev/null \
  || fail "ic_launcher_foreground.xml has no 1.5dp edge stroke — the soft grey edge is not in the source"
grep 'android:strokeAlpha="0.22"' "$ROOT/app/src/main/res/drawable/ic_launcher_foreground.xml" > /dev/null \
  || fail "ic_launcher_foreground.xml has no 0.22 stroke alpha — the soft grey edge is not in the source"
echo "ok: foreground halves carry the soft grey edge (1.5dp stroke, 0.22 alpha)"
grep 'android:fillColor="#9BA0A3"' "$ROOT/app/src/main/res/drawable/ic_launcher_background.xml" > /dev/null \
  || fail "ic_launcher_background.xml does not fill with the light frost grey #9BA0A3"
if grep 'android:fillColor="#3C4043"' "$ROOT/app/src/main/res/drawable/ic_launcher_background.xml" > /dev/null; then
  fail "ic_launcher_background.xml still fills with the dark slate #3C4043"
fi
echo "ok: background is the light frost grey, dark slate gone"

echo "== 21. P3.3 tappable clock/date/phone + icon refinement (D20/D39) =="
# (a) Tappable defaults: the picker sheet, the resolution flow and
# the three kinds must be referenced in the dex — otherwise the taps
# do nothing. Discrimination: fails on the P3.2 APK (no such symbols),
# passes on P3.3.
# NOTE: plain `grep` (no -q) — with pipefail, `grep -q` exits early
# on a match, `strings` then dies on SIGPIPE, and the pipeline
# spuriously fails (the P0 lesson).
for sym in DefaultAppPickerSheet resolveDefaultOpen DefaultAppKind; do
  FOUND_DEFAULT=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$sym" > /dev/null; then FOUND_DEFAULT="$dex"; break; fi
  done
  [ -n "$FOUND_DEFAULT" ] || fail "no classes*.dex references $sym — the P3.3 tappable defaults are not in the APK"
  echo "ok: $(basename "$FOUND_DEFAULT") references $sym"
done
# The default slots are string literals in the dex (not symbols), so
# they are grepped as strings, same pattern as the cap message in
# gate 20(a).
for slot in defaultClock defaultCalendar defaultPhone; do
  FOUND_SLOT=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$slot" > /dev/null; then FOUND_SLOT="$dex"; break; fi
  done
  [ -n "$FOUND_SLOT" ] || fail "no classes*.dex contains the \"$slot\" slot literal — the P3.3 default for that item is not stored"
  echo "ok: $(basename "$FOUND_SLOT") contains the \"$slot\" slot literal"
done

# (b) Icon refinement: the halves carry the 6.5dp rounded flat-side
# corners and the old square-corner arcs are gone, foreground and
# monochrome alike; the monochrome geometry matches the foreground;
# the background is the light frost grey #9BA0A3, not the P3.2 dark
# slate #3C4043; the mark stays centred (flat sides x=50/x=58, the
# corner arcs' endpoints symmetric about y=54). Source checks,
# mirroring gate 16(b)/17(b). Discrimination: fails on the P3.2
# source (square corners, #3C4043 background), passes on P3.3.
grep 'A 6.5,6.5 0 0 1 41.33,78.51' "$ROOT/app/src/main/res/drawable/ic_launcher_foreground.xml" > /dev/null \
  || fail "ic_launcher_foreground.xml has no rounded left flat-side corner (6.5dp arc)"
grep 'A 6.5,6.5 0 0 1 66.67,29.49' "$ROOT/app/src/main/res/drawable/ic_launcher_foreground.xml" > /dev/null \
  || fail "ic_launcher_foreground.xml has no rounded right flat-side corner (6.5dp arc)"
echo "ok: foreground halves carry the 6.5dp rounded flat-side corners"
if grep 'A 26,26 0 0 0 50,80' "$ROOT/app/src/main/res/drawable/ic_launcher_foreground.xml" > /dev/null; then
  fail "ic_launcher_foreground.xml still draws the old square-corner left half-disc"
fi
if grep 'A 26,26 0 0 1 58,80' "$ROOT/app/src/main/res/drawable/ic_launcher_foreground.xml" > /dev/null; then
  fail "ic_launcher_foreground.xml still draws the old square-corner right half-disc"
fi
echo "ok: old square-corner arcs gone from the foreground"
grep 'A 6.5,6.5 0 0 1 41.33,78.51' "$ROOT/app/src/main/res/drawable/ic_launcher_monochrome.xml" > /dev/null \
  || fail "ic_launcher_monochrome.xml does not match the foreground geometry (left corner)"
grep 'A 6.5,6.5 0 0 1 66.67,29.49' "$ROOT/app/src/main/res/drawable/ic_launcher_monochrome.xml" > /dev/null \
  || fail "ic_launcher_monochrome.xml does not match the foreground geometry (right corner)"
echo "ok: monochrome geometry matches the foreground (rounded corners)"
if grep 'A 26,26 0 0 0 50,80' "$ROOT/app/src/main/res/drawable/ic_launcher_monochrome.xml" > /dev/null; then
  fail "ic_launcher_monochrome.xml still draws the old square-corner left half-disc"
fi
if grep 'A 26,26 0 0 1 58,80' "$ROOT/app/src/main/res/drawable/ic_launcher_monochrome.xml" > /dev/null; then
  fail "ic_launcher_monochrome.xml still draws the old square-corner right half-disc"
fi
echo "ok: old square-corner arcs gone from the monochrome"
grep 'M 50,35.62' "$ROOT/app/src/main/res/drawable/ic_launcher_foreground.xml" > /dev/null \
  || fail "ic_launcher_foreground.xml is not centred (left flat side does not start at y=35.62)"
grep 'M 58,72.38' "$ROOT/app/src/main/res/drawable/ic_launcher_foreground.xml" > /dev/null \
  || fail "ic_launcher_foreground.xml is not centred (right flat side does not start at y=72.38)"
echo "ok: mark stays centred (flat sides x=50/x=58, corners symmetric about y=54)"
grep 'android:fillColor="#9BA0A3"' "$ROOT/app/src/main/res/drawable/ic_launcher_background.xml" > /dev/null \
  || fail "ic_launcher_background.xml does not fill with the light frost grey #9BA0A3"
if grep 'android:fillColor="#3C4043"' "$ROOT/app/src/main/res/drawable/ic_launcher_background.xml" > /dev/null; then
  fail "ic_launcher_background.xml still fills with the dark slate #3C4043"
fi
echo "ok: background is the light frost grey, dark slate gone"

# (c) Version: the shipped APK must be the P4.5 build (same BADGING
# captured in gate 10 — re-grepped here so gate 21 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 22. P3.4 first-run onboarding (D33) =="
# (a) Onboarding implementation: the screen, the first-run flag and
# the settings deep link must be referenced in the dex — otherwise
# the first run shows home straight away and the grant can never be
# asked for in-app. Discrimination: fails on the P3.3 APK (no such
# symbols), passes on P3.4.
# NOTE: plain `grep` (no -q) — with pipefail, `grep -q` exits early
# on a match, `strings` then dies on SIGPIPE, and the pipeline
# spuriously fails (the P0 lesson).
for sym in OnboardingScreen openAllFilesAccessSettings isOnboardingShown; do
  FOUND_ONBOARDING=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$sym" > /dev/null; then FOUND_ONBOARDING="$dex"; break; fi
  done
  [ -n "$FOUND_ONBOARDING" ] || fail "no classes*.dex references $sym — the P3.4 onboarding is not in the APK"
  echo "ok: $(basename "$FOUND_ONBOARDING") references $sym"
done
# (b) The All-files-access settings intent: the action string must be
# in the dex (the Settings constant is inlined at compile time), and
# the first-run flag key must be there too — otherwise the deep link
# or the once-only persistence is not built. Discrimination: fails on
# the P3.3 APK (neither literal present), passes on P3.4.
for lit in android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION onboarding_shown; do
  FOUND_LIT=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$lit" > /dev/null; then FOUND_LIT="$dex"; break; fi
  done
  [ -n "$FOUND_LIT" ] || fail "no classes*.dex contains the \"$lit\" literal — the P3.4 onboarding deep link / first-run flag is not in the APK"
  echo "ok: $(basename "$FOUND_LIT") contains the \"$lit\" literal"
done
# (c) Source wiring: MainActivity must actually show the onboarding
# screen on first run — the composable existing in the dex is not
# proof it is ever displayed. Discrimination: fails on the P3.3
# source (no such reference), passes on P3.4.
grep 'OnboardingScreen' "$ROOT/app/src/main/kotlin/com/otto/launcher/MainActivity.kt" > /dev/null \
  || fail "MainActivity.kt never shows OnboardingScreen — the P3.4 onboarding is not wired in"
echo "ok: MainActivity.kt shows OnboardingScreen on first run"

# (d) Version: the shipped APK must be the P4.5 build (same BADGING
# captured in gate 10 — re-grepped here so gate 22 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 23. P4 icon-pack engine (D28/D31) =="
# (a) Resolver + appfilter parsing: the shared resolver, its D31 entry
# points, the appfilter parser and the per-app override store must be
# referenced in the dex — otherwise the engine is not built and no pack
# can ever apply. Discrimination: fails on the P3.4 APK (no such
# symbols), passes on P4.
# NOTE: plain `grep` (no -q) — with pipefail, `grep -q` exits early
# on a match, `strings` then dies on SIGPIPE, and the pipeline
# spuriously fails (the P0 lesson).
for sym in IconPackResolver resolveIcon resolveIconBitmap parseAppFilter IconOverrideStore ottoIconOverrideAll; do
  FOUND_PACK=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$sym" > /dev/null; then FOUND_PACK="$dex"; break; fi
  done
  [ -n "$FOUND_PACK" ] || fail "no classes*.dex references $sym — the P4 icon-pack engine is not in the APK"
  echo "ok: $(basename "$FOUND_PACK") references $sym"
done
# (b) Pack discovery literals: the ADW themes action, the appfilter
# resource name and the default-pack and canvas-pack slots (D162) must be in the dex — otherwise
# the resolver never queries a pack or never reads a selection.
# Discrimination: fails on the P3.4 APK (none of these literals), passes
# on P4.
for lit in org.adw.launcher.THEMES appfilter iconPackDefault iconPackCanvas; do
  FOUND_LIT=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$lit" > /dev/null; then FOUND_LIT="$dex"; break; fi
  done
  [ -n "$FOUND_LIT" ] || fail "no classes*.dex contains the \"$lit\" literal — the P4 pack discovery / selection is not in the APK"
  echo "ok: $(basename "$FOUND_LIT") contains the \"$lit\" literal"
done
# (c) The manifest <queries> entry for icon-pack discovery: without it
# Android 11+ package visibility hides every pack and discoverPacks
# returns nothing (the Rosie S4.1 lesson, same as gate 9's drawer
# entry). Discrimination: fails on the P3.4 APK manifest (no such
# entry), passes on P4.
grep 'org.adw.launcher.THEMES' "$WORK/manifest.xml" > /dev/null \
  || fail "org.adw.launcher.THEMES missing from the APK manifest <queries> — icon-pack discovery would find no packs"
echo "ok: org.adw.launcher.THEMES present in the APK manifest <queries>"
# (d) Source wiring: the four surfaces must be defined and HomeScreen
# must actually pass the resolver into the drawer load and the rail
# defaults — the engine existing in the dex is not proof it is ever
# used. Discrimination: fails on the P3.4 source (no such lines),
# passes on P4. P5: the canvas surface (CANVAS, reading the drawer
# pack slot per D31) joins the enum — the gate moves to the new form.
grep 'enum class IconSurface { DOCK, DRAWER, RAIL, CANVAS }' "$ROOT/app/src/main/kotlin/com/otto/launcher/IconPack.kt" > /dev/null \
  || fail "IconPack.kt does not define the four surfaces (DOCK, DRAWER, RAIL, CANVAS) — the D31 precedence has no surfaces"
echo "ok: IconPack.kt defines the four surfaces (DOCK, DRAWER, RAIL, CANVAS)"
# P5.22 (D145): the drawer load also passes the label store, so a
# renamed app shows its custom label.
grep 'resolveDrawerApps(context, iconResolver, labelStore)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never passes the resolver + label store into the drawer load — the drawer does not use the engine / renames show nowhere"
echo "ok: HomeScreen.kt passes the resolver + label store into the drawer load"
grep 'resolveRailApps(context, iconResolver)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never passes the resolver into the rail defaults — the rail does not use the engine"
echo "ok: HomeScreen.kt passes the resolver into the rail defaults"

# (e) Version: the shipped APK must be the P4.5 build (same BADGING
# captured in gate 10 — re-grepped here so gate 23 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 24. P4.1 Settings + themes + haptics (D4/D8/D10/D16/D17/D19/D20/D21/D22/D37/D38) =="
# (a) Settings screen + settings store: the page, the typed store
# wrapper and the Rust store's UniFFI surface must be referenced in
# the dex — otherwise the Settings page is not built and no choice
# can ever stick. Discrimination: fails on the P4 APK (no such
# symbols), passes on P4.1.
# NOTE: plain `grep` (no -q) — with pipefail, `grep -q` exits early
# on a match, `strings` then dies on SIGPIPE, and the pipeline
# spuriously fails (the P0 lesson).
for sym in SettingsScreen SettingsStore ottoSettingsSet ottoSettingsGet ottoSettingsAll; do
  FOUND_SETTINGS=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$sym" > /dev/null; then FOUND_SETTINGS="$dex"; break; fi
  done
  [ -n "$FOUND_SETTINGS" ] || fail "no classes*.dex references $sym — the P4.1 Settings page / store is not in the APK"
  echo "ok: $(basename "$FOUND_SETTINGS") references $sym"
done
# (b) Haptics: the one object, the map and the double tick must be
# referenced in the dex — otherwise the dock has no feel at all.
# Discrimination: fails on the P4 APK (no such symbols), passes on P4.1.
for sym in com/otto/launcher/Haptics HapticEffect playLongPress; do
  FOUND_HAPTICS=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$sym" > /dev/null; then FOUND_HAPTICS="$dex"; break; fi
  done
  [ -n "$FOUND_HAPTICS" ] || fail "no classes*.dex references $sym — the P4.1 haptics are not in the APK"
  echo "ok: $(basename "$FOUND_HAPTICS") references $sym"
done
# (c) Settings-store literals: the SharedPreferences name and a
# settings key must be in the dex — otherwise the store is not wired.
# Discrimination: fails on the P4 APK (neither literal), passes on P4.1.
for lit in otto_settings railAutoHide; do
  FOUND_LIT=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$lit" > /dev/null; then FOUND_LIT="$dex"; break; fi
  done
  [ -n "$FOUND_LIT" ] || fail "no classes*.dex contains the \"$lit\" literal — the P4.1 settings store is not wired"
  echo "ok: $(basename "$FOUND_LIT") contains the \"$lit\" literal"
done
# (d) Source wiring: the Settings choices must actually drive the home
# screen — the screen existing in the dex is not proof it is ever
# used. Discrimination: fails on the P4 source (no such lines), passes
# on P4.1.
grep 'settings.clockVisible' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never reads settings.clockVisible — the clock remove toggle (D22) is not wired in"
echo "ok: HomeScreen.kt reads settings.clockVisible (clock remove toggle)"
grep 'settings.railAutoHide' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never reads settings.railAutoHide — the rail autohide toggle (D16) is not wired in"
echo "ok: HomeScreen.kt reads settings.railAutoHide (rail autohide toggle)"
grep 'settings.dockDisplay' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never reads settings.dockDisplay — the dock display mode (D6) is not wired in"
echo "ok: HomeScreen.kt reads settings.dockDisplay (dock display mode)"
grep 'applySystemBars' "$ROOT/app/src/main/kotlin/com/otto/launcher/MainActivity.kt" > /dev/null \
  || fail "MainActivity.kt never applies the system bars — the system-bars toggles (D10) are not wired in"
echo "ok: MainActivity.kt applies the system bars (D10 toggles)"
grep 'effectiveDark' "$ROOT/app/src/main/kotlin/com/otto/launcher/MainActivity.kt" > /dev/null \
  || fail "MainActivity.kt never uses effectiveDark — the status-bar fallback does not follow the forced theme (D4)"
echo "ok: MainActivity.kt follows the effective theme (D4)"
grep 'ColorFilter.tint' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never tints the wallpaper — the dimming toggle (D21) is not wired in"
echo "ok: HomeScreen.kt tints the wallpaper (dimming toggle)"
grep 'Settings.ACTION_SETTINGS' "$ROOT/app/src/main/kotlin/com/otto/launcher/AppResolve.kt" > /dev/null \
  || fail "AppResolve.kt never resolves the system Settings app — the rail Settings tile (D3) has no system Settings target"
echo "ok: the rail Settings tile resolves the system Settings app (D3)"
if grep -q 'onOpenSettings' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt"; then
  fail "Rail.kt still has onOpenSettings — the rail Settings tile (D3) still opens Otto Settings instead of the system Settings app"
fi
echo "ok: Rail.kt has no onOpenSettings — the tile no longer opens Otto Settings (D3)"
grep 'HomeMenuPopup' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never shows HomeMenuPopup — the long-press home menu (D22/F27) is not wired in"
echo "ok: HomeScreen.kt shows the long-press home menu (D22/F27)"

# (e) Version: the shipped APK must be the P4.5 build (same BADGING
# captured in gate 10 — re-grepped here so gate 24 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 25. P4.2 Icons in Settings + drawer long-press menu (D29/D31/D30/D40/D41/D43) =="
# Gate 25: P4.2 Icons in Settings + drawer long-press menu
# (D29/D31/D30/D40/D41/D43).
# (a) The P4.2 UI in the dex: the menu sheet, the change-icon sheet,
# the pack picker, the hidden-apps store and its Rust UniFFI surface
# must be referenced — otherwise the P4.2 UI is not built.
# Discrimination: fails on the P4.1 APK (no such symbols), passes on P4.2.
for sym in DrawerAppMenu ChangeIconSheet IconPackPickerSheet HiddenAppsStore ottoHiddenAppsHide ottoHiddenAppsUnhide ottoHiddenAppsAll; do
  FOUND_P42=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$sym" > /dev/null; then FOUND_P42="$dex"; break; fi
  done
  [ -n "$FOUND_P42" ] || fail "no classes*.dex references $sym — the P4.2 menu / icon-change / hidden-apps UI is not in the APK"
  echo "ok: $(basename "$FOUND_P42") references $sym"
done
# (b) The P4.2 literals: the hidden-apps store name, the per-surface
# default label, the Hide menu entry and the uninstall intent action
# must be in the dex — otherwise the store is not wired, the surface
# pickers have no default, the menu has no Hide entry and Uninstall
# never fires. (android.settings.APPLICATION_DETAILS_SETTINGS is NOT
# used: P4.1's Onboarding already inlines it as the below-API-30
# fallback, so it cannot discriminate.)
# Discrimination: fails on the P4.1 APK (none of these literals), passes on P4.2.
for lit in otto_hidden_apps "Use default pack" "Hide app" "android.intent.action.DELETE"; do
  FOUND_LIT=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$lit" > /dev/null; then FOUND_LIT="$dex"; break; fi
  done
  [ -n "$FOUND_LIT" ] || fail "no classes*.dex contains the \"$lit\" literal — the P4.2 hidden-apps / pack / menu wiring is not in the APK"
  echo "ok: $(basename "$FOUND_LIT") contains the \"$lit\" literal"
done
# (c) Source wiring: the sheets must actually be shown and the pack
# writes must refresh every surface — the symbols existing in the dex
# is not proof they are ever used. Discrimination: fails on the P4.1
# source (no such lines), passes on P4.2.
grep 'DrawerAppMenu' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never shows DrawerAppMenu — the drawer long-press menu (D40/D41/D30/D43) is not wired in"
echo "ok: HomeScreen.kt shows the drawer long-press menu (D40/D41/D30/D43)"
grep 'ChangeIconSheet' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never shows ChangeIconSheet — the per-app icon change (D30) is not wired in"
echo "ok: HomeScreen.kt shows the per-app icon change sheet (D30)"
grep 'refreshPacks()' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never calls refreshPacks() — a pack change does not refresh the pack caches"
echo "ok: HomeScreen.kt refreshes the pack caches after a pack write"
grep 'packVersion' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no packVersion — a pack change does not re-resolve the drawer, rail or dock icons"
echo "ok: HomeScreen.kt bumps packVersion after a pack write (drawer/rail/dock re-resolve)"
grep 'onLongPressApp' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no onLongPressApp — the drawer grid never opens the long-press menu"
echo "ok: Drawer.kt long-presses into the menu"
grep 'Hidden apps' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no Hidden apps list — hidden apps (D43) cannot be unhidden"
echo "ok: SettingsScreen.kt has the Hidden apps list (D43)"
grep 'IconPackPickerSheet' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt never shows IconPackPickerSheet — the per-surface pack pickers (D31) are not wired in"
echo "ok: SettingsScreen.kt shows the pack picker (D29/D31)"
grep 'otto_hidden_apps_hide' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs has no otto_hidden_apps_hide — the hidden-apps Rust store (D43) is not built"
echo "ok: lib.rs holds the hidden-apps Rust store (D43)"
# (d) Version: the shipped APK must be the P4.5 build (same BADGING
# captured in gate 10 — re-grepped here so gate 25 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 26. P4.3 drawer folders + grid sizes + checklist fixes (D47/D52/D3/D37/D38/D41) =="
# Gate 26: P4.3 Drawer folders (D47), drawer grid sizes (D52:
# 4x4, 4x6, 5x5, 5x6, default 4x4) and the four batch-checklist
# fixes — rail Settings tile to the system Settings app (D3),
# Calendar picker filtered to calendar apps (D20), haptics audit +
# refinement with the ToneGenerator audio click (D37/D38), and
# Uninstall with confirmation + the system popup (D41). P4.4
# (D77/D78) supersedes two of its checks: the ToneGenerator
# assertion in (c) (the beep is gone by design — the sound
# assertions move to gate 27) and the confirmation assertion in
# (e) (Otto's own dialog is gone — the check now asserts absence).
# (a) The P4.3 UI + Rust UniFFI surface in the dex: the folder
# store wrapper, the folder UI, the grid-size enum and the folder
# UniFFI functions must be referenced — otherwise the P4.3 work is
# not built. Discrimination: fails on the P4.2 APK (none of these
# symbols), passes on P4.3.
for sym in DrawerFoldersStore FolderTile FolderMenu FolderNameDialog DrawerGridSize ottoFoldersAll ottoFolderCreate ottoFolderRename ottoFolderDelete ottoFolderAddApp ottoFolderRemoveApp; do
  FOUND_P43=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$sym" > /dev/null; then FOUND_P43="$dex"; break; fi
  done
  [ -n "$FOUND_P43" ] || fail "no classes*.dex references $sym — the P4.3 folder / grid-size UI or Rust store is not in the APK"
  echo "ok: $(basename "$FOUND_P43") references $sym"
done
# (b) The P4.3 literals: the folder store name, the grid-size
# setting key and the four grid sizes (exact match — "4x6" also
# occurs inside an R8 lambda name in the P4.2 dex, so a substring
# match would not discriminate) must be in the dex. The four sizes
# are the Settings choice keys; the 4x4 default is one of them.
# Discrimination: fails on the P4.2 APK (no such literals), passes on P4.3.
for lit in otto_folders drawerGridSize; do
  FOUND_LIT=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$lit" > /dev/null; then FOUND_LIT="$dex"; break; fi
  done
  [ -n "$FOUND_LIT" ] || fail "no classes*.dex contains the \"$lit\" literal — the P4.3 folder store / grid-size setting is not wired in the APK"
  echo "ok: $(basename "$FOUND_LIT") contains the \"$lit\" literal"
done
for lit in "4x4" "4x6" "5x5" "5x6"; do
  FOUND_LIT=""
  for dex in "$WORK"/classes*.dex; do
    # strings -n 3, NOT plain strings: GNU strings defaults to a
    # minimum length of 4, so the 3-character grid sizes never appear
    # in its output at all and this gate can never pass as written
    # (Otto Feed CI run 46882160449 failed here on a tree whose
    # source does carry "4x4" — SettingsStore.kt DrawerGridSize).
    if strings -n 3 "$dex" | grep -x "$lit" > /dev/null; then FOUND_LIT="$dex"; break; fi
  done
  [ -n "$FOUND_LIT" ] || fail "no classes*.dex contains the exact \"$lit\" literal — the P4.3 grid-size choices are not in the APK"
  echo "ok: $(basename "$FOUND_LIT") contains the exact \"$lit\" literal"
done
# (c) SUPERSEDED in P4.4 (D77): the P4.3 haptics marker was the
# ToneGenerator click in the dex — but the P4.3 device checklist
# found the ToneGenerator tone IS a beep, and D77 replaces it with
# synthesized lifelike clicks (ClickSounds), so ToneGenerator is
# gone by design and the old assertion would fail the build it is
# meant to guard. The sound assertions move to gate 27(c). What
# survives here: the old playSoundEffect call must STILL be gone —
# the framework gates playSoundEffect on the system Touch-sounds
# setting, which is why the click never played (P4.3 audit).
# Discrimination: fails on any APK that still calls
# playSoundEffect; passes on P4.3 and P4.4. The dex check is a
# plain substring — dex has no comments, so the only
# playSoundEffect reference is the real call.
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep "playSoundEffect" > /dev/null; then
    fail "$(basename "$dex") still references playSoundEffect — the P4.3 audio-click fix did not remove the Touch-sounds-gated call"
  fi
done
echo "ok: no classes*.dex references playSoundEffect"
# (d) The P4.3 manifest permission: REQUEST_DELETE_PACKAGES must be
# declared — without it the system's uninstaller opens and finishes
# silently (AOSP UninstallerActivity gate), so Uninstall does
# nothing. Checked on the manifest via aapt2 xmltree, in the same
# --file form gate 1 uses (the permission is not a dex literal).
"$AAPT2" dump xmltree "$APK" --file AndroidManifest.xml > "$WORK/manifest26.xml" 2>/dev/null \
  || fail "aapt2 could not dump the manifest for the REQUEST_DELETE_PACKAGES check"
grep "REQUEST_DELETE_PACKAGES" "$WORK/manifest26.xml" > /dev/null \
  || fail "AndroidManifest.xml does not declare REQUEST_DELETE_PACKAGES — the P4.3 Uninstall fix is not in the APK"
echo "ok: AndroidManifest.xml declares REQUEST_DELETE_PACKAGES"
# (e) Source wiring: the folders must be shown and moved, the grid
# size must reach the drawer, the rail tile must NOT open Otto
# Settings any more, the Calendar candidates must come from the
# category intent only, and — P4.4 (D78) — Otto's own Uninstall
# confirmation must be GONE. Discrimination: fails on the P4.2
# source (no such lines, or the old wiring still present), passes
# on P4.3; the D78 absence check fails on the P4.3 source.
grep 'DrawerFoldersStore' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never holds DrawerFoldersStore — the drawer folders (D47) are not wired in"
echo "ok: HomeScreen.kt holds the drawer-folders store (D47)"
grep 'onMoveToFolder' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never passes onMoveToFolder — apps cannot be moved into a folder (D47)"
echo "ok: HomeScreen.kt moves apps into folders (D47)"
grep 'gridSize' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no gridSize — the drawer grid size (D52) never reaches the grid"
echo "ok: Drawer.kt takes the grid size (D52)"
grep 'Drawer grid size' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no Drawer grid size row — the grid size (D52) is not settable"
echo "ok: SettingsScreen.kt has the Drawer grid size row (D52)"
grep 'drawerGridSize' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs has no drawerGridSize — the grid-size setting (D52) is not in the Rust settings store"
echo "ok: lib.rs holds the drawerGridSize setting (D52)"
grep 'otto_folder_create' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs has no otto_folder_create — the folder Rust store (D47) is not built"
echo "ok: lib.rs holds the folder Rust store (D47)"
if grep -q 'opensOttoSettings' "$ROOT/app/src/main/kotlin/com/otto/launcher/AppResolve.kt" "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt"; then
  fail "opensOttoSettings still present — the rail Settings tile (D3) still opens Otto Settings instead of the system Settings app"
fi
echo "ok: opensOttoSettings is gone — the rail Settings tile opens the system Settings app (D3)"
if grep -q 'audio\.playSoundEffect' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt"; then
  fail "Haptics.kt still calls audio.playSoundEffect — the audio click (D38) is still gated by the system Touch-sounds setting"
fi
echo "ok: Haptics.kt no longer calls playSoundEffect (D38)"
grep 'candidateIntents' "$ROOT/app/src/main/kotlin/com/otto/launcher/DefaultApps.kt" > /dev/null \
  || fail "DefaultApps.kt has no candidateIntents — the Calendar picker (D20) is still fed by the broad VIEW intent"
echo "ok: DefaultApps.kt filters Calendar candidates to the category intent (D20)"
# P4.4 (D78): Otto's own uninstall confirmation is GONE — the
# system's confirmation alone stands. The check flips to assert
# ABSENCE: a confirmUninstall in the menu means the P4.4 fix did
# not land.
if grep -q 'confirmUninstall' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt"; then
  fail "DrawerAppMenu.kt still has confirmUninstall — Otto's own uninstall confirmation (D78) was not removed"
fi
echo "ok: DrawerAppMenu.kt has no Otto uninstall confirmation (D78)"
# (f) Version: the shipped APK must be the P4.5 build (same BADGING
# captured in gate 10 — re-grepped here so gate 26 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 27. P4.4 checklist fixes (D74/D75/D76/D71/D77/D78) =="
# Gate 27: P4.4 — the six P4.3 device-checklist findings: folder
# preview icons (D74), folder tiles in the matte frosted-glass kit
# (D75), pin folders to top (D76), the drawer custom order via Move
# (D71 REVISED), lifelike click sounds per feel (D77), and Otto's
# own uninstall confirmation removed (D78).
# (a) The P4.4 UI + Rust UniFFI surface in the dex: the drawer-order
# store wrapper, the click-sound engine must be referenced —
# otherwise the P4.4 work is not built. Discrimination: fails on
# the P4.3 APK (none of these symbols), passes on P4.4.
# P4.5 SUPERSEDES three P4.4 symbols, now checked by gate 28
# instead: DrawerReorderSheet + DrawerReorderItem (the sheet is
# deleted — reorder is in-drawer now, D71 REVISED AGAIN) and
# pinFoldersToTop (the global toggle is gone — pinning is per-item
# from the popup, D76 REVISED).
for sym in DrawerOrderStore ottoDrawerOrderAll ottoDrawerOrderSet ClickSounds ClickSound; do
  FOUND_P44=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$sym" > /dev/null; then FOUND_P44="$dex"; break; fi
  done
  [ -n "$FOUND_P44" ] || fail "no classes*.dex references $sym — the P4.4 drawer-order / click-sound UI or Rust store is not in the APK"
  echo "ok: $(basename "$FOUND_P44") references $sym"
done
# (b) The P4.4 literal: the drawer-order store name must be in the
# dex. Plain substring grep, NOT grep -x: a dex string's neighbours
# merge into its `strings` line whenever the next string's length
# byte is a printable character, so an exact-line match is luck of
# the layout — the -x form FAILED on the real P4.4 build (run
# 46898259441: "Move apps" sits mid-line in the P4.4 dex, while
# every other gate-27 check passed). P4.5 SUPERSEDES the "Move
# apps" literal check (the sheet is deleted — its title is gone,
# gate 28 asserts its absence). Discrimination: fails on the
# P4.3 APK (no such literal), passes on P4.4.
for lit in otto_drawer_order; do
  FOUND_LIT=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$lit" > /dev/null; then FOUND_LIT="$dex"; break; fi
  done
  [ -n "$FOUND_LIT" ] || fail "no classes*.dex contains the \"$lit\" literal — the P4.4 drawer-order store is not wired in the APK"
  echo "ok: $(basename "$FOUND_LIT") contains the \"$lit\" literal"
done
# (c) The P4.4 sound path (D77): the lifelike-click engine must be
# in the dex (ClickSounds + the long-press doublet's two sounds),
# and the ToneGenerator beep path must be GONE from every dex —
# the P4.3 device checklist found the tone IS a beep, so its
# presence means the D77 fix did not land. playSoundEffect must
# stay gone too (gate 26(c) — the Touch-sounds gate). The
# LONG_TICK/LONG_CLICK checks are NOT the same form, and the
# reason is the dex format itself: a dex string is stored as a
# length byte followed by its bytes, and `strings` treats TAB as
# printable but NEWLINE as not. LONG_TICK is 9 chars, so its
# length byte is 0x09 (TAB) — it merges into the previous
# `strings` line, and a line-start anchor can never match it
# (CI run 46899648442 failed exactly here). LONG_CLICK is 10
# chars, so its length byte is 0x0A (NEWLINE) — it always starts
# a `strings` line, and the ^ anchor is what excludes Android's
# ACTION_LONG_CLICK, which a plain substring would also match.
# Both forms were verified against the real P4.3 dex (neither
# matches there) and against controlled bytes (TAB merges,
# NEWLINE breaks). The ClickSounds check is a plain substring —
# dex has no comments, so the only references are the real ones.
# Discrimination: fails on the P4.3 APK (ClickSounds absent,
# ToneGenerator present), passes on P4.4.
FOUND_SND=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep "ClickSounds" > /dev/null; then FOUND_SND="$dex"; break; fi
done
[ -n "$FOUND_SND" ] || fail "no classes*.dex references ClickSounds — the P4.4 lifelike-click sound path (D77) is not in the APK"
echo "ok: $(basename "$FOUND_SND") references ClickSounds"
FOUND_SND=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep "LONG_TICK" > /dev/null; then FOUND_SND="$dex"; break; fi
done
[ -n "$FOUND_SND" ] || fail "no classes*.dex contains \"LONG_TICK\" — the P4.4 long-press tick sound (D77) is not in the APK"
echo "ok: $(basename "$FOUND_SND") contains \"LONG_TICK\""
FOUND_SND=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep "^LONG_CLICK" > /dev/null; then FOUND_SND="$dex"; break; fi
done
[ -n "$FOUND_SND" ] || fail "no classes*.dex contains \"LONG_CLICK\" at a line start — the P4.4 long-press click sound (D77) is not in the APK"
echo "ok: $(basename "$FOUND_SND") contains \"LONG_CLICK\" at a line start"
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep "ToneGenerator" > /dev/null; then
    fail "$(basename "$dex") still references ToneGenerator — the P4.4 lifelike-click fix (D77) did not remove the beep path"
  fi
done
echo "ok: no classes*.dex references ToneGenerator"
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep "playSoundEffect" > /dev/null; then
    fail "$(basename "$dex") still references playSoundEffect — the audio click is still gated by the system Touch-sounds setting"
  fi
done
echo "ok: no classes*.dex references playSoundEffect"
# (d) Otto's uninstall confirmation dialog absent (D78): the dex
# must not contain the dialog's body literal, and the source must
# not contain the confirmation state. The dialog body is the
# discriminating literal — the title "Uninstall <label>?" is built
# at runtime, but the body is a fixed string. Discrimination: fails
# on the P4.3 APK/source (literal + state present), passes on P4.4.
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep "This removes the app and all its data." > /dev/null; then
    fail "$(basename "$dex") still contains the uninstall-confirmation literal — Otto's own uninstall dialog (D78) was not removed"
  fi
done
echo "ok: no classes*.dex contains the uninstall-confirmation literal"
if grep -q 'confirmUninstall' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt"; then
  fail "DrawerAppMenu.kt still has confirmUninstall — Otto's own uninstall confirmation (D78) was not removed"
fi
echo "ok: DrawerAppMenu.kt has no Otto uninstall confirmation (D78)"
# (e) Source wiring: the folder preview icons and the frost kit
# must reach the tile, the custom order must reach the drawer,
# Move must be in the menu, ClickSounds must be in Haptics, and
# the drawer-order store must be in lib.rs. The dex existing is
# not proof any of it is ever used. Discrimination: fails on the
# P4.3 source (no such lines), passes on P4.4.
# P4.5 SUPERSEDES four P4.4 source checks, now checked by gate
# 28 instead: the three pin-folders checks (SettingsStore
# pinFoldersToTop, SettingsScreen "Pin folders to top", Drawer.kt
# pinFoldersToTop — the global toggle is gone, D76 REVISED) and
# the DrawerReorderSheet check (the sheet is deleted, D71 REVISED
# AGAIN).
grep 'memberIcons' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerFolders.kt" > /dev/null \
  || fail "DrawerFolders.kt has no memberIcons — the folder preview (D74) never shows its apps' icons"
echo "ok: DrawerFolders.kt shows the folder's member icons (D74)"
grep '\.frost(' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerFolders.kt" > /dev/null \
  || fail "DrawerFolders.kt has no .frost( call — the folder tile (D75) is not in the matte frosted-glass kit"
echo "ok: DrawerFolders.kt frosts the folder tile (D75)"
grep 'customOrder' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no customOrder — the drawer custom order (D71) never reaches the grid"
echo "ok: Drawer.kt takes the custom drawer order (D71)"
grep 'customOrder' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never passes customOrder — the drawer custom order (D71) is not wired in"
echo "ok: HomeScreen.kt passes the custom drawer order (D71)"
# grep -w, not plain grep: P4.3's onMoveToFolder contains "onMove"
# as a substring, so a plain grep would pass on the P4.3 source
# and prove nothing — verified against the real P4.3 tree.
grep -w 'onMove' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never passes onMove — the drawer menu (D71) has no Move entry"
echo "ok: HomeScreen.kt wires Move into the drawer menu (D71)"
grep -w 'onMove' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no onMove — the drawer menu (D71) has no Move entry"
echo "ok: DrawerAppMenu.kt has the Move entry (D71)"
grep 'ClickSounds' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" > /dev/null \
  || fail "Haptics.kt has no ClickSounds — the lifelike clicks (D77) are not wired into the haptics"
echo "ok: Haptics.kt plays the lifelike clicks (D77)"
grep 'otto_drawer_order_set' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs has no otto_drawer_order_set — the drawer-order Rust store (D71) is not built"
echo "ok: lib.rs holds the drawer-order Rust store (D71)"
# (f) Version: the shipped APK must be the P4.5 build (same BADGING
# captured in gate 10 — re-grepped here so gate 27 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 28. P4.5 checklist fixes (D79/D76/D71/D80/D81/D82) =="
# Gate 28: P4.5 — the six P4.4 device-checklist findings: black
# section letters in light mode (D79), per-item pinning from the
# long-press popup with the global toggle removed (D76 REVISED),
# in-drawer drag reorder with the sheet deleted (D71 REVISED
# AGAIN), subtle click sounds (D80), click sounds in perfect
# alignment with the haptics (D81), and white folder labels +
# section letters in dark mode (D82).
# Gate lessons, carried from gate 27 and written here so the next
# gate does not rediscover them: never use `grep -x` on dex
# strings (a dex string's neighbours merge into its `strings`
# line whenever the next string's length byte is a printable
# character, so an exact-line match is luck of the layout);
# match enum-name lengths to the form (a 9-char name's length
# byte 0x09 is TAB, so it merges into the previous line, while a
# 10-char name's length byte 0x0A is NEWLINE, so it starts its
# own line — the anchor that works for one can never match the
# other); plain `strings` never emits 3-char literals (its
# minimum length is 4), so a short literal needs `strings -n 3`
# or a raw byte search.
# (a) The P4.5 UI + Rust UniFFI surface in the dex: the pinned-
# items store wrapper must be referenced — otherwise the P4.5
# pin work is not built. Discrimination: fails on the P4.4 APK
# (no such symbols), passes on P4.5. NOTE: the thumbtack glyph
# (PushPin) is NOT checked here — it is a material-icons-extended
# library icon, so its name is in every build's dex whether the
# app uses it or not; only the source check in (d) proves it is
# wired.
for sym in DrawerPinnedStore ottoDrawerPinnedAll ottoDrawerPinnedSet; do
  FOUND_P45=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$sym" > /dev/null; then FOUND_P45="$dex"; break; fi
  done
  [ -n "$FOUND_P45" ] || fail "no classes*.dex references $sym — the P4.5 pinned-items store is not in the APK"
  echo "ok: $(basename "$FOUND_P45") references $sym"
done
# (b) The P4.5 literals: "Pin to top" / "Unpin from top" (the
# popup rows) and the pinned store name must be in the dex.
# Plain substring grep, NOT grep -x (see the gate lessons
# above). Discrimination: fails on the P4.4 APK (no such
# literals), passes on P4.5.
for lit in "Pin to top" "Unpin from top" otto_drawer_pinned; do
  FOUND_LIT=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$lit" > /dev/null; then FOUND_LIT="$dex"; break; fi
  done
  [ -n "$FOUND_LIT" ] || fail "no classes*.dex contains the \"$lit\" literal — the P4.5 pin wiring is not in the APK"
  echo "ok: $(basename "$FOUND_LIT") contains the \"$lit\" literal"
done
# (c) The deleted things must be ABSENT from the dex: the "Move
# apps" sheet title, the reorder sheet and its item, and the
# global pin-folders key. Their presence means the P4.5 removal
# did not land. Discrimination: fails on the P4.4 APK (all four
# present), passes on P4.5.
for lit in "Move apps" DrawerReorderSheet DrawerReorderItem pinFoldersToTop; do
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$lit" > /dev/null; then
      fail "$(basename "$dex") still contains \"$lit\" — the P4.5 removal (D71/D76) did not land"
    fi
  done
  echo "ok: no classes*.dex contains \"$lit\""
done
# (d) Source wiring: the header colour, the folder label, the
# pin rows, the pinned store, the toggle absence, the thumbtack
# + pinned order, the sheet absence + drag wiring, the lowered
# volume, the alignment wiring. Discrimination: fails on the
# P4.4 source (no such lines / the old lines still there),
# passes on P4.5.
# D79 + D82: drawerHeaderColor is black in light mode and the
# app-label colour in dark mode, with no grey left in it.
DHC=$(grep -A1 'private fun drawerHeaderColor' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt")
echo "$DHC" | grep -q 'Color.Black' \
  || fail "drawerHeaderColor has no Color.Black — the light-mode section letters (D79) are not black"
echo "ok: drawerHeaderColor is black in light mode (D79)"
echo "$DHC" | grep -q 'drawerLabelColor(isDark)' \
  || fail "drawerHeaderColor does not use the app-label colour in dark mode — the dark-mode section letters (D82) do not match the app labels"
echo "ok: drawerHeaderColor matches the app labels in dark mode (D82)"
echo "$DHC" | grep -q '0xFF555555\|0xFFBBBBBB' \
  && fail "drawerHeaderColor still has a grey — the D79/D82 colour fix did not land"
echo "ok: drawerHeaderColor has no grey left (D79/D82)"
# D82: the folder tile label takes the drawer's label colour.
grep -q 'labelColor: Color' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerFolders.kt" > /dev/null \
  || fail "FolderTile takes no labelColor — the folder label (D82) is still the default text colour"
grep -q 'color = labelColor' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerFolders.kt" > /dev/null \
  || fail "FolderTile never uses labelColor — the folder label (D82) is not on the label colour"
echo "ok: FolderTile labels its folders on the label colour (D82)"
# The FolderTile call only — a plain grep for 'labelColor =
# labelColor' would also match the AppCell call above it, so it
# proves nothing about the folder tile. The sed range extracts
# just the FolderTile(...) call.
sed -n '/^[[:space:]]*FolderTile(/,/^[[:space:]]*)/p' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" | grep 'labelColor = labelColor' > /dev/null \
  || fail "Drawer.kt never passes labelColor to FolderTile — the folder label (D82) is not wired in"
echo "ok: Drawer.kt passes labelColor to FolderTile (D82)"
# D76: Pin/Unpin in both long-press menus, the pinned store in
# lib.rs, the pinned set reaching the drawer — and the global
# toggle ABSENT from Settings, the store and the Rust allowlist.
grep -q 'Pin to top' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no Pin to top row — apps (D76) cannot be pinned"
grep -q 'Unpin from top' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no Unpin from top row — apps (D76) cannot be unpinned"
echo "ok: the app menu pins and unpins (D76)"
grep -q 'Pin to top' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerFolders.kt" > /dev/null \
  || fail "DrawerFolders.kt has no Pin to top row — folders (D76) cannot be pinned"
echo "ok: the folder menu pins (D76)"
grep -q 'otto_drawer_pinned_set' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs has no otto_drawer_pinned_set — the pinned-items Rust store (D76) is not built"
echo "ok: lib.rs holds the pinned-items Rust store (D76)"
grep -q 'DrawerPinnedStore' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never loads DrawerPinnedStore — the pinned set (D76) is not wired in"
echo "ok: HomeScreen.kt loads the pinned-items store (D76)"
if grep -q 'pinFoldersToTop' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt"; then
  fail "SettingsStore.kt still has pinFoldersToTop — the global pin toggle (D76) was not removed"
fi
if grep -q 'Pin folders to top' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt"; then
  fail "SettingsScreen.kt still has the Pin folders to top row — the global pin toggle (D76) was not removed"
fi
if grep -q 'pinFoldersToTop' "$ROOT/rust/otto-core/src/lib.rs"; then
  fail "lib.rs still has pinFoldersToTop — the global pin key (D76) was not removed"
fi
echo "ok: the global pin toggle is gone from Settings, the store and lib.rs (D76)"
# D76: the thumbtack glyph + the pinned order (folders first,
# then apps, each alphabetical by default).
grep -q 'PushPin' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no PushPin — the pinned section (D76) has no thumbtack mark"
grep -q 'PinnedHeader' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no PinnedHeader — the pinned section (D76) is not marked"
grep -q 'orderPinnedItems' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no orderPinnedItems — the pinned order (D76) is not built"
echo "ok: the pinned section has its thumbtack mark and its order (D76)"
# D71: the Move sheet ABSENT and the in-drawer drag wiring
# present. Move itself stays (gate 27(e)) — only the sheet goes.
[ -f "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerReorder.kt" ] \
  && fail "DrawerReorder.kt still exists — the Move sheet (D71) was not deleted"
echo "ok: DrawerReorder.kt is gone (D71)"
if grep -q 'DrawerReorderSheet' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt"; then
  fail "HomeScreen.kt still renders DrawerReorderSheet — the Move sheet (D71) was not removed"
fi
echo "ok: HomeScreen.kt never renders the reorder sheet (D71)"
grep -q 'detectDragGestures' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no detectDragGestures — the in-drawer drag reorder (D71) is not built"
grep -q 'reorderMode' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no reorderMode — the in-drawer drag reorder (D71) is not wired"
grep -q 'onCustomOrderChanged' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no onCustomOrderChanged — the drag reorder (D71) never saves"
grep -q 'drawerReorderMode = true' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never starts reorder mode — Move (D71) does not begin the drag"
echo "ok: the in-drawer drag reorder is wired (D71)"
# D80: the click volume lowered.
# P107 (D17): the master gain moved 0.15 -> 0.12 — slightly quieter overall.
# NOTE (P4.8, D91): the master gain moved 0.45 -> 0.15 — Robert's
# P4.6 verdict was "a little too loud"; the clicks must be very,
# very low and faint now. The old 0.45 grep went stale the same
# way P4.7's fix 1 went stale; this check pins the new value.
grep -q 'MASTER_GAIN = 0.12' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt has no MASTER_GAIN = 0.12 — the click sounds (D17) are not at the lower level"
echo "ok: ClickSounds has the very faint master gain (D91)"
# D81: the alignment wiring — the audio decision before the
# vibrate, and the tracks prewarmed at bind. P5.10 (item 7)
# rewrote play() around one up-front playGates() read, so the old
# literal 'val clickOn = audioClickOn(context)' is gone (the helper
# is deleted); this gate checks the behaviour in the form the code
# actually uses — the click is decided up front and fired before
# the vibrate composition.
grep -q 'private fun playGates' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" > /dev/null \
  || fail "Haptics.kt has no playGates — the audio click is not decided up front (D81)"
[ "$(grep -c 'val gates = playGates(context)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt")" = "2" ] \
  || fail "Haptics.kt does not use playGates for both decisions (D81)"
grep -q 'fun audioClickOn' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" > /dev/null \
  && fail "Haptics.kt still has audioClickOn — the old read-after-vibrate form (D81)"
CLICK_LINE="$(sed -n '/fun play(effect/,/^    }/p' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" | grep -n 'ClickSounds.play(effect.clickSound)' | head -1 | cut -d: -f1 || true)"
VIB_LINE="$(sed -n '/fun play(effect/,/^    }/p' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" | grep -n 'vibrateDelayed(context, effect' | head -1 | cut -d: -f1 || true)"
{ [ -n "$CLICK_LINE" ] && [ -n "$VIB_LINE" ] && [ "$CLICK_LINE" -lt "$VIB_LINE" ]; } \
  || fail "Haptics.kt never decides the audio click before vibrating — the sounds (D81) still lag the haptics"
grep -q 'prewarm' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" > /dev/null \
  || fail "Haptics.kt never prewarms the click tracks — the first sound (D81) still pays the build cost"
echo "ok: the clicks are decided before the vibrate and prewarmed (D81)"
# (e) Version: the shipped APK must be the P4.5 build (same BADGING
# captured in gate 10 — re-grepped here so gate 28 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 29. P4.6 fix build (crash fix + D83/D84/D85 REVISED/D86) =="
# Gate 29: P4.6 — the drawer crash fix (duplicate "h:A" header key),
# Done on the label colour (D83), the long-press popup as a compact
# floating menu in the kit (D84), pinned-only custom order (D85
# REVISED), and the reorder-mode wiggle + reliable pickup (D86).
# (a) The crash fix + new UI in the dex: the header-key literal
# "hdr:" (the "hdr:<letter>@<index>" key — plain substring grep,
# never grep -x on dex strings), the wiggle function and the
# floating-menu shell. Discrimination: fails on the P4.5 APK (none
# of the three present — verified 2026-12-02), passes on P4.6.
for sym in "hdr:" wiggleAngle FloatingMenuShell placeFloatingMenu; do
  FOUND_P46=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$sym" > /dev/null; then FOUND_P46="$dex"; break; fi
  done
  [ -n "$FOUND_P46" ] || fail "no classes*.dex contains \"$sym\" — the P4.6 crash fix / wiggle / floating menu is not in the APK"
  echo "ok: $(basename "$FOUND_P46") contains \"$sym\""
done
# (b) Source wiring. The crash fix: the grid keys headers by flat
# position (itemsIndexed), so two headers for one letter can never
# share a key.
grep -q 'itemsIndexed' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no itemsIndexed — the grid (P4.6 crash fix) does not key by position"
grep -F 'hdr:${item.letter}@$index' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no hdr:<letter>@<index> header key — the crash fix (P4.6) is not built"
echo "ok: the grid keys headers by position (P4.6 crash fix)"
# D83: Done follows the label colour — black in light mode, the
# app-label colour in dark mode. P5.13 (D119): the label colour itself
# is wallpaper-driven now, but Done sits on the panel (frost), so it
# takes the MODE label colour directly (drawerLabelColor) — the D83
# rule is unchanged, only the source moved.
grep -F 'val doneColor = if (isDark) drawerLabelColor(isDark) else Color.Black' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt doneColor is not the mode label colour — Done (D83) is still grey"
echo "ok: Done follows the label colour (D83)"
# D84: the floating menu — the shell + placement in the app menu,
# the same shell in the folder menu, the card frosted in the kit,
# and NO bottom sheet in either menu file.
# NOTE (P4.7 fix 1): D87 replaced the plain kit frost call with
# .frostStrong — the menu card is still frosted in the kit, just
# stronger. The old '.frost(hazeState, fill)' grep went stale and
# failed CI run 46940796233 at gate 29; this check now pins the
# frostStrong call instead (gate 30 pins the same call for D87).
grep -q 'FloatingMenuShell' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no FloatingMenuShell — the app popup (D84) is not a floating menu"
grep -q 'placeFloatingMenu' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no placeFloatingMenu — the app popup (D84) is not anchored to the pressed item"
grep -F '.frostStrong(hazeState, fill)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt never frosts the menu card — the popup (D84) is not in Otto's kit"
grep -q 'FloatingMenuShell' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerFolders.kt" > /dev/null \
  || fail "DrawerFolders.kt has no FloatingMenuShell — the folder popup (D84) is not a floating menu"
echo "ok: both popups are compact floating menus in the frosted kit (D84)"
if grep -q 'ModalBottomSheet' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt"; then
  fail "DrawerAppMenu.kt still has ModalBottomSheet — the app popup (D84) is still a bottom sheet"
fi
if grep -q 'ModalBottomSheet' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerFolders.kt"; then
  fail "DrawerFolders.kt still has ModalBottomSheet — the folder popup (D84) is still a bottom sheet"
fi
if grep -q 'DrawerAppMenuSheet' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt"; then
  fail "HomeScreen.kt still shows DrawerAppMenuSheet — the old sheet (D84) was not replaced"
fi
if grep -q 'FolderMenuSheet' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt"; then
  fail "HomeScreen.kt still shows FolderMenuSheet — the old sheet (D84) was not replaced"
fi
echo "ok: no bottom sheet survives in either popup (D84)"
# D85 REVISED (pinned-only): Move appears only on pinned items'
# popups, the drag pickup only fires for pinned items, the rest
# stays alphabetical (orderRestItems takes no custom order), and
# there is NO flat-list mode and NO Reset entry anywhere.
grep -F 'onMove = if (openFolder == null && "app:${app.id}" in drawerPinned) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never gates Move on the pinned set — the app popup (D85) offers Move to unpinned apps"
grep -F 'onMove = if ("folder:${folder.id}" in drawerPinned) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never gates the folder Move on the pinned set — the folder popup (D85) offers Move to unpinned folders"
grep -F 'if (id.isNullOrEmpty() || id !in pinnedIdsRef.value) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt never gates the drag pickup on the pinned set — a drag (D85) can start on an unpinned item"
# NOTE (P4.7 fix 2): D90 rebuilt the drag detector on
# awaitEachGesture — the pickup gate is now an early-return
# guard (unpinned press returns before any latch/drag starts),
# not the P4.6 positive-if block. Same D85 semantics; the old
# grep went stale and failed CI run 46942358987 at gate 29.
grep -F 'private fun orderRestItems(items: List<DrawerItem>): List<DrawerItem>' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt orderRestItems still takes a custom order — the rest of the drawer (D85) is not always alphabetical"
grep -F 'orderRestItems(rest)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt never calls orderRestItems(rest) — the rest of the drawer (D85) is not alphabetical"
if grep -rq 'Reset order' "$ROOT/app/src/main/kotlin/"; then
  fail "a Reset order entry exists — the withdrawn flat-list mode (D85) was built"
fi
echo "ok: custom order is pinned-only, the rest stays alphabetical, no Reset entry (D85)"
# D86: the wiggle, the clear lift, the reliable pickup.
grep -q 'wiggleAngle' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no wiggleAngle — the reorder-mode wiggle (D86) is not built"
grep -q '1.12f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no 1.12f lift — the held item (D86) does not lift clearly"
grep -q 'nearestItemAt' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no nearestItemAt — the drag pickup (D86) has no gap fallback"
echo "ok: the icons wiggle, the held item lifts, the pickup has its fallback (D86)"
# (c) Version: the shipped APK must be the P4.6 build (same BADGING
# captured in gate 10 — re-grepped here so gate 29 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"


echo "== 30. P4.7 drawer fixes (D87/D88/D89/D90) =="
# Gate 30: P4.7 — the drawer popup smaller + stronger-frosted +
# directional + clamped inside the drawer, no scrim (D87); the
# drawer grid perfectly aligned (D88); only pinned apps wiggle
# (D89); the drag latch quicker, with its own haptic tick + lift
# (D90).
# (a) The new symbols in the dex: frostStrong (the popup's
# stronger frost) and playDragLatch (the latch tick).
# Discrimination: fails on the P4.6 APK (neither present —
# verified 2026-12-02), passes on P4.7.
for sym in frostStrong playDragLatch; do
  FOUND_P47=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$sym" > /dev/null; then FOUND_P47="$dex"; break; fi
  done
  [ -n "$FOUND_P47" ] || fail "no classes*.dex contains \"$sym\" — the P4.7 popup frost / latch tick is not in the APK"
  echo "ok: $(basename "$FOUND_P47") contains \"$sym\""
done
# (b) Source wiring.
# D87: the popup is smaller (260dp max width), stronger-frosted
# (frostStrong + the denser menu fills), placed directionally
# (below first, above when below does not fit) and clamped
# inside the drawer (bottomInset — the dock + gap), with NO dim
# scrim (no .background() in the menu file at all).
grep -F '.widthIn(max = 260.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt never caps the menu at 260dp — the popup (D87) is still the P4.6 size"
grep -F '.frostStrong(hazeState, fill)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt never frosts the menu strong — the popup (D87) is still the kit frost"
# P5.25 (D98): the menu fill now comes from the resolved kit
# (LocalOttoKit.current.menuFill) — seed-tinted in Material You,
# today's denser constants in Neutral.
grep -F 'val fill = LocalOttoKit.current.menuFill' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt never uses the resolved menu fill — the popup (D87) still blends into the drawer"
grep -F 'var y = if (anchor != null) anchor.bottom + gapPx else (screenH - h) / 2' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "placeFloatingMenu never places below first — the popup (D87) is still above-first"
grep -F 'val bottomPx = screenH - with(density) { bottomInset.toPx() }.roundToInt() - marginPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "placeFloatingMenu never clamps to the drawer bottom — the popup (D87) can still run over the dock"
grep -F 'bottomInset = dockHeight + s.mock(12),' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never passes the drawer bottom to the menus — the popup (D87) is clamped to the screen, not the drawer"
if grep -q 'widthIn(max = 300.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt"; then
  fail "DrawerAppMenu.kt still caps the menu at 300dp — the popup (D87) is still the P4.6 size"
fi
if grep -q '\.background(' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt"; then
  fail "DrawerAppMenu.kt has a background() — the popup (D87) has a dim scrim"
fi
echo "ok: the popup is smaller, stronger-frosted, directional and clamped inside the drawer, no scrim (D87)"
# D88: the AppCell Column fills its grid slot (and the folder
# tile still does — the same pattern wherever it occurs).
# NOTE (P4.7 fix 3): these were `sed ... | grep -q` pipelines.
# Under `set -o pipefail`, grep -q exits on the first match and
# sed then dies with SIGPIPE ("couldn't flush stdout: Broken
# pipe"), so the pipeline fails even though the match was found
# — that is what failed CI run 46944585957 at gate 30 on the
# FolderTile check (the AppCell check passed only by timing
# luck). Plain grep (no -q) consumes all input, per the script's
# own standing rule (see the pipefail notes at the top) — the
# same fix is applied to the other two `sed | grep -q` pipelines
# (gate 28's FolderTile labelColor check, gate 30's playDragLatch
# ClickSound check), which carry the same race.
sed -n '/private fun AppCell/,/^}/p' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" | grep 'fillMaxWidth()' > /dev/null \
  || fail "AppCell never fills its cell — the grid (D88) is still centred on the label"
sed -n '/^fun FolderTile/,/^}/p' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerFolders.kt" | grep 'fillMaxWidth()' > /dev/null \
  || fail "FolderTile lost its fillMaxWidth — the folder cells (D88) are no longer centred on the cell"
echo "ok: every drawer cell fills its grid slot, icons centred on the cell (D88)"
# D89: only pinned cells wiggle.
grep -F 'val isPinnedCell = drawerItemOrderId(item) in pinnedIds' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt never gates the wiggle on the pinned set — the whole drawer (D89) still wiggles"
grep -F 'if (reorderMode && !isDragging && isPinnedCell &&' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt wiggle condition never uses the pinned gate — the whole drawer (D89) still wiggles"
echo "ok: only the pinned apps wiggle in reorder mode (D89)"
# D90: the latch fires on finger-down (awaitFirstDown — no
# detectDragGestures any more) with its own haptic tick
# (playDragLatch: PRIMITIVE_TICK 0.40f, haptic-only — no
# ClickSound, no dock feel reused in the drawer).
grep -q 'awaitFirstDown' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt never latches on finger-down — the drag latch (D90) still waits for touch slop"
grep -F 'Haptics.playDragLatch()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt never fires the latch tick — the drag latch (D90) has no feedback"
if grep -q 'detectDragGestures(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt"; then
  fail "Drawer.kt still uses detectDragGestures — the drag latch (D90) still waits for touch slop"
fi
grep -q 'fun playDragLatch' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" > /dev/null \
  || fail "Haptics.kt has no playDragLatch — the latch tick (D90) is not built"
grep -F '.addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.40f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" > /dev/null \
  || fail "playDragLatch is not a 0.40f tick — the latch tick (D90) is not its own feel"
if grep -q 'HapticEffect' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt"; then
  fail "Drawer.kt references HapticEffect — the latch tick (D90) reuses a dock feel"
fi
if sed -n '/fun playDragLatch/,/^    }/p' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" | grep 'ClickSound' > /dev/null; then
  fail "playDragLatch plays a click sound — the latch tick (D90) is haptic-only"
fi
echo "ok: the drag latches on finger-down with its own haptic-only tick (D90)"
# (c) Version: the shipped APK must be the P4.7 build (same BADGING
# captured in gate 10 — re-grepped here so gate 30 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 31. P4.8 haptics audio + Settings redesign + nav bar + pickers (D91/D92/D93/D94) =="
# Gate 31: P4.8 — click sounds very, very low and faint (D91,
# audio only); Settings as frosted-glass category pages, home
# long-press menu included (D92 — now a floating popup, F27); the nav bar hidden through any
# long-press (D93); the assignment pickers in the frosted kit
# (D94).
# (a) The new symbol in the dex: FrostedSheet (the shared sheet
# shell). P4.9 drops DialogSystemBars — the folder dialogs are
# FrostedSheets now, so there is no dialog window left to fix
# (item 7). Discrimination: fails on the P4.7 APK (no FrostedSheet
# — verified 2026-12-02), passes on P4.8 and P4.9.
for sym in FrostedSheet; do
  FOUND_P48=""
  for dex in "$WORK"/classes*.dex; do
    if strings "$dex" | grep "$sym" > /dev/null; then FOUND_P48="$dex"; break; fi
  done
  [ -n "$FOUND_P48" ] || fail "no classes*.dex contains \"$sym\" — the P4.8 sheet shell is not in the APK"
  echo "ok: $(basename "$FOUND_P48") contains \"$sym\""
done
# (b) Source wiring.
# D91: the master gain is 0.15 now (gate 28 pins the same value
# for D80's history) and the old 0.45 is gone; the per-feel gains
# are untouched (audio only — no haptic feel changes).
grep -F 'private const val MASTER_GAIN = 0.12f' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt has no MASTER_GAIN = 0.12f — the click sounds (D17) are not at the lower level"
if grep -q 'MASTER_GAIN = 0.45' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt"; then
  fail "ClickSounds.kt still has MASTER_GAIN = 0.45 — the click sounds (D91) are still the P4.5 level"
fi
echo "ok: the clicks are very, very faint (D91), per-feel gains untouched"
# D92: Settings is category pages — the category enum, the
# frosted cards (kit frost + kit fills, not a solid background),
# the wallpaper drawn behind the page (HomeScreen draws it
# always now, not only on the home branch).
grep -q 'enum class SettingsCategory' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no SettingsCategory — Settings (D92) is still one flat page"
grep -q 'fun SettingsCard' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no SettingsCard — the categories (D92) are not frosted cards"
grep -F '.frost(hazeState, fill)' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt never frosts its cards — Settings (D92) has no live blur"
if grep -q 'background(MaterialTheme.colorScheme.background)' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt"; then
  fail "SettingsScreen.kt still has the solid background — Settings (D92) is not on the live wallpaper"
fi
grep -q 'P4.8 (D92): the wallpaper is drawn ALWAYS' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never draws the wallpaper always — Settings (D92) has nothing to blur over"
grep -F 'hazeState = hazeState,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never passes the Haze state to Settings — the cards (D92) cannot frost"
echo "ok: Settings is frosted-glass category pages on the live wallpaper (D92)"
# D93: no sheet in the app is a dialog any more — every
# ModalBottomSheet is gone (the imports and the calls; the
# KDoc prose in FrostedSheet/AssignmentPicker/HomeMenu still
# names it, so the call/import greps below are the check, not a
# bare name grep). P4.9: there is no dialog window left at all —
# the folder AlertDialogs are FrostedSheets now (item 7), so the
# DialogSystemBars helper is deleted with them; the nav bar
# stays hidden because every sheet is inline in the activity
# window, which already holds the immersive flags.
if grep -rq 'import .*ModalBottomSheet' "$ROOT/app/src/main/kotlin/"; then
  fail "a Kotlin file still imports ModalBottomSheet — a sheet (D93) is still a dialog window"
fi
if grep -rq 'ModalBottomSheet(' "$ROOT/app/src/main/kotlin/"; then
  fail "a Kotlin file still calls ModalBottomSheet( — a sheet (D93) is still a dialog window"
fi
if grep -rq 'rememberModalBottomSheetState' "$ROOT/app/src/main/kotlin/"; then
  fail "a Kotlin file still uses rememberModalBottomSheetState — a sheet (D93) is still a dialog window"
fi
if grep -rq 'import .*AlertDialog' "$ROOT/app/src/main/kotlin/"; then
  fail "a Kotlin file still imports AlertDialog — a folder dialog (D93) is still a dialog window"
fi
if grep -rq 'AlertDialog(' "$ROOT/app/src/main/kotlin/"; then
  fail "a Kotlin file still calls AlertDialog( — a folder dialog (D93) is still a dialog window"
fi
if grep -rq 'fun DialogSystemBars' "$ROOT/app/src/main/kotlin/"; then
  fail "DialogSystemBars still exists — a dialog window (D93) is still being fixed instead of removed"
fi
if grep -rq 'DialogSystemBars(' "$ROOT/app/src/main/kotlin/"; then
  fail "a Kotlin file still calls DialogSystemBars( — a dialog window (D93) is still being fixed instead of removed"
fi
grep -q 'FrostedSheet(' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerFolders.kt" > /dev/null \
  || fail "DrawerFolders.kt never uses FrostedSheet — the folder dialogs (D93) are not inline sheets"
echo "ok: no sheet or dialog is a dialog window — every sheet is inline, and the folder dialogs hide the nav bar by construction (D93)"
# D94: every picker sheet is the shared frosted shell. P106 (F27):
# the home long-press menu is no longer a sheet at all — it is a
# floating popup (FloatingMenuShell, asserted in gate 77(g)) — so
# HomeMenu.kt is out of this loop, not a FrostedSheet user.
for sheet_file in AssignmentPicker.kt IconPackPicker.kt ChangeIcon.kt; do
  grep -q 'FrostedSheet(' "$ROOT/app/src/main/kotlin/com/otto/launcher/$sheet_file" > /dev/null \
    || fail "$sheet_file never uses FrostedSheet — its sheet (D94/D92) is still the black bottom sheet"
done
grep -q 'FloatingMenuShell(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null \
  || fail "HomeMenu.kt never uses FloatingMenuShell — the home menu (F27) is not a floating popup"
if grep -q 'FrostedSheet(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt"; then
  fail "HomeMenu.kt still uses FrostedSheet — the home menu (F27) is still a sheet"
fi
echo "ok: every picker sheet is the shared frosted shell (D94/D92); the home menu is a floating popup (F27)"
# (c) Version: the shipped APK must be the P4.8 build (same BADGING
# captured in gate 10 — re-grepped here so gate 31 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 32. P4.9 drag fix + click tone + default-launcher step + sheet edge + subtitle contrast + Hidden apps page + folder dialogs + onboarding (D90/D95/D96) =="
# Gate 32: P4.9 — the drag detector reads the down unconsumed
# (D90 regression fix); the clicks are sharper at the same faint
# volume (D95, audio only); onboarding asks to set Otto as the
# home app (D96); every FrostedSheet shows its bottom edge
# (item 4); light-mode subtitles are the D83 grey (item 5);
# Hidden apps is its own page with icons (item 6); the folder
# dialogs are FrostedSheets (item 7); onboarding is the frosted
# kit over the live wallpaper (item 8).
# (a) The new string in the dex: the default-launcher step title
# (item 3, D96). Discrimination: fails on the P4.8 APK (no such
# step — verified 2026-12-02), passes on P4.9.
FOUND_P49=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep "Set Otto as your home app" > /dev/null; then FOUND_P49="$dex"; break; fi
done
[ -n "$FOUND_P49" ] || fail "no classes*.dex contains \"Set Otto as your home app\" — the default-launcher step (D96) is not in the APK"
echo "ok: $(basename "$FOUND_P49") contains \"Set Otto as your home app\""
# (b) Source wiring.
# Item 1: the drag detector reads the down with
# requireUnconsumed = false — the P4.7 hand-rolled rebuild used
# the default (true), so the cell's combinedClickable consumed
# the down in the Main pass before the grid-level detector ever
# saw it: no lift, no tick, no drag (combined checklist item 4).
# detectDragGestures itself reads the down unconsumed — this is
# the P4.6-proven shape, with the hand-rolled on-down latch kept.
grep -F 'awaitFirstDown(requireUnconsumed = false)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt still uses awaitFirstDown() with requireUnconsumed = true — the drag detector (D90) still starves against the cell's combinedClickable"
echo "ok: the drag detector reads the down unconsumed (D90 fix)"
# Item 2: sharper clicks at the same faint volume — TALK_PRESS
# and LONG_TICK are the two ends of the retune (Talk deepest,
# LONG_TICK highest). P107 (D17) lowers MASTER_GAIN 0.15 -> 0.12
# (slightly quieter overall); the D95 tone retune is unchanged
# and the haptic feels do not change.
grep -F 'TALK_PRESS(1100.0, 5, 1.6, 0.85, 0.9)' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt has no retuned TALK_PRESS — the clicks (D95) are still the P4.8 tone"
grep -F 'LONG_TICK(3600.0, 5, 1.2, 0.65, 0.6)' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt has no retuned LONG_TICK — the clicks (D95) are still the P4.8 tone"
grep -F 'private const val MASTER_GAIN = 0.12f' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt MASTER_GAIN is not 0.12 — the clicks (D17) did not move to the lower level"
echo "ok: the clicks are sharper at the same faint volume (D95)"
# Item 3: the default-launcher step — RoleManager's home-role
# request, launched from onboarding (D96).
grep -q 'createRequestRoleIntent' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt never requests the home role — the default-launcher step (D96) is not wired"
grep -q 'ROLE_HOME' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt never names ROLE_HOME — the default-launcher step (D96) asks for the wrong role"
echo "ok: onboarding asks to set Otto as the home app (D96)"
# Item 4: the sheet sits 12dp above the bottom edge with 12dp
# corners all round — flush with top corners only, it read as
# cut off (combined checklist items 6 and 8). P4.11 (D99): the
# inset is now conditional — the full-bleed variant bleeds by
# design, and the default (floating-card) path still insets 12.dp;
# P4.12: the bleed is width + offset, not negative padding, so the
# conditional padding form is gone — the default path insets 12.dp
# in its own branch (same guarded behaviour, new literal).
# Gate 34 covers the full-bleed wiring.
grep -F '.padding(bottom = 12.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/FrostedSheet.kt" > /dev/null \
  || fail "FrostedSheet.kt has no 12.dp bottom inset on the default path — the sheet (item 4) is still flush with the screen's bottom edge"
grep -F 'RoundedCornerShape(12.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/FrostedSheet.kt" > /dev/null \
  || fail "FrostedSheet.kt has no all-round corners — the sheet (item 4) still has square bottom corners"
echo "ok: the default sheet shows its bottom edge (FrostedSheet inset + all-round corners)"
# Item 5: the light subtitle grey is the D83 drawer-label grey
# (0xFF333333), not the washed-out 0xFF666666 — in Settings and
# in the pickers' sheets, which sit on the same light frost.
grep -F 'val mutedColor = if (isDark) Color(0xFFAAAAAA) else Color(0xFF333333)' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt light mutedColor is not 0xFF333333 — the subtitles (item 5) still wash out"
grep -F 'if (isDark) Color(0xFFAAAAAA) else Color(0xFF333333)' "$ROOT/app/src/main/kotlin/com/otto/launcher/FrostedSheet.kt" > /dev/null \
  || fail "FrostedSheet.kt light sheetMutedColor is not 0xFF333333 — the picker subtitles (item 5) still wash out"
echo "ok: light-mode subtitles are the D83 grey (0xFF333333)"
# Item 6: Hidden apps is its own page — the HiddenAppEntry model
# (id + label + resolver icon) and the page state — and the old
# inline list is gone (audit shot 4).
grep -q 'data class HiddenAppEntry' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no HiddenAppEntry — the Hidden apps page (item 6) has no icon model"
grep -q 'hiddenAppsPage' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no hiddenAppsPage state — Hidden apps (item 6) is still inline"
if grep -q 'for ((id, label) in hiddenApps)' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt"; then
  fail "SettingsScreen.kt still lists hidden apps inline — the own page (item 6) is not the list"
fi
echo "ok: Hidden apps is its own page with icons (HiddenAppEntry)"
# Item 7: the folder dialogs are FrostedSheets — no dialog window
# left in the app (the AlertDialog / DialogSystemBars negative
# checks live in gate 31's D93 block).
grep -q 'FrostedSheet(' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerFolders.kt" > /dev/null \
  || fail "DrawerFolders.kt never uses FrostedSheet — the folder dialogs (item 7) are still stock AlertDialogs"
echo "ok: the folder dialogs are FrostedSheets (item 7)"
# Item 8: onboarding is the frosted kit — the panel frosts over
# the live wallpaper (MainActivity clears the wallpaper bitmap
# before showing onboarding, so the system-drawn wallpaper
# shows through) and the button is the kit button, not the
# solid white pill.
grep -F '.frost(hazeState, fill)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt never frosts its panel — onboarding (item 8) is still the flat opaque panel"
grep -q 'KitButton(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt never uses KitButton — onboarding (item 8) still has the solid white pill"
grep -F 'onWallpaperChanged(null)' "$ROOT/app/src/main/kotlin/com/otto/launcher/MainActivity.kt" > /dev/null \
  || fail "MainActivity.kt never clears the wallpaper bitmap for onboarding — the panel (item 8) has no live wallpaper to frost over"
echo "ok: onboarding is the frosted kit over the live wallpaper (item 8)"
# (c) Version: the shipped APK must be the P4.9 build (same BADGING
# captured in gate 10 — re-grepped here so gate 32 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 33. P4.10 popup fade + follow-the-finger drag + per-button release tones (D97) + picker last row + sheet sizing + header colour + onboarding scrim =="
# Gate 33: P4.10 — the popup fades in instead of appearing in
# one frame (item 1); the dragged item follows the finger for
# as long as the touch is held (item 2); every dock button has
# its own release tone (D97); the picker last row scrolls fully
# into view and the sheets size to their content (items 4 + 5);
# the section headers follow the mode, not the accent (item 6);
# onboarding has a full-screen scrim over the bright wallpaper
# (item 7).
# (a) The new fields in the dex: the three per-button release
# tones (D97, P107 D17 — the two EMPTY rows are gone), via
# dexdump on the ClickSound class — plain
# `strings` cannot prove it, because the HapticEffect enum
# already has TALK_RELEASE et al. as field names, so those
# strings exist in the P4.9 dex too; what is new in P4.10 is
# the ClickSound class's own fields. Discrimination: fails on
# the P4.9 APK (ClickSound has the shared RELEASE, no
# per-button fields — verified 2026-12-02), passes on P4.10.
# The popup fade labels are plain dex strings (item 1).
DEXDUMP="$(ls "$ANDROID_HOME"/build-tools/*/dexdump 2>/dev/null | sort -V | tail -1)"
[ -n "$DEXDUMP" ] || fail "dexdump not found under \$ANDROID_HOME/build-tools"
CLICKSOUND=""
for dex in "$WORK"/classes*.dex; do
  "$DEXDUMP" "$dex" > "$WORK/dexdump.txt" 2>/dev/null \
    || fail "dexdump failed on $(basename "$dex")"
  awk "/Class descriptor.*Lcom\/otto\/launcher\/ClickSound;'/ { f=1 } /Class descriptor/ && f && !/ClickSound;'/ { f=0 } f" "$WORK/dexdump.txt" > "$WORK/clicksound.txt"
  if [ -s "$WORK/clicksound.txt" ]; then CLICKSOUND="$dex"; break; fi
  rm -f "$WORK/dexdump.txt"
done
[ -n "$CLICKSOUND" ] || fail "no classes*.dex contains the ClickSound class — the click sounds (D97) are not in the APK"
rm -f "$WORK/dexdump.txt"
for name in TALK_RELEASE CENTRE_RELEASE SOFTKEY_RELEASE; do
  grep -qE "name +: '$name'" "$WORK/clicksound.txt" \
    || fail "ClickSound has no $name field — the per-button release tone (D97) is not in the APK"
done
if grep -qE "name +: 'RELEASE'" "$WORK/clicksound.txt"; then
  fail "ClickSound still has the shared RELEASE field — the release tones (D97) are not per-button"
fi
echo "ok: ClickSound has the three per-button release fields and no shared RELEASE (D97)"
FOUND_P410=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep "menuAlpha" > /dev/null; then FOUND_P410="$dex"; break; fi
done
[ -n "$FOUND_P410" ] || fail "no classes*.dex contains \"menuAlpha\" — the popup fade (item 1) is not in the APK"
echo "ok: $(basename "$FOUND_P410") contains \"menuAlpha\" (the popup fades in)"
# (b) Source wiring.
# Item 1: the popup fades in — menuAlpha 0→1 over 150 ms with a
# 0.96→1 scale, applied on the card (the flash was the card
# appearing in one frame at full opacity — measured on Robert's
# P4.9 video: the drawer backdrop does not dim).
grep -F 'label = "menuAlpha"' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no menuAlpha animation — the popup (item 1) still appears in one frame"
grep -F 'label = "menuScale"' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no menuScale animation — the popup (item 1) still appears in one frame"
echo "ok: the popup fades in over 150 ms (item 1)"
# Item 2: the dragged item follows the finger — dragCellCenter
# (the dragged cell's live centre) + localBoundingBoxOf (the
# grid-local coordinates) + the graphicsLayer translation that
# glues the item to dragPointer. Measured on Robert's P4.9 video:
# the drag never ended early — the item swapped back under a
# drifting finger, because moveDraggedTo re-targeted on every
# move and the item stayed in its slot while the finger wandered.
grep -q 'dragCellCenter' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no dragCellCenter — the dragged item (item 2) still renders in its slot while the finger wanders"
grep -q 'localBoundingBoxOf' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt never resolves grid-local coordinates — the drag (item 2) cannot follow the finger"
grep -F 'translationX = pointer.x - center.x' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no follow-the-finger translation — the dragged item (item 2) is still glued to its slot"
echo "ok: the dragged item follows the finger (item 2)"
# Item 3 (D97): the shared RELEASE is gone from ClickSounds.kt
# and all three release entries are per-button, each fainter and
# shorter than its press, paired with the release haptic each
# button already has (Haptics.kt).
if grep -q 'RELEASE(3400.0, 5, 1.4, 0.65, 0.55)' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt"; then
  fail "ClickSounds.kt still has the shared RELEASE — the release tones (D97) are not per-button"
fi
for entry in 'TALK_RELEASE(1400.0, 4, 2.0, 0.65, 0.45)' 'CENTRE_RELEASE(1900.0, 3, 1.6, 0.65, 0.4)' 'SOFTKEY_RELEASE(3000.0, 2, 1.2, 0.65, 0.35)'; do
  grep -F "$entry" "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
    || fail "ClickSounds.kt has no $entry — the per-button release tone (D97) is missing"
done
for name in TALK_RELEASE CENTRE_RELEASE SOFTKEY_RELEASE; do
  grep -q "ClickSound.$name" "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" > /dev/null \
    || fail "Haptics.kt never plays ClickSound.$name — the $name release (D97) is not wired"
done
echo "ok: the release tones are per-button, very faint (D97)"
# Items 4 + 5: the sheets size to their content — the content
# bottom padding is 16dp, not 32dp, in the picker sheets
# (the 32dp pad left a large empty band below the last row and
# pushed each sheet's top edge over the drawer row behind it),
# and the picker lists carry 16dp of bottom contentPadding so
# the last row scrolls fully into view instead of being cut
# mid-row at the sheet's bottom edge. HomeMenu.kt is NOT in
# this loop: its bottom padding is the home-menu card height,
# raised to 24dp in P4.14 and to 32dp in P4.15 on Robert's word
# (the card was still a little short), and is asserted at 32dp
# by gates 37(c) and 38(b) instead.
for f in AssignmentPicker.kt DrawerFolders.kt IconPackPicker.kt ChangeIcon.kt; do
  if grep -q 'bottom = 32.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/$f"; then
    fail "$f still has the 32dp sheet bottom padding — the sheet (items 4 + 5) is still too tall for its content"
  fi
done
grep -F 'contentPadding = PaddingValues(bottom = 16.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/AssignmentPicker.kt" > /dev/null \
  || fail "AssignmentPicker.kt has no bottom contentPadding — the picker last row (item 4) is still cut mid-row"
grep -F 'contentPadding = PaddingValues(bottom = 16.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/ChangeIcon.kt" > /dev/null \
  || fail "ChangeIcon.kt has no bottom contentPadding — the icon grid last row (item 4) is still cut mid-row"
echo "ok: the sheets size to their content (items 4 + 5)"
# Item 6: the section headers follow the mode — SettingsSection
# takes the caller's colour, and no header resolves from the
# dynamic accent (red over the red flower wallpaper washed
# every header out).
grep -F 'private fun SettingsSection(title: String, color: Color)' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt SettingsSection still takes no colour — the headers (item 6) still resolve from the accent"
if grep -q 'colorScheme.primary' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt"; then
  fail "SettingsScreen.kt still draws headers in colorScheme.primary — the headers (item 6) still wash out"
fi
echo "ok: the section headers follow the mode, not the accent (item 6)"
# Item 7: onboarding has the full-screen scrim — a mode-coloured
# wash that flattens the live wallpaper behind all the text
# (the blur is structurally unavailable until All-files is
# granted, so the scrim does the work, not more blur).
grep -F 'val scrimColor = if (isDark) Color.Black.copy(alpha = 0.60f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt has no scrim colour — onboarding (item 7) is still the bare kit fill over the bright wallpaper"
grep -F '.background(scrimColor)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt never draws the scrim — onboarding (item 7) is still unreadable over a bright wallpaper"
echo "ok: onboarding has the full-screen scrim (item 7)"
# (c) Version: the shipped APK must be the P4.10 build (same BADGING
# captured in gate 10 — re-grepped here so gate 33 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 34. P4.11 drag fix (Option A) + D99 full-bleed sheets + D100 rail auto-hide =="
# Gate 34: P4.11 — the drawer drag works after a hold (the cell's
# combinedClickable no longer starves the grid detector in reorder
# mode); the home menu + assignment picker sheets are full-bleed
# bottom panels (D99); the rail re-hides after ~5s of idleness
# only, never while it is touched or scrolled (D100).
# (a) The new symbols in the dex, scoped to the app's own classes
# via dexdump -d (plain `strings` cannot prove the first two:
# "zIndex" and "isScrollInProgress" both already occur in the
# P4.10 dex from the Compose libraries themselves - what is new
# in P4.11 is the app's own DrawerKt referencing zIndex and
# RailKt referencing isScrollInProgress. Plus the "OttoDrag"
# debug-log string, absent from the P4.10 dex entirely.
# TWO points the first version of this gate got wrong, fixed
# 2026-12-03 after CI round 3 failed on the zIndex check:
# (1) dexdump needs -d: without it there is no disassembly, so
# no method reference can ever match - the P4.10 "0 refs"
# prototype was vacuous. Gate 33 never hit this because it
# greps FIELD declarations, which dexdump prints without -d.
# (2) the extraction must include the DrawerKt$... / RailKt$...
# synthetic lambda classes: the zIndex call sits in the grid
# `items` lambda and the scroll/touch reads in the LaunchedEffect
# lambda, so they compile outside the *Kt class itself. Verified
# on the P4.10 APK with -d: `animateItem` is found in the
# DrawerKt lambda classes and `delay` in the RailKt lambda,
# while `zIndex` / `isScrollInProgress` are absent - the check
# still discriminates P4.11 from P4.10.
# Discrimination: every part MUST fail on the P4.10 APK and pass
# on P4.11.
DEXDUMP="$(ls "$ANDROID_HOME"/build-tools/*/dexdump 2>/dev/null | sort -V | tail -1)"
[ -n "$DEXDUMP" ] || fail "dexdump not found under \$ANDROID_HOME/build-tools"
DRAWERKT=""
RAILKT=""
for dex in "$WORK"/classes*.dex; do
  "$DEXDUMP" -d "$dex" > "$WORK/dexdump.txt" 2>/dev/null \
    || fail "dexdump failed on $(basename "$dex")"
  awk "/Class descriptor/ { f = (\$0 ~ /Lcom\/otto\/launcher\/DrawerKt/) } f" "$WORK/dexdump.txt" > "$WORK/drawerkt-tmp.txt"
  if [ -s "$WORK/drawerkt-tmp.txt" ] && [ -z "$DRAWERKT" ]; then cp "$WORK/drawerkt-tmp.txt" "$WORK/drawerkt.txt"; DRAWERKT="$dex"; fi
  awk "/Class descriptor/ { f = (\$0 ~ /Lcom\/otto\/launcher\/RailKt/) } f" "$WORK/dexdump.txt" > "$WORK/railkt-tmp.txt"
  if [ -s "$WORK/railkt-tmp.txt" ] && [ -z "$RAILKT" ]; then cp "$WORK/railkt-tmp.txt" "$WORK/railkt.txt"; RAILKT="$dex"; fi
  rm -f "$WORK/dexdump.txt" "$WORK/drawerkt-tmp.txt" "$WORK/railkt-tmp.txt"
  if [ -n "$DRAWERKT" ] && [ -n "$RAILKT" ]; then break; fi
done
[ -n "$DRAWERKT" ] || fail "no classes*.dex contains the DrawerKt class — the drawer is not in the APK"
[ -n "$RAILKT" ] || fail "no classes*.dex contains the RailKt class — the rail is not in the APK"
rm -f "$WORK/dexdump.txt"
grep -q "zIndex" "$WORK/drawerkt.txt" \
  || fail "DrawerKt has no zIndex reference — the dragged cell (drag fix) has no z-order boost"
echo "ok: DrawerKt references zIndex (the dragged cell draws above the displaced one)"
grep -q "isScrollInProgress" "$WORK/railkt.txt" \
  || fail "RailKt has no isScrollInProgress reference — the rail (D100) does not observe scroll state"
echo "ok: RailKt references isScrollInProgress (the rail watches for scrolling)"
# P103 (release switch): the OttoDrag slop log is behind
# BuildConfig.DEBUG, so it compiles OUT of the release APK —
# the old gate (asserting the dex CONTAINS "OttoDrag") would
# fail every release build. The release gate asserts the
# OPPOSITE: the debug-only string must NOT be in the dex. The
# source log stays (gate (b) below still greps it in Drawer.kt),
# so the debug build keeps its instrumentation.
FOUND_P411=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep "OttoDrag" > /dev/null; then FOUND_P411="$dex"; break; fi
done
[ -z "$FOUND_P411" ] || fail "$(basename "$FOUND_P411") contains \"OttoDrag\" — the debug-only drag log shipped in the release APK"
echo "ok: no classes*.dex contains \"OttoDrag\" (the debug-only slop log compiles out of the release build)"
# (b) Source wiring.
# Drag fix (Option A): AppCell and FolderTile install no
# combinedClickable in reorder mode — the gate is the `if
# (reorderMode) Modifier` branch in each cell, wired from the
# grid call sites; the dragged cell gets a z-order boost; the
# slop-starvation log is behind the debug flag.
grep -F 'if (reorderMode) Modifier' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt AppCell has no reorder-mode gate — the cell (drag fix) still installs combinedClickable in reorder mode"
grep -F 'if (reorderMode) Modifier' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerFolders.kt" > /dev/null \
  || fail "DrawerFolders.kt FolderTile has no reorder-mode gate — the folder tile (drag fix) still installs combinedClickable in reorder mode"
GATED_CALLS="$(grep -c 'reorderMode = reorderMode' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" || true)"
[ "$GATED_CALLS" = 2 ] \
  || fail "Drawer.kt passes reorderMode to $GATED_CALLS of 2 cell call sites — one cell (drag fix) is ungated"
grep -F '.zIndex(if (isDragging) 1f else 0f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no zIndex boost on the dragged cell — the swap (drag fix) still shows ghost frames"
grep -F 'Log.d("OttoDrag"' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no OttoDrag slop log — the starvation (drag fix) is not instrumented"
echo "ok: the cells install no combinedClickable in reorder mode, the dragged cell has a z-order boost, the slop log is in place (drag fix)"
# D99: the home menu + the three assignment picker sheets are
# full-bleed bottom panels; every other sheet keeps the P4.9
# floating-card shape. P5.3 (items 9, 11): D99 extends by Robert's
# decision to two more sheets — the folder-name dialog
# (DrawerFolders.kt) and the rail tile menu (Rail.kt). P4.15: the top
# corner radius is 32dp, not 12dp — a radius equal to the 12dp bleed
# reads as square, so the radius must exceed the bleed.
grep -F 'fullBleed: Boolean = false' "$ROOT/app/src/main/kotlin/com/otto/launcher/FrostedSheet.kt" > /dev/null \
  || fail "FrostedSheet.kt has no fullBleed variant — the sheets (D99) are still all floating cards"
grep -F 'RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/FrostedSheet.kt" > /dev/null \
  || fail "FrostedSheet.kt has no top-only rounded corners — the full-bleed sheet (D99) still has bottom corners"
# P4.13: the bleed is requiredWidth + offset, NOT negative
# padding — the P4.11 (-12).dp / (-1).dp padding crashed every
# fullBleed sheet on open ("Padding must be non-negative", three
# crash reports 2026-12-02). Gate 35 guards against the literals
# returning.
grep -F 'requiredWidth(maxWidth + 24.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/FrostedSheet.kt" > /dev/null \
  || fail "FrostedSheet.kt has no side bleed — the sheet (D99) still shows left/right lines"
grep -F '.offset(y = 1.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/FrostedSheet.kt" > /dev/null \
  || fail "FrostedSheet.kt has no flush bottom — the sheet (D99) still shows a bottom line"
FULLBLEED_HOME="$(grep -c 'fullBleed = true' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" || true)"
[ "$FULLBLEED_HOME" = 0 ] \
  || fail "HomeMenu.kt passes fullBleed = true $FULLBLEED_HOME times (want 0 — F27 made the home menu a popup, D99 no longer applies) — the home menu is still a full-bleed sheet"
FULLBLEED_PICKERS="$(grep -c 'fullBleed = true' "$ROOT/app/src/main/kotlin/com/otto/launcher/AssignmentPicker.kt" || true)"
[ "$FULLBLEED_PICKERS" = 3 ] \
  || fail "AssignmentPicker.kt passes fullBleed = true $FULLBLEED_PICKERS times (want 3) — an assignment picker (D99) is not full-bleed"
# P5.3 (items 9, 11): D99 extends to two more sheets by Robert's
# decision — the folder-name dialog (DrawerFolders.kt) and the rail
# tile menu (Rail.kt) are full-bleed now. DrawerFolders.kt must hold
# exactly two fullBleeds (the name dialog and the delete dialog —
# P5.10 card audit); its other sheets stay floating cards. Rail.kt
# is not in this loop — its full-bleed sheet is gated by 43(j).
# P5.10 card audit: D99 extends to the icon-change sheets
# (ChangeIcon.kt, both sheets) and the icon-pack picker
# (IconPackPicker.kt) — the old ban on fullBleed there is gone;
# gate 50(f) asserts the new form.
FULLBLEED_FOLDERS="$(grep -c 'fullBleed = true' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerFolders.kt" || true)"
[ "$FULLBLEED_FOLDERS" = 2 ] \
  || fail "DrawerFolders.kt passes fullBleed = true $FULLBLEED_FOLDERS times (want 2) — only the folder-name dialog (P5.3 item 9) and the delete dialog (P5.10 card audit) are full-bleed there"
echo "ok: the home menu + all three assignment pickers are full-bleed bottom panels (D99)"
# D100: the rail re-hides after 5s of idleness only — the countdown
# observes scroll state and touch activity, and the 4s timer is gone.
grep -F 'delay(5000L)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt has no 5000 ms delay — the rail (D100) still re-hides after 6s"
if grep -q 'delay(4000L)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt"; then
  fail "Rail.kt still has the 4000 ms delay — the rail (D100) still re-hides after 4s"
fi
grep -F 'listState.isScrollInProgress' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt never reads isScrollInProgress — the rail (D100) still hides while scrolling"
grep -F 'railInteracting' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt has no interaction flag — the rail (D100) still hides while touched"
grep -F 'awaitPointerEvent()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt has no pointer observer — the rail (D100) cannot see touch activity"
echo "ok: the rail re-hides after 5s of idleness only, never while touched or scrolled (D100)"
# (c) Version: the shipped APK must be the P4.11 build (same BADGING
# captured in gate 10 — re-grepped here so gate 34 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 35. P4.12 D99 crash fix + drag smoothness + install/uninstall refresh + D101 + D102/D103 =="
# Gate 35: P4.12 — the D99 crash is fixed (no negative padding in
# FrostedSheet.kt — the bleed is requiredWidth + offset); the drag follows
# the finger (the dragged cell's centre comes from the grid's layout
# info, not from onGloballyPositioned, which fed the cell's own
# translation back into the centre); installs/uninstalls refresh
# the drawer (package-change receiver); the Lock screen action
# locks via Accessibility first (D101); the rail + replaces the
# down-arrow (D102) and the scroll pill + edge fades show only when
# the rail scrolls (D103).
# (a) The new symbol in the dex: the OttoLockAccessibilityService
# class (plain `strings` proves it — the name occurs nowhere in
# the P4.11 dex).
# Discrimination: every part MUST fail on the P4.11 APK/source
# and pass on P4.12.
FOUND_P412=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep "OttoLockAccessibilityService" > /dev/null; then FOUND_P412="$dex"; break; fi
done
[ -n "$FOUND_P412" ] || fail "no classes*.dex contains \"OttoLockAccessibilityService\" — the Lock screen service (D101) is not in the APK"
echo "ok: $(basename "$FOUND_P412") contains \"OttoLockAccessibilityService\" (the Lock screen AccessibilityService)"
# (b) Source wiring.
# D99 crash guard: FrostedSheet.kt contains NO negative padding
# literal — the P4.11 (-12).dp / (-1).dp padding crashed every
# fullBleed sheet on open ("Padding must be non-negative") — and
# the bleed is requiredWidth + offset instead.
if grep -q '(-12).dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/FrostedSheet.kt"; then
  fail "FrostedSheet.kt still contains (-12).dp — the negative padding (D99 crash) is back"
fi
if grep -q '(-1).dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/FrostedSheet.kt"; then
  fail "FrostedSheet.kt still contains (-1).dp — the negative padding (D99 crash) is back"
fi
grep -F 'requiredWidth(maxWidth + 24.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/FrostedSheet.kt" > /dev/null \
  || fail "FrostedSheet.kt has no requiredWidth(maxWidth + 24.dp) — the side bleed (D99) is gone"
grep -F '.offset(y = 1.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/FrostedSheet.kt" > /dev/null \
  || fail "FrostedSheet.kt has no .offset(y = 1.dp) — the flush bottom (D99) is gone"
echo "ok: no negative padding in FrostedSheet.kt; the bleed is requiredWidth + offset (D99 crash fix)"
# Drag smoothness: the dragged cell's centre comes from the grid's
# layout info (the PLACEMENT offset — animateItem moves it, the
# cell's own graphicsLayer translation never touches it), not from
# onGloballyPositioned + localBoundingBoxOf, which fed the cell's
# own translation back into the centre and collapsed the drawn
# translation to ~0 (P4.11 item 1: the icon sat at slot centres
# and jumped on swaps).
# (P4.12 fix 3: the grep must be the drag-centre local itself —
# plain 'layoutInfo.visibleItemsInfo' already occurs in P4.11's
# itemAt + auto-scroll, so it does not discriminate.)
grep -F 'val dragCellCenter: Offset? = if (isDragging)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no layout-info dragCellCenter local — the dragged cell's centre (drag fix) is not the layout centre"
if grep -q 'dragCellCenter = gridCoords' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt"; then
  fail "Drawer.kt still feeds the cell's visual centre back into dragCellCenter — the feedback loop (drag fix) is back"
fi
echo "ok: the dragged cell's centre comes from the grid layout info, with no feedback write (drag fix)"
# Install/uninstall refresh: a package-change receiver bumps the
# reload trigger and the drawer load keys on it.
grep -F 'ACTION_PACKAGE_ADDED' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no package-added receiver — a new install (refresh) never appears"
grep -F 'ACTION_PACKAGE_REMOVED' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no package-removed receiver — an uninstalled app (refresh) stays until restart"
grep -F 'addDataScheme("package")' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never scopes the receiver to the package scheme — the receiver (refresh) never fires"
# P5.22 (D145): the drawer load also keys on labelVersion, so a
# rename re-resolves the list at once.
grep -F 'LaunchedEffect(packVersion, packageVersion, labelVersion)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt drawer load does not key on packageVersion + labelVersion — installs/uninstalls (refresh) / renames never reload the drawer"
echo "ok: the package-change receiver reloads the drawer on install/uninstall/replace (refresh); a rename reloads it too"
# D101: the Lock screen AccessibilityService, tried first, with
# Device Admin as fallback and Accessibility settings as the
# prompt when neither is set up.
grep -F 'OttoLockAccessibilityService' "$ROOT/app/src/main/AndroidManifest.xml" > /dev/null \
  || fail "AndroidManifest.xml has no OttoLockAccessibilityService entry — the Lock screen service (D101) is not declared"
grep -F 'android.accessibilityservice.AccessibilityService' "$ROOT/app/src/main/AndroidManifest.xml" > /dev/null \
  || fail "AndroidManifest.xml service entry has no AccessibilityService intent-filter — the service (D101) never binds"
[ -f "$ROOT/app/src/main/res/xml/accessibility_lock_service.xml" ] \
  || fail "res/xml/accessibility_lock_service.xml is missing — the Lock screen service (D101) has no config"
grep -F 'GLOBAL_ACTION_LOCK_SCREEN' "$ROOT/app/src/main/kotlin/com/otto/launcher/Assignments.kt" > /dev/null \
  || fail "Assignments.kt never performs GLOBAL_ACTION_LOCK_SCREEN — the Lock screen action (D101) does not try Accessibility first"
grep -F 'OttoLockAccessibilityService.lockScreen()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Assignments.kt" > /dev/null \
  || fail "Assignments.kt never calls OttoLockAccessibilityService.lockScreen() — the Lock screen action (D101) does not try the service"
grep -F 'ACTION_ACCESSIBILITY_SETTINGS' "$ROOT/app/src/main/kotlin/com/otto/launcher/Assignments.kt" > /dev/null \
  || fail "Assignments.kt never opens Accessibility settings — the Lock screen action (D101) does not prompt when nothing is set up"
echo "ok: the Lock screen AccessibilityService is declared and tried first, Device Admin falls back, Accessibility settings prompt (D101)"
# D102/D103: the rail add indicator is a + (gone at 15 apps) and
# the scroll pill + edge fades show only when the rail scrolls.
grep -F 'Text(text = "+",' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt has no + add indicator — the rail (D102) still shows the down-arrow"
if grep -q 'Text(text = "▼"' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt"; then
  fail "Rail.kt still has the down-arrow add indicator — the rail (D102) was not changed to +"
fi
grep -F 'apps.size < MAX_RAIL_APPS' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt does not derive the + visibility from the count — the + (D102) does not hide at 15 apps"
grep -F 'RailScrollPill' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt has no RailScrollPill — the rail (D103) has no scroll indicator"
grep -F 'apps.size > 5' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt does not gate the pill on more than 5 apps — the scroll pill (D103) shows when the rail does not scroll"
grep -F 'canScrollBackward' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt never reads canScrollBackward — the top edge fade (D103) is missing"
grep -F 'canScrollForward' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt never reads canScrollForward — the bottom edge fade (D103) is missing"
echo "ok: the rail + hides at 15 apps, the scroll pill shows only above 5 apps, the edge fades track the scroll (D102/D103)"
# (c) Version: the shipped APK must be the P4.12 build (same BADGING
# captured in gate 10 — re-grepped here so gate 35 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 36. P4.13 D99 sides + D100 revised + D104 pill + D105 dock hide + D106 onboarding lock step =="
# Gate 36: P4.13 — the five items from the P4.12 device checklist.
# (a) No new symbol in the dex — the checks are source greps, each
# targeting the specific new symbol (a shared API would not
# discriminate: plain `layoutInfo.visibleItemsInfo` already occurs
# in the old build, and `ACTION_APPLICATION_DETAILS_SETTINGS`
# already occurs as the API<30 fallback in openAllFilesAccessSettings).
# (b) Source wiring.
# D99 sides: the bleed is requiredWidth + offset, NOT width +
# offset. Modifier.width() coerces the requested size into the
# parent's constraints, so the P4.12 card rendered at exactly screen
# width and the sheet's side borders sat at the screen edges
# (Robert's screenshot: x≈2 and x≈910 on a 912px-wide screen) —
# the bleed never happened. Modifier.requiredWidth() does not
# coerce. Gate 35 greps the width literal and passed while the
# render was wrong — this gate greps the required form, and guards
# the width form's return (the guard greps `.width(` WITH the
# leading dot AND with -F: `requiredWidth(` contains the substring
# `width(` but not `.width(`, and without -F the regex dot would
# match the `d` in `requiredWidth` and the guard would always fail).
grep -F 'requiredWidth(maxWidth + 24.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/FrostedSheet.kt" > /dev/null \
  || fail "FrostedSheet.kt has no requiredWidth(maxWidth + 24.dp) — the side bleed (D99) still coerces to screen width"
if grep -F -q '.width(maxWidth + 24.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/FrostedSheet.kt"; then
  fail "FrostedSheet.kt still has .width(maxWidth + 24.dp) — the side bleed (D99) still coerces to screen width"
fi
grep -F '.offset(y = 1.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/FrostedSheet.kt" > /dev/null \
  || fail "FrostedSheet.kt has no .offset(y = 1.dp) — the flush bottom (D99) is gone"
echo "ok: the side bleed is requiredWidth + offset, the width form is gone (D99 sides)"
# D100 REVISED: the rail re-hides after 5s of idleness only (was
# 6s — Robert tested 6s on device and said 5s); the
# never-while-interacting half is unchanged.
grep -F 'delay(5000L)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt has no 5000 ms delay — the rail (D100) still re-hides after 6s"
if grep -q 'delay(6000L)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt"; then
  fail "Rail.kt still has the 6000 ms delay — the rail (D100) still re-hides after 6s"
fi
echo "ok: the rail re-hides after 5s of idleness only (D100 revised)"
# D104: the scroll pill is 14x24dp with a fixed 3x6dp thumb inset
# 3dp from the inside top and bottom edges, so it never touches
# them and never moves outside the pill; the pill uses the rail
# tiles' corner treatment; when pill and + both show (6–14 apps)
# the pair shifts right by 3.dp so the visible space between the
# pill and the + glyph is centred on the rail's vertical centreline
# (P4.14: the (pill+gap)/2 formula centred the invisible layout
# gap and overshot ~7dp on device).
grep -F 'val trackHeight = 24.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt pill is not 24dp tall — the scroll pill (D104) is still 28dp"
grep -F 'val thumbHeight = 6.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt thumb is not a fixed 6dp tall — the scroll thumb (D104) still scales with the visible fraction"
grep -F 'val thumbOffset = 3.dp + (trackHeight - thumbHeight - 6.dp) * scrollFraction' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt thumb travel is not inset 3dp — the scroll thumb (D104) still touches the inside edges"
grep -F '.width(3.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt thumb is not 3dp wide — the scroll thumb (D104) is still 4dp"
grep -F 'val pillShape = tileShape' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt pill does not use the rail tiles' corner treatment — the scroll pill (D104) is still a bare scrollbar shape"
grep -F 'val pairShift = if (apps.size > 5 && apps.size < MAX_RAIL_APPS) 3.dp else 0.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt pair shift is not 3.dp — the pill/+ pair (D104) still overshoots right of the icons' centre"
grep -F '.offset(x = pairShift)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt never applies the pair shift — the pill/+ pair (D104) does not shift"
echo "ok: the scroll pill is 14x24dp with a fixed 3x6dp thumb inset 3dp, the pair shifts 3.dp so the visible gap is centred (D104)"
# D105: the dock hides while any full-bleed sheet is open over
# home — any assignment picker. P106 (F26): the gate reads the
# sheet-only set (fullBleedSheetOpen minus the floating popups and
# the home menu, a popup since F27). The floating-card sheets
# (ChangeIcon, folder name/delete) keep the dock visible by design.
# P5.1 (D32): the same gate also hides the dock on the settled feed
# page, so its invisible buttons cannot eat taps meant for the feed.
grep -F 'val fullBleedSheetOpen = pickerSlot != null ||' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no full-bleed-sheet condition — the dock (D105) stays visible under a sheet"
grep -F 'if (!sheetOnlyOpen && !feedSettled) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never gates the dock on the sheet-only set — the dock (D105) still shows under a sheet"
echo "ok: the dock hides while any full-bleed sheet is open (D105/F26) and on the settled feed page (D32)"
# D106: onboarding gains an optional, skippable lock-setup step —
# restricted settings first (the app-info page), then the
# Accessibility toggle; it advances on any result and never traps
# the user. The just-in-time prompt in tryLockScreen stays.
# P5.20: the gate line gains || needsPermissions (the step-3
# permissions step, D44/D50) — the old three-condition literal
# moved with the build, not deleted.
grep -F 'val needsLock = !OttoLockAccessibilityService.isConnected' "$ROOT/app/src/main/kotlin/com/otto/launcher/MainActivity.kt" > /dev/null \
  || fail "MainActivity.kt has no lock-step condition — onboarding (D106) never offers the lock setup"
grep -F 'if (!isOnboardingShown(this) && (needsDefault || needsFiles || needsLock || needsPermissions)) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/MainActivity.kt" > /dev/null \
  || fail "MainActivity.kt onboarding gate ignores the lock or permissions step — onboarding (D106/D44/D50) never shows it"
grep -F 'val lockStage = remember { mutableStateOf(0) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/MainActivity.kt" > /dev/null \
  || fail "MainActivity.kt has no lock stage — the lock step (D106) has no restricted-settings stage"
grep -F 'fun appInfoSettingsIntent(context: Context): Intent' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt has no app-info intent — the lock step (D106) cannot open the restricted-settings toggle"
grep -F 'fun accessibilitySettingsIntent(context: Context): Intent' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt has no Accessibility intent — the lock step (D106) cannot open the Accessibility toggle"
grep -F 'onSkipLock' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt lock step has no skip — the lock step (D106) traps the user"
grep -F 'onAllowRestricted' "$ROOT/app/src/main/kotlin/com/otto/launcher/MainActivity.kt" > /dev/null \
  || fail "MainActivity.kt never wires the restricted-settings button — the lock step (D106) cannot advance"
grep -F 'onEnableAccessibility' "$ROOT/app/src/main/kotlin/com/otto/launcher/MainActivity.kt" > /dev/null \
  || fail "MainActivity.kt never wires the Accessibility button — the lock step (D106) cannot advance"
echo "ok: onboarding gains the optional, skippable lock-setup step (D106)"
# (c) Version: the shipped APK must be the P4.13 build (same BADGING
# captured in gate 10 — re-grepped here so gate 36 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 37. P4.14 D106 rework + D99 corners + home-menu card position + D104 pair shift + thumb + D107 lone pill =="
# Gate 37: P4.14 — the six items from the P4.13 device checklist.
# (a) D106 rework: the lock step is three stages in the order
# Android requires — the Accessibility attempt FIRST (that blocked
# attempt is what makes the "Allow restricted settings" option
# appear in App info), then App info, then the Accessibility
# toggle. It advances when Otto returns to the foreground
# (ON_RESUME), not on a launcher result — the result never came
# back from Settings' App-info page (Robert's video: two trips to
# App info, still stage 0 at 10 s). The just-in-time prompt in
# tryLockScreen guides the whole path with a toast.
# Three explicit stages in Onboarding.kt (P4.13 had two: stage 0
# plus an else).
grep -F 'else if (lockStage == 1) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt has no lock stage 1 — the lock step (D106) is still two stages in the wrong order"
grep -F 'text = "First, try switching Otto on"' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt stage 0 is not the Accessibility attempt — the lock step (D106) still sends the user to App info first"
grep -F 'tap the three-dot menu at the top right' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt stage 1 does not name the three-dot menu — the lock step (D106) cannot guide the restricted-settings toggle"
grep -F 'text = "Switch Otto on"' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt has no final Accessibility stage — the lock step (D106) never switches Otto on"
# The stage-0 text must not still claim restricted settings come first.
if grep -F -q 'Android asks you to allow restricted settings for Otto first' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt"; then
  fail "Onboarding.kt still says restricted settings come first — the lock step (D106) is still backwards"
fi
# Foreground-return advance in MainActivity.kt (the launcher-result
# advance is gone — grep the launcher name, not the shared
# rememberLauncherForActivityResult the default step still uses).
grep -F 'LifecycleEventObserver' "$ROOT/app/src/main/kotlin/com/otto/launcher/MainActivity.kt" > /dev/null \
  || fail "MainActivity.kt has no lifecycle observer — the lock step (D106) still waits on a launcher result"
grep -F 'Lifecycle.Event.ON_RESUME' "$ROOT/app/src/main/kotlin/com/otto/launcher/MainActivity.kt" > /dev/null \
  || fail "MainActivity.kt never observes ON_RESUME — the lock step (D106) has no foreground-return advance"
grep -F 'pendingLockReturn' "$ROOT/app/src/main/kotlin/com/otto/launcher/MainActivity.kt" > /dev/null \
  || fail "MainActivity.kt has no pending-return flag — the lock step (D106) advances on every resume, not just after a stage"
if grep -q 'lockStepLauncher' "$ROOT/app/src/main/kotlin/com/otto/launcher/MainActivity.kt"; then
  fail "MainActivity.kt still has the lock-step launcher — the lock step (D106) still waits on a result that never comes back"
fi
# Just-in-time prompt guides the whole path.
grep -F "allow restricted settings in Otto's App info" "$ROOT/app/src/main/kotlin/com/otto/launcher/Assignments.kt" > /dev/null \
  || fail "Assignments.kt tryLockScreen has no whole-path guidance — the just-in-time prompt (D106) dead-ends at the denial"
echo "ok: the lock step is three stages in Android's order and advances on return to the foreground (D106 rework)"
# (b) D99 corners: the top corner radius must EXCEED the bleed —
# a radius equal to the bleed completes exactly at the screen edge
# and reads as square (Robert's P4.13 device check). Both values
# are derived from the source and compared numerically, not
# hardcoded as a pair.
RADIUS="$(grep -oPm1 'topStart = \K[0-9]+' "$ROOT/app/src/main/kotlin/com/otto/launcher/FrostedSheet.kt")"
EXTRA="$(grep -oPm1 'requiredWidth\(maxWidth \+ \K[0-9]+' "$ROOT/app/src/main/kotlin/com/otto/launcher/FrostedSheet.kt")"
BLEED=$((EXTRA / 2))
[ -n "$RADIUS" ] && [ -n "$EXTRA" ] && [ "$RADIUS" -gt "$BLEED" ] \
  || fail "FrostedSheet.kt top radius ($RADIUS) does not exceed the bleed ($BLEED) — the top corners (D99) still read as square"
if grep -q 'The 12dp bleed equals the top' "$ROOT/app/src/main/kotlin/com/otto/launcher/FrostedSheet.kt"; then
  fail "FrostedSheet.kt still claims the 12dp bleed equals the corner radius — the D99 corner fix is not in"
fi
echo "ok: the top corner radius ($RADIUS dp) exceeds the bleed ($BLEED dp) (D99 corners)"
# (c) Home-menu card position (D99) — SUPERSEDED by P106 (F27):
# the home menu is a FloatingMenuShell popup now, not a card, so
# there is no card bottom and no 32dp Settings-row padding. The
# popup is placed by the shell; the card padding must be gone.
grep -F 'FloatingMenuShell(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null \
  || fail "HomeMenu.kt has no FloatingMenuShell — the home menu (F27) is not a popup"
if grep -F -q 'bottom = 32.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt"; then
  fail "HomeMenu.kt still has the 32dp card bottom padding — the home-menu card (D99) was not replaced by the popup"
fi
echo "ok: the home menu is a floating popup (F27), the D99 card padding is gone"
# (d) D104 pair shift: 3.dp (derived from the + glyph's width —
# half the glyph minus 2dp), and the old (pill+gap)/2 formula gone.
grep -F 'val pairShift = if (apps.size > 5 && apps.size < MAX_RAIL_APPS) 3.dp else 0.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt pair shift is not 3.dp — the pill/+ pair (D104) still overshoots right of the icons' centre"
if grep -F -q '(14.dp + s.mock(6)) / 2' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt"; then
  fail "Rail.kt still has the (pill+gap)/2 pair-shift formula — the pair (D104) still centres the invisible layout gap"
fi
echo "ok: the pill/+ pair shifts 3.dp so the visible gap is centred (D104 pair shift)"
# (e) D104 thumb: continuous tracking (the first visible item's
# partial scroll offset) driven DIRECTLY — no easing. P4.15: the
# P4.14 150ms ease lagged the finger (it restarted every
# recomposition) and covered any jump in a fixed 150ms, so the thumb
# zipped top-to-bottom. Robert's direction: accurately synced with
# the slide.
grep -F 'firstVisibleItemScrollOffset' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt thumb ignores the partial scroll offset — the thumb (D104) still jumps per item"
grep -F 'val scrollFraction = rawFraction' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt thumb is not driven directly off the scroll state — the thumb (D104) still lags the slide"
# P5.10 rail wiggle uses animateFloatAsState in railWiggleAngle, so
# the ban is scoped to the thumb function RailScrollPill, not the
# file: the thumb itself must still be direct-driven.
if sed -n '/private fun RailScrollPill/,/^}/p' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" | grep -F -q 'animateFloatAsState'; then
  fail "Rail.kt thumb still uses animateFloatAsState — the thumb (D104) still lags the slide"
fi
if grep -F -q 'FastOutSlowInEasing' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt"; then
  fail "Rail.kt still has the thumb easing — the thumb (D104) still lags the slide"
fi
if grep -F -q 'val scrollFraction = (listState.firstVisibleItemIndex.toFloat() / maxIndex.toFloat())' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt"; then
  fail "Rail.kt still has the integer-only scroll fraction — the thumb (D104) still jumps per item"
fi
echo "ok: the thumb tracks continuously and is driven directly off the slide (D104 thumb)"
# (f) D107: the lone pill stays centred at 15 apps — the pair shift
# is 0.dp when the + is gone (the `else 0.dp` in the single-line
# form above), and the single-child row stays centred.
grep -F 'apps.size < MAX_RAIL_APPS) 3.dp else 0.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt pair shift has no 0.dp branch at 15 apps — the lone pill (D107) no longer stays centred"
echo "ok: the lone pill stays centred at 15 apps (D107)"
# (g) Version: the shipped APK must be the P4.14 build (same BADGING
# captured in gate 10 — re-grepped here so gate 37 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 38. P4.15 D99 corners larger + home-menu card taller + thumb direct drive + alphabet slider + D108 letter-switch haptic =="
# Gate 38: P4.15 \u2014 the five items from the P4.14 device checklist
# plus the drawer findings.
# (a) D99 corners: the top corner radius is 32dp (was 24dp) \u2014
# Robert's P4.14 check: "Corners should be more rounded a little
# larger". The numeric radius-vs-bleed check is gate 37(b); this
# gate pins the literal.
grep -F 'RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/FrostedSheet.kt" > /dev/null \
  || fail "FrostedSheet.kt top corner radius is not 32dp \u2014 the corners (D99) are still 24dp"
if grep -F -q 'RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/FrostedSheet.kt"; then
  fail "FrostedSheet.kt still has the 24dp top corner radius \u2014 the corners (D99) are still 24dp"
fi
echo "ok: the top corner radius is 32dp (D99 corners)"
# (b) Home-menu card position (D99) — SUPERSEDED by P106 (F27):
# the home menu is a FloatingMenuShell popup now, not a card, so
# there is no card bottom and no 32dp Settings-row padding. The
# popup is placed by the shell; the card padding must be gone.
grep -F 'FloatingMenuShell(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null \
  || fail "HomeMenu.kt has no FloatingMenuShell — the home menu (F27) is not a popup"
if grep -F -q 'bottom = 32.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt"; then
  fail "HomeMenu.kt still has the 32dp card bottom padding — the home-menu card (D99) was not replaced by the popup"
fi
echo "ok: the home menu is a floating popup (F27), the D99 card padding is gone"
# (c) D104 thumb: direct drive \u2014 the fraction is read straight off
# the scroll state every recomposition, no easing, so the thumb is
# accurately synced with the slide (Robert's direction).
grep -F 'val scrollFraction = rawFraction' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt thumb is not driven directly off the scroll state \u2014 the thumb (D104) still lags the slide"
# P5.10 rail wiggle uses animateFloatAsState in railWiggleAngle, so
# the ban is scoped to the thumb function RailScrollPill, not the
# file: the thumb itself must still be direct-driven.
if sed -n '/private fun RailScrollPill/,/^}/p' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" | grep -F -q 'animateFloatAsState'; then
  fail "Rail.kt thumb still uses animateFloatAsState \u2014 the thumb (D104) still lags the slide"
fi
if grep -F -q 'FastOutSlowInEasing' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt"; then
  fail "Rail.kt still has the thumb easing \u2014 the thumb (D104) still lags the slide"
fi
grep -F 'firstVisibleItemScrollOffset' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt thumb ignores the partial scroll offset \u2014 the thumb (D104) still jumps per item"
grep -F 'val thumbOffset = 3.dp + (trackHeight - thumbHeight - 6.dp) * scrollFraction' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt thumb travel is not inset 3dp \u2014 the scroll thumb (D104) still touches the inside edges"
echo "ok: the thumb is driven directly off the slide, travel inset 3dp (D104 thumb)"
# (d) Alphabet slider (D5 refinement): P4.16 \u2014 the strip is back
# to its P4.14 width and height (horizontal padding 4dp, line-height
# 17sp) with the bigger 13sp letters kept, now 4dp from the edge (P104 F19) \u2014
# never touching the right edge, never impeding on the icons.
grep -F '.padding(end = 4.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt slider is not 4dp from the panel edge \u2014 the alphabet slider still sits 2dp in (P104 F19: 2dp reads as touching)"
grep -F '.padding(horizontal = 4.dp, vertical = 6.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt slider strip is not back to the P4.14 width \u2014 the alphabet slider is still too wide"
grep -F -A1 'fontSize = 13.sp' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" | grep -F 'lineHeight = 17.sp' > /dev/null \
  || fail "Drawer.kt slider letters are not 13sp/17sp \u2014 the alphabet slider is still too tall"
echo "ok: the alphabet slider is back to its P4.14 width and height with the bigger 13sp letters, 4dp from the edge (D5 refinement, P104 F19)"
# (e) D108: a very light, very faint haptic with NO sound as the
# letters switch. Second exception to D37 (after D90's latch tick).
grep -F 'Haptics.playLetterSwitch()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt never plays the letter-switch tick \u2014 the slider (D108) is silent"
grep -F 'lastSliderLetter' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no letter-switch dedup \u2014 the slider (D108) would buzz on every drag event"
grep -q 'fun playLetterSwitch' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" > /dev/null \
  || fail "Haptics.kt has no playLetterSwitch \u2014 the letter-switch tick (D108) is not built"
grep -F 'PRIMITIVE_TICK, 0.37f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" > /dev/null \
  || fail "playLetterSwitch is not a 0.37f tick \u2014 the letter-switch tick (D108) is still 0.35f"
if sed -n '/fun playLetterSwitch/,/^    }/p' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" | grep 'ClickSound' > /dev/null; then
  fail "playLetterSwitch plays a click sound \u2014 the letter-switch tick (D108) is haptic-only"
fi
echo "ok: the letter-switch tick is a very faint 0.37f tick with no sound, once per switch (D108)"
# (f) D107: the lone pill stays centred at 15 apps.
grep -F 'apps.size < MAX_RAIL_APPS) 3.dp else 0.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt pair shift has no 0.dp branch at 15 apps \u2014 the lone pill (D107) no longer stays centred"
echo "ok: the lone pill stays centred at 15 apps (D107)"
# (g) Version: the shipped APK must be the P4.15 build (same BADGING
# captured in gate 10 \u2014 re-grepped here so gate 38 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 39. P4.16 alphabet slider width + height back to P4.14 (letters kept 13sp) + D108 tick slightly stronger =="
# Gate 39: P4.16 \u2014 the two findings from the P4.15 device checklist
# (items 4 + 5 pass with findings).
# (a) Slider width: horizontal padding back to 4dp (was 5dp) \u2014 the
# strip is back to its P4.14 width. The end padding is 4dp now (P104 F19 — the
# 2dp form read as touching).
grep -F '.padding(horizontal = 4.dp, vertical = 6.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt slider strip is not back to the P4.14 width \u2014 the alphabet slider is still too wide"
if grep -F -q '.padding(horizontal = 5.dp, vertical = 6.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt"; then
  fail "Drawer.kt slider strip still has the 5dp horizontal padding \u2014 the alphabet slider is still too wide"
fi
grep -F '.padding(end = 4.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt slider is not 4dp from the panel edge \u2014 the alphabet slider moved back to 2dp from the edge (P104 F19)"
echo "ok: the alphabet slider is back to its P4.14 width, 4dp from the edge (P104 F19)"
# (b) Slider height: line-height back to 17sp with the 13sp letters
# kept \u2014 the strip height is 26 x line-height + 2 x vertical
# padding, so 17sp restores the P4.14 height exactly.
grep -F -A1 'fontSize = 13.sp' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" | grep -F 'lineHeight = 17.sp' > /dev/null \
  || fail "Drawer.kt slider letters are not 13sp/17sp \u2014 the alphabet slider height is still the taller P4.15 form"
if grep -F -q 'lineHeight = 19.sp' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt"; then
  fail "Drawer.kt slider still has the 19sp line-height \u2014 the alphabet slider is still too tall"
fi
echo "ok: the alphabet slider letters stay 13sp with the P4.14 height (17sp line-height)"
# (c) D108 tick: slightly stronger, 0.37f (was 0.35f) \u2014 still very
# faint, still below every dock tick and the 0.40f latch, still
# haptic-only with NO sound, still once per letter switch.
# P101 (D108 refinement): 0.35f -> 0.37f, still below the latch.
grep -F 'PRIMITIVE_TICK, 0.37f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" > /dev/null \
  || fail "playLetterSwitch is not a 0.37f tick \u2014 the letter-switch tick (D108) is still 0.35f"
if grep -F -q 'PRIMITIVE_TICK, 0.35f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt"; then
  fail "Haptics.kt still has the 0.35f letter-switch tick \u2014 the tick (D108) is still too faint"
fi
grep -F 'Haptics.playLetterSwitch()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt never plays the letter-switch tick \u2014 the slider (D108) is silent"
grep -F 'lastSliderLetter' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no letter-switch dedup \u2014 the slider (D108) would buzz on every drag event"
if sed -n '/fun playLetterSwitch/,/^    }/p' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" | grep 'ClickSound' > /dev/null; then
  fail "playLetterSwitch plays a click sound \u2014 the letter-switch tick (D108) is haptic-only"
fi
echo "ok: the letter-switch tick is a slightly stronger 0.37f tick with no sound, once per switch (D108)"
# (d) Version: the shipped APK must be the P4.16 build (same BADGING
# captured in gate 10 \u2014 re-grepped here so gate 39 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 40. P5 home canvas (D23/D45/D46/D52 canvas half/D56/D57/D61/D65/D66/D68/D69/D72 refined/D73) =="
# Gate 40: P5 — the home canvas. The dex checks prove the new code is
# IN the APK (the names exist only in P5, never in P4.16); the source
# checks pin the specific new forms (a shared API would not
# discriminate — e.g. plain `layoutInfo.visibleItemsInfo` already
# occurs in the old build, and `animateItem` already occurs in the
# drawer). Discrimination: every part MUST fail on the P4.16
# APK/source and pass on P5.
# (a) The canvas itself: the new composable + store in the dex, the
# Rust canvas store, the pager (home + one extra page, D46, plus the
# feed page when it is on — HorizontalPager never loops, D69), the
# first-free-cell placement (D23).
FOUND_CANVAS=""
FOUND_CANVASSTORE=""
FOUND_OTTOCANVAS=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep 'HomeCanvas' > /dev/null; then FOUND_CANVAS="$dex"; fi
  if strings "$dex" | grep 'CanvasStore' > /dev/null; then FOUND_CANVASSTORE="$dex"; fi
  if strings "$dex" | grep 'ottoCanvasAll' > /dev/null; then FOUND_OTTOCANVAS="$dex"; fi
done
[ -n "$FOUND_CANVAS" ] || fail "no classes*.dex references HomeCanvas — the home canvas (D23) is not in the APK"
[ -n "$FOUND_CANVASSTORE" ] || fail "no classes*.dex references CanvasStore — the canvas store (D23) is not in the APK"
[ -n "$FOUND_OTTOCANVAS" ] || fail "no classes*.dex references ottoCanvasAll — the Rust canvas store is not wired"
"$READELF" -sW --dyn-syms "$SO" 2>/dev/null | grep 'otto_canvas_all' > /dev/null \
  || fail "no otto_canvas_all symbol in libotto_core.so — the Rust canvas store (D23) is not exported"
grep -F 'HorizontalPager' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no HorizontalPager — the canvas pages (D46) are not a pager"
grep -F 'pageCount = { 2 + feedOffset }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt pager is not 2 + feedOffset pages — the canvas (D46) must be home + one extra page plus the feed page when on, never a loop (D69)"
grep -F 'initialPage = feedOffset' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt pager does not start on home — the feed page (D32) must sit left of home, not under it"
grep -F 'class CanvasStore' "$ROOT/app/src/main/kotlin/com/otto/launcher/CanvasStore.kt" > /dev/null \
  || fail "CanvasStore.kt has no CanvasStore — the canvas placements (D23) do not persist"
grep -F 'fun firstFreeCell' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no firstFreeCell — canvas placement (D23) has no free-cell rule"
grep -F 'otto_canvas_all' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs has no otto_canvas_all — the Rust canvas store (D23) is missing"
echo "ok: the canvas is in the APK (HomeCanvas + CanvasStore + otto_canvas_all), home + extra (+ feed when on), first-free-cell placement"
# (b) Canvas grid + icon size (D52 canvas half): its own grid setting
# (default 4x4, separate from the drawer), its own icon size.
grep -F 'canvasGridSize' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null \
  || fail "SettingsStore.kt has no canvasGridSize — the canvas grid (D52) has no setting of its own"
grep -F 'Canvas grid size' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no Canvas grid size row — the canvas grid (D52) is not changeable"
grep -F 'Canvas icon size' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no Canvas icon size row — the canvas icons (D52) are not changeable"
grep -F 'fun canvasRows' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no canvasRows — the canvas grid (D52) has no row rule"
echo "ok: the canvas grid (own setting, default 4x4) and canvas icon size are in Settings"
# (c) Per-slot manual icon picks (D56): the Rust slot-icon store, the
# Kotlin store, the slotOverride checked first in the resolver, and
# the per-slot change sheet.
FOUND_SLOTSTORE=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep 'SlotIconStore' > /dev/null; then FOUND_SLOTSTORE="$dex"; break; fi
done
[ -n "$FOUND_SLOTSTORE" ] || fail "no classes*.dex references SlotIconStore — the per-slot icon store (D56) is not in the APK"
grep -F 'otto_slot_icon_get' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs has no otto_slot_icon_get — the Rust slot-icon store (D56) is missing"
grep -F 'class SlotIconStore' "$ROOT/app/src/main/kotlin/com/otto/launcher/IconPack.kt" > /dev/null \
  || fail "IconPack.kt has no SlotIconStore — the per-slot icon picks (D56) do not persist"
grep -F 'slotOverride' "$ROOT/app/src/main/kotlin/com/otto/launcher/IconPack.kt" > /dev/null \
  || fail "IconPack.kt has no slotOverride — the resolver never checks the per-slot pick first (D56)"
grep -F 'SlotChangeIconSheet' "$ROOT/app/src/main/kotlin/com/otto/launcher/ChangeIcon.kt" > /dev/null \
  || fail "ChangeIcon.kt has no SlotChangeIconSheet — a slot's icon (D56) cannot be changed"
echo "ok: per-slot icon picks (D56) — Rust store, Kotlin store, slotOverride first in the resolver, change sheet"
# (d) Rail long-press menu + reorder (D57): the menu in the shared
# floating shell (P101 D157 — the full-bleed sheet is gone), the
# reorder mode in the rail, the live-save in HomeScreen.
FOUND_RAILMENU=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'RailTileMenu' > /dev/null; then FOUND_RAILMENU="$dex"; break; fi
done
[ -n "$FOUND_RAILMENU" ] || fail "no classes*.dex references RailTileMenu — the rail tile menu (D57) is not in the APK"
grep -F 'fun RailTileMenu(' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no RailTileMenu — the rail tile menu (D57) is missing"
if grep -F 'RailTileMenuSheet' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null; then
  fail "Rail.kt still has RailTileMenuSheet — the rail popup is still a full-bleed sheet"
fi
grep -F 'reorderMode' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt has no reorderMode — the rail drag-to-reorder (D57) is missing"
grep -F 'fun saveRailOrder' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no saveRailOrder — the rail reorder (D57) never saves"
grep -F 'onTileMenu' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt has no onTileMenu — a rail long-press never opens the menu (D57)"
echo "ok: the rail long-press menu (Set app / Change icon / Move) and drag-to-reorder with live-save (D57)"
# (e) Pinch overview (D61): the 0.75 pinch-in threshold in HomeScreen
# and the overview sheet in the dex.
FOUND_OVERVIEW=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep 'CanvasOverviewSheet' > /dev/null; then FOUND_OVERVIEW="$dex"; break; fi
done
[ -n "$FOUND_OVERVIEW" ] || fail "no classes*.dex references CanvasOverviewSheet — the pinch overview (D61) is not in the APK"
grep -F 'zoom < 0.75f' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no 0.75 pinch-in threshold — the pinch overview (D61) has no trigger"
echo "ok: the pinch overview (D61) — 0.75 pinch-in, thumbnails + widgets + Settings"
# (f) Layout lock (D65), canvas labels (D66), the page indicator
# (D72 REFINED SIXTH TIME, P5.11 line + slide) and font choice (D73).
# The indicator is a 20x3dp line sliding ±6dp from centre on the
# SETTLED page — the 28x7dp track + 3x3dp square are gone (P5.10
# item 3: the track read as a rail; Robert: back to a line, no
# track/rail, faint shadow behind the line). The 6x3dp line is
# gone too (P5.10 item 4).
grep -F 'fun setLayoutLocked' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null \
  || fail "SettingsStore.kt has no setLayoutLocked — the layout lock (D65) has no setting"
grep -F 'Show app labels on canvas' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no canvas-labels row — the canvas labels (D66) cannot be hidden"
grep -F '.size(width = 20.dp, height = 3.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt page indicator has no 20x3dp line — the indicator (D72 sixth refinement) is not the line"
grep -F 'indicatorLineOffsetPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no indicatorLineOffsetPx — the indicator line (D72 sixth refinement) does not slide"
if grep -F -A1 '.width(28.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" | grep -F '.height(7.dp)' > /dev/null; then
  fail "Canvas.kt still has the 28x7dp track — the indicator (D72) was not rebuilt as a line"
fi
if grep -F '.size(3.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the 3x3dp square — the indicator (D72) was not rebuilt as a line"
fi
if grep -F 'indicatorSquareOffsetPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has indicatorSquareOffsetPx — the indicator square (D72) was not removed"
fi
if grep -F -A1 '.width(6.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" | grep -F '.height(3.dp)' > /dev/null; then
  fail "Canvas.kt still has the 6x3dp page line — the indicator (D72) is not the 20x3dp line"
fi
grep -F 'fun fontFamilyFor' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClockBox.kt" > /dev/null \
  || fail "ClockBox.kt has no fontFamilyFor — the font choice (D73) has no mapping"
grep -F 'fontFamily = fontFamily' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClockBox.kt" > /dev/null \
  || fail "ClockBox.kt never applies the font choice — the clock (D73) ignores it"
echo "ok: layout lock (D65), canvas labels (D66), the 20x3dp sliding line (D72 sixth refinement), font choice (D73)"
# (g) Depth page effect (D68, P5.11 tune): the outgoing page turns
# away (rotationY up to ~35°), scales to ~0.93 and fades to ~0.7,
# with proper perspective (cameraDistance) — the factors in the
# pager's graphicsLayer. The old 0.08f/0.4f factors are gone, and
# the P5.10 tune (-30°, 12x) is gone too (P5.10 item 7: turn/shrink/
# fade right, tilt not perfect).
grep -F '0.07f * absOffset' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no 0.07 scale factor — the page depth effect (D68) does not scale the outgoing page to ~0.93"
grep -F '0.3f * absOffset' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no 0.3 alpha factor — the page depth effect (D68) does not fade the outgoing page to ~0.7"
grep -F 'rotationY = (-35f * pageOffset * sqrt(absOffset)).coerceIn(-30f, 30f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no rotationY turn — the page depth effect (D68) does not turn the outgoing page away"
grep -F 'cameraDistance = 10f * density.density' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no cameraDistance — the page depth effect (D68) has no perspective"
if grep -F '0.08f * absOffset' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the 0.08 scale factor — the page depth effect (D68) is still the old form"
fi
if grep -F '0.4f * absOffset' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the 0.4 alpha factor — the page depth effect (D68) is still the old form"
fi
if grep -F 'rotationY = -30f * pageOffset' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the -30° turn — the page depth effect (D68) is still the P5.10 tune"
fi
if grep -F 'cameraDistance = 12f * density.density' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the 12x camera distance — the page depth effect (D68) is still the P5.10 tune"
fi
echo "ok: the depth page effect (D68) — outgoing turns away ~35°, scales to ~0.93 and fades to ~0.7"
# (h) Add to Home only (D23, P5.2 amendment): the drag-out is OUT —
# the home-menu Add app/Add widget and the drawer's Add to Home
# screen row are the only ways to add. The drag-out detector is
# gone (Drawer.kt must not name onDragOutStart); the menu path stays.
if grep -F 'onDragOutStart' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null; then
  fail "Drawer.kt still has onDragOutStart — the drag-out (D23) was removed in P5.2"
fi
grep -F 'Add to Home screen' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no Add to Home screen row — the guaranteed canvas path (D23) is missing"
echo "ok: no drag-out from the drawer (D23 amendment) + Add to Home screen (D23)"
# (i) Version: the shipped APK must be the P5 build (same BADGING
# captured in gate 10 — re-grepped here so gate 40 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 41. P5.1 Google feed (D32/D58/D59) =="
# Gate 41: P5.1 — the Google feed page. The dex checks prove the new
# code is IN the APK (the names exist only in P5.1, never in P5); the
# source checks pin the specific new forms. Discrimination: every part
# MUST fail on the P5 APK/source and pass on P5.1.
# (a) The feed client: the launcher-side overlay client in the dex,
# the launcherclient overlay interface + the bridge interface, the
# WINDOW_OVERLAY action, and the two companion packages.
FOUND_FEEDCLIENT=""
FOUND_OVERLAY=""
FOUND_IBRIDGE=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'FeedClient' > /dev/null; then FOUND_FEEDCLIENT="$dex"; fi
  if strings "$dex" | grep -F 'com.google.android.libraries.launcherclient.ILauncherOverlay' > /dev/null; then FOUND_OVERLAY="$dex"; fi
  if strings "$dex" | grep -F 'amirz.aidlbridge.IBridge' > /dev/null; then FOUND_IBRIDGE="$dex"; fi
done
[ -n "$FOUND_FEEDCLIENT" ] || fail "no classes*.dex references FeedClient — the feed client (D32) is not in the APK"
[ -n "$FOUND_OVERLAY" ] || fail "no classes*.dex references the launcherclient overlay — the Google overlay interface (D32) is not in the APK"
[ -n "$FOUND_IBRIDGE" ] || fail "no classes*.dex references amirz.aidlbridge.IBridge — the bridge interface (D32) is not in the APK"
grep -F 'com.android.launcher3.WINDOW_OVERLAY' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null \
  || fail "FeedClient.kt has no WINDOW_OVERLAY action — the feed (D32) binds nothing"
grep -F 'com.otto.launcher.feed' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null \
  || fail "FeedClient.kt never names Otto Feed — the companion (D32) is not the first provider"
grep -F 'amirz.aidlbridge' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null \
  || fail "FeedClient.kt never names AIDLBridge — the staged proof (D32) has no second provider"
echo "ok: the feed client is in the APK (FeedClient + overlay + bridge interfaces, WINDOW_OVERLAY, both providers)"
# (b) The overlay call pattern: windowAttached2 for api >= 3 (and
# windowAttached for older), setActivityState for api >= 4, and the
# scroll trio that drives the overlay from the pager.
grep -F 'windowAttached2' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null \
  || fail "FeedClient.kt has no windowAttached2 — the overlay (D32) never gets its window attributes on api >= 3"
grep -F 'setActivityState' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null \
  || fail "FeedClient.kt has no setActivityState — the overlay (D32) never learns the activity state on api >= 4"
grep -F 'fun startScroll' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null \
  || fail "FeedClient.kt has no startScroll — the overlay (D32) never learns a swipe began"
grep -F 'fun setScroll' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null \
  || fail "FeedClient.kt has no setScroll — the pager (D32) never drives the overlay"
grep -F 'fun endScroll' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null \
  || fail "FeedClient.kt has no endScroll — the overlay (D32) never learns a swipe ended"
grep -F 'hasOverlayContent' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null \
  || fail "FeedClient.kt never checks hasOverlayContent — the failure note (D59) has no signal"
echo "ok: the overlay call pattern (windowAttached2, setActivityState, start/set/endScroll, hasOverlayContent)"
# (c) The -1 page (D32/D59): the page itself in the dex, the prompt
# text, the failure note, and the feed toggle in Settings.
FOUND_FEEDPAGE=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'FeedPage' > /dev/null; then FOUND_FEEDPAGE="$dex"; break; fi
done
[ -n "$FOUND_FEEDPAGE" ] || fail "no classes*.dex references FeedPage — the -1 page (D32) is not in the APK"
grep -F 'Open Google Discover' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedPage.kt" > /dev/null \
  || fail "FeedPage.kt has no Open Google Discover action — the prompt (D59) offers no way into the feed"
grep -F 'Otto Feed' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedPage.kt" > /dev/null \
  || fail "FeedPage.kt never names Otto Feed — the prompt (D59) does not explain what to install"
grep -F "The feed didn't load" "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedPage.kt" > /dev/null \
  || fail "FeedPage.kt has no failure note — an empty overlay (D59) shows a blank page"
grep -F 'feedOn' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null \
  || fail "SettingsStore.kt has no feedOn — the feed (D32) has no setting"
grep -F 'fun setFeedOn' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null \
  || fail "SettingsStore.kt has no setFeedOn — the feed (D32) cannot be turned off"
grep -F 'Google Discover feed' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no Google Discover feed row — the feed (D32) is not toggleable"
grep -F '"feedOn"' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs has no feedOn key — the Rust core (D32) rejects the feed setting"
echo "ok: the -1 page (FeedPage + prompt + failure note) and the feed toggle (feedOn, Settings row, Rust key)"
# (d) The pager refactor: the feed offset, the canvas-page mapping,
# the feed progress driving the overlay, and the chrome fading out as
# the feed comes in.
grep -F 'feedOffset' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no feedOffset — the pager (D32) never shifts for the feed page"
grep -F 'val canvasPage' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no canvasPage — the canvas helpers (D23) still read pager pages"
grep -F 'feedContent' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no feedContent — the -1 page (D32) is never rendered"
grep -F 'feedChromeAlpha' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no feedChromeAlpha — the home chrome (D32) never fades for the feed"
grep -F 'feedSettled' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no feedSettled — the chrome (D32) stays tappable over the feed"
grep -F 'overlayScrollChanged' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null \
  || fail "FeedClient.kt never reads overlayScrollChanged — a swipe inside the feed (D32) never brings Otto home"
echo "ok: the pager refactor (feedOffset + canvasPage + feedContent + feedChromeAlpha + feedSettled + overlay scroll-back)"
# (e) The signature lock (D58): the bridge checks the caller's
# certificate against its own, the launcher checks the companion's
# against its own, and both modules sign with the permanent key.
# NOTE: the dex check here is the method name, NOT the signing API:
# androidx.core's PackageInfoCompat already references
# getApkContentsSigners, so that string is in every Otto APK and
# cannot discriminate. bridgeCertMatches is Otto's own method and
# exists only in P5.1.
FOUND_CERTCHECK=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'bridgeCertMatches' > /dev/null; then FOUND_CERTCHECK="$dex"; break; fi
done
[ -n "$FOUND_CERTCHECK" ] || fail "no classes*.dex references bridgeCertMatches — the certificate check (D58) is not in the APK"
grep -F 'apkContentsSigners' "$ROOT/otto-feed/src/main/kotlin/com/otto/launcher/feed/OttoBridge.kt" > /dev/null \
  || fail "OttoBridge.kt has no apkContentsSigners — the bridge (D58) never checks the caller's certificate"
grep -F 'getCallingUid' "$ROOT/otto-feed/src/main/kotlin/com/otto/launcher/feed/OttoBridge.kt" > /dev/null \
  || fail "OttoBridge.kt has no getCallingUid — the bridge (D58) trusts the data URI instead of the UID"
grep -F 'apkContentsSigners' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null \
  || fail "FeedClient.kt has no apkContentsSigners — the launcher (D58) never checks the companion's certificate"
grep -F 'signingConfig = signingConfigs.getByName("otto")' "$ROOT/app/build.gradle.kts" > /dev/null \
  || fail "app/build.gradle.kts never applies the otto signing config — the app (D58) is not signed with the permanent key"
grep -F 'signingConfig = signingConfigs.getByName("otto")' "$ROOT/otto-feed/build.gradle.kts" > /dev/null \
  || fail "otto-feed/build.gradle.kts never applies the otto signing config — the companion (D58) is not signed with the permanent key"
echo "ok: the signature lock (D58) — both sides compare certificates, both modules sign with the permanent key"
# (f) The certificate (D58): the APK must be signed with the permanent
# key. OTTO_CERT_SHA256 comes from the workflow (keytool on the
# keystore, lowercase, no colons); the APK's signer fingerprint must
# equal it exactly. When the variable is unset the gate fails loudly
# — a local run must export it, the workflow always sets it.
[ -n "$OTTO_CERT_SHA256" ] || fail "OTTO_CERT_SHA256 is not set — the permanent-key check (D58) cannot run; export it from the keystore"
APK_CERT_SHA256=$("$APKSIGNER" verify --print-certs "$APK" 2>/dev/null | grep 'SHA-256 digest' | head -1 | awk '{print $NF}' | tr 'A-Z' 'a-z')
[ "$APK_CERT_SHA256" = "$OTTO_CERT_SHA256" ] || fail "the APK is not signed with the permanent Otto key (D58): signer $APK_CERT_SHA256, expected $OTTO_CERT_SHA256"
echo "ok: the APK is signed with the permanent Otto key (D58, cert $APK_CERT_SHA256)"
# (g) Version: the shipped APK must be the P5.1 build (same BADGING
# captured in gate 10 — re-grepped here so gate 41 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 42. P5.2 canvas Move fix (D109/D110/D72 refined again/D23 amendment) =="
# Gate 42: P5.2 — the P5 checklist fix build. The dex checks prove the
# new code is IN the APK (the names exist only in P5.2, never in P5.1);
# the source checks pin the specific new forms. Discrimination: every
# part MUST fail on the P5.1 APK/source and pass on P5.2.
# NOTE (pre-checked 2026-12-03 against the P5.1 APK): `DragOutState`
# occurs 5x in P5.1 classes4.dex (dex-absence discriminates) and
# `canvasWiggleAngle` 0x (dex-presence discriminates), but
# `awaitLongPressOrCancellation` occurs 15x in P5.1 classes.dex
# (referenced by library/other code) — so the widget long-press was
# gated by SOURCE only, never by dex.
# P5.3: (d) was reworked — the Compose detector is gone and the
# View-level WidgetLongPressFrame replaces it. The frame's class name
# discriminates in the dex (0x in the P5.2 APK — pre-checked
# 2026-12-03); the interception itself stays source-gated.
# (a) Move drag — Option A (drawer P4.11/P4.12): the canvas cells
# install NO combinedClickable in move mode. All four cell sites
# (app, folder, placeholder, missing-app) gate on moveMode, and the
# old ungated forms are gone. (The chained-form check is a regex,
# not -F: plain '.combinedClickable(' also matches the NEW
# 'Modifier.combinedClickable(' in the else branches — only a line
# STARTING with '.combinedClickable(' is the old placeholder form.)
MOVE_GATED="$(grep -c -F 'if (moveMode) Modifier' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" || true)"
[ "$MOVE_GATED" = "4" ] || fail "Canvas.kt gates the cell gestures on moveMode at $MOVE_GATED sites, not 4 — the move drag (Option A) is not applied to every cell"
if grep -F 'modifier = Modifier.combinedClickable(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still installs an ungated combinedClickable on a cell — the move-drag race (P5 dead hold) is still open"
fi
if grep -E '^[[:space:]]*\.combinedClickable\(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has a chained .combinedClickable( — the placeholder cell (P5) is not move-gated"
fi
echo "ok: move drag (Option A) — all four canvas cells install no combinedClickable in move mode"
# (b) D109 wiggle in move mode: the wiggle function in the dex and in
# source, applied as rotationZ on the cell.
FOUND_WIGGLE=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'canvasWiggleAngle' > /dev/null; then FOUND_WIGGLE="$dex"; break; fi
done
[ -n "$FOUND_WIGGLE" ] || fail "no classes*.dex references canvasWiggleAngle — the move-mode wiggle (D109) is not in the APK"
grep -F 'fun canvasWiggleAngle' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no canvasWiggleAngle — the wiggle (D109) has no function"
grep -F 'rotationZ = wiggle' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never applies the wiggle as rotationZ — the cells (D109) do not wiggle"
echo "ok: the move-mode wiggle (D109) — canvasWiggleAngle in the dex, applied as rotationZ"
# (c) Empty-spot long-press (D22): the canvas-layer detector — the
# callback exists, HomeScreen wires it to the home menu, and the
# detector itself (detectTapGestures) is in Canvas.kt.
grep -F 'onEmptyCanvasLongPress' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no onEmptyCanvasLongPress — the canvas-layer long-press (D22) is missing"
grep -F 'onEmptyCanvasLongPress = { offset ->' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never wires onEmptyCanvasLongPress to the home menu — the empty-spot long-press (D22/F27) opens nothing (the press Offset is not captured)"
grep -F 'detectTapGestures' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no detectTapGestures — the canvas-layer detector (D22) is missing"
echo "ok: the empty-spot long-press (D22) — canvas-layer detector wired to the home menu"
# (d) Widget long-press (P5.3 rework — the P5.2 Compose-side detector
# is GONE: Compose consume() never reaches the View hierarchy, so the
# widget launched on the same gesture. The long-press is now a
# View-level frame around the host view: WidgetLongPressFrame
# intercepts the long-press and swallows the gesture. The class name
# discriminates in the dex (0x in the P5.2 APK — pre-checked 2026-12-03);
# the interception itself is source-gated (onInterceptTouchEvent is a
# framework symbol, present in library code too).
grep -F 'class WidgetLongPressFrame' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no WidgetLongPressFrame — the widget long-press has no View-level frame"
grep -F 'onInterceptTouchEvent' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no onInterceptTouchEvent — the widget long-press frame intercepts nothing"
grep -F 'longPressEnabled = !moveMode' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never gates the widget long-press frame on move mode — the page drag detector does not own the touch then"
FOUND_FRAME=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'WidgetLongPressFrame' > /dev/null; then FOUND_FRAME="$dex"; break; fi
done
[ -n "$FOUND_FRAME" ] || fail "no classes*.dex references WidgetLongPressFrame — the widget long-press frame (P5.3) is not in the APK"
if grep -F 'awaitLongPressOrCancellation' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has awaitLongPressOrCancellation — the P5.2 Compose-side widget detector was not removed"
fi
if grep -F 'setOnLongClickListener' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has setOnLongClickListener — the widget long-press has two sources (the frame must be the single source)"
fi
echo "ok: the widget long-press — View-level WidgetLongPressFrame (dex + source), Compose detector gone"
# (e) D72 indicator centred (REFINED SIXTH TIME, P5.11 line + slide):
# the OLD slide is gone — no pageIndicatorOffset, no
# animateDpAsState — and the line still stands (gate 40(f) proves
# its size). The P5.11 slide is the line gliding ±6dp from centre
# on the SETTLED page (indicatorLineOffsetPx), not the old offset
# animation.
if grep -F 'pageIndicatorOffset' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has pageIndicatorOffset — the indicator (D72) still slides"
fi
if grep -F 'animateDpAsState' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has animateDpAsState — the indicator (D72) still slides"
fi
echo "ok: the D72 indicator is centred — the old slide offset is gone, the line stands (gate 40(f))"
# (f) Drag-out ABSENT (D23 amendment): no trace in the Kotlin tree
# and no trace in the dex.
if grep -r -F 'DragOutState' "$ROOT/app/src/main/kotlin/" > /dev/null; then
  fail "DragOutState still occurs in the Kotlin tree — the drag-out (D23) was not removed"
fi
if grep -r -F 'placeDragOut' "$ROOT/app/src/main/kotlin/" > /dev/null; then
  fail "placeDragOut still occurs in the Kotlin tree — the drag-out (D23) was not removed"
fi
if grep -r -F 'onDragOutStart' "$ROOT/app/src/main/kotlin/" > /dev/null; then
  fail "onDragOutStart still occurs in the Kotlin tree — the drag-out (D23) was not removed"
fi
BAD_DRAGOUT=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'DragOutState' > /dev/null; then BAD_DRAGOUT="$dex"; break; fi
done
[ -z "$BAD_DRAGOUT" ] || fail "classes*.dex still references DragOutState ($(basename "$BAD_DRAGOUT")) — the drag-out (D23) is still in the APK"
echo "ok: the drag-out is absent — no DragOutState / placeDragOut / onDragOutStart in source or dex"
# (g) D110 outline in move/edit mode: the kit's own border treatment
# at half alpha (light 0.10, dark 0.08), gated on moveItemId.
grep -F 'Frost.LightBorder.copy(alpha = 0.10f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no light move-mode outline (D110) — the canvas outline is missing in light mode"
grep -F 'Frost.DarkBorder.copy(alpha = 0.08f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no dark move-mode outline (D110) — the canvas outline is missing in dark mode"
grep -F 'Modifier.border(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no Modifier.border( — the canvas outline (D110) has no border"
echo "ok: the D110 move-mode outline — kit borders at half alpha, move/edit mode only"
# (h) Version: the shipped APK must be the P5.2 build (same BADGING
# captured in gate 10 — re-grepped here so gate 42 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 43. P5.3 item-2/4/8 checklist fix build (canvas bounds, move mode, widget no-launch, Resize handles, D72 Popup, folders, rail cards, rail crash) =="
# Gate 43: P5.3 — the item-2/4/8 checklist fix build. The dex checks prove
# the new code is IN the APK (the names exist only in P5.3, never in P5.2);
# the source checks pin the specific new forms. Discrimination: every
# part MUST fail on the P5.2 APK/source and pass on P5.3.
# NOTE (pre-checked 2026-12-03 against the P5.2 APK):
# `WidgetLongPressFrame`, `railAppIdentity`, `railAppTarget`,
# `addAppToCanvasFolder`, `onResizeLive`, `railOccupiedTargets` and
# `dragIndex` are all 0x in the P5.2 dex (dex-presence discriminates);
# `itemsIndexed` occurs 103x in the P5.2 dex (library code) — so the
# drag-index change is gated by SOURCE only, never by dex.
# A static literal gate cannot prove a GEOMETRY fix (item 1) — gate
# 43(a) proves the reference fractions are in the source; the device
# check is the proof that the canvas sits on them.
# (a) Canvas bounds to the D23 reference (fractions of the screen):
# left 0.0625, top 0.2022, right inset 0.256 (rail visible), bottom
# inset 0.195. The old clock/dock/rail arithmetic is gone.
grep -F 'maxHeight * 0.202f' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no canvas top at maxHeight * 0.202f — the canvas top is not the D23 reference fraction"
grep -F 'maxHeight * 0.195f' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no canvas bottom at maxHeight * 0.195f — the canvas bottom is not the D23 reference fraction"
grep -F 'maxWidth * 0.0625f' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no canvas start at maxWidth * 0.0625f — the canvas left is not the D23 reference fraction"
grep -F '0.256f' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no canvas end at 0.256f — the canvas right is not the D23 reference fraction"
if grep -F '62.dp + clockHeight' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still sizes the canvas top from the clock (62.dp + clockHeight) — the D23 reference fractions are not in use"
fi
if grep -F 'clockHeight' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still has clockHeight — the dead clock-measured state was not removed"
fi
echo "ok: the canvas bounds — D23 reference fractions (0.0625 / 0.202 / 0.256 / 0.195), old arithmetic gone"
# (b) Move mode stays open until Done: onCanvasMoveDrop no longer
# clears moveItemId (Done and Back exit the mode). The other two
# moveItemId = null sites (BackHandler, onMoveModeExit) stay.
awk '/fun onCanvasMoveDrop\(/,/^    }$/' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > "$WORK/movedrop.txt"
if grep -F 'moveItemId = null' "$WORK/movedrop.txt" > /dev/null; then
  fail "onCanvasMoveDrop still clears moveItemId — the mode still closes on drop"
fi
grep -F 'the mode stays OPEN until Done' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no (item 2) marker on onCanvasMoveDrop"
echo "ok: move mode stays open until Done — onCanvasMoveDrop keeps the mode"
# (c) Wiggle whenever edit mode is open: the item lifts only while
# actually dragged (the drag state — dragActive, set when the slop
# passes and cleared on drop), so it wiggles on mode entry like
# every other item (the drawer model). P5.15 (D117): the old test
# (dragOffset non-zero) flipped false mid-drag at a swap, so the
# wiggle tilted the dragged icon — the state cannot flicker.
grep -F 'lifted = isMoving && dragActive' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never lifts only while dragging — the moving item still lifts from mode entry and never wiggles"
if grep -F 'lifted = isMoving,' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has lifted = isMoving, — the item still lifts from mode entry"
fi
echo "ok: the wiggle — the moving item lifts only while dragged, wiggles on mode entry"
# (d) Done top-right in canvas edit mode: the canvas pill is TopEnd
# at 13sp (P5.10 item 2 — smaller, out of the way); the drawer Done
# stays 14sp.
grep -F 'Alignment.TopEnd' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no TopEnd Done pill — Done is not top-right in canvas edit mode"
if grep -F 'Alignment.TopCenter' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has a TopCenter Done pill — Done is not top-right"
fi
grep -A3 -F 'text = "Done"' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > "$WORK/donepill.txt"
grep -F 'fontSize = 13.sp' "$WORK/donepill.txt" > /dev/null \
  || fail "the canvas Done pill is not 13sp — the Done button was not shrunk (P5.10 item 2)"
grep -F 'Text(text = "Done", color = doneColor, fontSize = 14.sp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt Done is not 14sp — the drawer Done button is not smaller"
if grep -F 'Text(text = "Done", color = doneColor, fontSize = 15.sp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null; then
  fail "Drawer.kt Done is still 15sp — the drawer Done button was not shrunk"
fi
echo "ok: Done top-right in canvas edit mode — canvas Done 13sp, drawer Done 14sp"
# (e) Widget long-hold must NOT launch (the frame is the single source
# — gate 42(d) proves it is present; here the old Compose detector
# must be gone — also checked in 42(d), re-checked so gate 43 stands
# alone).
if grep -F 'awaitLongPressOrCancellation' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has awaitLongPressOrCancellation — the P5.2 Compose-side widget detector was not removed"
fi
echo "ok: the widget long-hold — no Compose-side detector left (the frame owns it, gate 42(d))"
# (f) Widget Resize (P5.10 item 3): in-place handles on the moved
# widget — the Resize SHEET is DELETED. P5.15 (D122): the handles
# are BOLD LINE segments (a bold outline with corner brackets), not
# the 8 frosted circles — the hit-test still uses the 8 shared
# centres (corners + edge midpoints). The handles draw on the moved
# widget only, the page detector hit-tests them first, and the span
# applies live (onWidgetResize); the old apply-on-Done param is gone
# with the sheet.
grep -F 'WidgetResizeHandles' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no WidgetResizeHandles — the in-place resize handles are not drawn"
grep -F 'widgetResizeHandleAt' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no widgetResizeHandleAt — the resize handles have no hit-test"
grep -F 'resizeSpanForHandle' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no resizeSpanForHandle — the resize drag has no span math"
grep -F 'onWidgetResize' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no onWidgetResize — the in-place resize has no live path"
grep -F 'onWidgetResize' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never passes onWidgetResize — the in-place resize has no live path"
if grep -F 'WidgetResizeSheet' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has WidgetResizeSheet — the Resize sheet was not deleted"
fi
if grep -F 'onResize: (spanCols: Int, spanRows: Int)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the apply-on-Done onResize param — the Resize sheet does not apply live"
fi
FOUND_RESIZE=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'onWidgetResize' > /dev/null; then FOUND_RESIZE="$dex"; break; fi
done
[ -n "$FOUND_RESIZE" ] || fail "no classes*.dex references onWidgetResize — the live Resize path (P5.10) is not in the APK"
echo "ok: the Resize handles — in-place handles on the moved widget, live apply (dex + source)"
# (g) D72 indicator restored as a Popup (above any AndroidView).
grep -F 'PopupProperties(focusable = false)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no non-focusable Popup — the D72 indicator is not above the widget views"
grep -F 'chromeAlpha' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no chromeAlpha — the Popup indicator does not fade with the drawer"
if grep -F '.align(Alignment.BottomCenter)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the Compose-drawn indicator — it still hides under widgets"
fi
echo "ok: the D72 indicator — non-focusable Popup with the chrome alpha, Compose Box gone"
# (h) Drag-to-add to an existing folder.
grep -F 'onAddToFolder' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no onAddToFolder — a drop onto a folder cannot add to it"
grep -F 'fun addAppToCanvasFolder' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no addAppToCanvasFolder — the drag-to-add handler is missing"
FOUND_ADDTOFOLDER=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'addAppToCanvasFolder' > /dev/null; then FOUND_ADDTOFOLDER="$dex"; break; fi
done
[ -n "$FOUND_ADDTOFOLDER" ] || fail "no classes*.dex references addAppToCanvasFolder — the drag-to-add handler (P5.3) is not in the APK"
echo "ok: drag-to-add to folders — onAddToFolder + addAppToCanvasFolder (dex + source)"
# (i) "New folder" name card restyled to the kit (full-bleed).
awk '/fun FolderNameDialog\(/,/^}$/' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerFolders.kt" > "$WORK/folderdialog.txt"
grep -F 'fullBleed = true' "$WORK/folderdialog.txt" > /dev/null \
  || fail "FolderNameDialog has no fullBleed = true — the New-folder card is still a floating card"
echo "ok: the New-folder card — full-bleed FrostedSheet (D99 family)"
# (j) Rail popup card restyled to match the assignment buttons/cards.
# P101 (D157): the rail popup is the shared floating menu now —
# the full-bleed sheet is gone; the menu opens leftward of the tile.
grep -F 'openLeftward = true' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "RailTileMenu does not open leftward — the rail popup (D157) still opens below/above"
if grep -F 'RailTileMenuSheet' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null; then
  fail "Rail.kt still has RailTileMenuSheet — the rail popup is still a full-bleed sheet"
fi
echo "ok: the rail popup — the shared floating menu, leftward of the tile (D157)"
# (k) Home folder preview = drawer preview (frosted tile, weight-based).
# P5.25 (D98): the tile fill now comes from the resolved kit
# (LocalOttoKit.current.tileFill) — seed-tinted in Material You,
# today's tile constants in Neutral.
grep -F 'LocalOttoKit.current.tileFill' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no resolved tileFill folder tile — the home folder preview is not the drawer's frosted tile"
if grep -F 'FolderMiniIcon' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has FolderMiniIcon — the rigid 2x2 minis were not replaced"
fi
grep -F 'Modifier.weight(1f).fillMaxHeight()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no weight-based folder preview — the home folder preview is not the drawer's"
echo "ok: the home folder preview — the drawer's frosted tile + weight-based preview"
# (l) Rail crash — slot key, dedupe-on-load + store heal, picker hole
# closed, identity-tracked drag on a pinned local copy (P5.10).
grep -F 'key = { _, app -> app.slot }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt does not key the rail list by slot — the duplicate lazy key is still open"
if grep -F 'key = { it.label }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null; then
  fail "Rail.kt still keys the rail list by label — the duplicate lazy key is still open"
fi
grep -F 'fun railAppIdentity' "$ROOT/app/src/main/kotlin/com/otto/launcher/AppResolve.kt" > /dev/null \
  || fail "AppResolve.kt has no railAppIdentity — the dedupe-on-load has no identity"
grep -F 'railAppIdentity(tile)' "$ROOT/app/src/main/kotlin/com/otto/launcher/AppResolve.kt" > /dev/null \
  || fail "applyRailAssignments never calls railAppIdentity — the dedupe-on-load is not wired"
grep -F 'LaunchedEffect(railDefaults, assignments, appById)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no rail store-heal effect — a stored duplicate is never cleared"
grep -F 'alreadyOnRail = railOccupiedTargets' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt does not pass railOccupiedTargets to the add picker — the picker hole is still open"
if grep -F 'alreadyOnRail = railApps.mapNotNull { it.target }.toSet()' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still excludes only stored targets from the add picker — default tiles' apps are still addable twice"
fi
grep -F 'excludeTargets' "$ROOT/app/src/main/kotlin/com/otto/launcher/AssignmentPicker.kt" > /dev/null \
  || fail "AssignmentPicker.kt has no excludeTargets — the Set-app picker can still duplicate a rail app"
if grep -F 'dragSlot' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null; then
  fail "Rail.kt still has dragSlot — the reorder drag still tracks the slot and moves the wrong tile after a swap"
fi
grep -F 'dragAppId' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt has no dragAppId — the reorder drag does not track by app identity"
grep -F 'railAppIdentity(it) == id' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt never re-derives the dragged tile by identity — the reorder drag still goes stale"
grep -F 'dragOrder' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt has no pinned dragOrder — the drag list is not pinned for the drag's duration"
if grep -F 'dragIndex = to' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null; then
  fail "Rail.kt still updates a dragged index on a swap — the reorder drag still tracks the index"
fi
FOUND_RAIL=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'railAppIdentity' > /dev/null; then FOUND_RAIL="$dex"; break; fi
done
[ -n "$FOUND_RAIL" ] || fail "no classes*.dex references railAppIdentity — the dedupe-on-load (P5.3) is not in the APK"
FOUND_RAILTARGET=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'railAppTarget' > /dev/null; then FOUND_RAILTARGET="$dex"; break; fi
done
[ -n "$FOUND_RAILTARGET" ] || fail "no classes*.dex references railAppTarget — the picker-hole fix (P5.3) is not in the APK"
echo "ok: the rail crash — slot key, dedupe-on-load + store heal, picker hole closed, identity-tracked drag on a pinned local copy (dex + source)"
# (m) Version: the shipped APK must be the P5.3 build (same BADGING
# captured in gate 10 — re-grepped here so gate 43 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"


echo "== 44. P5.4 feed-detection fix (manifest <queries> for the feed bridge) =="
# Gate 44: P5.4 — the P5.1 item-1 failure: the D59 prompt ("Otto Feed
# isn't installed") showed with Otto Feed installed. Root cause: the
# manifest <queries> declared the drawer, the icon packs and the clock,
# but no entry for the feed bridge — and on Android 11+ (Otto targets
# SDK 36) package visibility hides undeclared packages, so
# FeedClient.resolveProvider() failed BOTH gates: resolveService for
# the bridge returned null (isBridgeInstalled false) and getPackageInfo
# threw NameNotFoundException (bridgeCertMatches false via runCatching).
# The fix is manifest-only: an intent entry for the overlay contract
# (WINDOW_OVERLAY + app scheme) and package entries for
# com.otto.launcher.feed and amirz.aidlbridge. A static manifest gate
# cannot prove the runtime bind works — the device check is the proof
# that the feed loads. Discrimination: every part MUST fail on the P5.3
# APK/source and pass on P5.4.
# (a) The APK manifest declares the feed queries entries ($WORK/manifest.xml
# is the aapt2 xmltree dump from gate 8).
grep 'com.otto.launcher.feed' "$WORK/manifest.xml" > /dev/null \
  || fail "com.otto.launcher.feed missing from the APK manifest <queries> — the feed bridge is invisible to Otto (P5.1 item-1 failure)"
grep 'amirz.aidlbridge' "$WORK/manifest.xml" > /dev/null \
  || fail "amirz.aidlbridge missing from the APK manifest <queries> — the staged-proof bridge is invisible to Otto"
grep 'com.android.launcher3.WINDOW_OVERLAY' "$WORK/manifest.xml" > /dev/null \
  || fail "com.android.launcher3.WINDOW_OVERLAY missing from the APK manifest <queries> — resolveService for the bridge can never match"
echo "ok: the feed <queries> entries — Otto Feed + AIDLBridge packages and the WINDOW_OVERLAY action in the APK manifest"
# (b) Source: the entries live in the manifest <queries> block.
grep -F 'com.otto.launcher.feed' "$ROOT/app/src/main/AndroidManifest.xml" > /dev/null \
  || fail "AndroidManifest.xml has no com.otto.launcher.feed <queries> entry"
grep -F 'amirz.aidlbridge' "$ROOT/app/src/main/AndroidManifest.xml" > /dev/null \
  || fail "AndroidManifest.xml has no amirz.aidlbridge <queries> entry"
grep -F 'com.android.launcher3.WINDOW_OVERLAY' "$ROOT/app/src/main/AndroidManifest.xml" > /dev/null \
  || fail "AndroidManifest.xml has no WINDOW_OVERLAY <queries> entry"
echo "ok: the feed <queries> entries in the manifest source"
# (c) Version: the shipped APK must be the P5.4 build (same BADGING
# captured in gate 10 — re-grepped here so gate 44 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

# Gate 45: P5.5 — Back must never close Otto's home screen. Root cause:
# an unconsumed back press/gesture on plain home falls through to the
# default onBackPressed() -> finish() (there is no finish() call in
# Otto's code); on 2026-12-03 the activity finished itself
# (wm_finish_activity app-request) right after the feed connected, the
# system relaunched home, and Google's overlay side broke with a
# DeadObject flood — the feed never drew again. The fix is a catch-all
# BackHandler, registered first in HomeScreen so it is lowest priority
# (Compose runs callbacks last-registered-first) and does nothing when
# it fires. Discrimination: every part MUST fail on the P5.4 APK/source
# and pass on P5.5.
# (a) Source marker: the catch-all handler is present in HomeScreen.kt.
grep -F '// P5.5: home never exits on back' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no P5.5 catch-all back marker — plain home can still finish on Back"
grep -F 'BackHandler(enabled = true)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no always-enabled catch-all BackHandler"
echo "ok: the P5.5 catch-all back marker and handler in HomeScreen.kt"
# (b) Placement: the catch-all is composed BEFORE the feed-page handler
# (its line number is smaller), so the feed-page handler wins while on
# the feed page. awk, single process — no pipe under pipefail.
CATCH_LINE="$(awk '/P5.5: home never exits on back/{print NR; exit}' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")"
FEED_LINE="$(awk '/BackHandler\(enabled = feedOffset == 1/{print NR; exit}' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")"
[ -n "$CATCH_LINE" ] || fail "catch-all marker line not found in HomeScreen.kt"
[ -n "$FEED_LINE" ] || fail "feed-page BackHandler line not found in HomeScreen.kt"
[ "$CATCH_LINE" -lt "$FEED_LINE" ] || fail "catch-all BackHandler (line $CATCH_LINE) is not before the feed-page handler (line $FEED_LINE) — it would steal Back on the feed page"
echo "ok: the catch-all BackHandler (line $CATCH_LINE) is composed before the feed-page handler (line $FEED_LINE)"
# (c) The existing handlers are untouched: the feed page still animates
# home, move mode and rail reorder still exit on Back.
grep -F 'BackHandler(enabled = feedOffset == 1 && pagerState.currentPage == 0)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "feed-page BackHandler changed — Back on the feed page must still animate the pager home"
grep -F 'BackHandler(enabled = moveItemId != null)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "move-mode BackHandler changed — Back must still exit move mode"
grep -F 'BackHandler(enabled = railReorderMode)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "rail-reorder BackHandler changed — Back must still exit rail reorder mode"
echo "ok: the feed-page, move-mode and rail-reorder BackHandlers are untouched"
# (d) Version: the shipped APK must be the P5.5 build (same BADGING
# captured in gate 10 — re-grepped here so gate 45 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 46. P5.6 feed flicker fix (no onScroll after endScroll) =="
# Gate 46: P5.6 — feed flicker fix: no onScroll after endScroll. Root cause:
# the P5.5 drive loop sent setScroll(progress) unconditionally after the
# endScroll() block in the same collect iteration, so every settle's wire
# sequence was startScroll, onScroll…, endScroll, onScroll(final) — while
# the canonical protocol is startScroll -> onScroll* -> endScroll. A state
# machine fed a stray onScroll after endScroll leaves Google's window
# chasing a stale target: after many rapid swipes the feed page went bare
# (flicker), recovering on its own. Discrimination: every part MUST fail on
# the P5.5 tree/APK and pass on P5.6. A static gate cannot prove a runtime
# positioning fix — the device test (~20 rapid in/out cycles) is the proof.
# (a) Marker: the new drive-loop comment is present.
grep -F '// P5.6: no onScroll after endScroll' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no P5.6 drive-loop marker — the stray onScroll fix is missing"
echo "ok: the P5.6 drive-loop marker in HomeScreen.kt"
# (b) Ordering: the LAST setScroll(progress) line in HomeScreen.kt comes
# BEFORE the FIRST endScroll() line — so no onScroll is sent after
# endScroll in the drive loop. (The re-sync pulse's setScroll(1f) is a
# different literal and a separate well-formed sequence, so it does not
# match the setScroll(progress) pattern.) awk, single process — no pipe
# under pipefail.
LAST_SET="$(awk '/feedClient\.setScroll\(progress\)/{n=NR} END{print n+0}' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")"
FIRST_END="$(awk '/feedClient\.endScroll\(\)/{print NR; exit}' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")"
[ "$LAST_SET" -gt 0 ] || fail "no feedClient.setScroll(progress) in HomeScreen.kt"
[ -n "$FIRST_END" ] || fail "no feedClient.endScroll() in HomeScreen.kt"
[ "$LAST_SET" -lt "$FIRST_END" ] || fail "setScroll(progress) (line $LAST_SET) is not before endScroll() (line $FIRST_END) — onScroll still follows endScroll"
echo "ok: the last setScroll(progress) (line $LAST_SET) is before the first endScroll() (line $FIRST_END)"
# (c) The P5.5 trailing shape is gone: no collect-lambda-level
# setScroll(progress) at the 12-space indent (the P5.5 line-992 shape).
# P5.7: the drive loop is branched now (full-screen first, miniature in
# the else), so the setScroll(progress) lines sit one indent deeper — the
# 12-space check alone would pass vacuously. The settle block must still
# carry its final-value marker, proving the final value is delivered
# before endScroll in the new form.
if grep -qFx '            feedClient.setScroll(progress)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt"; then
  fail "HomeScreen.kt still has a lambda-level setScroll(progress) after the settle block — the P5.5 trailing call is still there"
fi
grep -F '// P5.6: final value before endScroll' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no P5.6 final-value marker — the settle block no longer delivers the final value before endScroll"
echo "ok: no lambda-level trailing setScroll(progress); the settle block still delivers the final value before endScroll"
# (d) Mirror echo guard + re-sync pulse markers present.
grep -F '// P5.6: mirror echo guard' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no P5.6 mirror echo guard"
grep -F 'lastFeedSettleMs' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no lastFeedSettleMs timestamp for the mirror guard"
grep -F '// P5.6: re-sync pulse' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no P5.6 re-sync pulse"
grep -F 'feedClient.setScroll(1f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no setScroll(1f) re-sync pulse"
echo "ok: the mirror echo guard and re-sync pulse in HomeScreen.kt"
# (e) Instrumentation: boundary logging + state dump + disconnect logs.
grep -F 'fun dumpState(prefix: String)' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null \
  || fail "FeedClient.kt has no dumpState — the protocol state dump is missing"
grep -F 'Log.d(TAG, "startScroll")' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null \
  || fail "FeedClient.kt has no startScroll boundary log"
grep -F 'Log.d(TAG, "endScroll")' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null \
  || fail "FeedClient.kt has no endScroll boundary log"
grep -F 'Log.w(TAG, "overlay service disconnected")' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null \
  || fail "FeedClient.kt does not log the overlay service disconnect"
grep -F 'Log.w(TAG, "bridge overlay disconnected")' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null \
  || fail "FeedClient.kt does not log the bridge overlay disconnect"
echo "ok: the protocol instrumentation in FeedClient.kt"
# (f) Version: the shipped APK must be the P5.10 build (same BADGING
# captured in gate 10 — re-grepped here so gate 46 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 47. P5.7 miniature-feed experiment (canvas-sized layout_params) =="
# Gate 47: P5.7 — the feed page stops being a full-screen Google overlay
# and becomes a MINIATURE feed: Otto hands Google layout params for the
# D23 canvas rect, so Google draws inside the home canvas with the clock,
# rail and dock visible around it. Motivation (P5.6 bug report, capture
# 14:26:44): the full-screen overlay's position will not converge to
# Otto's scroll values — Google's echo read 0.26018518 while Otto believed
# 1.0, and the re-sync pulse did not move it. A static canvas-sized window
# has no scroll position to desync and nothing to lag. Discrimination:
# every part except (e) MUST fail on the P5.6 tree/APK and pass on P5.7.
# A static gate cannot prove Google honors the size — the device test
# (feed drawn inside the canvas on every settle across ~20 in/out cycles)
# is the proof. (P5.7 device re-test: Google ignored the canvas params
# — the window came out 1080x2424. The miniature is CLOSED by Robert's
# word, 2026-12-03.)
# P5.8: the miniature is OFF by default. The mechanism stays behind
# the flag as the experiment record; (a) now asserts the default is
# false, and the rest of the gate still asserts the mechanism is present.
# P5.9: the miniature mechanism is REMOVED (the branch code is gone by
# design — the flag stays false as the closed-experiment record). (a)
# now asserts the flag is still false AND the mechanism is gone; (b)–
# (d) assert the removal in HomeScreen and the simplified full-screen
# chrome. Discrimination: every part except (e) MUST fail on the P5.8
# tree/APK (which still has the mechanism) and pass on P5.9.
# (a) The flag still defaults to false (the record), but the mechanism
# is gone: no rect setter, no TOP|START canvas params.
grep -F 'var miniatureFeed by mutableStateOf(false)' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null \
  || fail "FeedClient.kt miniatureFeed does not default to false — the miniature record is gone"
if grep -F 'fun setMiniatureRect(' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null 2>&1; then
  fail "FeedClient.kt still has setMiniatureRect — the miniature mechanism was not removed"
fi
if grep -F 'Gravity.TOP or Gravity.START' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null 2>&1; then
  fail "FeedClient.kt still builds TOP|START canvas params — the miniature mechanism was not removed"
fi
echo "ok: the miniatureFeed flag is still false and the mechanism is gone from FeedClient.kt"
# (b) HomeScreen no longer hands any canvas rect over: no
# setMiniatureRect call, no rect effect keyed on the measured coords.
if grep -F 'feedClient.setMiniatureRect(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null 2>&1; then
  fail "HomeScreen.kt still calls setMiniatureRect — the miniature branch was not removed"
fi
if grep -F 'LaunchedEffect(canvasCoords, canvasSizePx)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null 2>&1; then
  fail "HomeScreen.kt still has the miniature rect effect — the miniature branch was not removed"
fi
echo "ok: HomeScreen hands no canvas rect over (no setMiniatureRect, no rect effect)"
# (c) No static-window drive branch: no settle-pulse tracking, no
# settle-away pulse, no miniature flag reads in HomeScreen at all.
if grep -F 'miniatureSignaledFeed' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null 2>&1; then
  fail "HomeScreen.kt still has miniatureSignaledFeed — the static-window branch was not removed"
fi
if grep -F 'feedClient.setScroll(0f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null 2>&1; then
  fail "HomeScreen.kt still has the setScroll(0f) settle-away pulse — the static-window branch was not removed"
fi
if grep -F 'feedClient.miniatureFeed' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null 2>&1; then
  fail "HomeScreen.kt still reads miniatureFeed — the miniature branch was not removed"
fi
echo "ok: no static-window drive branch and no miniatureFeed reads in HomeScreen.kt"
# (d) The chrome fade and settle-hide are the plain full-screen form
# (no miniature exclusion — there is no miniature form left).
grep -F 'val feedChromeAlpha = if (feedClient.connected) 1f - feedProgress else 1f' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "feedChromeAlpha is not the plain full-screen form"
grep -F 'val feedSettled = feedClient.connected && feedProgress >= 1f' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "feedSettled is not the plain full-screen form"
echo "ok: the chrome fade + settle-hide are the plain full-screen form"
# (e) The P5.6 full-screen path is PRESERVED behind the flag (guard, not
# a discriminator — P5.6 has these too): the drive-loop marker and the
# re-sync pulse are still in HomeScreen.kt.
grep -F '// P5.6: no onScroll after endScroll' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "P5.6 drive-loop marker gone — the full-screen path was deleted, not kept behind the flag"
grep -F '// P5.6: re-sync pulse' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "P5.6 re-sync pulse gone — the full-screen path was deleted, not kept behind the flag"
echo "ok: the P5.6 full-screen path is preserved behind the flag"
# (f) Version: the shipped APK must be the P5.10 build (same BADGING
# captured in gate 10 — re-grepped here so gate 47 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 48. P5.8 revert to full-screen feed + temporary feed trace =="
# Gate 48: P5.8 — (1) the P5.7 miniature is OFF: miniatureFeed defaults
# to false, the P5.6 full-screen drive loop is live again. (2) A
# TEMPORARY feed trace toggle in Settings (default OFF, removed at P6):
# verbose logging, echo sampling after settle, on-screen live state.
# Discrimination: every part MUST fail on the P5.7 tree/APK and pass on
# P5.8. A static gate cannot prove the feed draws full-screen on device
# or that the trace readout is readable — the device test is the proof.
# (a) The revert — the flag defaults to false and the full-screen
# drive-loop markers are present and live.
grep -F 'var miniatureFeed by mutableStateOf(false)' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null \
  || fail "FeedClient.kt miniatureFeed does not default to false — the miniature is still live"
grep -F '// P5.6: no onScroll after endScroll' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no P5.6 drive-loop marker — the full-screen drive loop is gone"
grep -F '// P5.6: re-sync pulse' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no P5.6 re-sync pulse — the full-screen drive loop is gone"
echo "ok: the miniature is OFF by default and the full-screen drive loop is live"
# (b) P6: the trace toggle is REMOVED — the Rust schema must NOT
# know the key any more, the Kotlin state + setter must be gone,
# and the Settings row must be gone. (The P5.8 form below asserted
# presence; P6 flips it to absence — the trace was temporary and
# its removal was the P6 scope.)
if grep -F '"feedTrace"' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null; then
  fail "lib.rs still lists the feedTrace key — the temporary trace setting is not removed"
fi
if grep -F 'val feedTrace: Boolean = false' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null; then
  fail "SettingsStore.kt still has feedTrace — the temporary trace setting is not removed"
fi
if grep -F 'fun setFeedTrace(' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null; then
  fail "SettingsStore.kt still has setFeedTrace — the temporary trace setting is not removed"
fi
if grep -F 'Feed diagnostics (temporary)' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null; then
  fail "SettingsScreen.kt still has the Feed diagnostics row — the temporary trace is not removed"
fi
echo "ok: the trace toggle is gone (no Rust key, no Kotlin state/setter, no Settings row)"
# (c) P6: the three trace sites are REMOVED — no verbose trace
# logging with the layout_params, no echo sampling after settle,
# no on-screen readout, and no temporary-trace markers left.
if grep -F 'trace: exchangeConfig layout_params' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null; then
  fail "FeedClient.kt still logs the layout_params trace — the temporary trace is not removed"
fi
if grep -F 'trace: echo overlayScroll=' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null; then
  fail "FeedClient.kt still logs the echo trace — the temporary trace is not removed"
fi
if grep -F 'trace: echo sample' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still samples the echo trace — the temporary trace is not removed"
fi
if grep -F 'feed conn=' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still has the on-screen feed-state readout — the temporary trace is not removed"
fi
if grep -F '// P5.8: temporary feed trace — remove at P6' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null; then
  fail "FeedClient.kt still carries temporary-trace markers — the trace is not removed"
fi
if grep -F '// P5.8: temporary feed trace — remove at P6' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still carries temporary-trace markers — the trace is not removed"
fi
echo "ok: the three trace sites are gone (no trace logging, no echo sampling, no on-screen readout)"
# (d) Version: the shipped APK must be the P5.10 build (same BADGING
# captured in gate 10 — re-grepped here so gate 48 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
echo "== 49. P5.9 feed fix (auto-reconnect, re-attach, hasContent refresh, split flags, Home handling, pager unfreeze, mirror hardening, hygiene) =="
# Gate 49: P5.9 — the eight ranked items from the P5.8 code audit
# (p58-feed-code-audit/AUDIT.md §4), built against the proven P5.8
# failure: Google's app froze (do_freezer_trap, ANR, kill for 'bg
# anr' at adj 915 cached) while its overlay was focused, and the feed
# then showed a bare page / stuck pager. Discrimination: every part
# MUST fail on the P5.8 tree/APK and pass on P5.9. A static gate
# cannot prove the feed draws on device, that Google stops freezing,
# or that a Home press lands home — the device test is the proof.
FEED_SRC="$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt"
HOME_SRC="$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt"
CANVAS_SRC="$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt"
MAIN_SRC="$ROOT/app/src/main/kotlin/com/otto/launcher/MainActivity.kt"
MANIFEST_SRC="$ROOT/app/src/main/AndroidManifest.xml"
BRIDGE_SRC="$ROOT/otto-feed/src/main/kotlin/com/otto/launcher/feed/OttoBridge.kt"
FEED_GRADLE="$ROOT/otto-feed/build.gradle.kts"
# (a) Auto-reconnect + bound hygiene (F1, held step 6) — both
# onServiceDisconnected paths clear bound, and the settle branch
# reconnects when landing on the feed with no overlay.
DISC_COUNT="$(grep -c -F 'P5.9 (F1): clear bound so connect() can re-bind' "$FEED_SRC")"
[ "$DISC_COUNT" -eq 2 ] || fail "FeedClient.kt clears bound in $DISC_COUNT disconnect path(s) (expected 2: overlay + bridge)"
grep -F 'P5.9 (F1, held step 6)' "$HOME_SRC" > /dev/null \
  || fail "HomeScreen.kt has no feed-settle reconnect — a dead bridge is never re-bound"
grep -F 'if (!feedClient.connected) {' "$HOME_SRC" > /dev/null \
  || fail "HomeScreen.kt never reconnects on feed settle — the feed stays dead after a bridge death"
echo "ok: both disconnect paths clear bound and the settle branch reconnects"
# (b) Re-attach on feed settle (held step 5) — resync() opens
# exchangeConfig(), and the settle path calls it after the second grace.
grep -F 'fun resync()' "$FEED_SRC" > /dev/null \
  || fail "FeedClient.kt has no resync() — exchangeConfig() cannot be re-run on settle"
grep -F 'feedClient.resync()' "$HOME_SRC" > /dev/null \
  || fail "HomeScreen.kt never calls resync() — a mispositioned overlay is never re-attached"
echo "ok: resync() exists and the settle path calls it after the second grace"
# (c) Refresh hasContent on settle (F3) — the failure note can appear
# after a good first exchange.
grep -F 'fun refreshContent()' "$FEED_SRC" > /dev/null \
  || fail "FeedClient.kt has no refreshContent() — hasContent is write-once and the failure note can never fire"
grep -F 'feedClient.refreshContent()' "$HOME_SRC" > /dev/null \
  || fail "HomeScreen.kt never calls refreshContent() on feed settle"
echo "ok: hasContent is re-read on every feed settle"
# (d) Split client_options from bind flags + drop BIND_NOT_FOREGROUND
# (F4 + freeze fix) — client_options is the three booleans (7), the
# bind flags carry no NOT_FOREGROUND, and the api<3 attach + the
# bundle + the bridge bind each use the right value.
grep -F 'private val clientOptions: Int' "$FEED_SRC" > /dev/null \
  || fail "FeedClient.kt has no clientOptions — client_options is still the bind flags"
grep -F 'get() = 7' "$FEED_SRC" > /dev/null \
  || fail "FeedClient.kt client_options is not 7 — the three booleans, as Lawnchair sends"
if grep -F 'BIND_NOT_FOREGROUND' "$FEED_SRC" > /dev/null 2>&1; then
  fail "FeedClient.kt still carries BIND_NOT_FOREGROUND — Google can still be frozen while its overlay is focused"
fi
grep -F 'overlay.windowAttached(lp, overlayCallback, clientOptions)' "$FEED_SRC" > /dev/null \
  || fail "FeedClient.kt windowAttached does not send clientOptions — the api<3 path still sends the bind flags"
grep -F 'putInt("client_options", clientOptions)' "$FEED_SRC" > /dev/null \
  || fail "FeedClient.kt windowAttached2 bundle does not send clientOptions"
grep -F 'bindService(bridgeCallback, clientFlags)' "$FEED_SRC" > /dev/null \
  || fail "FeedClient.kt bridge bind does not use the bind flags"
echo "ok: client_options is 7, BIND_NOT_FOREGROUND is gone, each call site uses the right value"
# (e) Home handling (F7) — singleTask + onNewIntent + the go-home
# flow, so a Home press while on the feed lands home.
grep -F 'android:launchMode="singleTask"' "$MANIFEST_SRC" > /dev/null \
  || fail "AndroidManifest.xml has no launchMode singleTask on MainActivity — a Home press can stack a new activity"
grep -F 'override fun onNewIntent' "$MAIN_SRC" > /dev/null \
  || fail "MainActivity.kt has no onNewIntent — a Home press while on the feed goes nowhere"
grep -F 'goHomeRequests' "$MAIN_SRC" > /dev/null \
  || fail "MainActivity.kt has no goHomeRequests flow — onNewIntent has nothing to signal"
grep -F 'goHomeRequests' "$HOME_SRC" > /dev/null \
  || fail "HomeScreen.kt has no goHomeRequests — the Home press never reaches the pager"
echo "ok: singleTask + onNewIntent + go-home flow"
# (f) Pager unfreeze from move mode (F6) — frozen only while a finger
# is actually down in move mode, never while the mode merely sits open.
grep -F 'userScrollEnabled = dragFinger == null' "$CANVAS_SRC" > /dev/null \
  || fail "Canvas.kt still freezes the pager on moveItemId — a stuck-open move mode can still trap the user on the feed page"
echo "ok: the pager is frozen only while a finger is down in move mode"
# (g) Mirror hardening (F8) — freshness check + two consecutive
# sub-1 echoes before animating home.
grep -F 'echoAgeMs > 500' "$HOME_SRC" > /dev/null \
  || fail "HomeScreen.kt mirror has no freshness check — a stale echo can still yank the pager"
grep -F 'subOneEchoes' "$HOME_SRC" > /dev/null \
  || fail "HomeScreen.kt mirror has no two-echo rule — a single spurious echo can still yank the pager home"
echo "ok: the mirror ignores stale echoes and needs two consecutive sub-1 echoes"
# (h) Hygiene — detach routes through setOverlay(null), overlayScroll
# starts at 0, the miniature branch is gone, the bridge prunes stale
# connections. The P5.9 echo-sampler cancellation check is gone too:
# the sampler was the P5.8 temporary feed trace ("remove at P6" in its
# own comment) — P6 removed it, gate 48(b) asserts its absence, and
# the live F8 mirror is covered by 49(g). (P6 push 7: the old check
# required echoSamplerJob?.cancel() present, which contradicts 48(b).)
grep -F 'P5.9 (F10)' "$FEED_SRC" > /dev/null \
  || fail "FeedClient.kt onDetachedFromWindow does not route through setOverlay(null)"
grep -F 'var overlayScroll by mutableStateOf(0f)' "$FEED_SRC" > /dev/null \
  || fail "FeedClient.kt overlayScroll still starts at 1f — 'no echo yet' still reads as 'feed fully shown'"
if grep -F 'fun setMiniatureRect' "$FEED_SRC" > /dev/null 2>&1; then
  fail "FeedClient.kt still has setMiniatureRect — the dead miniature branch is not removed"
fi
if grep -F 'setMiniatureRect' "$HOME_SRC" > /dev/null 2>&1; then
  fail "HomeScreen.kt still calls setMiniatureRect — the dead miniature branch is not removed"
fi
grep -F 'pruneStaleConnections()' "$BRIDGE_SRC" > /dev/null \
  || fail "OttoBridge.kt has no pruneStaleConnections — stale connections still accumulate across Otto restarts"
echo "ok: detach hygiene, overlayScroll 0f, miniature branch gone, bridge pruning"
# (i) The feed companion is bumped (OttoBridge changed): 1.0.2 / code 3.
grep -F 'versionName = "1.0.2"' "$FEED_GRADLE" > /dev/null \
  || fail "otto-feed/build.gradle.kts is not 1.0.2 — the feed APK must be re-verified as 1.0.2"
grep -F 'versionCode = 3' "$FEED_GRADLE" > /dev/null \
  || fail "otto-feed/build.gradle.kts is not code 3"
echo "ok: Otto Feed is 1.0.2 (code 3)"
# (j) Version: the shipped APK must be the P5.10 build (same BADGING
# captured in gate 10 — re-grepped here so gate 49 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 50. P5.10 checklist fix build (18 items: stuck-app + accidental-folder, Done, in-place widget resize, D72 track+slide+auto-hide, icon slowness, haptics sync, dock icons, D108 tick, card audit 18, rail drag 12-step, pinch relocation, D68 hybrid depth, System rename, D113 widget corners, D114 move between pages, D115 transparent PNG icons) =="
# Gate 50: P5.10 — the checklist fix build. One check per item family
# (minimum); the moved gates (40(f), 40(g), 42(e), 43(d), 43(f), 43(l),
# 38(e), 39(c)) prove the renamed forms, this gate proves the rest.
# Discrimination: MUST fail on the P5.9 tree/APK and pass on P5.10.
# (a) Stuck-app grab switch + accidental-folder guard (items 1+5):
# a press on a DIFFERENT item grabs that item (onMoveGrab), and a
# cancelled grab drops nothing (no drop when the slop never comes).
grep -F 'onMoveGrab' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no onMoveGrab — move mode cannot switch to a different item"
grep -F 'fun onMoveGrab' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no onMoveGrab — the grab switch has no handler"
grep -F 'onMoveGrab(downItem)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never grabs the pressed item — the stuck item cannot be switched away from"
grep -F 'canvasOccupantAt' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no canvasOccupantAt — the drag has no hit-test"
echo "ok: the stuck-app grab switch — a press on another item grabs it (items 1+5)"
# (b) D72 auto-hide (items 4+10): the line hides 1.5 s after
# the page settles, fading out.
grep -F 'delay(1500)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no 1500ms auto-hide delay — the indicator (D72) never hides"
grep -F 'indicatorAlpha' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no indicatorAlpha — the indicator (D72) has no fade"
echo "ok: the D72 auto-hide — the line hides 1.5 s after settle (items 4+10)"
# (c) Icon slowness (item 6): a per-app icon change re-resolves just
# that app — the three photo/pack/reset sites call
# refreshDrawerAppIcon, not a full refreshPacks().
grep -F 'fun refreshDrawerAppIcon' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no refreshDrawerAppIcon — a per-app icon change still reloads every pack"
[ "$(grep -c 'refreshDrawerAppIcon(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "4" ] \
  || fail "HomeScreen.kt does not call refreshDrawerAppIcon at all three per-app sites — the targeted refresh is incomplete"
echo "ok: the targeted icon refresh — one app re-resolved, no full pack reload (item 6)"
# (d) Haptics sync (item 7): one settings read per play, and the click
# fires BEFORE the vibrate.
grep -F 'private fun playGates' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" > /dev/null \
  || fail "Haptics.kt has no playGates — play() still reads the settings store twice per press"
[ "$(grep -c 'val gates = playGates(context)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt")" = "2" ] \
  || fail "Haptics.kt does not use playGates in both play() and playLongPress() — one of them still reads twice"
if grep -F 'fun audioClickOn' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" > /dev/null; then
  fail "Haptics.kt still has audioClickOn — the second settings read per press is still there"
fi
CLICK_LINE="$(sed -n '/fun play(effect/,/^    }/p' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" | grep -n 'ClickSounds.play(effect.clickSound)' | head -1 | cut -d: -f1)"
VIB_LINE="$(sed -n '/fun play(effect/,/^    }/p' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" | grep -n 'vibrateDelayed(context, effect' | head -1 | cut -d: -f1)"
[ -n "$CLICK_LINE" ] && [ -n "$VIB_LINE" ] && [ "$CLICK_LINE" -lt "$VIB_LINE" ] \
  || fail "play() does not fire the click before the vibrate — the sound still lags the motor"
echo "ok: the haptics sync — one settings read per play, click before vibrate (item 7)"
# (e) Dock icons (item 8): a custom icon on an unassigned TALK/CENTRE
# slot shows — the picker offers Change icon for those slots, the
# override resolves alone, and the dock consults it first.
grep -F 'slot == AssignmentSlots.TALK || slot == AssignmentSlots.CENTRE' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never offers Change icon for unassigned TALK/CENTRE — the dock picker gate is still assigned-only"
grep -F 'fun resolveSlotOverride' "$ROOT/app/src/main/kotlin/com/otto/launcher/IconPack.kt" > /dev/null \
  || fail "IconPack.kt has no resolveSlotOverride — an unassigned slot's override has no resolver"
grep -F 'iconResolver.resolveSlotOverride(override)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never resolves a slot override alone — an unassigned slot's icon is never drawn"
DOCK_LINE="$(grep -n 'if (slot != null) dockIcons\[slot\]?.let { return it }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" | head -1 | cut -d: -f1)"
NULL_LINE="$(grep -n 'if (target == null' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" | head -1 | cut -d: -f1)"
[ -n "$DOCK_LINE" ] && [ -n "$NULL_LINE" ] && [ "$DOCK_LINE" -lt "$NULL_LINE" ] \
  || fail "Dock.kt consults dockIcons[slot] after the target-null return — an unassigned slot's custom icon never shows"
echo "ok: the dock icons — Change icon on unassigned TALK/CENTRE, override resolves alone, dock consults it first (item 8)"
# (f) Card audit (item 11): the sheets are full-bleed, the D59 prompt
# is frosted, the muted colour is the sheet colour, the font is
# "System", and the pack picker rows + radio are the audit form.
[ "$(grep -c 'fullBleed = true' "$ROOT/app/src/main/kotlin/com/otto/launcher/ChangeIcon.kt")" = "2" ] \
  || fail "ChangeIcon.kt does not have fullBleed on both sheets — the card audit is incomplete"
grep -F 'fullBleed = true' "$ROOT/app/src/main/kotlin/com/otto/launcher/IconPackPicker.kt" > /dev/null \
  || fail "IconPackPicker.kt has no fullBleed — the pack picker is not full-bleed"
sed -n '/fun FolderDeleteDialog/,/^}/p' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerFolders.kt" | grep -F 'fullBleed = true' > /dev/null \
  || fail "DrawerFolders.kt FolderDeleteDialog has no fullBleed — the folder delete dialog is not full-bleed"
if grep -F '0xFF666666' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null; then
  fail "DrawerAppMenu.kt still has the hardcoded 0xFF666666 muted colour — the card audit muted fix is missing"
fi
grep -F 'val mutedColor = sheetMutedColor(isDark)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt does not use sheetMutedColor — the card audit muted fix is missing"
grep -F '.frost(hazeState, fill)' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedPage.kt" > /dev/null \
  || fail "FeedPage.kt has no .frost(hazeState, fill) — the D59 prompt is still a flat fill"
grep -F 'FeedPage(client = feedClient, isDark = isDark, hazeState = hazeState)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never passes hazeState to FeedPage — the D59 frost has no source"
grep -F 'ChoiceOption(FontChoice.SYSTEM, "System")' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no System font option — the Satoshi mapping (P5.26) is missing"
if grep -F 'ChoiceOption(FontChoice.DEFAULT, "System")' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null; then
  fail "SettingsScreen.kt still labels DEFAULT as System — Default is Satoshi now (P5.26)"
fi
if grep -F 'ChoiceOption(FontChoice.DEFAULT, "Default")' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null; then
  fail "SettingsScreen.kt still has the Default font label — the System rename (D73) is incomplete"
fi
echo "ok: the card audit — full-bleed sheets, frosted D59 prompt, sheet muted colour, System font option (Satoshi default, item 11)"
# (g) Rail drag (item 12): identity tracking, nearest-item fallback,
# pinned local copy, latch at pickup, wiggle, Done pill, drop log.
grep -F 'fun nearestRailItemAt' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt has no nearestRailItemAt — a gap between tiles ends the drag targeting"
grep -F 'fun railWiggleAngle' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt has no railWiggleAngle — the reorder tiles do not wiggle"
grep -F 'Haptics.playDragLatch()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt never plays the drag latch — the rail drag has no pickup tick"
grep -F '"OttoRail"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no OttoRail drop log — the drop mapping is not logged"
echo "ok: the rail drag — identity tracking, nearest fallback, wiggle, latch, drop log (item 12)"
# (h) Pinch relocation (item 13): the canvas pinch opens the overview.
grep -F 'onPinchOverview' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no onPinchOverview — the canvas pinch does not open the overview"
grep -F 'onPinchOverview = { overviewOpen = true }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never wires onPinchOverview — the canvas pinch opens nothing"
echo "ok: the pinch relocation — canvas pinch opens the overview (item 13)"
# (i) D121 per-widget rounded corners (item 16): the GLOBAL toggle
# is GONE (P5.15, D121) — rounded corners are a per-widget flag on
# the canvas item now, OFF by default for every widget. The Rust
# store carries rounded_corners on CanvasItemData (serde default
# false, so old stored items read as OFF) and on the UniFFI
# CanvasItem record; Kotlin carries it on CanvasItemData and passes
# it through toRecord(); the widget's long-press menu offers the
# "Rounded corners" toggle next to Resize; the three-level clip is
# gated per widget on item.roundedCorners. The old global forms
# must be absent: no widgetRoundedCorners key in the Rust schema,
# no setter in SettingsStore, no row in SettingsScreen.
grep -F 'rounded_corners: bool' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs has no rounded_corners bool on CanvasItemData — the per-widget flag (D121) is not in the Rust store"
grep -F 'pub rounded_corners: bool' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs has no rounded_corners on the CanvasItem record — the per-widget flag (D121) never reaches Kotlin"
grep -F 'val roundedCorners: Boolean = false' "$ROOT/app/src/main/kotlin/com/otto/launcher/CanvasStore.kt" > /dev/null \
  || fail "CanvasStore.kt has no roundedCorners on CanvasItemData — the per-widget flag (D121) is not stored"
grep -F 'roundedCorners = roundedCorners' "$ROOT/app/src/main/kotlin/com/otto/launcher/CanvasStore.kt" > /dev/null \
  || fail "CanvasStore.kt never passes roundedCorners to the record — the per-widget flag (D121) never reaches Rust"
grep -F 'label = "Rounded corners"' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no Rounded corners menu row — the per-widget toggle (D121) is not offered"
grep -F 'applyWidgetClip(host, item.roundedCorners)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never clips per widget — the widget clip (D121) is not gated on the item flag"
if grep -F '"widgetRoundedCorners"' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null; then
  fail "lib.rs still has the widgetRoundedCorners bool key — the global toggle (D121) was not removed"
fi
if grep -F 'fun setWidgetRoundedCorners' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null; then
  fail "SettingsStore.kt still has setWidgetRoundedCorners — the global toggle (D121) was not removed"
fi
if grep -F 'Rounded widget corners' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null; then
  fail "SettingsScreen.kt still has the Rounded widget corners row — the global toggle (D121) was not removed"
fi
echo "ok: the D121 per-widget corners — Rust flag, Kotlin flag, menu toggle, per-widget clip, global toggle gone (item 16)"
# (j) D114 move between pages (item 17): edge dwell turns the page
# mid-drag and the item's page updates with it.
grep -F 'dragTargetPage' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no dragTargetPage — the move drag cannot turn the page"
grep -F 'fun onMovePageChange' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no onMovePageChange — the dragged item's page never updates mid-drag"
grep -F 'onMovePageChange = ::onMovePageChange' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never passes onMovePageChange — the page turn has no live path"
echo "ok: the D114 move between pages — edge dwell turns the page, item page updates mid-drag (item 17)"
# (k) D115 transparent PNG custom icons (item 18): the picked photo
# is saved as PNG, with its alpha intact — JPEG has no alpha, so a
# transparent PNG flattened to black.
[ "$(grep -c 'CompressFormat.PNG' "$ROOT/app/src/main/kotlin/com/otto/launcher/ChangeIcon.kt")" = "2" ] \
  || fail "ChangeIcon.kt does not save both photo kinds as PNG — a transparent PNG custom icon still flattens"
[ "$(grep -c '".png"' "$ROOT/app/src/main/kotlin/com/otto/launcher/ChangeIcon.kt")" = "2" ] \
  || fail "ChangeIcon.kt does not name both icon files .png — the saved icon files are not PNG"
if grep -F 'CompressFormat.JPEG' "$ROOT/app/src/main/kotlin/com/otto/launcher/ChangeIcon.kt" > /dev/null; then
  fail "ChangeIcon.kt still saves JPEG — a transparent PNG custom icon still flattens to black"
fi
if grep -F '".jpg"' "$ROOT/app/src/main/kotlin/com/otto/launcher/ChangeIcon.kt" > /dev/null; then
  fail "ChangeIcon.kt still names an icon file .jpg — the saved icon files are not PNG"
fi
echo "ok: the D115 transparent PNG icons — both photo saves are PNG with alpha intact (item 18)"
# (l) Dex: the new P5.10 entry points are in the built APK.
FOUND_P510=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'resolveSlotOverride' > /dev/null; then FOUND_P510="$dex"; break; fi
done
[ -n "$FOUND_P510" ] || fail "no classes*.dex references resolveSlotOverride — the dock-icon fix (P5.10) is not in the APK"
echo "ok: the P5.10 entry points are in the dex (resolveSlotOverride)"
# (m) Version: the shipped APK must be the P5.10 build (same BADGING
# captured in gate 10 — re-grepped here so gate 50 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 51. P5.11 checklist fix build (D72 sixth refinement + auto-hide mechanism + home-pages-only, overview preview refinement, D68 tilt tune, move-drag rework: swap + folder-on-drop-only + full-page drop refused + 'st' fragment + Done-over-pencil + widget-handle extras, D113 toggle no-effect fix, widget resize affordance) =="
# Gate 51: P5.11 — the P5.10 checklist fix build. One check per item
# family (minimum); the moved gates (40(f), 40(g), 42(e), 50(b)) prove
# the renamed forms, this gate proves the rest. Discrimination: MUST
# fail on the P5.10 tree/APK and pass on P5.11.
# (a) D72 sixth refinement — the line + slide + auto-hide mechanism
# + home-pages-only: the indicator is a 20x3dp line (gate 40(f)
# proves its size) that slides ±6dp on the settled page; the
# auto-hide is a Unit-keyed snapshotFlow watcher (the P5.10 keyed
# LaunchedEffect restarted on every key change and its 1.5 s timer
# never completed), and the Popup is gated on indicatorAllowed so
# it shows only on the home pages — never in the drawer, never over
# open cards/sheets.
grep -F 'snapshotFlow { pagerState.currentPage to pagerState.isScrollInProgress }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no snapshotFlow page watcher — the D72 auto-hide (P5.11) has no mechanism"
grep -F 'indicatorAllowed' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never gates on indicatorAllowed — the D72 indicator (P5.11) is not home-pages-only"
grep -F 'indicatorAllowed = indicatorAllowed' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never passes indicatorAllowed — the D72 home-pages-only gate has no source"
if grep -F 'indicatorScrolling' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has indicatorScrolling — the D72 auto-hide (P5.11) is still the broken keyed form"
fi
echo "ok: the D72 sixth refinement — line + snapshotFlow auto-hide + home-pages-only (item 3/4)"
# (b) Overview preview refinement (item 6): the thumbnails are
# miniatures now — apps show their real icon, widgets their provider
# label, free-placed items are positioned from their fractions
# (the old preview dropped every free-placed item and rendered
# widgets as blank slabs).
grep -F 'widgetLabels[item.id]' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never labels overview widgets — the overview preview (P5.11) has no widget labels"
grep -F 'item.x * contentW' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never positions free-placed overview items by fraction — the overview preview (P5.11) still drops them"
grep -F 'widgetLabels = widgetLabels' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never passes widgetLabels to the overview — the overview preview (P5.11) has no labels"
echo "ok: the overview preview refinement — real icons, labelled widget slabs, free-placed items included (item 6)"
# (c) D68 tilt tune (item 7): -35° turn, 10x camera distance (gate
# 40(g) proves both; re-grepped here so gate 51 stands alone).
grep -F 'rotationY = (-35f * pageOffset * sqrt(absOffset)).coerceIn(-30f, 30f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no -35° turn — the D68 tilt tune (P5.11) is not in"
grep -F 'cameraDistance = 10f * density.density' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no 10x camera distance — the D68 tilt tune (P5.11) is not in"
echo "ok: the D68 tilt tune — -35° turn, 10x camera distance (item 7)"
# (d) Move-drag rework (items 10/14): swap on leaving an occupied
# cell, folder only on the drop, full-page drop refused (the item
# returns to its origin), free-drop fractions clamped so the whole
# item stays on-canvas, and free-placed items occupy their cells.
grep -F 'fun onCanvasMoveSwap' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no onCanvasMoveSwap — the move swap (P5.11) has no handler"
grep -F 'onMoveSwap = ::onCanvasMoveSwap' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never passes onMoveSwap — the move swap (P5.11) has no path"
grep -F 'onMoveSwap(dragged, occupant)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never calls onMoveSwap — the drag (P5.11) never swaps"
grep -F 'fun onCanvasMoveDropRefused' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no onCanvasMoveDropRefused — the refused drop (P5.11) has no handler"
grep -F 'onMoveDropRefused = ::onCanvasMoveDropRefused' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never passes onMoveDropRefused — the refused drop (P5.11) has no path"
grep -F 'val dropped = dropCanvasItem(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never reads the drop result — the full-page drop (P5.11) cannot be refused"
if grep -F 'val freeOther = nearestFreeCell(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still falls back to the other page on drop — the full-page drop (P5.11) is not refused"
fi
grep -F 'hoverCellFor' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no hoverCellFor — the swap (P5.11) has no hover cell"
grep -F 'clampDragOffset' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no clampDragOffset — the dragged item (P5.11) can still hang half off the edge"
grep -F 'item.x * cols - item.spanCols / 2f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never counts free-placed items in canvasCellFree — a full page (P5.11) still accepts a drop"
echo "ok: the move-drag rework — swap, folder-on-drop-only, full-page drop refused, clamped drag (items 10/14)"
# (e) D113 toggle no-effect fix (item 13): the P5.10 Compose
# Modifier.clip on the AndroidView wrapper does NOT clip an embedded
# Android View's drawing — that is why the toggle changed nothing.
# The clip lives on the View itself now: clipToOutline + a rounded
# 12dp ViewOutlineProvider, applied in the AndroidView update block.
grep -F 'clipToOutline = true' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never sets clipToOutline — the widget clip (D113, P5.11) is not on the View"
grep -F 'roundedWidgetOutlineProvider' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no roundedWidgetOutlineProvider — the widget clip (D113, P5.11) has no outline"
if grep -F 'Modifier.clip(RoundedCornerShape(12.dp))' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still clips the AndroidView wrapper with Compose — the widget clip (D113) is still the no-effect form"
fi
echo "ok: the D113 toggle fix — clipToOutline + rounded ViewOutlineProvider on the host view (item 13)"
# (f) Widget resize affordance + Done-over-pencil (items 16 + 10
# extra): the widget menu offers Resize again (it enters move mode,
# where the 8 handles show), and the Done pill sits at its ORIGINAL
# pre-P5.11 position — 12dp from the top/right (D120, P5.13: Robert
# put it back where it was; the pencil overlap is accepted and closed.
# The P5.11 44dp and P5.12 72dp moves are gone.)
grep -F 'label = "Resize",' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no Resize menu row — the widget resize affordance (P5.11) is missing"
grep -F 'padding(top = 12.dp, end = 12.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt Done pill is not 12dp from the top/right — the Done pill (D120, P5.13) is not back at its original position"
if grep -F 'padding(top = 72.dp, end = 16.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the Done pill 72dp down — the P5.12 move is still in"
fi
if grep -F 'padding(top = 44.dp, end = 16.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the Done pill 44dp down — the P5.11 move is still in"
fi
echo "ok: the widget Resize menu row + Done pill back at its original 12dp position (D120)"
# (g) Dex: the new P5.11 entry points are in the built APK.
FOUND_P511=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'onCanvasMoveSwap' > /dev/null; then FOUND_P511="$dex"; break; fi
done
[ -n "$FOUND_P511" ] || fail "no classes*.dex references onCanvasMoveSwap — the move swap (P5.11) is not in the APK"
echo "ok: the P5.11 entry points are in the dex (onCanvasMoveSwap)"
# (h) Version: the shipped APK must be the P5.11 build (same BADGING
# captured in gate 10 — re-grepped here so gate 51 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 52. P5.12 fix build (D113 host-view clip, widget resize, D117 folders-by-menu + swap-on-entry, item-14 free-drop refusal + Done 72dp + long-press gate + clamp margin, D68 hinge-at-the-edge, D116 rail-under-cards, D118 real miniatures) =="
# Gate 52: P5.12 — the P5.11 re-test fix build. One check per item
# family (minimum); the moved gate (51(f), Done pill 44dp -> 72dp)
# proves the renamed form, this gate proves the rest.
# Discrimination: MUST fail on the P5.11 tree/APK and pass on P5.12.
# (a) D113 host-view clip (item 13): the P5.11 frame-only clip never
# cut the radar widget's corners — the outline was never invalidated
# and the host view (the View that draws the RemoteViews) was never
# clipped. The clip is on the host view now, in the factory and on
# every recomposition, with invalidateOutline() after setting the
# provider so the outline is recomputed from the real size.
grep -F 'applyWidgetClip' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no applyWidgetClip — the widget clip (D113, P5.12) has no host-view helper"
grep -F 'applyWidgetClip(host, item.roundedCorners)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never clips the host view — the widget clip (D113, P5.12) is still frame-only"
grep -F 'invalidateOutline()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never invalidates the outline — the widget clip (D113, P5.12) can go stale"
grep -F 'applyWidgetClip(hostView, item.roundedCorners)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never clips the host view at creation — the widget clip (D113, P5.12) is not in the factory"
echo "ok: the D113 host-view clip — applyWidgetClip on frame + host view, invalidateOutline (item 13)"
# (b) Widget resize (item 16): the handles show but the drag never
# started — WidgetLongPressFrame.onTouchEvent returned true
# unconditionally and swallowed every touch on the widget before it
# could reach the Compose detector. In move mode it returns false
# now, so the handle drag starts. The handles hug the widget's edges
# (inset by their radius, shared centres for hit-test and drawing),
# and the widget stops wiggling while a handle is held.
grep -F 'widgetResizeHandleCentres' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no widgetResizeHandleCentres — the resize handles (P5.12) have no shared inset centres"
grep -F 'if (!longPressEnabled) return false' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt WidgetLongPressFrame still swallows touches in move mode — the resize drag (P5.12) never starts"
grep -F 'resizing = isMoving && resizeActive' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never suppresses the wiggle during resize — the widget (P5.12) still wiggles on a handle drag"
grep -F 'resizeActive = true' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never sets resizeActive — the resize drag (P5.12) has no in-flight state"
echo "ok: the widget resize — inset handles, frame lets the touch through, no wiggle while resizing (item 16)"
# (c) D117 folders by long-press + swap-on-entry (items 10 + 11):
# the menu gains "Move to folder" (existing folders + "New
# folder…"); the drag only ever swaps, promptly on entry; the
# folder-on-drop path and the two-app fold are gone.
grep -F 'label = "New folder…"' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no New folder menu row — the canvas folder menu (D117) is missing"
grep -F 'commitCanvasFolderSingle' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no commitCanvasFolderSingle — the menu folder path (D117) has no creator"
grep -F 'addAppToCanvasFolder(item, folder)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never files the menu app into a folder — the canvas folder menu (D117) has no path"
grep -F 'cellOccupants[hoverCell]' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never swaps on entry — the swap (D117) is still the lagging swap-on-leaving"
if grep -F 'onCreateFolder(item, occupant)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still folds a folder on drop — the drag (D117) is not swap-only"
fi
if grep -F 'fun commitCanvasFolder(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still has the two-app fold — the drag-to-fold path (D117) is not gone"
fi
if grep -F 'cellOccupants[prev]' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still swaps on leaving — the swap (D117) is not on entry"
fi
echo "ok: D117 — Move to folder menu, swap-on-entry, no folder on drop (items 10 + 11)"
# (d) Item-14 refusal + extras: the free branch had no refusal at
# all, so a drop onto a full page always landed where the finger
# was, under the widget. A free drop that would overlap an existing
# item is refused now. The Done pill is back at its original 12dp
# position (D120, P5.13), the long-press runnable re-checks its gate,
# and the live-drag clamp keeps a 16dp margin inside the canvas.
grep -F 'dropLeft < oLeft + oW' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no free-drop overlap check — the free drop (item 14) is still never refused"
grep -F 'padding(top = 12.dp, end = 12.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt Done pill is not 12dp from the top/right — the Done pill (D120, P5.13) is not back at its original position"
grep -F 'if (!longPressEnabled) return@Runnable' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt long-press runnable never re-checks its gate — the widget (item 14) can still enter move mode mid-drag"
grep -F 'val margin = with(density) { 16.dp.toPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt drag clamp has no 16dp margin — the label (item 14) can still hang off the edge"
echo "ok: item 14 — free-drop refusal, Done 12dp (D120), long-press gate, clamp margin"
# (e) D68 hinge-at-the-edge (item 7): the page pivots around its
# near edge (the edge facing the other page) like a revolving door,
# instead of around its centre. The pivot is the right edge for a
# page turning away left (pageOffset < 0), the left edge for a page
# turning in from the right.
grep -F 'transformOrigin = TransformOrigin(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no transformOrigin — the D68 hinge (P5.12) still pivots on the centre"
grep -F 'if (pageOffset < 0f) 1f else 0f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never picks the near edge — the D68 hinge (P5.12) has no edge pivot"
grep -F 'rotationY = (-35f * pageOffset * sqrt(absOffset)).coerceIn(-30f, 30f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no -35° turn — the D68 hinge (P5.12) lost the tuned turn"
echo "ok: the D68 hinge-at-the-edge — near-edge pivot, -35° turn (item 7)"
# (f) D116 rail hides under cards: whenever any card/sheet is open,
# the rail auto-hides completely — no part visible, not even a
# sliver. The rail is gated on the sheet-only part of the
# full-bleed-sheet set (sheetHidesRail) plus the popup overlap test
# (popupCoversRail, P104 F17) — the Overview sheet left a sliver
# peeking at the right edge, and a popup that only partly covers the
# strip left one too.
grep -F 'if (settings.railVisible && !feedSettled && !sheetHidesRail && !popupCoversRail)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt rail gate does not hide the rail under sheets — the rail (D116) still peeks out"
grep -F 'newCanvasFolderApp != null' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt fullBleedSheetOpen has no newCanvasFolderApp — the rail (D116) set is incomplete"
echo "ok: D116 — rail hides completely under any card/sheet (P104 F17: sheets via sheetHidesRail, popups only on overlap)"
# (g) D118 real miniatures (item 6): the overview thumbnails show
# each page itself — the widget's snapshot bitmap (its actual
# content, taken when the overview opens), not a labelled slab. A
# widget with no snapshot falls back to the polished slab.
grep -F 'snapshotWidgetViews' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no snapshotWidgetViews — the overview (D118) has no miniature source"
grep -F 'widgetHostViews[item.id] = hostView' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never registers the host view — the overview (D118) has nothing to snapshot"
grep -F 'widgetSnapshots[item.id]' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never draws the widget snapshot — the overview (D118) is still slabs"
grep -F 'val first = snapshotWidgetViews(widgetHostViews, roundedIds = widgetRounded.filterValues { it }.keys)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never snapshots on overview open — the miniatures (D118) are never taken"
echo "ok: D118 — real overview miniatures from widget snapshots (item 6)"
# (h) Dex: the new P5.12 entry points are in the built APK.
FOUND_P512=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'applyWidgetClip' > /dev/null && \
     strings "$dex" | grep -F 'commitCanvasFolderSingle' > /dev/null && \
     strings "$dex" | grep -F 'snapshotWidgetViews' > /dev/null && \
     strings "$dex" | grep -F 'widgetResizeHandleCentres' > /dev/null; then FOUND_P512="$dex"; break; fi
done
[ -n "$FOUND_P512" ] || fail "no classes*.dex references the P5.12 entry points (applyWidgetClip / commitCanvasFolderSingle / snapshotWidgetViews / widgetResizeHandleCentres) — the P5.12 build is not in the APK"
echo "ok: the P5.12 entry points are in the dex"
# (i) Version: the shipped APK must be the P5.12 build (same BADGING
# captured in gate 10 — re-grepped here so gate 52 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 53. P5.13 fix build (D113 clip on the RemoteViews root + layout re-assert, resize/drop crash guard, item-14 commit-point refusal, no-lift drag, D118 snapshot retry + adjacent page, D68 arc + light sweep, D119 wallpaper labels, D120 Done back to 12dp) =="
# Gate 53: P5.13 — the P5.12 re-test fix build. One check per item
# family (minimum); the moved gates (51(f), 52(d) Done pill 72dp ->
# 12dp; 52(g) snapshot assignment) prove the renamed forms, this gate
# proves the rest.
# Discrimination: MUST fail on the P5.12 tree/APK and pass on P5.13.
# (a) D113 clip, third level (item 13): the P5.12 host-view clip never
# cut the radar widget's corners on device — the frame-only clip
# (P5.11) and the host-view clip (P5.12) both failed. The clip goes
# on the RemoteViews root too (the host view's child, the view that
# actually draws the widget's content), and a layout listener
# re-asserts the clip on every layout — the outline is computed from
# the view's size, and the factory/update can both run before the
# view is laid out (size 0 → an empty outline never recomputed).
# The gate asserts the clip is on the actual host view and its content
# root — never a pixel measurement of the corners (that misled P5.12).
grep -F 'applyWidgetClip(host, item.roundedCorners)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never clips the host view — the widget clip (D113, P5.13) is still frame-only"
grep -F 'applyWidgetClip(root, item.roundedCorners)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never clips the RemoteViews root — the widget clip (D113, P5.13) never reaches the content view"
grep -F 'layoutClipListener' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no layoutClipListener — the widget clip (D113, P5.13) is never re-asserted on layout"
grep -F 'addOnLayoutChangeListener(clipListener)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never installs the layout clip listener — the widget clip (D113, P5.13) has no layout hook"
grep -F 'removeOnLayoutChangeListener' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never removes the layout clip listener — the widget clip (D113, P5.13) leaks it"
grep -F 'roundedCorners = item.roundedCorners' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never stores the live toggle for the listener — the widget clip (D113, P5.13) can go stale"
echo "ok: the D113 clip — host view + RemoteViews root + layout re-assert (item 13)"
# (b) Resize/drop crash (item 16 + item 14): clampDragOffset built a
# coerceIn range with max -42.0 below min 42.0 for a full-width widget
# and coerceIn throws on an inverted range. The range is clamped
# itself now (minOf/maxOf) so it can never invert, for any item, from
# either entry point (Resize entry + drag onto page 2).
# P5.18 (item 1 + item 2b): the ranges also include 0 now (the 0f
# in the minOf/maxOf) — the rest position is in the range, so a Zero
# offset stays Zero instead of jumping 16dp toward the centre.
grep -F 'val loX = minOf(margin - x, 0f, canvasSize.width - margin - (x + w))' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt drag clamp has no minOf guard — the crash (item 16) can still fire"
grep -F 'offset.x.coerceIn(loX, hiX)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt drag clamp does not use the guarded range — the crash (item 16) can still fire"
if grep -F 'offset.x.coerceIn(margin - x, canvasSize.width - margin - (x + w))' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still coerces the raw inverted range — the crash (item 16) is still in"
fi
echo "ok: the resize/drop crash guard — the clamp range can never invert (items 16 + 14)"
# (c) Item-14 refusal, commit-point guard: the drop validates the
# FINAL placed rect with the positioning math (widgetRect) before
# anything is saved, in both branches — no placement path can store
# an overlap, and a refused drop returns the app to its origin.
grep -F 'fun dropRectOverlaps(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no dropRectOverlaps — the drop (item 14) has no commit-point guard"
grep -F 'widgetRect(other, cols, rows, canvasSize)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt commit-point guard does not use the positioning math — the drop (item 14) can still land on a widget"
grep -F 'dropRectOverlaps(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never calls the commit-point guard — the drop (item 14) is still unguarded"
echo "ok: item 14 — commit-point drop refusal in both branches"
# (d) D117 drag rendering (item 10): the dragged icon must NOT lift
# above the row — the 1.06x scale is gone; zIndex alone gives the
# draw order, and the icon stays flat, the same size, in the row
# plane. There is no second render path (each item renders once in
# the page loop), so no code change for a duplicate — the P5.12
# "two Metrolists" was a misread of the small chat thumbnails (the
# frames show exactly one icon each; see BUILD.md §0).
if grep -F 'scaleX = 1.06f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still scales the dragged icon 1.06x — the drag (D117) still lifts it above the row"
fi
if grep -F 'scaleY = 1.06f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still scales the dragged icon 1.06x — the drag (D117) still lifts it above the row"
fi
grep -F 'zIndex(if (lifted) 1f else 0f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt lost the dragged icon's zIndex — the drag (D117) has no draw order"
echo "ok: D117 — no lift on the dragged icon, zIndex kept (item 10)"
# (e) D118 real miniatures (item 6): the P5.12 capture silently
# dropped every failure and the pager composed only the current page,
# so page 2's host views did not exist until the user swiped there.
# The adjacent page stays composed now, failures are logged, the
# overview re-captures once for the widgets the first pass missed,
# and the captures merge over the last good snapshots (a transient
# miss keeps the previous miniature; the polished slab is only for a
# widget never snapshotted).
grep -F 'beyondViewportPageCount = 1' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt pager has no beyondViewportPageCount — the overview (D118) still cannot snapshot page 2 from home"
grep -F 'Log.w("OttoOverview"' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never logs a snapshot failure — the overview (D118) still fails silently"
grep -F 'onlyIds = missing' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never retries the missed snapshots — the overview (D118) still drops them"
grep -F 'widgetSnapshots = widgetSnapshots + first' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never keeps the last good snapshots — the overview (D118) still blanks on a transient miss"
if grep -F 'widgetSnapshots = emptyMap()' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still clears the snapshots on close — the overview (D118) still loses the last good miniature"
fi
echo "ok: D118 — adjacent page composed, snapshot retry + cache, failures logged (item 6)"
# (f) D68 ninth refinement (arc + light sweep, P5.15): the page dips
# 16dp at mid-turn and a faint highlight (max alpha 0.04 in P104 F20 —
# the P104 narrowing halves the P5.19 0.08) travels across it.
# The ninth doubled the eighth refinement (8dp / 0.08), which Robert
# could not see on device (2026-12-04 16:35 EST). Both peak at
# mid-turn and vanish at the ends. The hinge itself is untouched.
grep -F 'translationY = dipPx * sin(absOffset * PI).toFloat()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no page dip — the D68 arc (P5.13) is not in"
# P5.17 (D68 tenth refinement): the sweep is a narrow vertical band
# now, not a radial glow — the alpha is sin⁴ (0.04 peak in P104 F20,
# faster fall-off) and the gradient is linear, ~108 px wide, centred
# on the travelling centre.
# P107 (F40): the sweep overlay is REMOVED — the assertions below are absence checks now.
if grep -F 'val sweepAlpha = 0.01f * sweepSin * sweepSin * sweepSin * sweepSin' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep alpha — the F40 removal is incomplete"
fi
if grep -F 'Brush.linearGradient(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the linear sweep band — the F40 removal is incomplete"
fi
if grep -F 'val sweepHalfWidth = sweepBasisPx * 0.02f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep half-width — the F40 removal is incomplete"
fi
grep -F 'transformOrigin = TransformOrigin(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt lost the hinge transformOrigin — the D68 hinge (P5.13) is broken"
grep -F 'rotationY = (-35f * pageOffset * sqrt(absOffset)).coerceIn(-30f, 30f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt lost the -35° turn — the D68 hinge (P5.13) is broken"
echo "ok: the D68 arc — dip 16dp, hinge untouched; the light sweep is removed (F40)"
# (g) D119 wallpaper labels: canvas + drawer labels follow the
# wallpaper via the WallpaperColors hint (HINT_SUPPORTS_DARK_TEXT),
# recomputed on wallpaper change (every ON_RESUME); frost text stays
# mode-driven. The hint is the system's own colour analysis — not the
# P2.3 bitmap-luminance read that failed three times.
grep -F 'fun labelColorForWallpaperHint(wallpaperDark: Boolean?, isDark: Boolean): Color' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no labelColorForWallpaperHint — the wallpaper labels (D119) have no colour rule"
grep -F 'isStatusBarBackgroundDark(WallpaperManager.getInstance(context))' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never reads the wallpaper hint — the wallpaper labels (D119) have no source"
grep -F 'private data class WallpaperLoad(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt wallpaper state has no WallpaperLoad — the wallpaper labels (D119) have nowhere to flow from"
grep -F 'wallpaperDark = wallpaperDark' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never passes the wallpaper hint on — the wallpaper labels (D119) are not wired"
grep -F 'labelColorForWallpaperHint(wallpaperDark, isDark)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt never takes the wallpaper hint — the drawer labels (D119) still follow the mode"
grep -F 'headerColorForWallpaperHint(wallpaperDark, isDark)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt never takes the wallpaper hint for headers — the drawer headers (D119) still follow the mode"
grep -F 'val doneColor = if (isDark) drawerLabelColor(isDark) else Color.Black' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt Done no longer follows the mode colour — the frost text (D119) follows the wallpaper"
echo "ok: D119 — canvas + drawer labels follow the wallpaper hint, frost text stays mode-driven"
# (h) D120 Done pill: back at its ORIGINAL pre-P5.11 position — 12dp
# from the top/right. The pencil overlap is accepted and closed.
grep -F 'padding(top = 12.dp, end = 12.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt Done pill is not 12dp from the top/right — the Done pill (D120) is not back at its original position"
if grep -F 'padding(top = 72.dp, end = 16.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the Done pill 72dp down — the P5.12 move is still in"
fi
if grep -F 'padding(top = 44.dp, end = 16.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the Done pill 44dp down — the P5.11 move is still in"
fi
echo "ok: D120 — Done pill back at its original 12dp position"
# (i) Dex: the new P5.13 entry points are in the built APK.
FOUND_P513=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'dropRectOverlaps' > /dev/null && \
     strings "$dex" | grep -F 'labelColorForWallpaperHint' > /dev/null && \
     strings "$dex" | grep -F 'headerColorForWallpaperHint' > /dev/null && \
     strings "$dex" | grep -F 'layoutClipListener' > /dev/null; then FOUND_P513="$dex"; break; fi
done
[ -n "$FOUND_P513" ] || fail "no classes*.dex references the P5.13 entry points (dropRectOverlaps / labelColorForWallpaperHint / headerColorForWallpaperHint / layoutClipListener) — the P5.13 build is not in the APK"
echo "ok: the P5.13 entry points are in the dex"
# (j) Version: the shipped APK must be the P5.13 build (same BADGING
# captured in gate 10 — re-grepped here so gate 53 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"


echo "== 54. P5.14 launch-crash hotfix (D68 sweep, zero-radius radial gradient) =="
# (a) Size guard: the sweep overlay is only composed when the canvas has
# a real size — canvasSize starts as IntSize.Zero until measured, and the
# adjacent page is composed at launch with absOffset = 1 (beyondViewportPageCount
# = 1, P5.13 D118), so an unguarded sweep drew with radius 0 and
# RadialGradient threw ("ending radius must be > 0") on the first frame —
# the app never launched (Robert, 2026-12-04 13:25 EST, two identical reports).
# P5.18 (D68 eleventh refinement): the band is screen-space now, above
# the pager — it has no absOffset at all (its progress is turnFrac,
# from the pager's scroll position), so the guard is the canvas-size
# half only. The launch-crash protection (no overlay at zero size) is
# unchanged.
# P107 (F40): the sweep overlay is REMOVED — the assertions below are absence checks now.
if grep -F 'if (canvasSize.width > 0 && canvasSize.height > 0) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep size guard — the F40 removal is incomplete"
fi
# (b) Radius floor — SUPERSEDED in P5.17 (D68 tenth refinement): the
# sweep is a vertical band with a LINEAR gradient now, so there is no
# radius at all to be zero — the P5.13 crash vector (RadialGradient
# with a zero ending radius) is gone by construction, not by a floor.
# The check asserts the old form is fully gone: no sweepRadius, no
# radial gradient, no radius argument in the sweep.
if grep -F 'val sweepRadius' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has a sweepRadius — the P5.13 launch-crash vector is still in"
fi
if grep -F 'Brush.radialGradient(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has a radial sweep gradient — the P5.13 launch-crash vector is still in"
fi
if grep -F 'radius = sweepRadius,' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still passes a radius to the sweep — the P5.13 launch-crash vector is still in"
fi
# (c) The old unguarded forms must be gone: the bare absOffset-only
# condition and the raw maxOf radius.
if grep -F 'if (absOffset > 0.001f) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the unguarded sweep condition — the P5.13 launch crash is still in"
fi
if grep -F 'radius = maxOf(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the raw maxOf sweep radius — the P5.13 launch crash is still in"
fi
echo "ok: the sweep is gone (F40) — no overlay at zero size, no radius; the launch crash cannot fire"
# (d) Sibling audit — REWRITTEN in P5.17 (D68 tenth refinement): the
# sweep is a linear band now, so there is NO radial gradient left in
# the tree at all — the P5.13 crash vector is gone everywhere, not
# just floored in the sweep. The audit asserts zero radial gradients
# anywhere (a radial gradient with a size-derived radius would crash
# the same way the sweep did).
RADIAL_COUNT="$(grep -c -F 'Brush.radialGradient(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" || true)"
[ "$RADIAL_COUNT" = "0" ] || fail "Brush.radialGradient count in Canvas.kt is $RADIAL_COUNT, not 0 — the P5.13 launch-crash vector is still in the tree"
if grep -r -F 'radialGradient(' "$ROOT/app/src/main/kotlin" --exclude='Canvas.kt' > /dev/null; then
  fail "a radial gradient exists outside Canvas.kt — the sibling audit is incomplete"
fi
if grep -r -F 'RadialGradient(' "$ROOT/app/src/main/kotlin" > /dev/null; then
  fail "a direct RadialGradient use exists in the tree — the sibling audit is incomplete"
fi
echo "ok: sibling audit — no radial gradient anywhere in the tree"
# (e) The sweep itself is unchanged apart from the guards and the
# ninth-refinement doubling (16dp / 0.16) — and the P5.17 tenth
# refinement, which narrowed it to a band (linear gradient, sin⁴
# alpha), and the P5.19 twelfth refinement, which halves the peak to
# 0.04 and moves the width to the screen: the dip, the faint
# highlight, the peak (0.04) and the hinge are all still there.
if grep -F 'val sweepAlpha = 0.01f * sweepSin * sweepSin * sweepSin * sweepSin' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep alpha — the F40 removal is incomplete"
fi
grep -F 'translationY = dipPx * sin(absOffset * PI).toFloat()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt lost the page dip — the D68 arc (P5.13) is broken"
grep -F 'rotationY = (-35f * pageOffset * sqrt(absOffset)).coerceIn(-30f, 30f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt lost the -35° turn — the D68 hinge (P5.13) is broken"
echo "ok: the sweep is gone (F40); the dip + hinge are unchanged"
# (f) Version: the shipped APK must be the P5.14 build (same BADGING
# captured in gate 10 — re-grepped here so gate 54 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 55. P5.15 fix build (D121 per-widget corners, resize refinement + D122 bold-line handles, D124 dim + D123 close + D125 swipe, D117 flat drag, D118 snapshot retry + blank detection, D68 ninth refinement) =="
# Discrimination: MUST fail on the P5.14 tree/APK and pass on P5.15.
# (a) D121 per-widget toggle (item 13): the menu offers "Rounded
# corners" next to Resize for widgets, and the toggle flips the
# item's own flag (the global toggle's removal is gate 51(i)).
grep -F 'onToggleRoundedCorners' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt menu has no onToggleRoundedCorners — the per-widget toggle (D121) has no callback"
grep -F 'fun toggleWidgetRoundedCorners' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no toggleWidgetRoundedCorners — the per-widget toggle (D121) has no save path"
grep -F 'it.copy(roundedCorners = !it.roundedCorners)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never flips roundedCorners — the per-widget toggle (D121) does not persist"
echo "ok: D121 — menu toggle + flip + save (item 13)"
# (b) D122 CORRECTED handles (item 16, P5.16 — Robert 2026-12-04
# 18:06 EST: "The outlines should not have changes"): the outline
# is the regular 1dp outline (D110, the Frost border), NOT the P5.15
# bold band (4.5dp rim + 3dp outline) and NOT the 18dp corner
# brackets. Only the 8 dots become short small line segments
# (~12dp long, ~3dp wide, bolder than the outline) at the 8 handle
# centres. The handles still take the rect + rounding (the live
# rect while a handle is held) and follow the widget's rounding.
grep -F 'rect = handleRect,' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt handles do not take the live rect — the handles (D122) do not follow the finger"
grep -F 'rounded: Boolean,' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt WidgetResizeHandles takes no rounded — the handles (D122) do not follow the widget rounding"
grep -F 'drawRoundRect(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt draws no outline — the resize handles (D122) have no outline"
grep -F 'style = Stroke(width = with(density) { 1.dp.toPx() })' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt outline is not the regular 1dp outline — the handles (D122) are still the bold band"
grep -F 'rounded = moveItem!!.roundedCorners || selfRounded' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt handles ignore the widget rounding — the outline (D122) does not follow D121 or self-rounded"
if grep -F 'style = Stroke(width = with(density) { 4.5.dp.toPx() })' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the 4.5dp rim — the resize handles (D122) are still the bold band"
fi
if grep -F 'widgetResizeHandleCentres(rect, density).map { it.second }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still draws the 8 frosted circles — the resize handles (D122) were not replaced"
fi
echo "ok: D122 — regular 1dp outline + 8 line segments, no bold band, no dots (item 16)"
# (c) Resize 1:1 tracking + non-interactive widget (item 16): the
# live rect follows the finger on every drag event (not only on a
# span change), the widget renders at it, and the frame makes the
# widget inert in move mode so a tap can never open the app.
# P5.16 (item 16, audit §2b): the P5.15 intercept
# (onInterceptTouchEvent returning true) STARVED the resize — it
# claimed the gesture, then onTouchEvent returning false dropped
# the moves. The inertness now lives in dispatchTouchEvent
# (returns false while blocked: no child is offered the touch,
# and the frame never becomes the gesture target, so the touch
# bubbles to Compose).
grep -F 'fun resizeLiveRectForHandle(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no resizeLiveRectForHandle — the resize (item 16) has no live rect"
grep -F 'resizeLiveRect = resizeLiveRectForHandle(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never sets the live rect on a drag event — the resize (item 16) does not track 1:1"
# P5.17 (item 4): the live-rect argument grew a settle branch — after
# the handle is let go, the widget glides to its span rect (settleWidgetRect)
# instead of switching instantly. The first line is the same live-rect
# render; the second line is the settle.
grep -F 'liveRect = if (isMoving && resizeActive) resizeLiveRect' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never renders at the live rect — the resize (item 16) still jumps a cell at a time"
grep -F 'else if (isMoving && resizeSettling) settleWidgetRect else null,' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never glides to the span rect on release — the resize (item 16) still snaps on release"
grep -F 'var inputBlocked: Boolean = false' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt WidgetLongPressFrame has no inputBlocked — the widget (item 16) is still tappable in move mode"
grep -F 'it.inputBlocked = moveMode' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never blocks widget input in move mode — the widget (item 16) can still open its app"
grep -F 'override fun dispatchTouchEvent(ev: MotionEvent): Boolean {' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt frame has no dispatchTouchEvent — the widget (item 16) inertness has no home"
if grep -F 'if (inputBlocked) return true' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt frame still intercepts while blocked — the resize (item 16) is still starved"
fi
echo "ok: resize — live rect 1:1 tracking, widget inert in move mode (item 16)"
# (d) D124 dim the dragged icon (item 14): the refusal is computed
# on every drag event from the same conditions the drop refuses
# on, and the dragged item renders at 0.4 alpha while it would be
# refused.
grep -F 'fun wouldDropBeRefused(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no wouldDropBeRefused — the dim (D124) has no refusal test"
grep -F 'dropRefusedNow = if (draggedNow != null) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never computes the refusal during the drag — the dim (D124) never updates"
grep -F 'alpha = if (dimmed) 0.4f else 1f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never dims the dragged item — the refusal feedback (D124) is not drawn"
grep -F 'dimmed = isMoving && dropRefusedNow' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never passes the dim to the dragged item — the refusal feedback (D124) is not wired"
echo "ok: D124 — refusal computed per drag event, dragged icon dims (item 14)"
# (e) D123 REVISED (P101, item 14): a refused drop does NOT close
# edit mode any more — the editor stays open (the Done pill stays)
# and the pager returns to the edit-start page. The call is inside
# the refused-drop block — the Done pill's own onMoveModeExit()
# call does not count, so this is a piped check (the replay script
# lists piped greps as UNPARSED; it is accounted here by hand: on
# P5.14 the refusal block ends at the brace, with no
# onMoveModeExit() within 10 lines).
# P5.16 (D126): D123 now fires the refused variant
# (onMoveModeExitRefused), which returns to the edit-start page
# WITHOUT exiting — the window is -A14, not -A10, because the D126
# comment added lines between the restore and the call.
# P101 (D123/D126 REVISION): the window is -A20, not -A14, because
# the revision comments added lines between the restore and the call.
if ! grep -A20 -F 'onMoveDropRefused(dragOriginItems)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" | grep -F 'onMoveModeExitRefused()' > /dev/null; then
  fail "Canvas.kt never fires the refused-drop return on a refused drop — D123 is not in"
fi
echo "ok: D123 REVISED — refused drop keeps edit mode open and returns to the edit-start page (item 14)"
# (f) D125 page swipe in edit mode (item 14): a down on empty
# canvas returns early without claiming the gesture, so the pager
# stays scrollable. A down on an item still drags it.
grep -F 'val downOnEmpty = canvasOccupantAt(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never tests for an empty-canvas down — the swipe (D125) is not detected"
grep -F 'if (downOnEmpty) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never returns early on an empty-canvas down — the swipe (D125) still drags the moved item"
echo "ok: D125 — empty-canvas down does not claim the gesture (item 14)"
# (g) D117 flat drag (items 10+11): lifted is the drag STATE, not
# the offset value — the old exact-zero test flipped false
# mid-drag at a swap, so the wiggle tilted the dragged icon.
grep -F 'lifted = isMoving && dragActive' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt lifted is not the drag state — the flat drag (D117) still uses the offset test"
if grep -F 'lifted = isMoving && dragOffset != Offset.Zero' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still computes lifted from dragOffset — the flat drag (D117) still tilts at a swap"
fi
echo "ok: D117 — lifted from dragActive, no offset test (items 10+11)"
# (h) D118 snapshots for radar + calendar (item 6): a bounded
# retry loop (~2 s) for the widgets the first pass missed, blank
# detection (a placeholder capture counts as missing), and a
# measure/layout fallback for 0-size views. The P5.13 single
# 120 ms retry is gone.
grep -F 'while (missing.isNotEmpty()' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no snapshot retry loop — the radar/calendar (D118) still get one 120 ms retry"
grep -F 'System.currentTimeMillis() + 2000' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt retry loop has no 2 s budget — the radar/calendar (D118) retry is unbounded"
grep -F 'if (distinct.size <= 2) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no blank detection — the radar/calendar (D118) can cache a placeholder as real"
grep -F 'view.measure(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never measures a 0-size view — the radar/calendar (D118) still skip silently"
grep -F 'view.layout(0, 0, pw, ph)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never lays out a 0-size view — the radar/calendar (D118) still skip silently"
if grep -F 'delay(120)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still has the single 120 ms retry — the D118 retry loop (P5.15) did not replace it"
fi
echo "ok: D118 — retry loop + blank detection + measure/layout fallback (item 6)"
# (i) D68 ninth refinement (item 7): dip 16dp, sweep 0.08 alpha in
# P5.19 (the twelfth refinement halves the ninth's 0.16) — the ninth
# doubled the eighth refinement (8dp / 0.08). The P5.14 canvas-size
# guard is kept — the launch crash must not come back.
# P5.17 (D68 tenth refinement): the sweep is a narrow vertical band
# now (linear gradient, sin⁴ alpha), not a radial glow — the 1f
# radius floor is gone with the radial gradient (no radius to be
# zero), and the band is ~108 px wide, centred on the travelling
# centre.
# P107 (F40): the sweep overlay is REMOVED — the assertions below are absence checks now.
grep -F 'val dipPx = with(density) { 16.dp.toPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt dip is not 16dp — the D68 ninth refinement is not in"
if grep -F 'val sweepAlpha = 0.01f * sweepSin * sweepSin * sweepSin * sweepSin' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep alpha — the F40 removal is incomplete"
fi
# P5.18 (D68 eleventh refinement): the band is screen-space now, so
# the guard is the canvas-size half only (no absOffset — the band's
# progress is turnFrac). The launch-crash protection is unchanged.
if grep -F 'if (canvasSize.width > 0 && canvasSize.height > 0) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep size guard — the F40 removal is incomplete"
fi
if grep -F 'val sweepHalfWidth = sweepBasisPx * 0.02f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep half-width — the F40 removal is incomplete"
fi
if grep -F 'Brush.linearGradient(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the linear sweep band — the F40 removal is incomplete"
fi
echo "ok: D68 — dip 16dp, sweep removed (F40) (item 7)"
# (j) Dex: the new P5.15 entry points are in the built APK.
# (toggleWidgetRoundedCorners is a local function in HomeScreen —
# its name is not a stable dex string, so the save path is
# asserted in source in (a) above, not here.)
FOUND_P515=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'wouldDropBeRefused' > /dev/null && \
     strings "$dex" | grep -F 'resizeLiveRectForHandle' > /dev/null && \
     strings "$dex" | grep -F 'detectWidgetSelfRounded' > /dev/null && \
     strings "$dex" | grep -F 'inputBlocked' > /dev/null; then FOUND_P515="$dex"; break; fi
done
[ -n "$FOUND_P515" ] || fail "no classes*.dex references the P5.15 entry points (wouldDropBeRefused / resizeLiveRectForHandle / detectWidgetSelfRounded / inputBlocked) — the P5.15 build is not in the APK"
echo "ok: the P5.15 entry points are in the dex"
# (k) Version: the shipped APK must be the P5.16 build (same BADGING
# captured in gate 10 — re-grepped here so gate 55 stands alone).
# P5.16: the version moved (0.1.0-p5.15/code 51 -> 0.1.0-p5.16/code
# 52); gate 56 re-asserts it standalone.
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "ALL P5.15 APK GATES PASSED"

echo "== 56. P5.16 fix build (resize fix + corrected D122, D126 return-to-start, D125 refined fling-vs-grab, label shift + D127 long labels, D128 rounded preview cards, D68 smoothness, D129 120 fps) =="
# Discrimination: MUST fail on the P5.15 tree/APK and pass on P5.16.
# (a) Resize (1a): the handle branch awaits touch slop before drag().
grep -F 'val resizeSlop = awaitTouchSlopOrCancellation(down.id)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt handle branch never awaits touch slop — the resize (item 16) still starves on the first moves"
grep -F 'if (resizeSlop == null) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt handle branch never bails on a cancelled slop — the resize (item 16) can start without a claim"
echo "ok: resize — handle branch awaits touch slop (item 16)"
# (b) Resize (1b): the frame no longer intercepts in move mode — the
# inertness is dispatchTouchEvent returning false while blocked.
grep -F 'override fun dispatchTouchEvent(ev: MotionEvent): Boolean {' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt frame has no dispatchTouchEvent — the widget (item 16) inertness has no home"
grep -F 'if (inputBlocked) return false' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt frame never declines while blocked — the widget (item 16) can still open its app"
if grep -F 'if (inputBlocked) return true' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt frame still intercepts while blocked — the resize (item 16) is still starved"
fi
echo "ok: resize — frame inert via dispatch, no intercept (item 16)"
# (c) Resize (1c): the handle drag re-reads the moved item per event.
grep -F 'val current = moveItemRef.value ?: widget' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt handle drag never re-reads the moved item — the live-rect base still goes stale after a span commit"
grep -F 'onWidgetResize(current, lastCols, lastRows, lastCol, lastRow)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt handle drag still commits from the stale capture — the span can jump after a commit"
echo "ok: resize — per-event re-read of the moved item (item 16)"
# (d) Resize (1d): the live rect SIZES the Box — the Box sits at the
# live rect (offset + liveW/liveH size), so the host view re-lays out
# at the finger's size and the content reflows instead of being
# scaled to it.
# P5.18 (item 1a): this SUPERSEDES the P5.16 placement-only form
# (Box at the span rect + a graphicsLayer scale). The scale stretched
# the RemoteViews content instead of reflowing it (the radar ◎ marker
# squashed 48x48 → 48x27 mid-drag) — the scale is gone, the Box is
# sized to the live rect. The "still remeasures per event" fail
# messages below are retired with it: re-layout IS the fix now.
grep -F 'val liveOffsetX = if (liveRect != null) liveRect.left - xPx else 0f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no live-rect offset — the resize (item 16) has no live rect at all"
grep -F 'val liveW = if (liveRect != null) liveRect.width else wPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no live-rect width — the Box is not sized to the live rect (item 1a)"
grep -F 'width = with(density) { liveW.toDp() },' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt Box is not sized to the live rect — the content still squashes mid-drag (item 1a)"
if grep -F 'val liveScaleX = if (liveRect != null && wPx > 0f) liveRect.width / wPx else 1f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the live-rect render scale — the content still squashes mid-drag (item 1a)"
fi
if grep -F 'scaleX = liveScaleX' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still applies the live-rect scale — the content still squashes mid-drag (item 1a)"
fi
if grep -F 'val (xPx, yPx, wPx, hPx) = if (liveRect != null) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still sizes the Box from a destructured live rect — the resize (item 16) is not the P5.18 form"
fi
echo "ok: resize — live-rect sizing, no render scale (item 16 + item 1a)"
# (e) D122 corrected (item 16): the 8 line segments, bolder than the
# 1dp outline, at the handle centres; no bold band, no brackets.
grep -F 'val segLen = with(density) { 12.dp.toPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no 12dp handle segments — the handles (D122) are not the corrected form"
grep -F 'for ((name, centre) in widgetResizeHandleCentres(rect)) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never draws the 8 segments at the handle centres — the handles (D122) are not the corrected form"
if grep -F 'style = Stroke(width = with(density) { 4.5.dp.toPx() })' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the 4.5dp rim — the handles (D122) are still the bold band"
fi
if grep -F 'val leg = with(density) { 18.dp.toPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the 18dp corner brackets — the handles (D122) are still the bold band"
fi
echo "ok: D122 — 8 short line segments, regular 1dp outline (item 16)"
# (f) D126: the refused-drop exit returns to the edit-start page.
grep -F 'var editStartPage by remember { mutableStateOf(0) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never captures the edit-start page — D126 has no page to return to"
grep -F 'editStartPage = canvasPage' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never records the edit-start page on Move — D126 returns to the wrong page"
grep -F 'onMoveModeExitRefused = {' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no refused-drop exit — D126 is not wired"
grep -F 'pagerState.animateScrollToPage(target)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never scrolls back on a refused drop — D126 does not move the pager"
echo "ok: D126 — refused drop returns to the edit-start page"
# (g) D125 refined: a fast fling turns the page even from a widget;
# a slow drag moves it. The slop change is consumed in the wait's
# callback — the wait only returns what the callback consumed, so the
# consume IS the claim — and the velocity is then read off the
# returned change to decide fling vs grab. A fling drives the page
# turn directly (P5.17, gate 57(a)); a grab claims the change and
# enters the drag loop.
# P5.18 (item 2, DRAG-INVESTIGATION.md): this SUPERSEDES the P5.16
# form (an EMPTY slop callback, so the pager could take over a
# fling). The empty callback made the wait ALWAYS return null — the
# velocity test, the grab and the drag loop were unreachable dead
# code, and drag was dead in P5.16 and P5.17. The pager no longer
# takes over a fling; the fling is driven programmatically.
grep -F 'val slop = awaitTouchSlopOrCancellation(down.id) { change, _ ->' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt move branch slop wait has no consume callback — the drag (item 2) is still dead"
grep -F 'slopSpeedPxPerSec > 800f && abs(slopDx) > abs(slopDy)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no fling-vs-grab velocity test — D125 refined is not in"
grep -F 'slop.consume()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never claims the slop change on a grab — the pager (D125) can steal a slow drag"
echo "ok: D125 refined — fling turns the page, grab moves the widget"
# (h) Label shift + D127: the labels are centred full-width, keyed
# by id, and long names render at full size and truncate instead of
# shrinking or wrapping (D144, P5.22 — the P5.21 shrink is gone).
grep -F 'key(item.id) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt item loop has no key(item.id) — the labels can still go stale after a swap"
# P5.21 (D136/D137): the label is the shared AppLabelText now
# (LabelText.kt) — the per-canvas label and its two-line splitter are
# deleted; long names shrink on one line and ellipsis, never wrap.
grep -F 'fun AppLabelText(' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null \
  || fail "LabelText.kt has no AppLabelText — the shared label (D137) is missing"
if grep -F 'splitLabelTwoLines' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has splitLabelTwoLines — the two-line branch (D127) is not gone"
fi
grep -F 'textAlign = TextAlign.Center,' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null \
  || fail "LabelText.kt labels are not centre-aligned — the label shift is not fixed"
echo "ok: labels — centred, keyed, long names full size + ellipsis on one line (D144 revises D137, D137 revises D127)"
# (i) D128: the overview preview cards are rounded at 12dp. The
# border literal is OverviewThumbnail-specific (the clip literal
# also appears on the dead-icon box), so the border is the check.
grep -F '.border(1.dp, border, RoundedCornerShape(12.dp))' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt overview cards are not rounded at 12dp — D128 is not in"
echo "ok: D128 — preview cards rounded 12dp"
# (j) D68 smoothness (item 7) — P5.19 twelfth refinement (item-5 video
# P107 (F40): the sweep overlay is REMOVED — the assertions below are absence checks now.
# analysis): the band is fainter (peak 0.04, the P104 narrowing —
# halves the brightness over dark widgets), drawn UNDER the page
# content (before the pager, so the pager paints over it), and back to
# ~108 px wide (the half-width is 5% of the SCREEN width now — the
# canvas-width basis measured ~1.7x narrower than spec). The dip
# (16dp), the hinge, the fixed chrome and the sin⁴ fall-off are
# untouched; the centre stays in canvas coordinates (verified by the
# P5.18 travel fit). The gradient stops are explicit now (0.0/0.5/1.0).
grep -F 'rotationY = (-35f * pageOffset * sqrt(absOffset)).coerceIn(-30f, 30f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt rotation is not eased + capped — the D68 smoothness is not in"
if grep -F 'val sweepBasisPx = if (screenWidthPx > 0) screenWidthPx else canvasSize.width' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the screen-based sweep width — the F40 removal is incomplete"
fi
if grep -F 'val sweepHalfWidth = sweepBasisPx * 0.02f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep half-width — the F40 removal is incomplete"
fi
if grep -F 'Brush.linearGradient(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the linear sweep band — the F40 removal is incomplete"
fi
if grep -F 'colorStops = arrayOf(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep gradient stops — the F40 removal is incomplete"
fi
grep -F 'val dipPx = with(density) { 16.dp.toPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt dip is not 16dp — the D68 smoothness changed the dip"
if grep -F 'val sweepAlpha = 0.01f * sweepSin * sweepSin * sweepSin * sweepSin' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep alpha — the F40 removal is incomplete"
fi
if grep -q 'sweepAlpha' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt"; then
  fail "Canvas.kt still has a sweep band — the F40 removal is incomplete"
fi
echo "ok: D68 — eased rotation, 30° cap, sweep removed (F40); dip untouched (item 7)"
# (k) D129 SUPERSEDED (Robert 2026-12-05 00:30 EST): the 120 fps
# toggle is GONE — no Settings row, no Rust key, no apply path.
# Otto auto-detects instead: on launch and on every resume it asks
# the window for the display's CURRENT mode (whatever refresh rate
# the system is using), so it holds the system's rate without ever
# forcing higher. The removed identifiers must not appear anywhere
# in Kotlin source — not even in a comment.
for dead in fps120 setFps120 applyFps120 displaySupports120Hz; do
  if grep -r -F "$dead" "$ROOT/app/src/main/kotlin/com/otto/launcher/" > /dev/null; then
    fail "Kotlin source still references $dead — the removed 120 fps toggle is still in"
  fi
done
if grep -r -F 'title = "120 fps",' "$ROOT/app/src/main/kotlin/com/otto/launcher/" > /dev/null; then
  fail "Settings still has a 120 fps row — the removed toggle is still in"
fi
if grep -r -F '"fps120"' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null; then
  fail "lib.rs still has an fps120 key — the removed toggle is still in the schema"
fi
grep -F 'fun applyAutoFps(activity: Activity)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no applyAutoFps — the auto-detect has no home"
grep -F 'val mode = activity.windowManager.defaultDisplay.mode' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt does not read the display's current mode — the auto-detect cannot know the system's rate"
grep -F 'attrs.preferredDisplayModeId = mode.modeId' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never sets preferredDisplayModeId to the current mode — the auto-detect never asks"
grep -F 'LaunchedEffect(Unit) { applyAutoFps(activity) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt does not auto-detect on launch — the 120 fps auto-detect never runs"
[ "$(grep -c 'applyAutoFps(activity)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" -ge 2 ] \
  || fail "HomeScreen.kt applies the auto-detected rate fewer than twice (launch + resume) — the resume re-apply is missing"
echo "ok: D129 — toggle gone (key/row/apply removed), auto-detect on launch + resume"
# (l) Dex: the new P5.16 entry points are in the built APK.
# (editStartPage is a local state variable, not a dex string, so it
# is asserted in source in (f) above. P5.19: the 120 Hz helpers are
# gone — applyAutoFps replaces displaySupports120Hz / applyFps120 /
# fps120 as the third dex literal here.)
FOUND_P516=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'AppLabelText' > /dev/null && \
     strings "$dex" | grep -F 'applyAutoFps' > /dev/null; then FOUND_P516="$dex"; break; fi
done
[ -n "$FOUND_P516" ] || fail "no classes*.dex references the P5.16 entry points (AppLabelText / applyAutoFps) — the P5.16 build is not in the APK"
echo "ok: the P5.16 entry points are in the dex"
# (m) Version: the shipped APK must be the P5.16 build (same BADGING
# captured in gate 10 — re-grepped here so gate 56 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "ALL P5.16 APK GATES PASSED"

echo "== 57. P5.17 fix build (drag restored, content-bounds outline + visible line + settle, D122 rounded-corner brackets, letterSpacing + two-line spacing, D118 preview rounding, widgets don't wiggle, 120 fps schema key, D68 sweep band) =="
# Discrimination: MUST fail on the P5.16 tree/APK and pass on P5.17.
# (a) Drag restored (item 1, audit §1): the move branch sets dragFinger
# on down (before the slop wait, like the handle branch) and drives a
# fling through pagerState.animateScrollToPage directly — the pager
# cannot take over a mid-flight gesture once it is disabled. The old
# dead fling (which only cleared dragFinger and hoped the pager would
# take the swipe) is gone.
grep -F 'val target = (pagerState.currentPage + if (slopDx < 0f) 1 else -1)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt move branch never computes a fling target — the drag (item 1) is not restored"
grep -F 'pagerState.animateScrollToPage(target)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never drives a fling via animateScrollToPage — the drag (item 1) is not restored"
# P5.17 fix 1: the scroll is launched on the remembered scope (the
# detector block is a restricted-suspension scope and cannot call it
# directly), with a sequence guard so an old scroll's cleanup cannot
# unfreeze the pager during a newer gesture.
grep -F 'if (flingSeq == seq) dragFinger = null' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt fling has no sequence guard — an old scroll can unfreeze the pager mid-gesture"
if grep -F 'dragFinger was never set' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the dead fling branch — the drag (item 1) still hands the swipe to nobody"
fi
echo "ok: drag — dragFinger on down, fling driven via animateScrollToPage (item 1)"
# (b) Content-bounds outline (item 2): the outline rect comes from the
# widget's VISIBLE CONTENT bounds (measured by scanning the host view's
# drawn bitmap), not the span rect. The hit-test uses the outline rect,
# and the outline's live rect is content-based (the widget's live rect
# stays span-based, so the widget never jumps to the content bounds on
# grab).
grep -F 'private fun detectWidgetContentInsets(view: View): Rect?' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no detectWidgetContentInsets — the content-bounds outline (item 2) is not in"
grep -F 'private fun widgetOutlineRect(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no widgetOutlineRect — the content-bounds outline (item 2) is not in"
grep -F 'contentInsets = widgetContentInsets,' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt hit-test never uses the content insets — the handles (item 2) still sit on the span rect"
grep -F 'baseRect = widgetOutlineRect(current, widgetContentInsets, cols, rows, canvasSize, density),' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt outline live rect is not content-based — the outline (item 2) still tracks the span"
echo "ok: outline — visible content bounds, hit-test + live rect content-based (item 2)"
# (c) Outline visibility (item 3, audit §2b): the 1dp outline is the
# glyph colour at FULL strength, not the Frost border at 8–10% alpha
# (effectively transparent over photographic content).
grep -F 'val outlineColor = glyph' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt outline is not the full-strength glyph colour — the outline (item 3) is still invisible"
if grep -F 'val outlineColor = if (isDark)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the 8–10% alpha outline — the outline (item 3) is still invisible"
fi
echo "ok: outline — full-strength glyph colour, 1dp weight kept (item 3)"
# (d) Release settle (item 4, audit §2c): the outline and the widget
# GLIDE from their last live rects to their resting rects (content
# rect for the outline, span rect for the widget) over ~200 ms instead
# of switching instantly on release.
grep -F 'var resizeSettling by remember { mutableStateOf(false) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no resizeSettling — the release settle (item 4) is not in"
grep -F 'var resizeSettleProgress by remember { mutableStateOf(0f) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no settle progress state — the release settle (item 4) is not in"
grep -F 'animate(0f, 1f, animationSpec = tween(200)) { value, _ -> resizeSettleProgress = value }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt settle is not a 200 ms glide — the release settle (item 4) is not in"
grep -F 'lerp(fromWidget, spanTarget, resizeSettleProgress)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget never glides to its span rect — the release settle (item 4) is not in"
grep -F 'lerp(fromOutline, outlineTarget, resizeSettleProgress)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt outline never glides to its content rect — the release settle (item 4) is not in"
echo "ok: settle — 200 ms glide to the resting rects (item 4)"
# (e) D122 rounded-corner brackets (item 5, DECIDED 2026-12-04 20:12
# EST): the 4 corner handles are small rounded-corner brackets
# (drawArc) following the outline's corner — NOT diagonal slashes.
# The side/top line segments stay.
grep -F 'drawArc(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no drawArc corner brackets — D122 (item 5) is not the rounded-corner form"
grep -F 'val arcRadius = if (rounded) radius else segLen' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt corner arc does not share the outline radius — D122 (item 5) is not the rounded-corner form"
if grep -F '0.7071f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the diagonal corner slashes — D122 (item 5) is still the P5.16 form"
fi
echo "ok: D122 — rounded-corner brackets, no diagonal slashes (item 5)"
# (f) letterSpacing (item 6, audit §3): every label carries
# letterSpacing = 0.5.sp, unscaled.
# P5.22 (D144): the measurer and the shrink are gone — there is no
# scale any more, so the rendered letterSpacing is the plain 0.5.sp
# and no scaled form may survive.
grep -F 'letterSpacing = 0.5.sp,' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null \
  || fail "LabelText.kt label has no letterSpacing — the label (item 6) still clips"
if grep -F '0.5.sp * scale' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null; then
  fail "LabelText.kt still has a scaled letterSpacing — the D144 no-shrink rule is not in"
fi
echo "ok: letterSpacing — plain 0.5.sp, no scaled form (item 6)"
# (g) D127 two-line spacing (item 7) is SUPERSEDED by D137 (P5.21)
# and D144 (P5.22): the two-line branch is gone — every label is one
# line at full size that ellipsises — so there is no second line
# whose spacing could gap, and no shrink either.
# What stands: the shared label is single-line, and the two-line
# lineHeight literal is gone from Canvas.kt.
grep -F 'maxLines = 1,' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null \
  || fail "LabelText.kt label is not single-line — D137 (item 7) is not in"
if grep -F 'lineHeight = 14.sp * scale,' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the two-line lineHeight — the D127 branch (item 7) is not gone"
fi
echo "ok: D144 — single-line label at full size, two-line branch gone (item 7)"
# (h) D118 preview widget rounding (item 8, REFINED 2026-12-04 20:21
# EST; P5.27: the radius is 6dp, not 4dp — 4dp read as sharp at
# thumbnail size — and the thumbnail reads the D121 toggle directly).
# The miniatures clip each widget at 6dp when it is rounded on the
# real screen (D121 toggle OR self-detected — the same formula as
# the resize outline) and 0dp when it is square. The snapshot bitmap
# does not carry the clip, so the miniature applies it.
grep -F 'internal fun detectWidgetSelfRounded(view: View): Boolean' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt detectWidgetSelfRounded is still private — the overview (item 8) cannot reuse the detection"
grep -F 'widgetRounded = canvasItems.filter { it.kind == "widget" }.associate { item ->' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never computes widgetRounded — the overview (item 8) has no rounding map"
grep -F 'val rounded = item.roundedCorners || (widgetRounded[item.id] == true)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt overview never reads the D121 toggle directly — the miniatures (item 8) still trust the stale map"
grep -F 'val widgetCorner = if (rounded) 6.dp else 0.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt overview never clips by the rounded flag — the miniatures (item 8) still draw every widget square"
grep -F '.clip(RoundedCornerShape(widgetCorner))' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt overview never applies the widget corner clip — the miniatures (item 8) still draw every widget square"
echo "ok: D118 — miniatures reproduce the widgets' rounded corners (item 8)"
# (i) D109 widgets don't wiggle (item 9, REFINED 2026-12-04 20:45 EST):
# the wiggle applies to icons only (apps and folders); widgets stay
# still in edit mode.
grep -F 'val wiggle = if (moveMode && item.kind != "widget" && !lifted && !resizing) canvasWiggleAngle(wiggleIndex) else 0f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt wiggle is not gated on non-widgets — the widgets (item 9) still rock in edit mode"
if grep -F 'val wiggle = if (moveMode && !lifted && !resizing)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the ungated wiggle — the widgets (item 9) still rock in edit mode"
fi
echo "ok: D109 — widgets don't wiggle, icons still do (item 9)"
# (j) 120 fps schema key SUPERSEDED (item 10, P5.19): the toggle is
# gone — no "fps120" in the Rust schema any more. A removed key must
# leave the schema, or the schema gate would assert a dead key.
# PLUS the schema gate: EVERY key SettingsStore writes must appear
# in the Rust schema — a Kotlin-only setting is a silent no-op and
# must never ship again.
if grep -F '"fps120"' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null; then
  fail "lib.rs still has an fps120 key — the removed toggle (item 10) is still in the schema"
fi
# Every key SettingsStore writes, single-line or split across two lines:
# the same-line form setRaw("key", ...) and the split form setRaw(\n "key", ...).
KEYS="$(grep -o 'setRaw("[^"]*"' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" | sed 's/setRaw("//; s/"//g'; grep -A1 'setRaw($' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" | grep -o '"[^"]*"' | sed 's/"//g' || true)"
[ -n "$KEYS" ] || fail "no setRaw keys extracted — the schema gate is blind"
for key in $KEYS; do
  grep -F "\"$key\"" "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
    || fail "SettingsStore writes \"$key\" but the Rust schema has no \"$key\" — a Kotlin-only setting is a silent no-op"
done
echo "ok: 120 fps key gone from the schema; every SettingsStore key is in the schema (item 10)"
# (k) D68 sweep narrowing, twelfth refinement (item 11, item-5 video
# P107 (F40): the sweep overlay is REMOVED — the assertions below are absence checks now.
# analysis), P104 F20: the sweep is a narrow vertical band (~108 px)
# with a horizontal linear gradient, centred on the travelling centre,
# and the alpha is sin⁴ (peak 0.04 now — halves the P5.19 0.08 —
# fast fall-off, no ~1 s linger). The dip (16dp), the hinge, the
# fixed chrome and the sin⁴ fall-off are untouched. The band is UNDER
# the page content now (before the pager), and its width is 5% of the
# SCREEN width (the canvas-width basis measured ~1.7x narrower than
# spec); the gradient stops are explicit (0.0/0.5/1.0).
# P5.18 (D68 eleventh refinement, item 7): the band is screen-space
# now — its progress is turnFrac (the fractional part of the pager's
# scroll position), not absOffset/pageOffset. The per-page centre
# formula is gone; the centre stays in canvas coordinates.
if grep -F 'val sweepSin = sin(turnFrac * PI).toFloat()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has sweepSin — the F40 removal is incomplete"
fi
if grep -F 'val sweepAlpha = 0.01f * sweepSin * sweepSin * sweepSin * sweepSin' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep alpha — the F40 removal is incomplete"
fi
if grep -F 'val sweepBasisPx = if (screenWidthPx > 0) screenWidthPx else canvasSize.width' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the screen-based sweep width — the F40 removal is incomplete"
fi
if grep -F 'val sweepHalfWidth = sweepBasisPx * 0.02f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep half-width — the F40 removal is incomplete"
fi
if grep -F 'val sweepCentreX = canvasSize.width * turnFrac' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep centre — the F40 removal is incomplete"
fi
if grep -F 'Brush.linearGradient(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the linear sweep band — the F40 removal is incomplete"
fi
if grep -F 'colorStops = arrayOf(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep gradient stops — the F40 removal is incomplete"
fi
grep -F 'val dipPx = with(density) { 16.dp.toPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt dip is not 16dp — the D68 band changed the dip"
if grep -F 'Brush.radialGradient(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has a radial sweep gradient — the D68 band (item 11) is still the old glow"
fi
if grep -q 'sweepAlpha' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt"; then
  fail "Canvas.kt still has a sweep band — the F40 removal is incomplete"
fi
echo "ok: D68 — sweep removed (F40), dip untouched (item 11)"
# (l) Dex: the new P5.17 entry points are in the built APK.
FOUND_P517=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'detectWidgetContentInsets' > /dev/null && \
     strings "$dex" | grep -F 'widgetOutlineRect' > /dev/null; then FOUND_P517="$dex"; break; fi
done
[ -n "$FOUND_P517" ] || fail "no classes*.dex references the P5.17 entry points (detectWidgetContentInsets / widgetOutlineRect) — the P5.17 build is not in the APK"
echo "ok: the P5.17 entry points are in the dex"
# (m) Version: the shipped APK must be the P5.17 build (same BADGING
# captured in gate 10 — re-grepped here so gate 57 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 58. P5.18 fix build (outline position via clamp-0, drag consume restored, label cell containment, D118 2dp detection, D68 screen-space band, D130 nearest-span settle, resize squash + handle inset) =="
# Discrimination: MUST fail on the P5.17 tree/APK and pass on P5.18.
# (a) Drag restored (item 2, audit §3 / DRAG-INVESTIGATION.md): the
# move branch's slop wait consumes in its callback — the wait only
# returns what the callback consumed, so the consume IS the claim
# (P5.17's empty callback made the wait always return null and the
# whole drag loop dead code). The two wrong comments are corrected.
# The grep is "val slop =" (the MOVE branch), not just the call:
# the HANDLE branch ("val resizeSlop =") already consumed in P5.17,
# so a bare call grep would match P5.17 and not discriminate.
grep -F 'val slop = awaitTouchSlopOrCancellation(down.id) { change, _ ->' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt move branch slop wait has no consume callback — the drag (item 2) is still dead"
grep -F 'the consume IS the claim' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt slop comment still says the callback is not the claim — the P5.17 wrong comment is still there"
echo "ok: drag — slop wait consumes in its callback, comments corrected (item 2)"
# (b) Clamp includes 0 (item 2b + item 1 outline position, audit §0):
# the clamp's X and Y ranges both include the rest position, so a
# Zero offset stays Zero — an edge item no longer jumps 16dp toward
# the canvas centre on Move entry, and the moved widget no longer
# sits 42px above its outline (the outline is drawn at the correct
# position; the widget was what moved). The outline itself is
# unchanged (content-bounds, gate 57(b) — re-grepped here so gate 58
# stands alone).
grep -F 'minOf(margin - x, 0f, canvasSize.width - margin - (x + w))' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt clamp X range excludes 0 — edge items still jump on Move entry (item 2b)"
grep -F 'minOf(margin - y, 0f, canvasSize.height - margin - (y + h))' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt clamp Y range excludes 0 — the widget still sits 42px above its outline (item 1)"
grep -F 'private fun widgetOutlineRect(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no widgetOutlineRect — the content-bounds outline (item 1) is not in"
echo "ok: clamp — both ranges include 0, outline still content-bounds (items 1 + 2b)"
# (c) Label cell containment (item 3): AppLabelText renders at full
# size on one line and truncates with an ellipsis, so two adjacent
# long labels no longer meet at the shared boundary and read as one
# word. P5.22 (D144): the shrink-to-fit (fitWidthPx) is gone — the
# containment is the ellipsis, not the shrink.
grep -F 'maxLines = 1,' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null \
  || fail "LabelText.kt label is not single-line — adjacent long labels still touch (item 3)"
grep -F 'overflow = TextOverflow.Ellipsis,' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null \
  || fail "LabelText.kt label has no ellipsis — adjacent long labels still touch (item 3)"
if grep -F 'fitWidthPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null; then
  fail "LabelText.kt still has fitWidthPx — the D144 no-shrink rule is not in"
fi
echo "ok: label — full size + ellipsis stays inside the cell (item 3)"
# (d) D118 preview rounding (item 4): detectWidgetSelfRounded samples
# the corners at 2dp inset (was 6dp) — geometry proves 6dp only
# detects radii > ~20.5dp, so normally-rounded widgets (radius
# ~8–16dp) read as square; 2dp detects radii >= ~7dp.
grep -F 'val inset = (2f * density).toInt().coerceAtLeast(1)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt self-rounded detection still samples at 6dp — preview widgets still read as square (item 4)"
echo "ok: D118 — self-rounded detection at 2dp inset (item 4)"
# (e) D68 screen-space band (item 7, twelfth refinement, P5.19): ONE
# P107 (F40): the sweep overlay is REMOVED — the assertions below are absence checks now.
# band, a sibling of the pager BEFORE it (under the page content, so
# it washes the wallpaper behind the apps/widgets and never brightens
# them — the P5.18 band sat over them), centre tied to the pager's
# scroll position — the fractional part of the scroll sweeps 0 → 1
# across the screen during a turn. The per-page band is gone (it
# turned WITH the page and read as a stationary stripe). Peak 0.04,
# width 5% of the screen, sin⁴ fall-off, dip 16dp unchanged.
if grep -F 'val scrollPos = pagerState.currentPage + pagerState.currentPageOffsetFraction' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep scroll position — the F40 removal is incomplete"
fi
if grep -F 'val sweepCentreX = canvasSize.width * turnFrac' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep centre — the F40 removal is incomplete"
fi
if grep -F '0.5f + 0.5f * pageOffset' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the per-page band centre — the D68 band (item 7) still turns with the page"
fi
if grep -F 'val sweepAlpha = 0.01f * sweepSin * sweepSin * sweepSin * sweepSin' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep alpha — the F40 removal is incomplete"
fi
if grep -F 'val sweepHalfWidth = sweepBasisPx * 0.02f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep half-width — the F40 removal is incomplete"
fi
if grep -q 'sweepAlpha' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt"; then
  fail "Canvas.kt still has a sweep band — the F40 removal is incomplete"
fi
echo "ok: D68 — sweep removed (F40) (item 7)"
# (f) D130 nearest-span settle (item 6): the left/top snap cases round
# to the nearest cell (+0.5f), like right/bottom already did — a
# resize released past halfway commits to the new span, before
# halfway returns to the old span (replaces spring-back).
grep -F 'newCol = (finger.x / cellW + 0.5f).toInt()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt left-handle snap still floors — a part-way resize still springs back (item 6)"
grep -F 'newRow = (finger.y / cellH + 0.5f).toInt()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt top-handle snap still floors — a part-way resize still springs back (item 6)"
echo "ok: D130 — left/top snap rounds to the nearest span (item 6)"
# (g) Resize squash + handle inset (items 1a + 1b, folded into item
# 1): the moved widget's Box is sized to the LIVE rect (re-layout,
# so the content reflows) — the render-scale on the AndroidView is
# gone. The resize handle centres sit ON the rect edges (inset 0),
# so the brackets straddle the outline.
grep -F 'width = with(density) { liveW.toDp() },' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt moved widget is not sized to the live rect — the content still squashes mid-drag (item 1a)"
# The handle grep is a REGEX with a $-anchor, not -F: P5.17's line
# is "val left = rect.left + with(density) { 6.dp.toPx() }" and a
# fixed-string grep for "val left = rect.left" would match it as a
# substring. Only P5.18's line ends at rect.left (inset 0).
grep -q 'val left = rect.left$' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" \
  || fail "Canvas.kt handle centres are still inset — the brackets still sit inside the outline (item 1b)"
echo "ok: resize — live-rect sizing (no squash), handles on the edges (items 1a + 1b)"
# (h) Version: the shipped APK must be the P5.18 build (same BADGING
# captured in gate 10 — re-grepped here so gate 58 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "ALL P5.18 APK GATES PASSED"

echo "== 59. P5.19 combined build (D121 toggle fix, D68 twelfth refinement, D111 own widget picker, D112 fonts app-wide, D44 badges, D50 suggestions, D129 auto-detect, D131 clock replacement) =="
# Discrimination: MUST fail on the P5.18 tree/APK and pass on P5.19.
# (a) D121 toggle fix (item 1, audit §0): the widget long-press menu
# opens with the LIVE item — the AndroidView update block refreshes
# the callback (the factory runs once and its capture goes stale),
# and the toggle handler re-reads the STORED item after the flip
# (flipping the stale snapshot re-showed the old value on reopen).
grep -F 'it.onWidgetLongPress = { onItemMenu(item) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt update block never refreshes onWidgetLongPress — the D121 menu still opens with the stale flag"
grep -F 'canvasMenuItem = canvasItems.firstOrNull { it.id == item.id }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt toggle handler never re-reads the stored item — the D121 menu still flips a stale snapshot"
echo "ok: D121 — live-item menu callback + stored-item re-read after the flip"
# (b) D68 twelfth refinement (item 2, item-5 video analysis): peak
# P107 (F40): the sweep overlay is REMOVED — the assertions below are absence checks now.
# 0.04, width 5% of the SCREEN, explicit gradient stops, and the
# band BEFORE the pager (under the page content).
if grep -F 'val sweepAlpha = 0.01f * sweepSin * sweepSin * sweepSin * sweepSin' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep alpha — the F40 removal is incomplete"
fi
if grep -F 'val sweepBasisPx = if (screenWidthPx > 0) screenWidthPx else canvasSize.width' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the screen-based sweep width — the F40 removal is incomplete"
fi
if grep -F 'val sweepHalfWidth = sweepBasisPx * 0.02f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep half-width — the F40 removal is incomplete"
fi
if grep -F 'colorStops = arrayOf(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep gradient stops — the F40 removal is incomplete"
fi
if grep -q 'sweepAlpha' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt"; then
  fail "Canvas.kt still has a sweep band — the F40 removal is incomplete"
fi
echo "ok: D68 — sweep removed (F40)"
# (c) D111 own widget picker (item 3): grouped by app, tap expands
# downward, previews where supplied, and the existing bind chain
# places the pick. The system picker intent is gone entirely.
grep -F 'groupBy { it.provider.packageName }' "$ROOT/app/src/main/kotlin/com/otto/launcher/WidgetPicker.kt" > /dev/null \
  || fail "WidgetPicker.kt does not group by app — the D111 picker is not grouped"
grep -F 'expandedPackage' "$ROOT/app/src/main/kotlin/com/otto/launcher/WidgetPicker.kt" > /dev/null \
  || fail "WidgetPicker.kt has no expand-down state — the D111 picker does not expand per app"
grep -F 'provider.loadPreviewImage(context, densityDpi)' "$ROOT/app/src/main/kotlin/com/otto/launcher/WidgetPicker.kt" > /dev/null \
  || fail "WidgetPicker.kt has no previewImage — the D111 picker shows no previews"
grep -F 'bindAppWidgetIdIfAllowed(id, info.provider)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt pick does not run the bind chain — the D111 picker cannot place a widget"
if grep -r -F 'AppWidgetManager.ACTION_APPWIDGET_PICK' "$ROOT/app/src/main/kotlin/com/otto/launcher/" > /dev/null; then
  fail "Kotlin source still fires ACTION_APPWIDGET_PICK — the system picker is still in"
fi
if grep -r -F 'widgetPickLauncher' "$ROOT/app/src/main/kotlin/com/otto/launcher/" > /dev/null; then
  fail "Kotlin source still has widgetPickLauncher — the system picker launcher is still in"
fi
echo "ok: D111 — own picker, grouped by app, expand-down, previews, bind chain; system picker gone"
# (d) D112 fonts app-wide (item 4): the theme level is MaterialTheme's
# typography (every Text without an explicit family inherits it), CUSTOM
# resolves to the imported file (malformed falls back to Default —
# Satoshi since P5.26), and no themed UI hardcodes a font family.
grep -F 'fun typographyWithFont(fontFamily: FontFamily): Typography' "$ROOT/app/src/main/kotlin/com/otto/launcher/OttoTheme.kt" > /dev/null \
  || fail "OttoTheme.kt has no typographyWithFont — the D112 font is not theme-level"
grep -F 'val typography = remember(fontFamily) { typographyWithFont(fontFamily) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/OttoTheme.kt" > /dev/null \
  || fail "OttoTheme.kt does not set the typography default family — the D112 font is not theme-level"
grep -F 'FontChoice.CUSTOM -> if (customTypeface != null) FontFamily(customTypeface) else SatoshiFontFamily' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClockBox.kt" > /dev/null \
  || fail "ClockBox.kt CUSTOM does not resolve to the imported font with a Satoshi (Default) fallback — the D112 font is not in"
grep -F 'Typeface.createFromFile' "$ROOT/app/src/main/kotlin/com/otto/launcher/CustomFontStore.kt" > /dev/null \
  || fail "CustomFontStore.kt never loads the file — the D112 import cannot apply"
grep -F 'ChoiceOption(FontChoice.CUSTOM' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no Custom font option — the D112 import has no UI"
grep -F 'title = "Import custom font…"' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no font import row — the D112 import cannot be reached"
if grep -r -F 'fontFamily = FontFamily.' "$ROOT/app/src/main/kotlin/com/otto/launcher/" > /dev/null; then
  fail "themed UI still hardcodes a font family — the D112 font is not theme-level"
fi
if grep -rn 'FontFamily\.' "$ROOT/app/src/main/kotlin/com/otto/launcher/MainActivity.kt" > /dev/null; then
  fail "MainActivity.kt still hardcodes a font family — the crash screen is not theme-level"
fi
echo "ok: D112 — theme-level font, CUSTOM import with Default fallback, no hardcoded families"
# (e) D44 notification badges (item 5): the listener service + the
# shared resolver + the frosted dot, on every icon surface, toggleable
# in Settings. Never the stock red dot.
grep -F 'class OttoNotificationListener : NotificationListenerService()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Badges.kt" > /dev/null \
  || fail "Badges.kt has no notification listener — the D44 counts have no source"
grep -F 'fun badgeCountFor(counts: Map<String, Int>, componentId: String): Int' "$ROOT/app/src/main/kotlin/com/otto/launcher/Badges.kt" > /dev/null \
  || fail "Badges.kt has no shared badge resolver — the D44 surfaces cannot share counts"
grep -F 'fun BadgeDot(count: Int, isDark: Boolean, modifier: Modifier = Modifier, topEndRadius: Dp = 6.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Badges.kt" > /dev/null \
  || fail "Badges.kt has no BadgeDot — the D44 dot has no home"
grep -F 'android:name=".OttoNotificationListener"' "$ROOT/app/src/main/AndroidManifest.xml" > /dev/null \
  || fail "AndroidManifest.xml does not declare the listener — the D44 service never runs"
grep -F 'android.permission.BIND_NOTIFICATION_LISTENER_SERVICE' "$ROOT/app/src/main/AndroidManifest.xml" > /dev/null \
  || fail "AndroidManifest.xml does not gate the listener on BIND_NOTIFICATION_LISTENER_SERVICE"
if grep -F 'Color.Red' "$ROOT/app/src/main/kotlin/com/otto/launcher/Badges.kt" > /dev/null; then
  fail "Badges.kt uses Color.Red — the D44 dot is the stock red dot"
fi
[ "$(grep -c 'badgeCounts = badgeCounts' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" -eq 4 ] \
  || fail "HomeScreen.kt threads badgeCounts to fewer than 4 surfaces (canvas, rail, dock, drawer) — a D44 surface is unbadged"
grep -F 'fun setBadgesOn(on: Boolean)' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null \
  || fail "SettingsStore.kt has no setBadgesOn — the D44 toggle cannot be turned off"
grep -F 'val badgesOn: Boolean = true,' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null \
  || fail "SettingsStore.kt badgesOn does not default ON — the D44 default moved"
grep -F 'title = "Notification badges",' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no badges toggle — the D44 toggle is not in Settings"
grep -F 'title = "Grant notification access",' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no notification-access grant row — the D44 grant cannot be reached"
echo "ok: D44 — listener + resolver + frosted dot on all 4 surfaces, toggleable, never red"
# (f) D50 app suggestions (item 6): the Rust core ranks usage, the
# drawer shows the top 6, OFF by default, with a usage-access grant.
grep -F 'pub fn otto_suggest_rank(usage: Vec<UsageEntry>) -> Vec<String>' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs has no otto_suggest_rank — the D50 ranking has no home"
grep -F 'pub struct UsageEntry {' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs has no UsageEntry — the D50 ranking has no input"
grep -F 'val suggestionsOn: Boolean = false,' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null \
  || fail "SettingsStore.kt suggestionsOn does not default OFF — the D50 default moved"
grep -F 'data class Suggestions(val apps: List<DrawerApp>) : DrawerItem' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no Suggestions row — the D50 suggestions have nowhere to show"
# P101 (D158): the Settings rows are HIDDEN until the D148 fix —
# the toggle + grant row sit behind SUGGESTIONS_VISIBLE (false);
# they must still be IN the source (gated) for the one-line
# flip-back, and the stored setting is untouched.
grep -F 'const val SUGGESTIONS_VISIBLE = false' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt has no SUGGESTIONS_VISIBLE = false — the D158 hide is not in"
grep -F 'if (SUGGESTIONS_VISIBLE) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt never gates the suggestions rows on SUGGESTIONS_VISIBLE — the D158 hide is not wired"
grep -F 'title = "App suggestions",' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no suggestions toggle — the D50 toggle is gone entirely (it must stay, gated, for the flip-back)"
grep -F 'title = "Allow usage access",' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no usage-access grant row — the D50 grant is gone entirely (it must stay, gated, for the flip-back)"
grep -F 'ACTION_USAGE_ACCESS_SETTINGS' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt never opens the usage-access screen — the D50 grant goes nowhere"
echo "ok: D50 — Rust ranking, drawer row, OFF by default, usage-access grant (Settings rows hidden behind SUGGESTIONS_VISIBLE, D158)"
# (g) D129 auto-detect (item 7): the toggle is gone, the current mode
# is asked for on launch and on resume.
for dead in fps120 setFps120 applyFps120 displaySupports120Hz; do
  if grep -r -F "$dead" "$ROOT/app/src/main/kotlin/com/otto/launcher/" > /dev/null; then
    fail "Kotlin source still references $dead — the removed 120 fps toggle is still in"
  fi
done
grep -F 'fun applyAutoFps(activity: Activity)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no applyAutoFps — the auto-detect has no home"
grep -F 'LaunchedEffect(Unit) { applyAutoFps(activity) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt does not auto-detect on launch — the D129 auto-detect never runs"
echo "ok: D129 — toggle gone, auto-detect on launch + resume"
# (h) D131 clock replacement (item 8): long-press the clock, pick a
# fitting widget, restore the clock from the replacement's menu.
grep -F 'onLongPress: () -> Unit = {},' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClockBox.kt" > /dev/null \
  || fail "ClockBox.kt has no onLongPress — the D131 menu has no entry"
grep -F '.combinedClickable(onClick = {}, onLongClick = onLongPress),' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClockBox.kt" > /dev/null \
  || fail "ClockBox.kt long-press never fires — the D131 menu cannot open"
grep -F 'key(clockReplacementId)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt replacement has no key on the id — a new D131 pick would not recreate the view"
# P107 (F38): the labels moved with the menu into HomeMenu.kt's
# ClockMenuPopup (one combined label line) — same rows, new home.
grep -F '"Replace with widget…"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null \
  || fail "HomeMenu.kt has no 'Replace with widget…' — the D131 menu entry is missing"
grep -F '"Restore clock"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null \
  || fail "HomeMenu.kt has no 'Restore clock' — the D131 restore path is missing"
grep -F 'fun launchClockWidgetPicker()' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no clock picker entry — the D131 pick cannot open"
grep -F 'maxWidthDp = widgetPickerFilter?.first,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never filters the picker to the clock slot — the D131 pick shows widgets that do not fit"
grep -F 'const val NONE = -1' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClockWidgetStore.kt" > /dev/null \
  || fail "ClockWidgetStore.kt has no NONE sentinel — the D131 clock/replacement switch has no off state"
echo "ok: D131 — long-press replace, fitting-widget filter, restore clock"
# (i) Dex: the new P5.19 entry points are in the built APK.
FOUND_P519=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'WidgetPickerSheet' > /dev/null && \
     strings "$dex" | grep -F 'BadgeDot' > /dev/null && \
     strings "$dex" | grep -F 'ClockWidgetStore' > /dev/null && \
     strings "$dex" | grep -F 'ottoSuggestRank' > /dev/null && \
     strings "$dex" | grep -F 'applyAutoFps' > /dev/null && \
     strings "$dex" | grep -F 'NotificationBadges' > /dev/null; then FOUND_P519="$dex"; break; fi
done
[ -n "$FOUND_P519" ] || fail "no classes*.dex references the P5.19 entry points (WidgetPickerSheet / BadgeDot / ClockWidgetStore / ottoSuggestRank / applyAutoFps / NotificationBadges) — the P5.19 build is not in the APK"
echo "ok: the P5.19 entry points are in the dex"
# (j) Version: the shipped APK must be the P5.19 build (same BADGING
# captured in gate 10 — re-grepped here so gate 59 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 60. P5.20 fix build (badges onboarding + grant path, badge square style, suggestions onboarding, suggestions dedupe, D132 frost fade + scale app-open animation, D133 haptics & sound sync diagnostics, D134 empty-pill '+' + onboarding, D135 drawer side inset) =="
# Discrimination: MUST fail on the P5.19 tree/APK and pass on P5.20.
# (a) Suggestions dedupe (item 4, Robert's P5.19 re-test FAIL): the
# Rust ranker aggregates usage by package FIRST — UsageStatsManager
# returns one entry per package per day, so an app used every day
# contributed seven entries and filled the row with itself six times
# — and only the distinct packages are scored.
grep -F 'let mut by_package: std::collections::HashMap<String, (i64, i64)> =' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs never aggregates usage by package — the dedupe root cause is still in (one app fills the row)"
grep -F 'fn suggest_rank_dedupes_packages()' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs has no dedupe regression test — the ranker can regress silently"
echo "ok: dedupe — Rust aggregates by package first + regression test"
# (b) Suggestions belt-and-braces (item 4): the Kotlin row can never
# repeat an app whatever the ranker returns.
grep -F ".distinctBy { it.id.substringBefore('/') }" "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt never distinctBys the row — a ranker regression repeats an app"
grep -F "return ordered.take(5)" "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt does not take 5 — the D141 row is still 6"
if grep -F "take(6)" "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null; then
  fail "Suggestions.kt still takes 6 — the D141 row is still 6"
fi
echo "ok: suggestions row distinctBy + take(5) — each app at most once, five visible (D141)"
# (c) Badge style (item 2, Robert's P5.19 re-test finding): the badge
# is a SHORT rounded-corner SQUARE, not a wide rounded rectangle —
# 18dp minimum on both sides, 6dp corners, and the number at 11sp
# Bold so it stays easy to read at every count. P5.24: the shape is
# per-corner now — the top-end radius is a parameter (default 6dp)
# so the rail's badge can match its tile's corner. P5.25
# (perfected): a tile-match radius gets 0dp competing corners so
# Skia cannot scale it down, and the size floor is raised to the
# radius itself (maxOf) so the single radius always fits the box.
grep -F 'RoundedCornerShape(topStart = 6.dp, topEnd = topEndRadius, bottomEnd = 6.dp, bottomStart = 6.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Badges.kt" > /dev/null \
  || fail "Badges.kt badge shape is not the per-corner RoundedCornerShape — the badge is still the wide rectangle"
grep -F '.sizeIn(minWidth = maxOf(18.dp, topEndRadius), minHeight = maxOf(18.dp, topEndRadius))' "$ROOT/app/src/main/kotlin/com/otto/launcher/Badges.kt" > /dev/null \
  || fail "Badges.kt badge has no 18dp/radius minimum square — the badge is still wide, or the tile-match radius can be clamped"
grep -F 'fontSize = 11.sp,' "$ROOT/app/src/main/kotlin/com/otto/launcher/Badges.kt" > /dev/null \
  || fail "Badges.kt badge number is not 11sp — the count is still the small 10sp"
echo "ok: badge square — per-corner RoundedCornerShape (6dp, top-end parameterised) + 18dp/radius min square + 11sp number"
# (d) Onboarding permissions step (items 1+3, Robert's P5.19 re-test
# findings): notification access for badges and usage access for
# suggestions are offered in onboarding (step 3, the last step), each
# with its own grant; MainActivity routes to the step whenever
# either grant is missing.
grep -F 'text = if (SUGGESTIONS_VISIBLE) "Badges and suggestions" else "Badges",' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt has no step-3 title — the permissions step is missing"
grep -F 'fun openNotificationAccessSettings(context: Context)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt has no notification-access grant helper — the badge grant path is missing"
grep -F 'fun openUsageAccessSettings(context: Context)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt has no usage-access grant helper — the suggestions grant path is missing"
grep -F 'resumeTick: Int = 0,' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt never re-reads the grants on resume — a grant made in Settings shows as ungranted"
grep -F 'val needsPermissions = !hasNotificationAccess(this) || (SUGGESTIONS_VISIBLE && !hasUsageAccess(this))' "$ROOT/app/src/main/kotlin/com/otto/launcher/MainActivity.kt" > /dev/null \
  || fail "MainActivity.kt never computes needsPermissions — the permissions step is never reached"
STEP3_ROUTES=$(grep -c 'step.value = 3' "$ROOT/app/src/main/kotlin/com/otto/launcher/MainActivity.kt")
[ "$STEP3_ROUTES" = "3" ] || fail "MainActivity.kt routes to step 3 only $STEP3_ROUTES times (want 3: lock completion + advanceFromDefault + advanceFromFiles)"
echo "ok: onboarding step 3 — badges grant (+ suggestions grant when visible, D158), MainActivity routes"
# (e) D132 frost fade + scale app-open animation (item 5): the app
# window fades in while scaling gently up from just under full size
# (alpha 0->1, scale 0.96->1, 280ms, decelerate cubic) via
# ActivityOptions.makeCustomAnimation, at ALL ten app-launch sites
# (canvas, drawer, picker, folder, stored default, single
# candidate, system default, assigned target, rail, Discover open).
[ -f "$ROOT/app/src/main/res/anim/otto_app_open_enter.xml" ] || fail "otto_app_open_enter.xml is missing — the D132 enter animation does not exist"
[ -f "$ROOT/app/src/main/res/anim/otto_app_open_exit.xml" ] || fail "otto_app_open_exit.xml is missing — the D132 exit animation does not exist"
grep -F 'android:fromAlpha="0.0" android:toAlpha="1.0"' "$ROOT/app/src/main/res/anim/otto_app_open_enter.xml" > /dev/null \
  || fail "otto_app_open_enter.xml never fades 0->1 — the D132 fade is not in"
grep -F 'android:fromXScale="0.96" android:toXScale="1.0"' "$ROOT/app/src/main/res/anim/otto_app_open_enter.xml" > /dev/null \
  || fail "otto_app_open_enter.xml never scales 0.96->1 — the D132 scale is not in"
grep -F 'ActivityOptions.makeCustomAnimation(' "$ROOT/app/src/main/kotlin/com/otto/launcher/AppLaunchAnimation.kt" > /dev/null \
  || fail "AppLaunchAnimation.kt never calls makeCustomAnimation — the D132 animation is not Otto's own"
grep -F 'R.anim.otto_app_open_enter,' "$ROOT/app/src/main/kotlin/com/otto/launcher/AppLaunchAnimation.kt" > /dev/null \
  || fail "AppLaunchAnimation.kt never uses the enter animation — the D132 animation is not wired"
HS60=$(grep -c 'startAppWithOttoAnimation(context, launch)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")
DA60=$(grep -c 'startAppWithOttoAnimation(context, launch)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DefaultApps.kt")
AS60=$(grep -c 'startAppWithOttoAnimation(context, intent)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Assignments.kt")
RA60=$(grep -c 'startAppWithOttoAnimation(context, intent)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt")
FE60=$(grep -c 'startAppWithOttoAnimation(context, intent)' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedPage.kt")
TOTAL60=$((HS60 + DA60 + AS60 + RA60 + FE60))
[ "$TOTAL60" = "10" ] || fail "only $TOTAL60 of 10 launch sites route through the helper (HomeScreen $HS60/4, DefaultApps $DA60/3, Assignments $AS60/1, Rail $RA60/1, FeedPage $FE60/1)"
echo "ok: D132 — frost fade + scale at all 10 launch sites"
# (f) D133 haptics & sound sync diagnostics (item 6): REMOVED in
# P101 — the diagnostics screen, its test button, the trace store
# and the play() instrumentation are all gone; the audio-latency
# vibrate delay (P5.23) stays, in play() with no trace.
if [ -f "$ROOT/app/src/main/kotlin/com/otto/launcher/HapticsSyncDiagnostics.kt" ]; then
  fail "HapticsSyncDiagnostics.kt still exists — the D133 screen is not removed"
fi
if grep -r -F 'HapticsSyncTrace' "$ROOT/app/src/main/kotlin/com/otto/launcher/" > /dev/null; then
  fail "Kotlin source still references HapticsSyncTrace — the D133 trace store is not removed"
fi
if grep -r -F 'HapticsSyncDiagnostics' "$ROOT/app/src/main/kotlin/com/otto/launcher/" > /dev/null; then
  fail "Kotlin source still references HapticsSyncDiagnostics — the D133 screen is not removed"
fi
if grep -F 'Haptics & sound sync' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null; then
  fail "SettingsScreen.kt still has the 'Haptics & sound sync' row — the D133 page is not removed"
fi
grep -F 'fun play(effect: HapticEffect)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" > /dev/null \
  || fail "Haptics.kt play() still takes the diagnostics params — the D133 instrumentation is not removed"
echo "ok: D133 removed — no diagnostics screen, no trace store, no play() instrumentation (P101)"
# (g) Dex: the P5.20 entry point that SURVIVES is in the built APK
# (the app-open animation helper); the D133 names are gone (P101).
FOUND_P520=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'startAppWithOttoAnimation' > /dev/null; then FOUND_P520="$dex"; break; fi
done
[ -n "$FOUND_P520" ] || fail "no classes*.dex references startAppWithOttoAnimation — the P5.20 build is not in the APK"
if strings "$WORK"/classes*.dex 2>/dev/null | grep -F 'HapticsSyncTrace' > /dev/null; then
  fail "a classes*.dex still references HapticsSyncTrace — the D133 trace store is in the APK"
fi
if strings "$WORK"/classes*.dex 2>/dev/null | grep -F 'HapticsSyncDiagnosticsContent' > /dev/null; then
  fail "a classes*.dex still references HapticsSyncDiagnosticsContent — the D133 screen is in the APK"
fi
echo "ok: the P5.20 entry points are in the dex (animation helper kept, D133 names gone)"
# (i) D134 empty dock pills (item 7): an unassigned pill shows a
# faint '+' (the Add icon at 0.45 alpha) instead of bare frosted
# glass, and onboarding step 0 teaches what it does. The far-right
# dashed circle (the Empty button) keeps its dashed ring — untouched.
grep -F 'import androidx.compose.material.icons.filled.Add' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt never imports the Add icon — the empty-pill '+' is not in"
grep -F 'if (target == null && icon == null) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt Softkey never checks for a truly empty pill — the '+' shows on the wrong slots or not at all"
grep -F 'tint = glyph.copy(alpha = 0.45f),' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt empty-pill '+' is not faint (0.45 alpha) — the placeholder cue is too loud"
grep -F 'Your dock starts with empty pill slots' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt never teaches the '+' — a first-time user is never told what it does"
grep -F 'EmptyRing(color = emptyRing, canvasSize = s.mock(20))' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt lost the Empty button's dashed ring — the far-right circle was touched and must not be"
echo "ok: D134 — faint '+' on empty pills, onboarding teaches it, dashed circle untouched"
# (j) D135 drawer side inset (item 8): the panel sits a few dp in
# from both screen edges, so labels no longer nearly touch the
# letter rail.
grep -F '.padding(horizontal = 8.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt panel has no 8dp side inset — it still runs flush against both screen edges"
grep -F 'P5.20 (D135)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no D135 inset comment — the side inset is not the P5.20 change"
echo "ok: D135 — drawer panel inset 8dp on the sides"
# (k) Version: the shipped APK must be the P5.20 build (same BADGING
# captured in gate 10 — re-grepped here so gate 60 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "== 61. P5.21 fix build (D136 label shadow, D137 unified label rule, D138 immersive status bubbles, D139 status bar hidden by default + onboarding option) =="
# Discrimination: MUST fail on the P5.20 tree/APK and pass on P5.21.
# (a) D136: the shared label carries the faint shadow — the Shadow
# itself plus the luminance branch that picks Black on light labels
# and White on dark ones — and every icon-label surface uses it.
grep -F 'Shadow(' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null \
  || fail "LabelText.kt has no Shadow — the D136 faint label shadow is missing"
grep -F 'color.luminance() > 0.5f' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null \
  || fail "LabelText.kt has no luminance branch — the D136 shadow colour is not picked from the label"
grep -F 'blurRadius = with(density) { 2.dp.toPx() },' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null \
  || fail "LabelText.kt shadow has no real-2dp blur — the D136 shadow is still raw pixels"
grep -F 'offset = Offset(0f, with(density) { 1.dp.toPx() }),' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null \
  || fail "LabelText.kt shadow has no real-1dp offset — the D136 shadow is still raw pixels"
if grep -F 'blurRadius = 2f,' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null; then
  fail "LabelText.kt still has the raw-pixel blur — the D136 dp fix is not in"
fi
grep -F 'AppLabelText(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never calls AppLabelText — the canvas labels are not the shared label"
grep -F 'AppLabelText(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt never calls AppLabelText — the drawer labels are not the shared label"
grep -F 'AppLabelText(' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerFolders.kt" > /dev/null \
  || fail "DrawerFolders.kt never calls AppLabelText — the folder labels are not the shared label"
if grep -F 'splitLabelTwoLines' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has splitLabelTwoLines — the two-line branch is not deleted"
fi
echo "ok: D136 — faint label shadow (luminance branch, real 2dp blur + 1dp offset), shared label on canvas + drawer + folders"
# (b) D144 (P5.22, revises D137): one line only, at full size — maxLines
# = 1 with an ellipsis, and NO shrink anywhere in the label path: the
# 0.75 floor and the fit width are gone, and no two-line branch
# anywhere.
grep -F 'maxLines = 1,' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null \
  || fail "LabelText.kt label is not maxLines = 1 — D144 is not single-line"
grep -F 'overflow = TextOverflow.Ellipsis,' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null \
  || fail "LabelText.kt label has no ellipsis — D144 truncates nothing"
if grep -F '.coerceIn(0.75f, 1f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null; then
  fail "LabelText.kt still has the 0.75 shrink floor — D144 (no shrinking) is not in"
fi
if grep -F 'fitWidthPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null; then
  fail "LabelText.kt still has fitWidthPx — D144 (no shrinking) is not in"
fi
if grep -F 'maxLines = 2' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null; then
  fail "LabelText.kt still has maxLines = 2 — the D127 two-line branch survived"
fi
if grep -F 'maxLines = 2' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has maxLines = 2 — the D127 two-line branch survived"
fi
echo "ok: D144 — single-line label at full size, ellipsis, no shrink floor, no maxLines = 2"
# (c) D138: the status bubbles exist, the manifest declares both
# permissions, HomeScreen renders the bubbles, and the low-battery
# threshold is the named constant.
[ -f "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" ] || fail "StatusBubbles.kt is missing — the D138 bubbles do not exist"
grep -F 'data class StatusData(' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no StatusData — the D138 status model is missing"
grep -F 'fun BoxScope.StatusBubbles(' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no StatusBubbles — the D138 bubbles have no entry point"
grep -F 'const val BATTERY_LOW_PCT = 30' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no BATTERY_LOW_PCT = 30 — the D138 low-battery threshold is not the named constant"
grep -F 'android.permission.READ_PHONE_STATE' "$ROOT/app/src/main/AndroidManifest.xml" > /dev/null \
  || fail "AndroidManifest.xml never declares READ_PHONE_STATE — the cellular bubble has no permission"
grep -F 'android.permission.ACCESS_WIFI_STATE' "$ROOT/app/src/main/AndroidManifest.xml" > /dev/null \
  || fail "AndroidManifest.xml never declares ACCESS_WIFI_STATE — the Wi-Fi bubble has no permission"
grep -F 'StatusBubbles(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never calls StatusBubbles — the D138 bubbles never render"
grep -F 'rememberStatusData(' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt never reads the live status — the D138 bubbles never update"
echo "ok: D138 — StatusData + StatusBubbles, both manifest permissions, HomeScreen renders, BATTERY_LOW_PCT = 30"
# (d) D139: the status bar is hidden by default (both the data-class
# default and the stored fallback) and onboarding offers the choice.
grep -F 'val statusBarVisible: Boolean = false,' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null \
  || fail "SettingsStore.kt statusBarVisible still defaults true — D139 is not in"
grep -F 'statusBarVisible = map["statusBarVisible"]?.toBooleanStrictOrNull() ?: false,' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null \
  || fail "SettingsStore.kt all() still falls back to visible — D139 is not in for stored settings"
grep -F 'text = "Hide the status bar"' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt has no 'Hide the status bar' — the D139 onboarding option is missing"
grep -F 'onStatusBarHiddenChange = { hidden -> SettingsStore(this).setStatusBarVisible(!hidden) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/MainActivity.kt" > /dev/null \
  || fail "MainActivity.kt never wires onStatusBarHiddenChange — the D139 toggle writes nowhere"
grep -F 'statusBarHidden = !storedSettings.statusBarVisible,' "$ROOT/app/src/main/kotlin/com/otto/launcher/MainActivity.kt" > /dev/null \
  || fail "MainActivity.kt never passes statusBarHidden — the D139 toggle starts from the wrong value"
echo "ok: D139 — status bar hidden by default, onboarding toggle wired"
# (e) Dex: the new P5.21 entry points are in the built APK.
FOUND_P521=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'AppLabelText' > /dev/null && \
     strings "$dex" | grep -F 'StatusBubbles' > /dev/null && \
     strings "$dex" | grep -F 'StatusData' > /dev/null; then FOUND_P521="$dex"; break; fi
done
[ -n "$FOUND_P521" ] || fail "no classes*.dex references the P5.21 entry points (AppLabelText / StatusBubbles / StatusData) — the P5.21 build is not in the APK"
echo "ok: the P5.21 entry points are in the dex"
# (f) Version: the shipped APK must be the P5.21 build (same BADGING
# captured in gate 10 — re-grepped here so gate 61 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "ALL P5.21 APK GATES PASSED"

echo "== 62. P5.22 fix build (badge fix, onboarding auto-finish, D140-D145, D132 Activity-level transition, D133 forceClick + four test buttons, D136 real-dp shadow, D138 bubbles rework) =="
# Discrimination: MUST fail on the P5.21 tree/APK and pass on P5.22.
# The P5.22 items change literals old gates grepped, so those gates
# moved with them: 56(h) wording (D144), 57(f) scaled letterSpacing,
# 57(g) wording (D144), 58(c) fitWidthPx, 59(b) take(6), 60(f) play()
# signature + centre-only test, 61(a) raw-pixel blur, 61(b) 0.75
# floor. Gate 57(j) still pins the schema rule (every setRaw key in
# the Rust schema) — it covers the two new suggestions keys.
# P5.23 moves two of these checks: (a) the rail straddle is gone
# (the badge sits outside the tile's clip now), (h) the TopEnd +
# 8dp group placement is gone (the group anchors to the measured
# rail strip now). (d) was moved to the remote animation and
# restored in fix-1 (the remote path is not in the public SDK).
# (a) Badge fix (item 1, Robert's P5.21 re-test finding): the dock
# shows the number only (BadgeNumber, no shape), and every badge
# except the rail's straddles its icon's corner — half the dot over
# the wallpaper instead of double frost. P5.23 (Robert's P5.22
# re-test): the rail badge sits OUTSIDE the tile's clipped Box,
# flush on the corner with NO straddle — the P5.22 straddle pushed
# it half outside the tile and the tile's own clip sheared it, so
# the number was not even visible.
grep -F 'fun BadgeNumber(count: Int, isDark: Boolean, modifier: Modifier = Modifier)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Badges.kt" > /dev/null \
  || fail "Badges.kt has no BadgeNumber — the dock number-only badge is missing"
[ "$(grep -F -c 'BadgeNumber(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt")" = "4" ] \
  || fail "Dock.kt does not use BadgeNumber 4 times (want 4: Talk, centre, empty, softkey)"
if grep -F 'BadgeDot' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null; then
  fail "Dock.kt still has a BadgeDot — the dock badge is still shaped"
fi
[ "$(grep -F -c '.offset(x = 9.dp, y = -9.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")" = "2" ] \
  || fail "Canvas.kt does not straddle 2 badges (want 2: app icon + folder)"
for f in Drawer.kt DrawerFolders.kt; do
  grep -F '.offset(x = 9.dp, y = -9.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/$f" > /dev/null \
    || fail "$f has no straddle offset — the badge still sits on the icon"
done
[ "$(grep -F -c '.offset(x = 9.dp, y = -9.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt")" = "0" ] \
  || fail "Rail.kt still straddles the badge — the P5.23 rail badge must sit flush, outside the tile's clip"
grep -F 'modifier = Modifier.align(Alignment.TopEnd),' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt badge is not flush on the tile's TopEnd corner — the P5.23 rail badge placement is not in"
grep -F 'fun BadgeDot(count: Int, isDark: Boolean, modifier: Modifier = Modifier, topEndRadius: Dp = 6.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Badges.kt" > /dev/null \
  || fail "Badges.kt has no BadgeDot — the non-dock badge is missing"
echo "ok: badges — dock number-only (4), straddle on canvas x2 + drawer + folders, rail flush outside the clip, BadgeDot kept elsewhere"
# (b) Onboarding auto-finish (item 2): a grant made in Settings while
# onboarding is open finishes onboarding on its own — no manual
# Continue. A grant already allowed before onboarding does NOT
# auto-finish (the remembered initial states).
grep -F 'val initialNotifGranted = remember { notifGranted }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt never remembers the initial notification grant — the auto-finish cannot tell a new grant from an old one"
grep -F 'val initialUsageGranted = remember { usageGranted }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt never remembers the initial usage grant — the auto-finish cannot tell a new grant from an old one"
grep -F 'LaunchedEffect(notifGranted, usageGranted)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt has no grant-watch effect — the auto-finish never runs"
grep -F 'onFinishPermissions()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt never calls onFinishPermissions — the auto-finish finishes nothing"
echo "ok: onboarding auto-finish — initial grants remembered, effect watches both, finishes on a new grant"
# (c) Suggestions (items 3-6, D140-D143): Otto never suggests
# itself; 5 visible, not 6; the mode (Most/Recently Used) and the
# new-apps-first toggle are Rust-backed settings with Settings rows;
# the drawer row follows the inset.
grep -F '.filter { it != OTTO_PACKAGE }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt never filters OTTO_PACKAGE — D140 (Otto suggests itself)"
grep -F 'return ordered.take(5)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt does not take 5 — D141 (five visible) is not in"
grep -F '"suggestionsMode" => &["most", "recent"],' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs has no suggestionsMode key — D142 (mode) is a Kotlin-only no-op"
grep -F '"suggestionsNewAppsFirst"' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs has no suggestionsNewAppsFirst key — D143 (new-apps-first) is a Kotlin-only no-op"
grep -F 'enum class SuggestionsMode' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null \
  || fail "SettingsStore.kt has no SuggestionsMode — D142 has no type"
grep -F 'suggestionsMode: SuggestionsMode = SuggestionsMode.RECENTLY_USED,' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null \
  || fail "SettingsStore.kt suggestionsMode does not default Recently Used — D142 changed the ranking"
grep -F 'suggestionsNewAppsFirst: Boolean = false,' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null \
  || fail "SettingsStore.kt suggestionsNewAppsFirst does not default false — D143 is on by default"
# P101 (D158): the order choice + new-apps-first toggle are
# HIDDEN with the suggestions toggle — they must still be IN the
# source (gated) for the one-line flip-back.
grep -F 'title = "Suggestions order"' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no 'Suggestions order' picker — D142 is gone entirely (it must stay, gated, for the flip-back)"
grep -F 'title = "New apps first"' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no 'New apps first' toggle — D143 is gone entirely (it must stay, gated, for the flip-back)"
grep -F 'end = 6.dp,' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt suggestions row has no end padding — D141 (row follows the inset) is not in"
echo "ok: suggestions — D140 self-excluded, D141 take(5) + inset, D142 mode (Rust-backed, Recently Used default), D143 toggle (Settings rows hidden behind SUGGESTIONS_VISIBLE, D158)"
# (d) D132 (item 7): the frost fade + scale is applied at the
# Activity level too — overrideActivityTransition (API 34+) or
# overridePendingTransition below it — because the options Bundle
# alone did not take effect on Robert's phone (P5.21 re-test).
# P5.23 fix-1: the remote animation was tried first and removed —
# RemoteAnimation is not in the public SDK, so the override is
# restored as the best public mechanism.
grep -F 'ActivityOptions.makeCustomAnimation(' "$ROOT/app/src/main/kotlin/com/otto/launcher/AppLaunchAnimation.kt" > /dev/null \
  || fail "AppLaunchAnimation.kt never calls makeCustomAnimation — the D132 Bundle is gone"
grep -F 'overrideActivityTransition(' "$ROOT/app/src/main/kotlin/com/otto/launcher/AppLaunchAnimation.kt" > /dev/null \
  || fail "AppLaunchAnimation.kt never calls overrideActivityTransition — the D132 fix is not in (API 34+)"
grep -F 'overridePendingTransition(' "$ROOT/app/src/main/kotlin/com/otto/launcher/AppLaunchAnimation.kt" > /dev/null \
  || fail "AppLaunchAnimation.kt never calls overridePendingTransition — the D132 fix is not in (below 34)"
echo "ok: D132 — Bundle kept, Activity-level transition added (overrideActivityTransition / overridePendingTransition)"
# (e) D133 (item 8): REMOVED in P101 — the diagnostics test
# (forceClick + four test buttons) is gone with the screen; the
# Try-it rows in SoundHapticsRows still fire the plain press
# effects.
if grep -F 'forceClick' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" > /dev/null; then
  fail "Haptics.kt still has forceClick — the D133 test instrumentation is not removed"
fi
if [ -f "$ROOT/app/src/main/kotlin/com/otto/launcher/HapticsSyncDiagnostics.kt" ]; then
  fail "HapticsSyncDiagnostics.kt still exists — the D133 test buttons are not removed"
fi
echo "ok: D133 removed — no forceClick path, no test buttons (P101)"
# (f) D136 (item 9): the label shadow is real dp — 1dp offset, 2dp
# blur — not raw pixels (the P5.21 values were ~0.7dp of blur on
# the Pixel 10a and invisible).
grep -F 'offset = Offset(0f, with(density) { 1.dp.toPx() }),' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null \
  || fail "LabelText.kt shadow offset is not real 1dp — the D136 dp fix is not in"
grep -F 'blurRadius = with(density) { 2.dp.toPx() },' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null \
  || fail "LabelText.kt shadow blur is not real 2dp — the D136 dp fix is not in"
if grep -F 'blurRadius = 2f,' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null; then
  fail "LabelText.kt still has the raw-pixel blur — the D136 dp fix is not in"
fi
if grep -F 'offset = Offset(0f, 1f),' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null; then
  fail "LabelText.kt still has the raw-pixel offset — the D136 dp fix is not in"
fi
echo "ok: D136 — shadow is real dp (1dp offset, 2dp blur), no raw-pixel forms"
# (g) D144 (item 10): same font size on all labels — no shrinking,
# long labels truncate at full size.
grep -F 'maxLines = 1,' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null \
  || fail "LabelText.kt label is not single-line — D144 is not in"
grep -F 'overflow = TextOverflow.Ellipsis,' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null \
  || fail "LabelText.kt label has no ellipsis — D144 truncates nothing"
if grep -F 'fitWidthPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null; then
  fail "LabelText.kt still has fitWidthPx — D144 (no shrinking) is not in"
fi
if grep -F 'rememberTextMeasurer' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelText.kt" > /dev/null; then
  fail "LabelText.kt still has the measurer — D144 (no shrinking) is not in"
fi
echo "ok: D144 — full size, single line, ellipsis, no shrink (no measurer, no fit width)"
# (h) D138 (item 11): the bubbles rework, per the approved mockup
# (P5.23): the signal group sits DIRECTLY above the unmoved rail,
# 8 dp narrower than the rail and centred on it (P5.24, D138
# REFINED 3), 8 dp above it, anchored to the MEASURED strip
# (RailStripBounds) — not TopEnd + fixed dp. The corner radii are
# P5.25 (D138 REFINED 4): the outer pill matches the RAIL STRIP's
# radius (threaded through RailStripBounds, never hardcoded), the
# inner chips take one consistent 10dp, and the BATTERY bubble
# stays the CLOCK's 12dp. The Wi-Fi chip shows only on Wi-Fi; the
# network type shows only when NOT on Wi-Fi (in the second chip);
# the signal shows 5 bars in the same bubble as the Wi-Fi.
grep -F 'railStripBounds: RailStripBounds? = null,' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt takes no railStripBounds — the D138 group is not anchored to the measured rail"
grep -F 'onStripBounds: ((RailStripBounds) -> Unit)? = null,' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt never reports its strip bounds — the D138 group has nothing to anchor to"
grep -F '.onGloballyPositioned { coords ->' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt never measures its strip — the D138 group has nothing to anchor to"
grep -F '8.dp.roundToPx()' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no 8dp gap above the rail — the D138 mockup gap is not in"
grep -F 'val outerShape = if (!railEnabled || placedAtTop) batteryShape else RoundedCornerShape(stripRadius)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt outer radius is not the rail strip radius when the rail is on (battery 12dp when off, D156) — the D138 group does not match the rail"
grep -F 'val innerShape = RoundedCornerShape(10.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt inner bubble is not 10dp — the D138 icon bubbles have no consistent radius"
grep -F 'val batteryShape = RoundedCornerShape(12.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt battery bubble is not the clock's 12dp — the battery no longer matches the clock"
if grep -F 'CircleShape' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has a CircleShape — the D138 bubbles are still circles"
fi
if grep -F 'val outerShape = RoundedCornerShape(8.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt outer bubble is still the P5.22 8dp — the D138 corners do not match the rail"
fi
grep -F 'val filledBars = (cellLevel ?: 0) * 5 / 4' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt does not fill 5 bars — the D138 signal is still 4 bars"
grep -F 'val barW = 1.8.dp.toPx()' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt signal bars are not shrunk — the D138 signal does not fit the Wi-Fi bubble"
grep -F 'private fun readNetworkType(context: Context): String?' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no readNetworkType — the D138 signal type (5G/LTE) never shows"
grep -F 'if (status.wifiLevel != null) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt shows the Wi-Fi chip even when not on Wi-Fi — the D138 mockup shows no Wi-Fi icon off Wi-Fi"
grep -F '} else if (status.networkType != null) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt shows the network type even on Wi-Fi — the D138 mockup shows the type only off Wi-Fi"
echo "ok: D138 — group anchored to the measured rail strip (8dp gap, clock 12dp corners), no circles, 5 bars, Wi-Fi only on Wi-Fi, type only off Wi-Fi"
# (i) D145 (item 12): long-press renames the app — the override
# store, Rename in both long-press menus, the shared name dialog,
# and the override applied at app-list resolution.
[ -f "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelOverrideStore.kt" ] || fail "LabelOverrideStore.kt is missing — the D145 rename has no store"
grep -F 'otto_label_overrides' "$ROOT/app/src/main/kotlin/com/otto/launcher/LabelOverrideStore.kt" > /dev/null \
  || fail "LabelOverrideStore.kt has no otto_label_overrides prefs — the D145 store has no home"
grep -F 'onRename: (() -> Unit)? = null,' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no onRename — the D145 drawer Rename row is missing"
grep -F 'onRename: (() -> Unit)? = null,' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no onRename — the D145 canvas Rename row is missing"
[ "$(grep -F -c 'renameApp = app' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "2" ] \
  || fail "HomeScreen.kt does not wire Rename twice (want 2: drawer menu + canvas menu)"
grep -F 'title = "Rename ${app.label}",' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no Rename dialog — the D145 rename has no UI"
grep -F 'labelStore: LabelOverrideStore? = null,' "$ROOT/app/src/main/kotlin/com/otto/launcher/AppResolve.kt" > /dev/null \
  || fail "AppResolve.kt resolveDrawerApps takes no label store — the D145 rename shows nowhere"
echo "ok: D145 — LabelOverrideStore, Rename in drawer + canvas menus, shared dialog, override at resolution"
# (j) Dex: the new P5.22 entry points are in the built APK.
FOUND_P522=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'BadgeNumber' > /dev/null && \
     strings "$dex" | grep -F 'LabelOverrideStore' > /dev/null && \
     strings "$dex" | grep -F 'SuggestionsMode' > /dev/null && \
     strings "$dex" | grep -F 'readNetworkType' > /dev/null && \
     strings "$dex" | grep -F 'ottoSuggestRankMostUsed' > /dev/null; then FOUND_P522="$dex"; break; fi
done
[ -n "$FOUND_P522" ] || fail "no classes*.dex references the P5.22 entry points (BadgeNumber / LabelOverrideStore / SuggestionsMode / readNetworkType / ottoSuggestRankMostUsed) — the P5.22 build is not in the APK"
echo "ok: the P5.22 entry points are in the dex"
# (k) Version: the shipped APK must be the P5.22 build (same BADGING
# captured in gate 10 — re-grepped here so gate 62 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"

echo "ALL P5.22 APK GATES PASSED"

echo "== 63. P5.23 fix build (rail badge restored, drawer card fits, D142/D143 re-rank proof, D132 remote path removed, D133 vibrate delayed by audio latency, D138 bubbles per approved mockup, D145 rename immediate) =="
# Discrimination: MUST fail on the P5.22 tree/APK and pass on P5.23.
# Every check below names a P5.23 literal that P5.22 does not have
# (or a P5.22 literal P5.23 removed) — the fail-side script replays
# these against the P5.22 tree/APK.
# (a) Rail badge (fix 1): the badge sits outside the tile's
# clipped Box on an unclipped wrapper, flush, no straddle.
[ "$(grep -F -c '.offset(x = 9.dp, y = -9.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt")" = "0" ] \
  || fail "Rail.kt still straddles the badge — the P5.23 rail badge must sit flush"
if ! grep -F -A1 'modifier = modifier' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" | grep -F '.size(tileSize)' > /dev/null; then
  fail "Rail.kt has no unclipped wrapper Box around the tile — the badge is still inside the tile's clip"
fi
grep -F 'modifier = Modifier.align(Alignment.TopEnd),' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt badge is not flush on the tile's TopEnd corner"
echo "ok: rail badge — unclipped wrapper, flush TopEnd, no straddle"
# (b) Drawer card (fix 2): the top inset is the plain status-bars
# inset floored at 24dp — the plain inset is 0 while the status bar
# is hidden, which put the card at y=0; the 24dp floor IS the
# status-bar height, so it covers the hidden state. (Fix-2: the
# Compose statusBarsIgnoringVisibility inset is not in this
# project's Compose BOM 2024.10.01.)
grep -F 'val drawerTop = maxOf(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no drawerTop — the drawer card has no floored top inset"
grep -F '24.dp,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt drawerTop has no 24dp floor — the drawer card still sits at y=0 when the status bar is hidden"
grep -F 'top = drawerTop,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt drawer card does not use drawerTop — the card still sits at y=0"
echo "ok: drawer card — status-bar inset + 24dp floor, drawerTop used"
# (c) D142/D143 re-rank proof (fix 3): the two Rust rankers must
# diverge on the same input (the test), the ranking is logged on
# every query, and the suggestions effect re-keys on the mode and
# the toggle. Defaults stay Recently Used / 7 days (gate 62(c)).
grep -F 'fn suggest_rank_modes_diverge_on_same_input()' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs has no suggest_rank_modes_diverge_on_same_input — the D142/D143 re-rank is unproven"
grep -F 'assert_ne!(recent, most_used);' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs divergence test never asserts the orders differ — the D142/D143 re-rank is unproven"
grep -F '"Suggestions: mode=$mode newAppsFirst=$newAppsFirst " +' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt never logs the mode + toggle + row — the D142/D143 re-rank cannot be verified from logcat"
grep -F 'LaunchedEffect(settings.suggestionsOn, settings.suggestionsMode, settings.suggestionsNewAppsFirst, drawerApps, packageVersion, suggestionsVersion, drawerOpen)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt suggestions effect does not key on the mode + toggle + resume/drawer — the row never re-reads the setting or re-ranks on return"
echo "ok: D142/D143 — Rust divergence test, ranking logged, effect re-keys on mode + toggle"
# (d) D132 remote animation REMOVED (fix-1): the remote path does
# not compile — RemoteAnimation is not in the public SDK
# (android-36 android.jar has no RemoteAnimationAdapter /
# RemoteAnimationTarget / IRemoteAnimationRunner /
# makeRemoteAnimation) — so the Bundle + Activity-level override
# is restored as the best public mechanism. The comment literal
# below discriminates fix-1 from P5.22; the override wiring and
# the absent remote file are guards (they hold on P5.22 too).
grep -F 'RemoteAnimation is not in the public SDK' "$ROOT/app/src/main/kotlin/com/otto/launcher/AppLaunchAnimation.kt" > /dev/null \
  || fail "AppLaunchAnimation.kt never records the remote removal — the D132 fix-1 is not in"
grep -F 'applyOpenTransition(context)' "$ROOT/app/src/main/kotlin/com/otto/launcher/AppLaunchAnimation.kt" > /dev/null \
  || fail "AppLaunchAnimation.kt never applies the Activity-level transition — the D132 override is not wired"
[ ! -f "$ROOT/app/src/main/kotlin/com/otto/launcher/AppOpenRemoteAnimation.kt" ] \
  || fail "AppOpenRemoteAnimation.kt still exists — the uncompilable remote animation was not removed"
echo "ok: D132 — remote path removed (not in the public SDK), Bundle + Activity-level override restored"
# (e) D133 vibrate delay (fix 5): the vibrate waits for the device
# audio output latency — computed from the two public AudioManager
# properties, frames-per-buffer / sample-rate — never a guessed
# constant. P101: the diagnostics screen that showed the latency
# is removed (D133 removal) — the delay itself stays. (Fix-2:
# getLatency() and PROPERTY_OUTPUT_LATENCY are not in the public
# SDK — the push-1 build guessed both and failed compile.)
grep -F 'PROPERTY_OUTPUT_FRAMES_PER_BUFFER' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt never reads frames-per-buffer — the D133 delay has no real latency source"
grep -F 'PROPERTY_OUTPUT_SAMPLE_RATE' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt never reads the sample rate — the D133 delay has no real latency source"
grep -F 'fun latencyMs(context: Context, sound: ClickSound): Int' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt has no latencyMs — the D133 delay has no latency source"
grep -F 'ClickSounds.latencyMs(context, effect.clickSound)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" > /dev/null \
  || fail "Haptics.kt never reads the audio latency — the D133 vibrate is not delayed"
grep -F 'handler.postDelayed(fireVibrate, vibrateDelayMs)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" > /dev/null \
  || fail "Haptics.kt never delays the vibrate — the D133 fix is not in"
if [ -f "$ROOT/app/src/main/kotlin/com/otto/launcher/HapticsSyncDiagnostics.kt" ]; then
  fail "HapticsSyncDiagnostics.kt still exists — the D133 screen is not removed"
fi
echo "ok: D133 — latency from frames-per-buffer/sample-rate, vibrate delayed (diagnostics screen removed, P101)"
# (f) D138 bubbles per mockup (fix 6): the group anchors to the
# measured strip (state in HomeScreen, wired to Rail), the chips
# are equal size, the group is 8dp narrower than the rail and
# centred on it (P5.24, D138 REFINED 3) with the 8dp gap.
grep -F 'var railStripBounds by remember { mutableStateOf<RailStripBounds?>(null) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt holds no railStripBounds — the D138 group has nothing to anchor to"
grep -F 'onStripBounds = { bounds ->' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never wires the strip measurement — the D138 group has nothing to anchor to"
grep -F 'railStripBounds = if (settings.railVisible) railStripBounds else null,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never passes the strip bounds to StatusBubbles — the D138 group is not anchored"
[ "$(grep -F -c '.weight(1f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt")" = "3" ] \
  || fail "StatusBubbles.kt does not have 3 equal-size chips (want 3: bars + Wi-Fi/type)"
grep -F '.padding(horizontal = 6.dp, vertical = 3.dp),' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt group padding is not 6dp/3dp — the D138 chips are not equal with a matching gap"
echo "ok: D138 — strip bounds wired (HomeScreen + Rail + StatusBubbles), 3 equal chips, 6dp/3dp group padding"
# (g) D145 rename immediate (fix 7): the save patches the label
# in the loaded lists in place — no waiting for the ~3s reload.
grep -F 'fun applyRenameImmediately(app: DrawerApp, name: String)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no applyRenameImmediately — the D145 rename still waits for the reload"
grep -F 'it.copy(label = newLabel)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never patches the label in place — the D145 rename still waits for the reload"
grep -F 'applyRenameImmediately(app, name)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt rename save never applies immediately — the D145 rename still waits for the reload"
grep -F 'labelVersion++' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt rename save no longer bumps labelVersion — the reload convergence path is gone"
echo "ok: D145 — rename applied immediately in place, labelVersion bump kept as convergence"
# (h) Version: the shipped APK must be the P5.23 build (same BADGING
# captured in gate 10 — re-grepped here so gate 63 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
# (i) Dex: the new P5.23 entry points are in the built APK.
# fix-1: OttoRemoteAnimationRunner is gone (not in the public
# SDK); systemLabelFor (D145, new in P5.23) takes its place.
FOUND_P523=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'systemLabelFor' > /dev/null && \
     strings "$dex" | grep -F 'applyRenameImmediately' > /dev/null && \
     strings "$dex" | grep -F 'RailStripBounds' > /dev/null && \
     strings "$dex" | grep -F 'latencyMs' > /dev/null; then FOUND_P523="$dex"; break; fi
done
[ -n "$FOUND_P523" ] || fail "no classes*.dex references the P5.23 entry points (systemLabelFor / applyRenameImmediately / RailStripBounds / latencyMs) — the P5.23 build is not in the APK"
echo "ok: the P5.23 entry points are in the dex"

echo "== 64. P5.24 fix build (rail badge corner matches the tile, dock number hugs the icon, D143 new-apps-first actually includes no-usage apps + D142 realistic divergence proof, D138 group narrower + clock-matched corners, D146 rename reset, D147 bubbles hide when covered) =="
# Discrimination: MUST fail on the P5.23 tree/APK and pass on P5.24.
# Every check below names a P5.24 literal that P5.23 does not have
# (or a P5.23 literal P5.24 removed) — the fail-side script replays
# these against the P5.23 tree/APK.
# (a) Rail badge top-end corner matches the tile (item 1): BadgeDot
# takes the tile's corner radius and the rail passes s.mock(14).
grep -F 'tileCornerRadius: Dp = 6.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt RailTile takes no tileCornerRadius — the badge cannot match the tile"
grep -F 'tileCornerRadius = s.mock(14)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt never passes s.mock(14) as the tile corner radius — the badge corner does not match the tile"
grep -F 'topEndRadius = tileCornerRadius' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt never passes the tile radius to BadgeDot — the badge corner does not match the tile"
echo "ok: rail badge corner — tileCornerRadius (s.mock(14)) threaded into BadgeDot top-end"
# (b) Dock number badge hugs the icon (item 2): anchored to the
# icon's OUTER edge (CenterStart on the right, CenterEnd on the
# left), lifted 2dp — the old button-corner placement (TopEnd +
# end 4dp / top 2dp) is gone. P5.26 (D149): Talk badges left
# (CenterEnd), centre / empty / softkey-right badge right
# (CenterStart); the softkey has one branch per side, so the
# lift count is 5, not 4. P5.29 (D154): the two half-disc
# badges (Talk, Empty) move BELOW the icon (BottomCenter) —
# the half-discs are 32dp wide, so there is no room to the
# side; centre + softkey-right stay CenterStart (2), the
# softkey-left stays CenterEnd (1), and all five branches
# are still lifted 2dp.
[ "$(grep -F -c 'align(Alignment.CenterStart)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt")" = "2" ] \
  || fail "Dock.kt does not anchor 2 badges to CenterStart (want 2: centre, softkey-right)"
[ "$(grep -F -c 'align(Alignment.CenterEnd)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt")" = "1" ] \
  || fail "Dock.kt does not anchor 1 badge to CenterEnd (want 1: softkey-left)"
[ "$(grep -F -c 'align(Alignment.BottomCenter)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt")" = "2" ] \
  || fail "Dock.kt does not anchor 2 badges to BottomCenter (want 2: Talk, Empty — below the icon)"
[ "$(grep -F -c 'y = -2.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt")" = "5" ] \
  || fail "Dock.kt does not lift 5 badge branches by 2dp (want 5: Talk, centre, empty, softkey-left, softkey-right)"
[ "$(grep -F -c 'padding(end = 4.dp, top = 2.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt")" = "0" ] \
  || fail "Dock.kt still has the old button-corner badge placement — the badge still sits low in the corner"
echo "ok: dock badge — centre + softkeys on the outer side, Talk + Empty below the icon (BottomCenter), all lifted 2dp, old corner placement gone"
# (c) D143 fix + D142 proof (items 3-4): newly installed apps with
# NO usage are prepended from ONE getInstalledPackages(0) map, and
# the log carries BOTH rankers' orders; the realistic divergence
# test proves the modes separate on daily-driver data.
grep -F 'getInstalledPackages(0)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt never calls getInstalledPackages(0) — the no-usage scan has no install-time source"
grep -F 'newWithoutUsage' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt has no newWithoutUsage — newly installed apps with no usage never enter the row"
grep -F 'fn suggest_rank_modes_diverge_realistic_daily_driver()' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs has no suggest_rank_modes_diverge_realistic_daily_driver — the D142 mechanism is unproven on realistic data"
grep -F 'recent=[${recentRanked.joinToString' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt never logs both rankers' orders — the D142 mechanism cannot be verified from logcat"
echo "ok: D143/D142 — no-usage new apps prepended from one install map, both rankers logged, realistic divergence test"
# (d) D138 group narrower + centred (item 5): the group is the
# measured strip width minus 8dp, centred on the strip.
grep -F -- '- 8.dp } ?: 72.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt group is not the strip width minus 8dp — the group is still as wide as the rail"
grep -F 'val centreInHome = rightInHome - bounds.widthPx / 2f' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt never centres the group on the strip — the group is still right-aligned"
echo "ok: D138 group — strip width minus 8dp, centred on the strip"
# (e) D138 corners, REFINED 4 (item 6): the battery bubble stays
# the clock's 12dp (the only 12dp bubble left), the outer pill
# takes the rail strip's radius and the inner chips 10dp — and no
# radius is hardcoded as mock(22) in StatusBubbles.kt (the strip
# radius is threaded in through RailStripBounds).
[ "$(grep -F -c 'RoundedCornerShape(12.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt")" = "1" ] \
  || fail "StatusBubbles.kt does not have 1 RoundedCornerShape(12.dp) (want 1: the battery, clock-matched)"
[ "$(grep -F -c '.mock(22)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt")" = "0" ] \
  || fail "StatusBubbles.kt still has mock(22) — the D138 outer radius is hardcoded, not threaded from the rail"
echo "ok: D138 corners — battery 12dp (the clock's), outer = rail strip radius, inner 10dp, mock(22) gone"
# (f) D146 rename reset (item 7): the shared dialog takes an
# optional reset, and only the app-rename call site passes it.
grep -F 'onResetToDefault: (() -> Unit)? = null' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerFolders.kt" > /dev/null \
  || fail "DrawerFolders.kt FolderNameDialog takes no onResetToDefault — the rename card has no reset"
grep -F '"Reset to default"' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerFolders.kt" > /dev/null \
  || fail "DrawerFolders.kt has no Reset to default button — the rename card has no one-click reset"
grep -F 'onResetToDefault = {' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt rename never passes onResetToDefault — the reset button never shows on the app-rename card"
grep -F 'labelStore.clear(app.id)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt reset never clears the label override — the reset does not restore the default name"
echo "ok: D146 — Reset to default in the shared dialog, wired only on the app-rename card, override cleared"
# (g) D147 bubbles hide when covered (item 8): StatusBubbles takes
# a visible flag and returns early, and HomeScreen hides them
# under any full-bleed sheet, the drawer, Settings, or rename.
grep -F 'visible: Boolean = true' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt takes no visible flag — the bubbles cannot hide when covered"
grep -F 'if (!visible) return' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt never returns early on visible — the bubbles still draw when covered"
grep -F 'visible = !(sheetOnlyOpen || drawerOpen || settingsOpen || renameApp != null || popupCoversRail || canvasFolderItem != null || canvasMenuItem != null && popupCoversBubbles),' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never hides the bubbles under sheets/drawer/Settings/rename or a popup hiding the rail — the bubbles are still covered"
echo "ok: D147 — bubbles hide under full-bleed sheets, drawer, Settings, rename, or a popup hiding the rail"
# (h) Version: the shipped APK must be the P5.24 build (same BADGING
# captured in gate 10 — re-grepped here so gate 64 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
# (i) Dex: the new P5.24 entry points are in the built APK.
FOUND_P524=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'Reset to default' > /dev/null && \
     strings "$dex" | grep -F 'getInstalledPackages' > /dev/null; then FOUND_P524="$dex"; break; fi
done
[ -n "$FOUND_P524" ] || fail "no classes*.dex references the P5.24 entry points (Reset to default / getInstalledPackages) — the P5.24 build is not in the APK"
echo "ok: the P5.24 entry points are in the dex"

echo "ALL P5.24 APK GATES PASSED"

echo "== 65. P5.25 combined build (badge corner perfected, re-rank trace + D148 unopened-only, D138 REFINED 4 rail-matched bubbles, Material You D98) =="
# Discrimination: MUST fail on the P5.24 tree/APK and pass on P5.25.
# Every check below names a P5.25 literal that P5.24 does not have
# (or a P5.24 literal P5.25 removed).
# (a) Rail badge corner, PERFECTED (item 1): the tile-match radius
# gets 0dp competing corners on the edges adjacent to it (topStart
# and bottomEnd) so Skia cannot scale it down, the size floor is
# raised to the radius itself, and the rail still passes the
# tile's radius; canvas/drawer badges keep the uniform 6dp.
# P5.26: the bottom-left (bottomStart) is 6dp, not 0dp — rounded
# per Robert's P5.25 re-test; the edge sums (0 + 6, 6 + 0) stay
# under the box, so the top-end radius still cannot be clamped.
grep -F 'RoundedCornerShape(topStart = 0.dp, topEnd = topEndRadius, bottomEnd = 0.dp, bottomStart = 6.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Badges.kt" > /dev/null \
  || fail "Badges.kt has no tile-match branch (bottom-left 6dp) — the badge corner is still square"
grep -F '.sizeIn(minWidth = maxOf(18.dp, topEndRadius), minHeight = maxOf(18.dp, topEndRadius))' "$ROOT/app/src/main/kotlin/com/otto/launcher/Badges.kt" > /dev/null \
  || fail "Badges.kt size floor is not raised to the radius — the tile-match radius can still exceed the box"
grep -F 'tileCornerRadius = s.mock(14)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt never passes s.mock(14) as the tile corner radius — the badge corner does not match the tile"
grep -F 'topEndRadius = tileCornerRadius' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt never passes the tile radius to BadgeDot — the badge corner does not match the tile"
grep -F 'RoundedCornerShape(topStart = 6.dp, topEnd = topEndRadius, bottomEnd = 6.dp, bottomStart = 6.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Badges.kt" > /dev/null \
  || fail "Badges.kt has no uniform 6dp branch — the canvas/drawer badges lost their corners"
echo "ok: badge corner perfected — tile radius in, bottom-left rounded 6dp, size floor at the radius, uniform 6dp elsewhere"
# (b) Mode re-rank TRACE (item 3): per-app usage data + both
# rankers' orders + the mode actually applied + the final row, in
# a clearly-delimited log block; the one-line summary stays.
grep -F 'queryLaunchCounts' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt has no queryLaunchCounts — the trace has no launch counts"
grep -F 'MOVE_TO_FOREGROUND' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt never counts MOVE_TO_FOREGROUND — the launch count has no source"
grep -F 'Suggestions trace begin:' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt has no trace begin — the trace block is not delimited"
grep -F 'Suggestions trace end:' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt has no trace end — the trace block is not delimited"
grep -F 'launches=${launchCounts[pkg] ?: 0}' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt trace has no per-app launch count — the trace cannot show usage"
grep -F 'rankersDiverge=${recentRanked != mostUsedRanked}' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt trace never says whether the rankers diverge — the trace cannot answer the question"
grep -F 'recent=[${recentRanked.joinToString' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt never logs both rankers' orders — the D142 mechanism cannot be verified from logcat"
echo "ok: re-rank trace — launch counts + per-app usage + both rankers + mode + row, delimited, summary kept"
# (c) D148 — new-apps-first, UNOPENED only (item 4): opened apps
# are never boosted; the no-usage prepend stays; the subtitle
# says unopened.
grep -F 'newWithoutUsage + distinct' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt does not order newWithoutUsage + distinct — opened apps are still boosted"
if grep -F 'newWithUsage' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null; then
  fail "Suggestions.kt still has newWithUsage — opened apps are still boosted to the front"
fi
grep -F 'Put new unopened apps installed in the last 7 days' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt New apps first subtitle does not say unopened — D148 is not in the UI"
echo "ok: D148 — opened apps never boosted, no-usage prepend kept, subtitle says unopened"
# (d) D138 REFINED 4 (item 5): outer pill = rail strip radius
# (threaded, never hardcoded), inner chips one consistent 10dp,
# battery stays the clock's 12dp, group = strip width minus 8dp,
# centred.
grep -F 'stripCornerRadius: Dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt RailStripBounds carries no strip corner radius — the bubbles cannot match the rail"
grep -F 'stripCornerRadius = s.mock(22)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt never reports s.mock(22) as the strip radius — the bubbles cannot match the rail"
grep -F 'val outerShape = if (!railEnabled || placedAtTop) batteryShape else RoundedCornerShape(stripRadius)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt outer pill is not the strip radius when the rail is on (battery 12dp when off, D156) — the D138 group does not match the rail"
grep -F 'val innerShape = RoundedCornerShape(10.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt inner chips are not 10dp — the D138 icon bubbles have no consistent radius"
grep -F 'val batteryShape = RoundedCornerShape(12.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt battery bubble is not the clock's 12dp — the battery no longer matches the clock"
grep -F -- '- 8.dp } ?: 72.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt group is not the strip width minus 8dp — the group is still as wide as the rail"
grep -F 'val centreInHome = rightInHome - bounds.widthPx / 2f' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt never centres the group on the strip — the group is still right-aligned"
echo "ok: D138 REFINED 4 — outer = rail strip radius (battery 12dp when rail off, D156), inner 10dp, battery 12dp, strip width minus 8dp centred"
# (e) Theme store (D98): the family + strength keys in the Rust
# schema and the Kotlin state, with the Standard default.
grep -F '"themeFamily" => &["neutral", "material_you"],' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs has no themeFamily key — the theme family is a Kotlin-only no-op"
grep -F '"strength" => &["subtle", "standard", "bold"],' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs has no strength key — the colour strength is a Kotlin-only no-op"
grep -F 'themeFamily: ThemeFamily = ThemeFamily.NEUTRAL,' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null \
  || fail "SettingsStore.kt has no themeFamily — the theme family is not stored"
grep -F 'strength: ColourStrength = ColourStrength.STANDARD,' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null \
  || fail "SettingsStore.kt strength does not default Standard — the colour strength default changed"
grep -F 'fun setThemeFamily(family: ThemeFamily): SettingsState' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null \
  || fail "SettingsStore.kt has no setThemeFamily — the theme family cannot be picked"
grep -F 'fun setStrength(strength: ColourStrength): SettingsState' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null \
  || fail "SettingsStore.kt has no setStrength — the colour strength cannot be picked"
echo "ok: theme store — themeFamily + strength in Rust schema and Kotlin state, Standard default"
# (f) Theme rows (D98): Theme + Colour strength in Appearance,
# shown when Wallpaper colours is active; NO seed row.
# P5.28 (D153): the theme is renamed "Wallpaper colours".
grep -F 'ChoiceOption(ThemeFamily.MATERIAL_YOU, "Wallpaper colours", "Tinted by your wallpaper")' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no Wallpaper colours theme option — the theme cannot be picked"
grep -F 'title = "Colour strength",' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no Colour strength row — the tint strength cannot be picked"
grep -F 'if (settings.themeFamily == ThemeFamily.MATERIAL_YOU) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt shows Colour strength for every theme — the strength row is not Material-You-only"
if grep -F '"Seed"' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null; then
  fail "SettingsScreen.kt has a Seed row — Q3 decided wallpaper-derived only"
fi
echo "ok: theme rows — Neutral / Wallpaper colours + Colour strength (Wallpaper colours only), no seed row"
# (g) Scheme resolution (D98): the dynamic scheme on 31+, the
# SchemeTonalSpot fallback below 31, the seed from the wallpaper,
# and the ONE shared kit resolver.
grep -F 'SchemeTonalSpot(Hct.fromInt(seedArgb), dark, 0.0)' "$ROOT/app/src/main/kotlin/com/otto/launcher/OttoTheme.kt" > /dev/null \
  || fail "OttoTheme.kt has no SchemeTonalSpot fallback — Material You is dead below API 31"
grep -F 'getWallpaperColors(WallpaperManager.FLAG_SYSTEM)' "$ROOT/app/src/main/kotlin/com/otto/launcher/OttoTheme.kt" > /dev/null \
  || fail "OttoTheme.kt never reads the wallpaper colours — the below-31 seed has no source"
grep -F 'CompositionLocalProvider(LocalOttoKit provides kit)' "$ROOT/app/src/main/kotlin/com/otto/launcher/OttoTheme.kt" > /dev/null \
  || fail "OttoTheme.kt never provides the kit — the surfaces cannot read the resolved theme"
grep -F 'fun resolveOttoKit(' "$ROOT/app/src/main/kotlin/com/otto/launcher/ThemeKit.kt" > /dev/null \
  || fail "ThemeKit.kt has no resolveOttoKit — there is no shared resolver"
grep -F 'Hct.fromInt(seedArgb).hue' "$ROOT/app/src/main/kotlin/com/otto/launcher/ThemeKit.kt" > /dev/null \
  || fail "ThemeKit.kt never derives the hue from the seed — the tint has no seed"
grep -F 'ColourStrength.STANDARD -> if (dark) 60.0 else 75.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ThemeKit.kt" > /dev/null \
  || fail "ThemeKit.kt has no Standard chroma (75 light / 60 dark) — the strength table is wrong"
echo "ok: scheme resolution — dynamic 31+, SchemeTonalSpot below 31, wallpaper seed, one shared resolver"
# (h) The kit reaches the surfaces (D98): the fills resolve from
# the kit, not from hardcoded constants.
grep -F 'val fill = kit.fill' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt fill is not the resolved kit — the dock never tints"
grep -F 'val stripFill = kit.stripFill' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt strip fill is not the resolved kit — the rail never tints"
grep -F 'val fill = LocalOttoKit.current.fill' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClockBox.kt" > /dev/null \
  || fail "ClockBox.kt fill is not the resolved kit — the clock never tints"
grep -F 'val searchFill = kit.searchFill' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt search pill is not the resolved kit — the search pill never tints"
grep -F 'val sliderFill = kit.sliderFill' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt letter rail is not the resolved kit — the letter rail never tints"
grep -F 'val fill = LocalOttoKit.current.fill' "$ROOT/app/src/main/kotlin/com/otto/launcher/FrostedSheet.kt" > /dev/null \
  || fail "FrostedSheet.kt fill is not the resolved kit — the sheets never tint"
grep -F 'val fill = LocalOttoKit.current.fill' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt fill is not the resolved kit — the bubbles never tint"
grep -F 'val fill = LocalOttoKit.current.fill' "$ROOT/app/src/main/kotlin/com/otto/launcher/Badges.kt" > /dev/null \
  || fail "Badges.kt fill is not the resolved kit — the badges never tint"
grep -F 'val fill = LocalOttoKit.current.menuFill' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt fill is not the resolved menu fill — the menus never tint"
grep -F 'LocalOttoKit.current.tileFill' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerFolders.kt" > /dev/null \
  || fail "DrawerFolders.kt folder tile is not the resolved tile fill — the folder tiles never tint"
grep -F 'LocalOttoKit.current.tileFill' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt folder tile is not the resolved tile fill — the home folder preview never tints"
grep -F 'val fill = LocalOttoKit.current.fill' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt card fill is not the resolved kit — the Settings cards never tint"
echo "ok: kit reaches the surfaces — dock, rail, clock, drawer, sheets, bubbles, badges, menus, tiles, Settings cards"
# (i) Accent spots (D98, Material You only): the current letter
# and the dock pressed tint. The selected Settings row has NO
# fill any more (P5.26, item 5 — Robert's P5.25 re-test: the
# option rows must not carry a background, matching Slate).
grep -F 'kit.accentPrimary ?: titleColor' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt current letter is not the accent primary — the letter-slider spot is missing"
if grep -F 'LocalOttoKit.current.accentPrimaryContainer' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null; then
  fail "SettingsScreen.kt still references accentPrimaryContainer — the option-row fill is back (P5.26 removed it)"
fi
grep -F 'pressTint = kit.accentPrimaryContainer' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt pressed buttons have no primaryContainer tint — the dock press spot is missing"
grep -F 'pressTint.copy(alpha = 0.30f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt press tint is not low-alpha — the dock press spot is not a tint"
echo "ok: accent spots — current letter, dock pressed tint (Material You only); option rows have no fill"
# (j) Neutral kit unchanged + guards (D98): today's constants
# still declared, the neutral kit built from them, the BOM
# unbumped, the page-indicator line neutral, borders neutral,
# the battery fill never tinted.
grep -F 'val LightFillTint = Color(0xFFEEEEEE)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Frost.kt" > /dev/null \
  || fail "Frost.kt does not declare LightFillTint = Color(0xFFEEEEEE) — the neutral kit changed"
grep -F 'val DarkFill = Color(0xFF161616).copy(alpha = 0.40f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Frost.kt" > /dev/null \
  || fail "Frost.kt does not declare DarkFill = 0xFF161616 at 0.40 — the neutral kit changed"
grep -F 'fill = Frost.DarkFill,' "$ROOT/app/src/main/kotlin/com/otto/launcher/ThemeKit.kt" > /dev/null \
  || fail "ThemeKit.kt neutral kit is not built from Frost.DarkFill — Neutral is not byte-identical"
grep -F 'fill = Frost.LightFill,' "$ROOT/app/src/main/kotlin/com/otto/launcher/ThemeKit.kt" > /dev/null \
  || fail "ThemeKit.kt neutral kit is not built from Frost.LightFill — Neutral is not byte-identical"
grep -F 'composeBom = "2024.10.01"' "$ROOT/gradle/libs.versions.toml" > /dev/null \
  || fail "libs.versions.toml BOM is not 2024.10.01 — the BOM was bumped"
grep -F 'material-color-utilities = "0.1.2"' "$ROOT/gradle/libs.versions.toml" > /dev/null \
  || fail "libs.versions.toml does not pin material-color-utilities 0.1.2"
grep -F 'me.tatarka.google.material:material-color-utilities' "$ROOT/gradle/libs.versions.toml" > /dev/null \
  || fail "libs.versions.toml does not use me.tatarka.google.material:material-color-utilities — com.google.android.material:material-color-utilities does not exist"
grep -F '.background(glyphColor.copy(alpha = 0.8f))' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt page-indicator line is not the neutral glyph colour — the D72 line resolves from the accent"
grep -F 'val border = if (isDark) Frost.DarkBorder else Frost.LightBorder' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt border is not the neutral kit constant — a border is tinted"
grep -F 'val border = if (isDark) Frost.DarkBorder else Frost.LightBorder' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt border is not the neutral kit constant — a border is tinted"
if grep -F 'Frost.DarkBorder' "$ROOT/app/src/main/kotlin/com/otto/launcher/ThemeKit.kt" > /dev/null; then
  fail "ThemeKit.kt references the border constants — a border resolves from the kit"
fi
grep -F '0xFF4CAF50' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt battery green is gone — the battery status colour changed"
grep -F 'val fillColor = batteryColor(status.batteryPct, status.powerSave)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt battery fill no longer comes from batteryColor — the status colour is tinted"
if grep -F 'batteryColor' "$ROOT/app/src/main/kotlin/com/otto/launcher/ThemeKit.kt" > /dev/null; then
  fail "ThemeKit.kt knows the battery colour — the battery fill resolves from the theme"
fi
echo "ok: neutral kit unchanged, BOM unbumped, indicator neutral, borders neutral, battery fill never tinted"
# (k) Version: the shipped APK must be the P5.25 build (same BADGING
# captured in gate 10 — re-grepped here so gate 65 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
# (l) Dex: the new P5.25 entry points are in the built APK.
FOUND_P525=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'Wallpaper colours' > /dev/null && \
     strings "$dex" | grep -F 'themeFamily' > /dev/null && \
     strings "$dex" | grep -F 'Colour strength' > /dev/null; then FOUND_P525="$dex"; break; fi
done
[ -n "$FOUND_P525" ] || fail "no classes*.dex references the P5.25 entry points (Wallpaper colours / themeFamily / Colour strength) — the P5.25 build is not in the APK"
echo "ok: the P5.25 entry points are in the dex"

echo "ALL P5.25 APK GATES PASSED"

echo "== 66. P5.26 fix build (rail badge bottom-left, suggestions trace view, D148 real fix, strength steps that work, option rows no fill, D149 dock badges, Satoshi default font) =="
# Discrimination: MUST fail on the P5.25 tree/APK and pass on P5.26.
# Every check below names a P5.26 literal that P5.25 does not have
# (or a P5.25 literal P5.26 removed).
# (a) Rail badge bottom-left (item 1): rounded 6dp, not square;
# the top-end radius still cannot be clamped (edge sums under
# the box).
grep -F 'RoundedCornerShape(topStart = 0.dp, topEnd = topEndRadius, bottomEnd = 0.dp, bottomStart = 6.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Badges.kt" > /dev/null \
  || fail "Badges.kt tile-match branch has no rounded bottom-left — the badge corner is still square"
if grep -F 'bottomStart = 0.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/Badges.kt" > /dev/null; then
  fail "Badges.kt still has a 0dp bottomStart — the bottom-left corner is still square"
fi
echo "ok: rail badge bottom-left rounded 6dp, top-end still unclampable"
# (b) Suggestions trace view (item 2): the trace store + record +
# the diagnostics page + the Settings entry.
grep -F 'object SuggestionsTraceStore' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt has no SuggestionsTraceStore — the trace has nowhere to live for the phone"
grep -F 'SuggestionsTraceStore.record(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt never records the trace — the diagnostics page stays empty"
grep -F 'fun SuggestionsTraceContent(' "$ROOT/app/src/main/kotlin/com/otto/launcher/SuggestionsTraceDiagnostics.kt" > /dev/null \
  || fail "SuggestionsTraceDiagnostics.kt has no SuggestionsTraceContent — the trace page does not exist"
grep -F 'title = "Suggestions trace",' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no Suggestions trace entry — the page is unreachable"
grep -F 'onSuggestionsTraceClick = { suggestionsTracePage = true }' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt never opens the trace page — the entry goes nowhere"
echo "ok: suggestions trace view — store + record + page + Settings entry"
# (c) D148 real fix (item 3): the usage test reads the raw
# UsageStats, not the capped ranker output.
grep -F 'val usedPkgs = stats' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt has no usedPkgs from stats — the usage test still reads the capped ranker output"
grep -F 'pkg !in usedPkgs' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt newWithoutUsage still tests rankedPkgs — opened apps ranked 9th+ are still boosted"
if grep -F 'val rankedPkgs' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null; then
  fail "Suggestions.kt still declares rankedPkgs — the capped-output test is still in the code"
fi
echo "ok: D148 real fix — usage from raw UsageStats, rankedPkgs gone"
# (d) Strength steps that work (item 4): tone moves with the
# strength. P5.28: the light tones move down again (Subtle 80,
# Standard 76, Bold 68) and Subtle chroma rises to 50 — the
# P5.27 Subtle (88/40) still read as near-white on Robert's
# red-flower wallpaper; the P5.26 tones (92/88/82) were still
# too pale to register; Standard is no longer the P5.25 default.
grep -F 'ColourStrength.SUBTLE -> 50.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ThemeKit.kt" > /dev/null \
  || fail "ThemeKit.kt Subtle chroma is not 50 — the light-mode steps still cannot move"
grep -F 'ColourStrength.BOLD -> if (dark) 80.0 else 90.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ThemeKit.kt" > /dev/null \
  || fail "ThemeKit.kt Bold chroma is not 80 dark — the dark-mode steps are still too subtle"
grep -F 'ColourStrength.SUBTLE -> if (dark) 24.0 else 80.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ThemeKit.kt" > /dev/null \
  || fail "ThemeKit.kt Subtle fill tone is not 24/80 — the tone does not move with the strength"
grep -F 'ColourStrength.STANDARD -> if (dark) 20.0 else 76.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ThemeKit.kt" > /dev/null \
  || fail "ThemeKit.kt Standard fill tone is not 20/76 — the light Standard does not register"
grep -F 'ColourStrength.BOLD -> if (dark) 16.0 else 68.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ThemeKit.kt" > /dev/null \
  || fail "ThemeKit.kt Bold fill tone is not 16/68 — the tone does not move with the strength"
grep -F 'ColourStrength.STANDARD -> if (dark) 60.0 else 75.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ThemeKit.kt" > /dev/null \
  || fail "ThemeKit.kt Standard chroma changed — the P5.25 default moved"
echo "ok: strength steps — tone moves with strength, light 80/76/68"
# (e) Option rows: no fill (item 5).
if grep -F 'LocalOttoKit.current.accentPrimaryContainer' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null; then
  fail "SettingsScreen.kt still references accentPrimaryContainer — the option-row fill is back"
fi
grep -F 'kit.accentPrimary ?: titleColor' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt current letter lost the accent primary — the letter spot went with the fill"
grep -F 'pressTint = kit.accentPrimaryContainer' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt pressed buttons lost the primaryContainer tint — the dock press spot went with the fill"
echo "ok: option rows have no fill; letter + dock press spots stay"
# (f) D149 dock badges (item 6): outer side + 2dp gap.
# P5.28: the 2dp tuck still sat the number tight against the
# glyph (Robert's P5.27 re-test finding); a 2dp gap puts clear
# frost between the number and the icon. P5.27: 8dp put the
# whole number on the icon (invisible).
[ "$(grep -F -c 'align(Alignment.BottomCenter)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt")" = "2" ] \
  || fail "Dock.kt does not anchor 2 badges below the icon (want 2: Talk, Empty — D154)"
grep -F 'offset(x = s.mock(80) / 2 + s.mock(32) / 2 + 2.dp, y = -2.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt centre badge has no 2dp gap — the centre badge still sits tight against its icon"
grep -F 'badgeLeft: Boolean = false' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt Softkey has no badgeLeft — the softkeys cannot badge on the outer side"
grep -F 'badgeLeft = true' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt soft1/soft2 never pass badgeLeft — the left softkeys still badge right"
if grep -F '/ 2 - 2.dp, y = -2.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null; then
  fail "Dock.kt still has a - 2.dp badge offset — a dock badge still tucks into its icon"
fi
echo "ok: D149 — centre + softkeys outer side with 2dp gap, Talk + Empty below the icon (D154)"
# (g) Satoshi (item 7): the build-time download + hash check,
# the font mapping, the Settings rows, the README credit (the app
# credit is gone, D151 — P5.27).
grep -F 'https://api.fontshare.com/v2/fonts/download/satoshi' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no Fontshare download — the font is not fetched at build time"
grep -F '711c6243cdc5431f9cc966e4de18bfb940365bad81acffd1e7948dbe3f254386' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no Satoshi Regular SHA-256 — the download is not verified"
grep -F '93330866d109f6b2e298748958ec6fa4010cacef586783f281a0b268cab7fc6e' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no Satoshi Medium SHA-256 — the download is not verified"
grep -F 'app/src/main/res/font/satoshi_regular.otf' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml never places Satoshi Regular as a font resource — the build has no default font"
grep -F 'Font(R.font.satoshi_regular, FontWeight.Normal)' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClockBox.kt" > /dev/null \
  || fail "ClockBox.kt has no Satoshi Regular font resource — Default is not Satoshi"
grep -F 'Font(R.font.satoshi_medium, FontWeight.Medium)' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClockBox.kt" > /dev/null \
  || fail "ClockBox.kt has no Satoshi Medium font resource — the clock/headings are not Medium"
grep -F 'FontChoice.DEFAULT -> SatoshiFontFamily' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClockBox.kt" > /dev/null \
  || fail "ClockBox.kt Default does not map to Satoshi — the default font did not change"
grep -F 'FontChoice.SYSTEM -> FontFamily.Default' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClockBox.kt" > /dev/null \
  || fail "ClockBox.kt has no System mapping — there is no way back to the device font"
grep -F 'DEFAULT("default"), SYSTEM("system"), SERIF("serif"), MONO("mono"), CUSTOM("custom");' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null \
  || fail "SettingsStore.kt FontChoice has no SYSTEM entry — System cannot be picked or stored"
grep -F '"fontChoice" => &["default", "system", "serif", "mono", "custom"],' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs fontChoice has no system — the Rust schema rejects the System choice"
grep -F 'ChoiceOption(FontChoice.SYSTEM, "System")' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no System font option — System cannot be picked"
grep -F "Otto's default font is used unless you choose another." "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no default-font caption — the default is unnamed"
grep -F 'title = "Reset to default",' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no Reset to default — there is no way back to Satoshi"
grep -F 'Typography: Satoshi by Indian Type Foundry, used under the ITF Free Font License — fontshare.com' "$ROOT/README.md" > /dev/null \
  || fail "README.md has no Satoshi credit line — the README credit is missing"
echo "ok: Satoshi — build-time download + hashes, mapping, Settings rows, README credit only"
# (h) Version: the shipped APK must be the P5.26 build (same BADGING
# captured in gate 10 — re-grepped here so gate 66 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
# (i) Dex + APK: the new P5.26 entry points are in the built APK,
# and the two Satoshi files are embedded in it — resolved through
# the resource table, not the zip listing: release builds obfuscate
# res/ file names (see gate 18 — the stored path is a short name
# like res/XX.otf, while the logical font/satoshi_* name in the
# table is untouched), so a zip grep for 'res/font/satoshi_*.otf'
# finds nothing on a release APK. The table gives the stored path;
# the zip listing confirms that exact path is present.
FOUND_P526=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'SuggestionsTraceStore' > /dev/null && \
     strings "$dex" | grep -F 'SuggestionsTraceContent' > /dev/null && \
     strings "$dex" | grep -F 'SatoshiFontFamily' > /dev/null; then FOUND_P526="$dex"; break; fi
done
[ -n "$FOUND_P526" ] || fail "no classes*.dex references the P5.26 entry points (SuggestionsTraceStore / SuggestionsTraceContent / SatoshiFontFamily) — the P5.26 build is not in the APK"
"$AAPT2" dump resources "$APK" >"$WORK/resources.txt" 2>/dev/null \
  || fail "aapt2 could not dump resources from the APK"
for font in satoshi_regular satoshi_medium; do
  FONT_PATH="$(grep -A1 "font/$font" "$WORK/resources.txt" | grep '(file)' | sed 's/.*(file) //')"
  [ -n "$FONT_PATH" ] || fail "resource table has no font/$font — Satoshi is not embedded"
  unzip -l "$APK" | grep -F "$FONT_PATH" > /dev/null \
    || fail "the APK has no $FONT_PATH — Satoshi $font is not embedded"
done
echo "ok: the P5.26 entry points are in the dex and both Satoshi files are in the APK"

echo "== 67. P5.27 fix build (D148 three-part fix, light strength steps that register, D149 dock badges visible, D150 group follows rail, D151 app credit gone, D118 preview rounding) =="
# Discrimination: MUST fail on the P5.26 tree/APK and pass on P5.27.
# Every check below names a P5.27 literal that P5.26 does not have
# (or a P5.26 literal P5.27 removed).
# (a) D148, three parts (item 1): recompute on return + drawer open,
# real-time launch count for "opened", boost gated to Recently Used.
grep -F 'suggestionsVersion++' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never bumps suggestionsVersion on resume — the row still never recomputes on return"
grep -F 'suggestionsVersion, drawerOpen' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt suggestions effect has no suggestionsVersion/drawerOpen keys — the row still never re-ranks on return or drawer open"
grep -F '(launchCounts[pkg] ?: 0) == 0' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt opened test ignores the real-time launch count — a just-opened app still reads as unopened for minutes"
grep -F 'mode != SuggestionsMode.RECENTLY_USED' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt boost is not gated to Recently Used — Most Used still boosts new apps"
echo "ok: D148 — recompute on return + drawer open, real-time opened test, Recently Used only"
# (b) Light strength steps that register (item 2): the light tones
# are 80/76/68 now (P5.28 — the P5.27 Subtle still read as
# near-white); the P5.26 pale tones are gone.
grep -F 'ColourStrength.STANDARD -> if (dark) 20.0 else 76.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ThemeKit.kt" > /dev/null \
  || fail "ThemeKit.kt light Standard tone is not 77 — the default still does not register"
if grep -F 'else 92.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ThemeKit.kt" > /dev/null; then
  fail "ThemeKit.kt still has the P5.26 Subtle light tone 92 — the pale steps are still in the code"
fi
if grep -F 'else 82.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ThemeKit.kt" > /dev/null; then
  fail "ThemeKit.kt still has the P5.26 Bold light tone 82 — the pale steps are still in the code"
fi
echo "ok: light strength — Standard 76, pale 92/82 tones gone"
# (c) D149 dock badges visible (item 3): 2dp gap on the softkeys
# (P5.28 — the 2dp tuck still sat the number tight against the
# glyph), and no 8dp badge offset anywhere.
grep -F 'offset(x = -(scale.mock(44) / 2 + scale.mock(12) / 2 + 2.dp), y = -2.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt left softkey badge has no 2dp gap — the badge still sits tight against its icon"
grep -F 'offset(x = scale.mock(44) / 2 + scale.mock(12) / 2 + 2.dp, y = -2.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt right softkey badge has no 2dp gap — the badge still sits tight against its icon"
if grep -F -e '- 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null; then
  fail "Dock.kt still has an 8dp badge offset — a dock badge still sits on its icon"
fi
echo "ok: D149 — 2dp gap on the softkeys, no 8dp badge offset left"
# (d) D150 group follows the rail (item 4): the rail reports its
# autohide visibility, HomeScreen threads it through, the group
# slides with the rail and centres when the rail is disabled.
grep -F 'onVisibilityChange: ((Boolean) -> Unit)? = null,' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt has no onVisibilityChange — the rail never reports its autohide state"
grep -F 'LaunchedEffect(visible) { onVisibilityChange?.invoke(visible) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt never fires onVisibilityChange — the group never learns the rail hid"
grep -F 'onVisibilityChange = { railAutohideVisible = it },' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never wires onVisibilityChange — the group never follows the rail"
grep -F 'railVisible = railAutohideVisible,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never passes the rail visibility to StatusBubbles — the group never follows the rail"
grep -F 'val groupSlideX by animateDpAsState(' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no group slide — the group never moves with the rail"
grep -F '.padding(start = railOffStart, top = 26.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no railOffStart placement — the group does not move up next to the battery when the rail is disabled (D156)"
echo "ok: D150 — rail reports visibility, group slides with it, moves up next to the battery when disabled (D156)"
# (e) D151 app credit gone (item 5): no Satoshi credit in the app
# source, and the README credit stays.
if grep -F 'Typography: Satoshi by Indian Type Foundry' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null; then
  fail "SettingsScreen.kt still has the Satoshi credit line — D151 did not remove it from the app"
fi
grep -F 'Typography: Satoshi by Indian Type Foundry, used under the ITF Free Font License — fontshare.com' "$ROOT/README.md" > /dev/null \
  || fail "README.md lost the Satoshi credit line — D151 keeps the README credit"
echo "ok: D151 — app credit gone, README credit stays"
# (f) D118 preview rounding (item 6): toggle read directly, 6dp
# miniature radius, hardened detection, rounding baked into the
# snapshot.
grep -F 'val rounded = item.roundedCorners || (widgetRounded[item.id] == true)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt thumbnail never reads the D121 toggle directly — a stale map can still un-round a widget"
grep -F 'val widgetCorner = if (rounded) 6.dp else 0.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt miniature radius is not 6dp — the rounding still reads as sharp"
grep -F 'roundedIds: Set<String> = emptySet(),' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt snapshotWidgetViews takes no roundedIds — the rounding is not baked into the snapshot"
grep -F 'canvas.clipPath(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never clipPaths the snapshot — the captured bitmap is still sharp"
grep -F 'for (dy in -1..1) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt detection still samples single pixels — one anti-aliased pixel still flips it"
WIDGET_ROUNDED_RUNS="$(grep -c 'widgetRounded = canvasItems.filter' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" || true)"
[ "$WIDGET_ROUNDED_RUNS" = 2 ] \
  || fail "HomeScreen.kt computes widgetRounded $WIDGET_ROUNDED_RUNS times, not 2 — the detection is not re-run after the retry loop"
echo "ok: D118 — toggle read directly, 6dp radius, hardened detection, rounding baked in"
# (g) Version: the shipped APK must be the P5.27 build (same BADGING
# captured in gate 10 — re-grepped here so gate 67 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
# (h) Dex: the removed app credit string is gone from the built APK
# (it lived only in SettingsScreen.kt), and the Satoshi files are
# still embedded — resolved through the resource table, not the zip
# listing (release builds obfuscate res/ file names; see gate 18).
if strings "$WORK"/classes*.dex 2>/dev/null | grep -F 'Typography: Satoshi by Indian Type Foundry' > /dev/null; then
  fail "the dex still contains the Satoshi credit string — D151 did not remove it from the app"
fi
"$AAPT2" dump resources "$APK" >"$WORK/resources.txt" 2>/dev/null \
  || fail "aapt2 could not dump resources from the APK"
for font in satoshi_regular satoshi_medium; do
  FONT_PATH="$(grep -A1 "font/$font" "$WORK/resources.txt" | grep '(file)' | sed 's/.*(file) //')"
  [ -n "$FONT_PATH" ] || fail "resource table has no font/$font — Satoshi is not embedded"
  unzip -l "$APK" | grep -F "$FONT_PATH" > /dev/null \
    || fail "the APK has no $FONT_PATH — Satoshi $font is not embedded"
done
echo "ok: the app credit string is gone from the dex and both Satoshi files are in the APK"

echo "== 68. P5.28 fix build (light Subtle registers, D150 rail-off grouping shows, D149 badge gap, D152 icon shapes, D153 Wallpaper colours rename, D118 investigation) =="
# Discrimination: MUST fail on the P5.27 tree/APK and pass on P5.28.
# Every check below names a P5.28 literal that P5.27 does not have
# (or a P5.27 literal P5.28 removed).
# D118 (item 6) has NO checks here: the investigation found no break
# in the state-read path (toggle writes by ID into live canvasItems
# and persists via saveCanvas; the menu re-reads the stored item;
# the live page clips in factory + update block + layout listener;
# the thumbnail reads item.roundedCorners directly) — yet the live
# radar and the miniature are both square with the toggle ON, so
# the break is downstream of the flag in runtime behaviour no
# static analysis can reach. Per Robert's word ("if it don't work
# I give up") D118 preview rounding is ABANDONED — no third
# attempt, no renderer change to force it. The P5.27 D118 checks
# in gate 67(f) still apply (the renderer code is unchanged).
# (a) Light Subtle registers (item 1): Subtle tone 80 / chroma 50,
# Standard 76, Bold 68. The P5.27 pale Subtle (88/40) is gone.
grep -F 'ColourStrength.SUBTLE -> 50.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ThemeKit.kt" > /dev/null \
  || fail "ThemeKit.kt Subtle chroma is not 50 — Light Subtle still cannot register colour"
grep -F 'ColourStrength.SUBTLE -> if (dark) 24.0 else 80.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ThemeKit.kt" > /dev/null \
  || fail "ThemeKit.kt Subtle light tone is not 80 — Light Subtle is still near-white"
grep -F 'ColourStrength.STANDARD -> if (dark) 20.0 else 76.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ThemeKit.kt" > /dev/null \
  || fail "ThemeKit.kt Standard light tone is not 77 — the steps moved together"
grep -F 'ColourStrength.BOLD -> if (dark) 16.0 else 68.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ThemeKit.kt" > /dev/null \
  || fail "ThemeKit.kt Bold light tone is not 68 — the steps moved together"
if grep -F 'else 88.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ThemeKit.kt" > /dev/null; then
  fail "ThemeKit.kt still has the P5.27 Subtle light tone 88 — the pale Subtle is still in the code"
fi
if grep -F 'else 70.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ThemeKit.kt" > /dev/null; then
  fail "ThemeKit.kt still has the P5.27 Bold light tone 70 — the pale steps are still in the code"
fi
echo "ok: light Subtle registers — tones 80/76/68, Subtle chroma 50, pale 88/70 tones gone"
# (b) D150 rail-off grouping shows (item 2): the slide stays home
# when the rail is disabled, so the centred fallback shows.
grep -F 'targetValue = if (!railEnabled || railVisible) 0.dp else 90.dp,' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt slide still keys on railVisible alone — the group still slides off-screen when the rail is disabled"
if grep -F 'targetValue = if (railVisible) 0.dp else 90.dp,' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has the railVisible-only slide target — the rail-off grouping is still hidden"
fi
echo "ok: D150 — group slide stays home when the rail is disabled"
# (c) D149 badge gap (item 3): all five badge offsets are + 2.dp
# (a 2dp gap), and no - 2.dp tuck remains.
[ "$(grep -F -c 'align(Alignment.BottomCenter)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt")" = "2" ] \
  || fail "Dock.kt does not anchor 2 badges below the icon (want 2: Talk, Empty — D154)"
grep -F 'offset(x = s.mock(80) / 2 + s.mock(32) / 2 + 2.dp, y = -2.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt centre badge has no 2dp gap — the number still sits tight against its icon"
grep -F 'offset(x = -(scale.mock(44) / 2 + scale.mock(12) / 2 + 2.dp), y = -2.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt left softkey badge has no 2dp gap — the number still sits tight against its icon"
grep -F 'offset(x = scale.mock(44) / 2 + scale.mock(12) / 2 + 2.dp, y = -2.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt right softkey badge has no 2dp gap — the number still sits tight against its icon"
if grep -F '/ 2 - 2.dp, y = -2.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null; then
  fail "Dock.kt still has a - 2.dp badge offset — a dock badge still tucks into its icon"
fi
echo "ok: D149 — 2dp gap on centre + softkeys, Talk + Empty below the icon (D154), no tuck left"
# (d) D152 icon shapes (item 4): the enum + store + Rust schema +
# the resolver mask + the Settings row + the HomeScreen wiring.
grep -F 'enum class IconShape(val key: String) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null \
  || fail "SettingsStore.kt has no IconShape enum — the shape has nowhere to be stored"
grep -F 'CIRCLE("circle"), SQUIRCLE("squircle"), IOS("ios"), ONE_UI("oneui"), OTTO("otto");' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null \
  || fail "SettingsStore.kt IconShape has no five shapes — Circle / Squircle / iOS / OneUI / Otto Default are not all offered"
grep -F 'val iconShape: IconShape = IconShape.OTTO,' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null \
  || fail "SettingsStore.kt SettingsState has no iconShape — the shape defaults nowhere"
grep -F 'fun setIconShape(shape: IconShape): SettingsState =' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null \
  || fail "SettingsStore.kt has no setIconShape — the shape cannot be written"
grep -F '"iconShape" => &["otto", "circle", "squircle", "ios", "oneui"],' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs has no iconShape schema entry — the Rust store rejects the shape on write"
grep -F 'var iconShape: IconShape = IconShape.OTTO' "$ROOT/app/src/main/kotlin/com/otto/launcher/IconPack.kt" > /dev/null \
  || fail "IconPack.kt resolver has no iconShape — nothing carries the shape to the mask"
grep -F 'return if (iconShape == IconShape.OTTO) base' "$ROOT/app/src/main/kotlin/com/otto/launcher/IconPack.kt" > /dev/null \
  || fail "IconPack.kt never masks the final bitmap — the shape changes nothing"
grep -F 'val base: ImageBitmap? = run {' "$ROOT/app/src/main/kotlin/com/otto/launcher/IconPack.kt" > /dev/null \
  || fail "IconPack.kt has no final-bitmap run block — pack icons never reach the mask"
grep -F 'private fun applyIconShape(bitmap: ImageBitmap, shape: IconShape): ImageBitmap {' "$ROOT/app/src/main/kotlin/com/otto/launcher/IconPack.kt" > /dev/null \
  || fail "IconPack.kt has no applyIconShape — there is no masking code"
grep -F 'private fun superellipsePath(w: Float, h: Float, n: Double): Path {' "$ROOT/app/src/main/kotlin/com/otto/launcher/IconPack.kt" > /dev/null \
  || fail "IconPack.kt has no superellipsePath — the three squircles have no shape"
if grep -F 'title = "Icon shape",' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null; then
  fail "SettingsScreen.kt still has the Icon shape row — D152 abandoned, the dead setting must go"
fi
grep -F 'onIconShapeChanged = { packVersion++ },' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never re-resolves on a shape pick — the icons stay the old shape"
grep -F 'iconResolver.iconShape = settings.iconShape' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never gives the resolver the setting — the shape never reaches the mask"
echo "ok: D152 — five shapes, enum + store + schema + mask + re-resolution, Settings row REMOVED (abandoned)"
# (e) D153 rename (item 5): "Wallpaper colours" / "Tinted by your
# wallpaper"; the old "Material You" label is gone.
grep -F 'ChoiceOption(ThemeFamily.MATERIAL_YOU, "Wallpaper colours", "Tinted by your wallpaper")' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt still labels the theme Material You — D153 not applied"
if grep -F 'ChoiceOption(ThemeFamily.MATERIAL_YOU, "Material You"' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null; then
  fail "SettingsScreen.kt still has the old Material You label — the rename is not complete"
fi
echo "ok: D153 — Wallpaper colours / Tinted by your wallpaper, old label gone"
# (f) Version: the shipped APK must be the P5.28 build (same BADGING
# captured in gate 10 — re-grepped here so gate 68 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
# (g) Dex: the new user-visible strings are in the built APK, the
# old Material You label is gone from it, and the shape code is in.
FOUND_P528=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'Wallpaper colours' > /dev/null && \
     strings "$dex" | grep -F 'squircle' > /dev/null; then FOUND_P528="$dex"; break; fi
done
[ -n "$FOUND_P528" ] || fail "no classes*.dex references the P5.28 strings (Wallpaper colours / squircle) — the P5.28 build is not in the APK"
if strings "$WORK"/classes*.dex 2>/dev/null | grep -F 'Material You' > /dev/null; then
  fail "the dex still contains the Material You label — D153 did not remove it from the app"
fi
echo "ok: P5.28 strings in the dex, Material You label gone from the dex"

echo "ALL P5.28 APK GATES PASSED"

echo "== 69. P5.29 fix build (D156 rail-off grouping up next to the battery - replaces D150 centred, D154 half-disc badge below the icon, D152 icon shapes actually working) =="
# Discrimination: the D156 checks MUST fail on the P5.29 tree/APK
# and pass on P5.30 (the centred placement is removed, the top
# placement is new); the D154/D152 checks still discriminate P5.28
# vs P5.29 and pass on P5.30. Every check below names a literal
# the previous build does not have (or a literal it removed).
# (a) D156 rail-off grouping moves UP next to the battery (item 1,
# P5.30): Robert rejected the P5.29 centred placement (P5.29 re-test
# item 1) — when the rail is off the group sits immediately to the
# battery's right (start 18dp + battery width + 8dp gap, top 26dp,
# the same row as the battery, above the clock), and its bubble
# matches the clock/battery bubble (12dp) instead of the rail
# strip's radius. The P5.29 centredOffset is REMOVED, not kept.
# The anchored (rail-enabled) path is untouched — groupOffset still
# governs it, and the group still slides with the rail's autohide.
grep -F 'val railOffStart = 18.dp + batteryWidthDp + 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no railOffStart — the rail-off group is not next to the battery"
grep -F '.onSizeChanged { batteryWidthPx = it.width }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt never measures the battery width — the rail-off start is a guess, not the battery's right edge"
grep -F '.padding(start = railOffStart, top = 26.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt signal Box never uses railOffStart — the group is not up next to the battery"
grep -F 'val outerShape = if (!railEnabled || placedAtTop) batteryShape else RoundedCornerShape(stripRadius)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt outer shape does not match the battery bubble when the rail is off"
if grep -F 'val centredOffset' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has centredOffset — the P5.29 centred placement was not removed"
fi
if grep -F 'LocalConfiguration.current.screenHeightDp' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still reads the display height — the centred placement is still in"
fi
echo "ok: D156 — rail-off grouping up next to the battery (railOffStart), bubble matches clock/battery (12dp)"
# (b) D154 half-disc badge below the icon (item 2): the Talk and
# Empty half-discs are 32dp wide, so there is no horizontal room
# to the side — the P5.28 2dp gap still overlapped the icon
# (Robert's P5.28 re-test). They are 64dp tall, so the number
# goes below the icon (BottomCenter, lifted 2dp). The centre
# badge and both softkeys keep the outer-side placement (they
# already passed).
[ "$(grep -F -c 'align(Alignment.BottomCenter)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt")" = "2" ] \
  || fail "Dock.kt does not anchor 2 badges to BottomCenter (want 2: Talk, Empty — below the icon)"
[ "$(grep -F -c 'P5.29 (D154): the number goes BELOW the icon' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt")" = "2" ] \
  || fail "Dock.kt does not carry the D154 note twice (want 2: Talk, Empty)"
grep -F 'offset(x = s.mock(80) / 2 + s.mock(32) / 2 + 2.dp, y = -2.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt centre badge lost its 2dp outer-side gap — D154 moved a badge that already passed"
grep -F 'offset(x = -(scale.mock(44) / 2 + scale.mock(12) / 2 + 2.dp), y = -2.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt left softkey badge lost its 2dp outer-side gap — D154 moved a badge that already passed"
grep -F 'offset(x = scale.mock(44) / 2 + scale.mock(12) / 2 + 2.dp, y = -2.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt right softkey badge lost its 2dp outer-side gap — D154 moved a badge that already passed"
if grep -F 'offset(x = -(s.mock(32) / 2 + s.mock(20) / 2 + 2.dp), y = -2.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null; then
  fail "Dock.kt Talk badge still has the side offset — D154 did not move it below the icon"
fi
if grep -F 'offset(x = s.mock(32) / 2 + s.mock(20) / 2 + 2.dp, y = -2.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null; then
  fail "Dock.kt Empty badge still has the side offset — D154 did not move it below the icon"
fi
echo "ok: D154 — Talk + Empty badges below the icon (BottomCenter), centre + softkeys keep the outer side"
# (c) D152 icon shapes actually working (item 3): P5.28 only
# shaped the system-icon fallback, so with a pack set (Robert's
# device) no icon ever reached the mask and the setting changed
# nothing on any surface. P5.29 masks the FINAL resolved bitmap
# — pack icon, pack composite, or system icon — while explicit
# per-slot / per-app overrides still return unshaped (the user's
# explicit pick wins as-is).
grep -F 'val base: ImageBitmap? = run {' "$ROOT/app/src/main/kotlin/com/otto/launcher/IconPack.kt" > /dev/null \
  || fail "IconPack.kt has no final-bitmap run block — the shape still only reaches the system-icon fallback"
grep -F 'return if (iconShape == IconShape.OTTO) base' "$ROOT/app/src/main/kotlin/com/otto/launcher/IconPack.kt" > /dev/null \
  || fail "IconPack.kt never masks the final bitmap — the shape still changes nothing with a pack set"
grep -F 'return@run pack.composite(it.asAndroidBitmap(), size)' "$ROOT/app/src/main/kotlin/com/otto/launcher/IconPack.kt" > /dev/null \
  || fail "IconPack.kt pack composite never flows into the mask — an uncovered app still comes out unshaped"
grep -F 'runCatching { d.toImageBitmap(size) }.getOrNull()?.let { return@run it }' "$ROOT/app/src/main/kotlin/com/otto/launcher/IconPack.kt" > /dev/null \
  || fail "IconPack.kt pack icon never flows into the mask — a pack-covered app still comes out unshaped"
[ "$(grep -F -c 'applyOverride(value, size)?.let { return it }' "$ROOT/app/src/main/kotlin/com/otto/launcher/IconPack.kt")" = "2" ] \
  || fail "IconPack.kt does not return both overrides unshaped (want 2: per-slot, per-app) — the explicit pick no longer wins as-is"
if grep -F 'return if (iconShape == IconShape.OTTO) systemIcon' "$ROOT/app/src/main/kotlin/com/otto/launcher/IconPack.kt" > /dev/null; then
  fail "IconPack.kt still has the P5.28 step-4-only mask — pack icons still never reach it"
fi
echo "ok: D152 — the shape masks the final resolved bitmap (pack icons included), overrides stay unshaped"
# (d) Version: the shipped APK must be the P5.29 build (same BADGING
# captured in gate 10 — re-grepped here so gate 69 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
# (e) Dex: the P5.30 StatusBubbles code is in the built APK — the
# new railOffStart local (D156). There is no new user-visible string
# in P5.30 (D156/D155 change placement and drawing, not text), so
# no string check is possible; the local name was the proof the new
# code compiled in — on DEBUG builds only. P103 (release switch):
# railOffStart is a LOCAL val, so its name lives only in dex debug
# info, which release builds strip (the computation still runs;
# only the name is gone — push 3 CI failed exactly here). The dex
# half is dropped; the D156 code is pinned by the source checks in
# (a) above (the railOffStart declaration, the battery-width
# measurement, and the placement), which discriminate P5.29
# (centred placement, no railOffStart) from P5.30. Source-only by
# design, like gate 73(e).
echo "ok: P5.30 StatusBubbles code pinned by source (railOffStart declaration + placement in (a))"

echo "ALL P5.29 APK GATES PASSED"

echo "== 71. P6 v1 release (D155 revert — dock back to P5.29 glyphs on frost, feed trace out, startup gate, dex guard) =="
# Discrimination: MUST fail on the P5.30 tree/APK and pass on P6.
# (a) D155 revert — the dock is P5.29 again: glyphs drawn on the
# frost (Image/Icon imports back, 4 Image( sites), no cutout code
# anywhere, GridIcon/EmptyRing without a cutout param) and the badge
# is a plain number again (Text, no CircleShape clip, no 18dp disc
# floor, no D155 note).
grep -F 'import androidx.compose.foundation.Image' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt has no Image import — the dock bitmap icons are not drawn on the frost (D155 revert missing)"
grep -F 'import androidx.compose.material3.Icon' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt has no Icon import — the dock vector icons are not drawn on the frost (D155 revert missing)"
[ "$(grep -F -c 'Image(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt")" = "4" ] \
  || fail "Dock.kt does not draw bitmap icons at 4 sites (want 4: Talk, Centre, Empty, Softkey)"
if grep -F 'CutoutBitmapIcon' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null; then
  fail "Dock.kt still has CutoutBitmapIcon — the D155 cutout is not reverted"
fi
if grep -F 'CutoutVectorIcon' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null; then
  fail "Dock.kt still has CutoutVectorIcon — the D155 cutout is not reverted"
fi
if grep -F 'BlendMode.Clear' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null; then
  fail "Dock.kt still uses BlendMode.Clear — the D155 cutout is not reverted"
fi
if grep -F 'CompositingStrategy.Offscreen' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null; then
  fail "Dock.kt still forces an offscreen layer — the D155 cutout is not reverted"
fi
if grep -F 'cutout: Boolean' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null; then
  fail "Dock.kt GridIcon/EmptyRing still take a cutout param — the D155 cutout is not reverted"
fi
if grep -F 'cutout = true' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null; then
  fail "Dock.kt still cuts out the grid/ring — the D155 cutout is not reverted"
fi
grep -F 'text = if (count > 99) "99+" else count.toString(),' "$ROOT/app/src/main/kotlin/com/otto/launcher/Badges.kt" > /dev/null \
  || fail "Badges.kt BadgeNumber is not a plain number — the D155 flush disc is not reverted"
if grep -F '.clip(CircleShape)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Badges.kt" > /dev/null; then
  fail "Badges.kt BadgeNumber still clips a CircleShape disc — the D155 flush disc is not reverted"
fi
if grep -F '.sizeIn(minWidth = 18.dp, minHeight = 18.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Badges.kt" > /dev/null; then
  fail "Badges.kt BadgeNumber still has the 18dp disc floor — the D155 flush disc is not reverted"
fi
if grep -F 'P5.30 (D155)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Badges.kt" > /dev/null; then
  fail "Badges.kt still carries the D155 note — the flush disc is not reverted"
fi
echo "ok: D155 reverted — dock glyphs on frost (4 Image sites, no cutout), badge a plain number"
# (b) Feed trace OUT — the P5.8 temporary diagnostics are gone: no
# toggle in Settings, no trace flag/logging/readout in the feed
# client or HomeScreen, no setting in the store, no key in the Rust
# schema. (lastEchoMs stays: it is live P5.9 F8 mirror logic, not trace.)
if grep -F 'Feed diagnostics' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null; then
  fail "SettingsScreen still has the Feed diagnostics toggle — the temporary trace is not removed"
fi
if grep -F 'Diagnostics (temporary)' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null; then
  fail "SettingsScreen still has the Diagnostics section — the temporary trace is not removed"
fi
if grep -F 'feedTrace' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null; then
  fail "FeedClient still references feedTrace — the temporary trace is not removed"
fi
if grep -F 'lastEchoWallMs' "$ROOT/app/src/main/kotlin/com/otto/launcher/FeedClient.kt" > /dev/null; then
  fail "FeedClient still has lastEchoWallMs — the trace readout state is not removed"
fi
if grep -F 'feedTrace' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen still references feedTrace — the temporary trace is not removed"
fi
if grep -F 'traceNowMs' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen still has the trace readout clock — the temporary trace is not removed"
fi
if grep -F 'echoSamplerJob' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen still has the echo sampler — the temporary trace is not removed"
fi
if grep -F 'feedTrace' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null; then
  fail "SettingsStore still has feedTrace — the temporary trace setting is not removed"
fi
if grep -F 'setFeedTrace' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null; then
  fail "SettingsStore still has setFeedTrace — the temporary trace setting is not removed"
fi
if grep -F '"feedTrace"' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null; then
  fail "Rust schema still lists the feedTrace key — the temporary trace setting is not removed"
fi
echo "ok: feed trace out — no toggle, no trace flag/logging/readout, no setting, no schema key"
# (c) Startup gate present — the Robolectric test that loads
# MainActivity, the test dependencies, the JNA host-lib wiring,
# and the CI step that runs it.
grep -F 'createAndroidComposeRule<MainActivity>' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest does not load MainActivity — the startup gate is missing"
grep -F 'onAllNodes(isRoot())' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest does not handle the indicator Popup root — onRoot() fails with two roots (push-4 CI failure)"
grep -F '@Config(sdk = [35])' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest is not pinned to SDK 35 — the startup gate is not the decided one"
grep -F 'org.robolectric:robolectric:4.19-beta-1' "$ROOT/app/build.gradle.kts" > /dev/null \
  || fail "build.gradle.kts has no Robolectric dependency — the startup gate cannot run"
grep -F 'jna.library.path' "$ROOT/app/build.gradle.kts" > /dev/null \
  || fail "build.gradle.kts does not wire jna.library.path — the startup gate cannot load the Rust core"
grep -F 'jna.boot.library.path' "$ROOT/app/build.gradle.kts" > /dev/null \
  || fail "build.gradle.kts does not wire jna.boot.library.path — JNA cannot load its dispatch library in the test JVM (push-2 CI failure)"
grep -F 'extractJnaHostDispatch' "$ROOT/app/build.gradle.kts" > /dev/null \
  || fail "build.gradle.kts has no extractJnaHostDispatch task — the host dispatch library is never extracted"
grep -F 'testDebugUnitTest' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "CI does not run testDebugUnitTest — the startup gate never runs"
echo "ok: startup gate present — Robolectric test loads MainActivity, CI runs testDebugUnitTest"
# (d) Dex guard — no app method over 255 registers (the HowlingDog
# v1.3.0 class: the main screen composable grew past 255 registers
# and ART's verifier rejected the class at launch; CI green did NOT
# catch it because Robolectric runs on the JVM, not ART). Piped
# through dexdump, never written to disk — a full -d dump of
# classes.dex is ~380 MB and $WORK is a tmpfs. Discrimination: the
# guard must report the true max; a synthetic 300-register fragment
# fed through the same awk in the fail side must report 300.
DEXDUMP="$(ls "$ANDROID_HOME"/build-tools/*/dexdump 2>/dev/null | sort -V | tail -1)"
[ -n "$DEXDUMP" ] || fail "dexdump not found under \$ANDROID_HOME/build-tools"
DEX_MAX=0
DEX_WORST=""
for dex in "$WORK"/classes*.dex; do
  DEX_OUT="$("$DEXDUMP" -d "$dex" 2>/dev/null | awk '
    /Class descriptor/ { cls=$0; f = (cls ~ /Lcom\/otto\/launcher\//); meth="" }
    f && /name[ ]+: / { meth=$0 }
    f && /registers[ ]+: [0-9]+/ { n=$3+0; if (n > max) { max=n; worst=cls " :: " meth } }
    END { print max+0; print worst }')"
  DEX_N="$(echo "$DEX_OUT" | head -1)"
  DEX_W="$(echo "$DEX_OUT" | tail -1)"
  if [ "$DEX_N" -gt "$DEX_MAX" ]; then DEX_MAX="$DEX_N"; DEX_WORST="$(basename "$dex"): $DEX_W"; fi
done
[ "$DEX_MAX" -le 255 ] || fail "dex guard: an app method uses $DEX_MAX registers (> 255) — $DEX_WORST"
echo "ok: dex guard — no app method over 255 registers (max $DEX_MAX)"
# (e) Version: the shipped APK must be the P6 v1 build (same BADGING
# captured in gate 10 — re-grepped here so gate 71 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
# (f) Dex: the P6 revert code is in the built APK — no cutout
# function survives in any dex, the trace readout state is gone,
# and the kept D156 code is still there. Discrimination: the P5.30
# dex contains CutoutBitmapIcon and lastEchoWallMs.
if strings "$WORK"/classes*.dex 2>/dev/null | grep -F 'CutoutBitmapIcon' > /dev/null; then
  fail "a classes*.dex still references CutoutBitmapIcon — the D155 cutout is in the APK"
fi
if strings "$WORK"/classes*.dex 2>/dev/null | grep -F 'lastEchoWallMs' > /dev/null; then
  fail "a classes*.dex still references lastEchoWallMs — the trace readout state is in the APK"
fi
# P103 (release switch): the kept-D156 half used to grep the
# railOffStart LOCAL val in the dex — its name lives only in dex
# debug info, which release builds strip, so the presence check
# fails on every release APK while the code is fine (push 3 CI
# failed on the same name in gate 69(e)). Dropped; the D156 code
# is pinned by the source checks (gate 69(a) + the StatusBubbles
# source greps in this gate's (a)–(c)).
echo "ok: P6 code in the dex (no CutoutBitmapIcon, no lastEchoWallMs; kept D156 code pinned by source)"
# (g) Bug report (P6, Robert 2026-12-06 12:13–12:14 EST) — the
# "Report a bug" row in About opens the in-app form, which asks
# for the device name (pre-filled, editable), a description, and
# other details, and sends by email. The destination address is
# the default recipient ONLY — it must appear exactly once in
# SettingsScreen.kt, on the mailto line, never as a visible label.
# Discrimination: the P5.30 tree has no bug report row at all.
grep -F '"Report a bug"' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen has no Report a bug row — the bug report feature is missing"
grep -F 'BugReportContent' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen has no BugReportContent — the in-app report form is missing"
grep -F 'DEVICE_NAME' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "BugReportContent does not pre-fill the device name — the form must ask for it"
grep -F 'ACTION_SENDTO' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "BugReportContent does not send by email intent — the report has no destination"
[ "$(grep -F -c 'ottodev.reports@yahoo.com' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt")" = "1" ] \
  || fail "the bug report destination appears more than once in SettingsScreen.kt — it must appear exactly once, as the mailto recipient (never as a visible label)"
[ "$(grep -F 'ottodev.reports@yahoo.com' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" | grep -c 'mailto:')" = "1" ] \
  || fail "the bug report destination is not on the mailto line — it must be the email recipient only, never a visible label"
if strings "$WORK"/classes*.dex 2>/dev/null | grep -F 'ottodev.reports@yahoo.com' > /dev/null; then
  :
else
  fail "no classes*.dex references ottodev.reports@yahoo.com — the bug report destination is not in the APK"
fi
echo "ok: bug report — Report a bug row + in-app form, destination hidden (mailto only, in the dex)"

echo "== 72. P101 day-one patch (D23 free-drop nearest fit, D123/D126 refused-drop stays open + returns, D157 unified popups, D86/D108 refinements, D133 removal, D158 suggestions hide, D159 notification pill, D160 tappable status bubbles) =="
# Discrimination: MUST fail on the P6 tree/APK and pass on P101.
# (a) Version: the shipped APK must be the current build (same BADGING
# captured in gate 10 — re-grepped here so gate 72 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
# (b) D23 — the free-placed widget's nearest-fit fallback: the helper
# exists in Canvas.kt (with the D23 case named), the free branch uses
# it, and the built APK has it. Discrimination: the P6 tree has no
# nearestFittingCentre anywhere.
grep -F 'fun nearestFittingCentre(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no nearestFittingCentre — the D23 free-drop fallback is not in"
grep -F 'P101 (D23)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never names the D23 case — the fallback has no case comment"
FOUND_D23=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'nearestFittingCentre' > /dev/null; then FOUND_D23="$dex"; break; fi
done
[ -n "$FOUND_D23" ] || fail "no classes*.dex references nearestFittingCentre — the D23 fallback is not in the APK"
echo "ok: D23 — free-placed widgets fall back to the nearest fitting centre"
# (c1) D123 REVISED — a refused drop does NOT close edit mode: the
# refused-drop return in HomeScreen sets no moveItemId = null (the
# manual Done exit still does — that is the only moveItemId = null
# outside the BackHandler). Piped check (the replay lists piped
# greps as UNPARSED; accounted here by hand).
REFUSED_LAMBDA="$(sed -n '/onMoveModeExitRefused = {/,/^            },/p' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")"
if echo "$REFUSED_LAMBDA" | grep -F 'moveItemId = null' > /dev/null; then
  fail "HomeScreen.kt still exits edit mode on a refused drop — D123 REVISED is not in"
fi
echo "ok: D123 REVISED — refused drop does not close edit mode"
# (c2) D126 REVISED — the refused-drop return still scrolls to the
# edit-start page (with the editor open there, per (c1)).
grep -F 'val target = editStartPage + feedOffset' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never targets the edit-start page on a refused drop — D126 REVISED is not in"
grep -F 'pagerState.animateScrollToPage(target)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never scrolls back on a refused drop — D126 REVISED is not in"
echo "ok: D126 REVISED — refused drop returns to the edit-start page, editor open"
# (d) D157 — ONE shared popup everywhere: the drawer, canvas, dock
# and rail menus all call FloatingMenuShell (4 call sites in
# DrawerAppMenu.kt); the canvas, rail and dock menus exist; the rail
# menu opens leftward; the dock popup has the inline quick-pick list
# + "Choose another app…"; both full-bleed sheets are gone (source
# + dex).
[ "$(grep -c 'FloatingMenuShell(' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt")" = "5" ] \
  || fail "DrawerAppMenu.kt does not call FloatingMenuShell from all four surfaces (want 5: 4 calls — drawer, canvas, dock, rail — + the definition)"
grep -F 'fun CanvasItemMenu(' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no CanvasItemMenu — the canvas popup (D157) is not in the shared shell"
grep -F 'fun RailTileMenu(' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no RailTileMenu — the rail popup (D157) is not in the shared shell"
grep -F 'fun DockSlotMenu(' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no DockSlotMenu — the dock popup (D157) is not in the shared shell"
grep -F 'openLeftward = true' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "no menu opens leftward — the rail popup (D157) still opens below/above"
grep -F 'Choose another app…' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no 'Choose another app…' row — the dock popup (D157) has no full picker"
grep -F 'Recently used' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no inline quick-pick section — the dock popup (D157) has no inline list"
if grep -r -F 'CanvasItemMenuSheet' "$ROOT/app/src/main/kotlin/com/otto/launcher/" > /dev/null; then
  fail "Kotlin source still references CanvasItemMenuSheet — the canvas popup is still a full-bleed sheet"
fi
if grep -r -F 'RailTileMenuSheet' "$ROOT/app/src/main/kotlin/com/otto/launcher/" > /dev/null; then
  fail "Kotlin source still references RailTileMenuSheet — the rail popup is still a full-bleed sheet"
fi
if strings "$WORK"/classes*.dex 2>/dev/null | grep -F 'CanvasItemMenuSheet' > /dev/null; then
  fail "a classes*.dex still references CanvasItemMenuSheet — the canvas sheet is in the APK"
fi
if strings "$WORK"/classes*.dex 2>/dev/null | grep -F 'RailTileMenuSheet' > /dev/null; then
  fail "a classes*.dex still references RailTileMenuSheet — the rail sheet is in the APK"
fi
echo "ok: D157 — one shared popup on all four surfaces, leftward rail menu, dock quick-pick, both sheets gone"
# (e) D86 refinement — the drawer reorder drag settles slightly
# slower: an explicit 250 ms placement tween on the reorder
# animateItem, no bare animateItem() left in Drawer.kt, and the
# wiggle's own 150 ms tween untouched.
grep -F 'animateItem(placementSpec = tween(250))' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no 250 ms placementSpec on the reorder animateItem — the D86 refinement is not in"
if grep -F 'animateItem()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null; then
  fail "Drawer.kt still has a bare animateItem() — the reorder drag still uses the framework default spec"
fi
grep -F 'tween(150, easing = LinearEasing)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt wiggle tween moved — the D86 change touched the wiggle"
echo "ok: D86 — reorder drag settles on a 250 ms placement tween, wiggle untouched"
# (f) D108 refinement — the alphabet-slider haptic is slightly
# stronger: 0.37f (was 0.35f), still below the 0.40f latch, still
# haptic-only, still once per switch. The dex half checks the
# function is built (a float literal has no strings form).
grep -F 'PRIMITIVE_TICK, 0.37f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" > /dev/null \
  || fail "playLetterSwitch is not a 0.37f tick — the D108 refinement is not in"
if sed -n '/fun playLetterSwitch/,/^    }/p' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" | grep -F '0.35f' > /dev/null; then
  fail "playLetterSwitch still has the 0.35f tick — the D108 refinement is not in"
fi
if sed -n '/fun playLetterSwitch/,/^    }/p' "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt" | grep 'ClickSound' > /dev/null; then
  fail "playLetterSwitch plays a click sound — the letter-switch tick (D108) is haptic-only"
fi
FOUND_D108=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'playLetterSwitch' > /dev/null; then FOUND_D108="$dex"; break; fi
done
[ -n "$FOUND_D108" ] || fail "no classes*.dex references playLetterSwitch — the D108 tick is not in the APK"
echo "ok: D108 — letter-switch tick is 0.37f, haptic-only, once per switch"
# (g) D133 removal — the diagnostics file is gone, no reference to
# either diagnostics name anywhere in source, no Settings row, and
# neither name in any dex.
if [ -f "$ROOT/app/src/main/kotlin/com/otto/launcher/HapticsSyncDiagnostics.kt" ]; then
  fail "HapticsSyncDiagnostics.kt still exists — the D133 screen is not removed"
fi
if grep -r -F 'HapticsSyncDiagnostics' "$ROOT/app/src/main/kotlin/com/otto/launcher/" > /dev/null; then
  fail "Kotlin source still references HapticsSyncDiagnostics — the D133 screen is not removed"
fi
if grep -r -F 'HapticsSyncTrace' "$ROOT/app/src/main/kotlin/com/otto/launcher/" > /dev/null; then
  fail "Kotlin source still references HapticsSyncTrace — the D133 trace store is not removed"
fi
if grep -F 'Haptics & sound sync' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null; then
  fail "SettingsScreen.kt still has the 'Haptics & sound sync' row — the D133 page is not removed"
fi
if strings "$WORK"/classes*.dex 2>/dev/null | grep -F 'HapticsSyncDiagnostics' > /dev/null; then
  fail "a classes*.dex still references HapticsSyncDiagnostics — the D133 screen is in the APK"
fi
if strings "$WORK"/classes*.dex 2>/dev/null | grep -F 'HapticsSyncTrace' > /dev/null; then
  fail "a classes*.dex still references HapticsSyncTrace — the D133 trace store is in the APK"
fi
echo "ok: D133 removed — no diagnostics screen, no trace store, no Settings row (source + dex)"
# (h) D158 — the suggestions UI is hidden behind SUGGESTIONS_VISIBLE
# (false): the constant, the four Settings rows inside its gate
# (P102 F4: the trace row is inside the gate too — five rows now),
# the drawer query, the onboarding step and the MainActivity
# permissions step; no stored setting is ever written false; and
# the toggle label never reaches the dex (the const folds the dead
# branches away). The extraction awk counts to the SECOND closing
# brace: the inner suggestionsOn block closes at the same indent,
# so a first-match range would stop before the trace row.
grep -F 'const val SUGGESTIONS_VISIBLE = false' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt has no SUGGESTIONS_VISIBLE = false — the D158 hide is not in"
grep -F 'if (SUGGESTIONS_VISIBLE) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt never gates the suggestions rows on SUGGESTIONS_VISIBLE — the D158 hide is not wired"
awk '/if \(SUGGESTIONS_VISIBLE\) \{/ { p = 1 } p { print; if (/^    \}$/) { n++; if (n == 2) exit } }' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > "$WORK/suggate.txt"
for row in 'title = "App suggestions",' 'title = "Allow usage access",' 'title = "Suggestions order"' 'title = "New apps first"'; do
  grep -F "$row" "$WORK/suggate.txt" > /dev/null \
    || fail "the SUGGESTIONS_VISIBLE gate does not contain $row — a D158 row is outside the hide"
done
grep -F 'title = "Suggestions trace",' "$WORK/suggate.txt" > /dev/null \
  || fail "the SUGGESTIONS_VISIBLE gate does not contain the trace row — the F4 hide is not in"
grep -F 'suggestedApps = if (SUGGESTIONS_VISIBLE && settings.suggestionsOn)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never gates the drawer suggestions query — the D158 hide does not reach the drawer"
grep -F '(SUGGESTIONS_VISIBLE && !hasUsageAccess(this))' "$ROOT/app/src/main/kotlin/com/otto/launcher/MainActivity.kt" > /dev/null \
  || fail "MainActivity.kt still forces the permissions step for usage access — the D158 hide does not reach onboarding"
if grep -r -F 'setSuggestionsOn(false)' "$ROOT/app/src/main/kotlin/com/otto/launcher/" > /dev/null; then
  fail "source writes suggestionsOn = false — the D158 hide must never touch the stored setting"
fi
if strings "$WORK"/classes*.dex 2>/dev/null | grep -F 'App suggestions' > /dev/null; then
  fail "a classes*.dex still references 'App suggestions' — the hidden toggle label is in the APK"
fi
echo "ok: D158 — suggestions UI hidden behind SUGGESTIONS_VISIBLE=false (trace row hidden with it), stored setting untouched, toggle label out of the dex"
# (i) D159 — the notification pill: the recency flow (top-2 packages
# by postTime) + total in NotificationBadges, the pill in
# StatusBubbles with its split zero rule (P102 F6: rail on renders a
# dimmed bell + "0" at zero total, rail off hides at zero — the old
# bare zero-total hide guard is gone), the shade action in the
# accessibility service (and nowhere else — no swipe-down
# gesture), and the pill code in the dex.
grep -F 'val recent: StateFlow<List<String>>' "$ROOT/app/src/main/kotlin/com/otto/launcher/Badges.kt" > /dev/null \
  || fail "Badges.kt exposes no recency flow — the D159 pill has no '2 most recent'"
grep -F 'postTime' "$ROOT/app/src/main/kotlin/com/otto/launcher/Badges.kt" > /dev/null \
  || fail "Badges.kt never reads postTime — the recency is not by post time"
grep -F 'if (railEnabled || totalNotifications > 0)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no split zero guard — the F6 rule (rail on renders at zero) is not in"
grep -F 'text = "0"' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no zero-state \"0\" — the F6 dimmed-bell content is not in"
grep -F 'tint = glyph.copy(alpha = 0.4f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no dimmed bell — the F6 zero-state bell is not in"
grep -F 'AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS' "$ROOT/app/src/main/kotlin/com/otto/launcher/OttoLockAccessibilityService.kt" > /dev/null \
  || fail "OttoLockAccessibilityService.kt has no GLOBAL_ACTION_NOTIFICATIONS — the D159 tap has no shade action"
if grep -r -F 'AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS' "$ROOT/app/src/main/kotlin/com/otto/launcher/" | grep -v 'OttoLockAccessibilityService.kt' > /dev/null; then
  fail "GLOBAL_ACTION_NOTIFICATIONS is referenced outside the service — the shade opens from somewhere other than the pill tap"
fi
FOUND_D159=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'showNotifications' > /dev/null && strings "$dex" | grep -F 'tryShowNotifications' > /dev/null; then FOUND_D159="$dex"; break; fi
done
[ -n "$FOUND_D159" ] || fail "no classes*.dex references showNotifications/tryShowNotifications — the D159 pill tap is not in the APK"
echo "ok: D159 — notification pill (recency flow, split zero rule: dimmed bell + 0 rail on, hidden rail off, shade tap, no swipe-down)"
# (j) D160 — every status bubble opens its Settings page: the three
# intent actions + the battery literal in StatusBubbles.kt, every
# launch behind the resolveActivity guard in openSettingsPage (the
# only two startActivity calls in the file), and the action strings
# in the dex.
grep -F 'fun openSettingsPage(' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no openSettingsPage — the D160 taps have no guarded launcher"
grep -F 'resolveActivity' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt never guards a launch with resolveActivity — the D160 taps can crash"
grep -F 'POWER_USAGE_SUMMARY_ACTION' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no battery-usage action — the battery bubble (D160) opens nothing"
grep -F 'Settings.ACTION_WIFI_SETTINGS' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt never opens Wi-Fi settings — the Wi-Fi chip (D160) opens nothing"
grep -F 'Settings.ACTION_DATA_USAGE_SETTINGS' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt never opens Data usage settings — the cellular chip (D160) opens nothing"
grep -F 'Settings.ACTION_NETWORK_OPERATOR_SETTINGS' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no network-operator fallback — the cellular chip (D160) has no second page"
[ "$(grep -c 'startActivity' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt")" = "2" ] \
  || fail "StatusBubbles.kt has startActivity calls outside openSettingsPage — a D160 tap is unguarded"
for action in 'android.intent.action.POWER_USAGE_SUMMARY' 'android.settings.WIFI_SETTINGS' 'android.settings.DATA_USAGE_SETTINGS' 'android.settings.NETWORK_OPERATOR_SETTINGS'; do
  strings "$WORK"/classes*.dex 2>/dev/null | grep -F "$action" > /dev/null \
    || fail "no classes*.dex references $action — the D160 page is not in the APK"
done
echo "ok: D160 — battery / Wi-Fi / cellular bubbles open their Settings pages, all launches guarded"
# (k1) Startup gate present — the Robolectric test that loads
# MainActivity, the test dependencies, the JNA host-lib wiring,
# and the CI step that runs it.
grep -F 'createAndroidComposeRule<MainActivity>' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest does not load MainActivity — the startup gate is missing"
grep -F 'onAllNodes(isRoot())' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest does not handle the indicator Popup root — onRoot() fails with two roots (push-4 CI failure)"
grep -F '@Config(sdk = [35])' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest is not pinned to SDK 35 — the startup gate is not the decided one"
grep -F 'org.robolectric:robolectric:4.19-beta-1' "$ROOT/app/build.gradle.kts" > /dev/null \
  || fail "build.gradle.kts has no Robolectric dependency — the startup gate cannot run"
grep -F 'jna.library.path' "$ROOT/app/build.gradle.kts" > /dev/null \
  || fail "build.gradle.kts does not wire jna.library.path — the startup gate cannot load the Rust core"
grep -F 'jna.boot.library.path' "$ROOT/app/build.gradle.kts" > /dev/null \
  || fail "build.gradle.kts does not wire jna.boot.library.path — JNA cannot load its dispatch library in the test JVM (push-2 CI failure)"
grep -F 'extractJnaHostDispatch' "$ROOT/app/build.gradle.kts" > /dev/null \
  || fail "build.gradle.kts has no extractJnaHostDispatch task — the host dispatch library is never extracted"
grep -F 'testDebugUnitTest' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "CI does not run testDebugUnitTest — the startup gate never runs"
echo "ok: startup gate present — Robolectric test loads MainActivity, CI runs testDebugUnitTest"
# (k2) Dex guard — no app method over 255 registers (the HowlingDog
# v1.3.0 class: the main screen composable grew past 255 registers
# and ART's verifier rejected the class at launch; CI green did NOT
# catch it because Robolectric runs on the JVM, not ART). Piped
# through dexdump, never written to disk — a full -d dump of
# classes.dex is ~380 MB and $WORK is a tmpfs. Discrimination: the
# guard must report the true max; a synthetic 300-register fragment
# fed through the same awk in the fail side must report 300.
DEXDUMP="$(ls "$ANDROID_HOME"/build-tools/*/dexdump 2>/dev/null | sort -V | tail -1)"
[ -n "$DEXDUMP" ] || fail "dexdump not found under \$ANDROID_HOME/build-tools"
DEX_MAX=0
DEX_WORST=""
for dex in "$WORK"/classes*.dex; do
  DEX_OUT="$("$DEXDUMP" -d "$dex" 2>/dev/null | awk '
    /Class descriptor/ { cls=$0; f = (cls ~ /Lcom\/otto\/launcher\//); meth="" }
    f && /name[ ]+: / { meth=$0 }
    f && /registers[ ]+: [0-9]+/ { n=$3+0; if (n > max) { max=n; worst=cls " :: " meth } }
    END { print max+0; print worst }')"
  DEX_N="$(echo "$DEX_OUT" | head -1)"
  DEX_W="$(echo "$DEX_OUT" | tail -1)"
  if [ "$DEX_N" -gt "$DEX_MAX" ]; then DEX_MAX="$DEX_N"; DEX_WORST="$(basename "$dex"): $DEX_W"; fi
done
[ "$DEX_MAX" -le 255 ] || fail "dex guard: an app method uses $DEX_MAX registers (> 255) — $DEX_WORST"
echo "ok: dex guard — no app method over 255 registers (max $DEX_MAX)"
# (l) Feed byte-identical to 1.0.2 — the feed is OFF by Robert's
# word (fix deferred): the Feed APK shipped with this build must be
# the same bytes as 1.0.2. The Feed APK is the optional second
# argument (CI runs check-apk.sh with the Otto APK only, so the
# check skips there; the P101 verification runs it with both APKs).
if [ -n "${2:-}" ]; then
  FEED_APK="$2"
  FEED_SHA="$(sha256sum "$FEED_APK" | awk '{print $1}')"
  FEED_SIZE="$(stat -c %s "$FEED_APK")"
  [ "$FEED_SHA" = "3de71d16caf7ba9c6edebbc08d86037f13a20eda1f42adb0b0baec2a96710a0e" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: SHA-256 $FEED_SHA"
  [ "$FEED_SIZE" = "2454002" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: size $FEED_SIZE B (want 2454002)"
echo "ok: Feed byte-identical to 1.0.2 (SHA-256 + 2454002 B)"
else
echo "ok: Feed byte-identical check skipped (no Feed APK passed as \$2)"
fi

echo "== 73. P102 day-one patch hotfix (F1 drawer popup cutout clamp, F2 drawer cutout inset, F3 Try-it removal, F4 trace row hide, F5 pill top-right rail off, F6 zero dimmed bell + 0, F7 canvas size with rail off, F8 pill 26dp height, F9/F10 drop reads the drag's own swap bookkeeping, F11 rail reorder one step at a time, F12 rail popup Remove) =="
# Discrimination: MUST fail on the P101 tree/APK and pass on P102.
# (a) Version: the shipped APK must be the P102 build (same BADGING
# captured in gate 10 — re-grepped here so gate 73 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
# (b) F1 — the drawer popup clamps below the cutout: the placement
# code names the F1 case and the defeated step (the topInset INPUT,
# not the clamp), and all seven popup call sites pass the
# cutout-aware drawerTop as topInset (P111, F51: the five canvas
# sites were the last holdouts). Static gates cannot prove a
# popup sits on-screen — the device re-test is the proof.
grep -F 'P102 (F1)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt never names the F1 case — the placement fix has no case comment"
[ "$(grep -c 'topInset = drawerTop' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "7" ] \
  || fail "HomeScreen.kt does not pass drawerTop as topInset at all seven popup call sites — the F1/F51 clamp still takes the bare statusBarTop"
FOUND_F1=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'placeFloatingMenu' > /dev/null; then FOUND_F1="$dex"; break; fi
done
[ -n "$FOUND_F1" ] || fail "no classes*.dex references placeFloatingMenu — the F1 placement is not in the APK"
echo "ok: F1 — drawer popup clamps below the cutout (cutout-aware topInset at both drawer menus)"
# (c) F2 — the drawer panel clears the display cutout: drawerTop
# reads the cutout's bottom edge, and the 24.dp floor stays as a
# minimum. The read is the Android View API
# (rootWindowInsets.displayCutout.safeInsetTop), NOT the Compose
# WindowInsets.displayCutout inset — that needs Compose 1.8+ and
# this project's BOM is 2024.10.01 (Compose 1.7.5); CI failed
# compile on it (unresolved reference, run 47707406940).
# Device re-test is the proof: nothing runs under the hole-punch.
grep -F 'rootWindowInsets?.displayCutout' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never reads the display cutout — the F2 inset is not in"
grep -F 'cutoutTop,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never feeds the cutout edge into drawerTop — the F2 inset does not reach the panel"
sed -n '/val drawerTop = maxOf/,/^        )/p' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" | grep -F '24.dp,' > /dev/null \
  || fail "drawerTop has no 24.dp floor — the F2 cutout inset dropped the minimum"
echo "ok: F2 — drawer panel inset below the camera cutout (24.dp floor kept)"
# (d) F3 — the five Try-it preview rows are REMOVED: no TryItRow
# reference and no "Try it" string anywhere in SettingsScreen.kt,
# the caption reads "Haptics, audio click", and the "Try it" label
# is absent from every classes*.dex (the rows cannot render if
# their label is gone).
if grep -F 'TryItRow' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null; then
  fail "SettingsScreen.kt still references TryItRow — the F3 removal is not complete"
fi
if grep -F '"Try it"' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null; then
  fail "SettingsScreen.kt still has a \"Try it\" string — the F3 removal is not complete"
fi
grep -F '"Haptics, audio click"' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt caption is not \"Haptics, audio click\" — the F3 caption is not in"
if strings "$WORK"/classes*.dex 2>/dev/null | grep -F 'Try it' > /dev/null; then
  fail "a classes*.dex still references 'Try it' — the F3 rows are in the APK"
fi
echo "ok: F3 — Try-it preview rows removed (source + dex), caption is \"Haptics, audio click\""
# (e) F4 — the Suggestions trace row is HIDDEN inside the
# SUGGESTIONS_VISIBLE gate: the gate block (same counting awk as
# gate 72(h)) lists five rows — the four D158 rows + the trace
# row. Source-only by design: the strings stay in the APK (they
# return with the D148 fix), so a dex grep proves nothing.
awk '/if \(SUGGESTIONS_VISIBLE\) \{/ { p = 1 } p { print; if (/^    \}$/) { n++; if (n == 2) exit } }' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > "$WORK/suggate.txt"
for row in 'title = "App suggestions",' 'title = "Allow usage access",' 'title = "Suggestions order"' 'title = "New apps first"' 'title = "Suggestions trace",'; do
  grep -F "$row" "$WORK/suggate.txt" > /dev/null \
    || fail "the SUGGESTIONS_VISIBLE gate does not contain $row — the F4 hide is not in"
done
echo "ok: F4 — Suggestions trace row hidden inside the SUGGESTIONS_VISIBLE gate (five rows)"
# (f) F5 SUPERSEDED by P109 (F45) — the notification pill NO LONGER
# goes top-right IN the top row when the rail is off: it goes CENTRED
# just above the dropped clock (pillOffsetNow, lerped between the
# rail-on anchor below the rail and the centred rail-off anchor on
# railExpandFrac, the clock's shared 300ms tween). The F5 case comment
# and the TopEnd pill branch are gone; the pill still never sits to
# the signal group's right. Device re-test is the proof: rail off,
# the pill is centred above the clock, clear of the cutout.
if grep -F 'OR rail DISABLED (F5)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still names the F5 top-right rule — the F45 move is not in"
fi
if grep -F 'railOffStart + groupWidth' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still places the pill to the signal group's right — the F5 move is not in"
fi
if grep -F 'var pillAtTop by remember { mutableStateOf(false) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has pillAtTop — the F5 top-right placement flip is not gone"
fi
grep -F 'val pillOffsetNow = IntOffset(' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no pillOffsetNow lerp — the F45 centred pill is not in"
grep -F '.offset { pillOffsetNow }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt pill does not use its tweened offset — the F45 placement is not wired"
echo "ok: F5 SUPERSEDED by P109 (F45) — pill centred above the dropped clock on the shared tween, never top-right"
# (g) F6 — zero notifications: rail on renders a dimmed bell + "0",
# rail off hides. The guard is split on railEnabled / total, not a
# bare zero-total hide. Device re-test is the proof.
grep -F 'if (railEnabled || totalNotifications > 0)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no split zero guard — the F6 rule (rail on renders at zero) is not in"
grep -F 'text = "0"' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no zero-state \"0\" — the F6 dimmed-bell content is not in"
grep -F 'tint = glyph.copy(alpha = 0.4f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no dimmed bell — the F6 zero-state bell is not in"
echo "ok: F6 — zero notifications: dimmed bell + 0 (rail on), hidden (rail off)"
# (h) F7 REVERSED by P106 (D163) — the canvas now EXPANDS when the
# rail is off: the pager end padding is the animated canvasEndFrac
# (0.256f rail on, 0.0625f rail off/autohidden), with no railVisible
# ternary on that line. Device re-test is the proof: toggling the
# rail moves the canvas.
grep -F 'end = maxWidth * canvasEndFrac' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt pager end padding is not maxWidth * canvasEndFrac — the D163 expansion is not in"
if grep -F 'if (settings.railVisible) 0.256f' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still ternaries the pager end padding on railVisible — the D163 expansion is not in"
fi
echo "ok: D163 — canvas expands with the rail off (end padding is the animated canvasEndFrac, F7 reversed)"
# (i) F8 — the notification pill is pinned to 26.dp high, the same
# as the battery bubble and the signal group. Device re-test is the
# proof: pill and battery bubble the same height, side by side.
grep -F '.height(26.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no .height(26.dp) on the pill — the F8 pin is not in"
echo "ok: F8 — notification pill pinned to 26.dp"
# (j) F9 — an icon moves back to its previous location: the drop
# reads the drag's own hand-kept swap bookkeeping (dropItemsFor),
# not the lagging itemsRef — a lift in the same input batch as the
# entry swap used to read the pre-swap list and land the item back
# at its drag-start cell. Static gates cannot prove a move-back —
# the device re-test is the proof.
grep -F 'P102 (F9/F10)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never names the F9/F10 case — the drop fix has no case comment"
grep -F 'items = dropItemsFor(dropPage)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt drop does not read dropItemsFor — the F9 fix is not in"
FOUND_F9=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'dropItemsFor' > /dev/null; then FOUND_F9="$dex"; break; fi
done
[ -n "$FOUND_F9" ] || fail "no classes*.dex references dropItemsFor — the F9/F10 drop fix is not in the APK"
echo "ok: F9 — drop reads the drag's own swap bookkeeping (icon moves back)"
# (k) F10 — a cross-page move lands where dropped: same dropItemsFor
# fix as F9, and the drop-finger page translation is intact
# (dragCurrentPage is set synchronously in the turn effect — it was
# verified, not the defect). Static gates cannot prove a cross-page
# drop lands — the device re-test is the proof.
grep -F 'items = dropItemsFor(dragPageNow)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt refusal dim does not read dropItemsFor — the F10 fix does not agree with the drop"
grep -F 'finger.x - (dropPage - canvasPage) * canvasSize.width' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no drop-finger page translation — the F10 cross-page drop has no page math"
echo "ok: F10 — cross-page drop lands where dropped (same bookkeeping, translation intact)"
# (l) F11 — rail reorder moves one position at a time: the swap
# target clamps to the adjacent neighbour (from ± 1), and the
# displaced tiles glide on an explicit 250 ms placement tween.
# Device re-test (Robert's feel) is the proof.
grep -F 'val to = if (targetIndex > from) from + 1 else from - 1' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt does not clamp the reorder swap to the adjacent neighbour — the F11 fix is not in"
if grep -F 'val to = current.indexOfFirst' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null; then
  fail "Rail.kt still swaps straight to the finger's tile — the F11 clamp is not in"
fi
grep -F 'animateItem(placementSpec = tween(250))' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt has no 250 ms placement tween on the rail tiles — the F11 glide is not in"
if grep -F 'Modifier.animateItem()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null; then
  fail "Rail.kt still has a bare animateItem() — the F11 glide is not in"
fi
echo "ok: F11 — rail reorder one position at a time, displaced tiles glide (250 ms)"
# (m) F12 — the rail long-press popup gains a Remove row: the row is
# inside RailTileMenu (scoped extraction — the canvas menu already
# has its own Remove row), wired to onRemove, and the call site
# clears the slot. The dex check is presence-only (the 'Remove'
# label was already in the dex from the canvas menu) — the source
# check is the proof, the device re-test confirms the behaviour.
awk '/^fun RailTileMenu\(/,/^}$/' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > "$WORK/railtilemenu.txt"
grep -F 'label = "Remove"' "$WORK/railtilemenu.txt" > /dev/null \
  || fail "RailTileMenu has no Remove row — the F12 row is not in"
grep -F 'onClick = onRemove' "$WORK/railtilemenu.txt" > /dev/null \
  || fail "RailTileMenu Remove row is not wired to onRemove — the F12 row does nothing"
grep -F 'assignmentStore.clear(app.slot)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt rail menu does not clear the slot — the F12 Remove does not remove"
if strings "$WORK"/classes*.dex 2>/dev/null | grep -F 'Remove' > /dev/null; then
  echo "ok: F12 — rail popup gains Remove (source + dex label present)"
else
  fail "no classes*.dex references 'Remove' — the F12 label is not in the APK"
fi
# (n1) Startup gate present — re-grepped here so gate 73 stands
# alone (the (k1) pattern from gate 72; PERMANENT, never removed
# to get a build green).
grep -F 'createAndroidComposeRule<MainActivity>' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest does not load MainActivity — the startup gate is missing"
grep -F 'onAllNodes(isRoot())' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest does not handle the indicator Popup root — onRoot() fails with two roots (push-4 CI failure)"
grep -F '@Config(sdk = [35])' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest is not pinned to SDK 35 — the startup gate is not the decided one"
grep -F 'org.robolectric:robolectric:4.19-beta-1' "$ROOT/app/build.gradle.kts" > /dev/null \
  || fail "build.gradle.kts has no Robolectric dependency — the startup gate cannot run"
grep -F 'jna.library.path' "$ROOT/app/build.gradle.kts" > /dev/null \
  || fail "build.gradle.kts does not wire jna.library.path — the startup gate cannot load the Rust core"
grep -F 'jna.boot.library.path' "$ROOT/app/build.gradle.kts" > /dev/null \
  || fail "build.gradle.kts does not wire jna.boot.library.path — JNA cannot load its dispatch library in the test JVM (push-2 CI failure)"
grep -F 'extractJnaHostDispatch' "$ROOT/app/build.gradle.kts" > /dev/null \
  || fail "build.gradle.kts has no extractJnaHostDispatch task — the host dispatch library is never extracted"
grep -F 'testDebugUnitTest' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "CI does not run testDebugUnitTest — the startup gate never runs"
echo "ok: startup gate present — Robolectric test loads MainActivity, CI runs testDebugUnitTest"
# (n2) Dex guard — no app method over 255 registers (the (k2)
# pattern from gate 72; PERMANENT, never removed to get a build
# green). Re-run here so gate 73 stands alone.
DEXDUMP="$(ls "$ANDROID_HOME"/build-tools/*/dexdump 2>/dev/null | sort -V | tail -1)"
[ -n "$DEXDUMP" ] || fail "dexdump not found under \$ANDROID_HOME/build-tools"
DEX_MAX=0
DEX_WORST=""
for dex in "$WORK"/classes*.dex; do
  DEX_OUT="$("$DEXDUMP" -d "$dex" 2>/dev/null | awk '
    /Class descriptor/ { cls=$0; f = (cls ~ /Lcom\/otto\/launcher\//); meth="" }
    f && /name[ ]+: / { meth=$0 }
    f && /registers[ ]+: [0-9]+/ { n=$3+0; if (n > max) { max=n; worst=cls " :: " meth } }
    END { print max+0; print worst }')"
  DEX_N="$(echo "$DEX_OUT" | head -1)"
  DEX_W="$(echo "$DEX_OUT" | tail -1)"
  if [ "$DEX_N" -gt "$DEX_MAX" ]; then DEX_MAX="$DEX_N"; DEX_WORST="$(basename "$dex"): $DEX_W"; fi
done
[ "$DEX_MAX" -le 255 ] || fail "dex guard: an app method uses $DEX_MAX registers (> 255) — $DEX_WORST"
echo "ok: dex guard — no app method over 255 registers (max $DEX_MAX)"
# (o) Feed byte-identical to 1.0.2 — the feed is OFF by Robert's
# word (fix deferred): the Feed APK shipped with this build must be
# the same bytes as 1.0.2. The Feed APK is the optional second
# argument (CI runs check-apk.sh with the Otto APK only, so the
# check skips there; the P102 verification runs it with both APKs).
if [ -n "${2:-}" ]; then
  FEED_APK="$2"
  FEED_SHA="$(sha256sum "$FEED_APK" | awk '{print $1}')"
  FEED_SIZE="$(stat -c %s "$FEED_APK")"
  [ "$FEED_SHA" = "3de71d16caf7ba9c6edebbc08d86037f13a20eda1f42adb0b0baec2a96710a0e" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: SHA-256 $FEED_SHA"
  [ "$FEED_SIZE" = "2454002" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: size $FEED_SIZE B (want 2454002)"
echo "ok: Feed byte-identical to 1.0.2 (SHA-256 + 2454002 B)"
else
echo "ok: Feed byte-identical check skipped (no Feed APK passed as \$2)"
fi

echo "== 74. P103 day-one patch hotfix 2 (release-build switch, F13 pill icons/count, F14 auto-hide two-phase pill, F15 canvas 4x4 + D161 snap-only, F16 popup frost diagnosis) =="
# Discrimination: MUST fail on the P102 tree/APK and pass on P103.
# (a) Version: the shipped APK must be the P103 build (same BADGING
# captured in gate 10 — re-grepped here so gate 74 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
# (b) Release build: the Otto APK must NOT be debuggable — the
# mirror of the feed gate (which REQUIRES debuggable, because the
# Google app only serves its overlay to debuggable apps). A release
# APK carrying application-debuggable means the workflow still
# builds debug.
if echo "$BADGING" | grep '^application-debuggable$' > /dev/null; then
  fail "the Otto APK is debuggable — the release build still carries application-debuggable"
fi
echo "ok: release build — not debuggable"
# (c) The release build type is signed with the D58 permanent key:
# the env-gated signingConfig mirrors debug exactly (same
# OTTO_KEYSTORE_PATH conditional, same signingConfigs "otto").
# Without it the release APK ships without the permanent key and
# will NOT install over 1.1.0. The cert itself is checked by
# gate 10 (OTTO_CERT_SHA256) on the built APK.
awk '/^        release \{/{p=1} p{print} p && /^        \}/{exit}' "$ROOT/app/build.gradle.kts" > "$WORK/releaseblock.txt"
grep -F 'signingConfig = signingConfigs.getByName("otto")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release build type has no signingConfig — the release APK ships without the D58 permanent key and will not install over 1.1.0"
grep -F 'System.getenv("OTTO_KEYSTORE_PATH")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release signingConfig is not env-gated — the build breaks where the key is absent"
[ "$(grep -F -c 'signingConfig = signingConfigs.getByName("otto")' "$ROOT/app/build.gradle.kts")" = "2" ] \
  || fail "build.gradle.kts does not sign both build types with the otto config — debug and release must mirror"
echo "ok: release build type signed with the D58 key (env-gated, mirrors debug)"
# (d) CI builds the release variant and uploads it as
# otto-release-apk (the Feed step stays :otto-feed:assembleDebug —
# the companion MUST stay debuggable). The gate path is the
# release APK.
grep -F './gradlew assembleRelease' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "CI does not build assembleRelease — the Otto APK is still the debug variant"
if grep -F './gradlew assembleDebug' "$ROOT/.github/workflows/android.yml" > /dev/null; then
  fail "CI still builds the bare assembleDebug — the Otto step was not switched to release"
fi
grep -F 'name: otto-release-apk' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "CI does not upload otto-release-apk — the artifact name was not switched"
grep -F 'app/build/outputs/apk/release/app-release.apk' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "CI does not gate the release APK path — the gate still points at the debug APK"
echo "ok: CI builds assembleRelease, uploads otto-release-apk, gates the release path"
# (e) F13 — the pill icons clear the bubble's edges and the count
# sits centred: the three pill icons are 16dp (the 26dp pill holds
# 20dp of content, so 20dp icons touched the edges), no 20dp icon
# remains in StatusBubbles.kt, and both count states carry the
# 1dp upward nudge. The 26dp height itself is gate 73(i).
# Device re-test is the proof: icons clear of the edges, number centred.
[ "$(grep -F -c 'Modifier.size(16.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt")" = "5" ] \
  || fail "StatusBubbles.kt does not have 5 size(16.dp) (want 5: 3 pill icons + 2 signal canvases) — the F13 icon shrink is not in"
if grep -F 'Modifier.size(20.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has a 20dp icon — the F13 shrink is not complete"
fi
[ "$(grep -F -c 'Modifier.offset(y = (-1).dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt")" = "2" ] \
  || fail "StatusBubbles.kt does not nudge both count states up 1dp — the F13 centring is not in"
echo "ok: F13 — pill icons 16dp, count nudged up 1dp in both states"
# (f) F14 SUPERSEDED by P109 (F45) — the pill has NO own two-phase
# autohide animation any more: no pillSlide Animatable, no pillAtTop
# flip, no rail-state LaunchedEffect. The pill rides the shared tween
# instead (pillOffsetNow, lerped on railExpandFrac, the clock's own
# 300ms fraction) — rail-on below the rail, rail-off centred just
# above the dropped clock, autohide the same as rail-off. The signal
# group keeps groupSlideX (count 1 below).
# Device re-test is the proof: the move is animated, not a jump.
if grep -F 'val pillSlide = remember { Animatable(0.dp, Dp.VectorConverter) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has pillSlide — the F14 two-phase slide is not gone"
fi
if grep -F 'var pillAtTop by remember { mutableStateOf(false) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has pillAtTop — the F14 placement flip is not gone"
fi
if grep -F 'LaunchedEffect(railEnabled, railVisible)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has the rail-state effect — the F14 sequence is not gone"
fi
if grep -F 'pillSlide.animateTo(90.dp, tween(durationMillis = 300))' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still slides the pill off — the F14 phase 1 is not gone"
fi
if grep -F 'pillSlide.animateTo(0.dp, tween(durationMillis = 300))' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still glides the pill back in — the F14 phase 2 is not gone"
fi
if grep -F '.offset { IntOffset(pillSlide.value.roundToPx(), 0) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt pill still offsets by pillSlide — the F14 slide is not gone"
fi
grep -F 'val pillOffsetNow = IntOffset(' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no pillOffsetNow lerp — the F45 shared-tween pill is not in"
[ "$(grep -F -c 'IntOffset(groupSlideX.roundToPx(), 0)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt")" = "1" ] \
  || fail "StatusBubbles.kt has the shared slide on more than the signal group — the pill still rides groupSlideX"
echo "ok: F14 SUPERSEDED by P109 (F45) — no two-phase pill slide; the pill rides the shared tween, group keeps groupSlideX (P114 F60: the group is the documented exception — two 300ms phases in hide mode, out right then in from above)"
# (g) F15 + D161 — the canvas grid is 4x4 and snap is the ONLY way:
# the re-grid migration maps free items to their nearest cell on
# grid change (and once on launch), the Canvas always snaps
# (snapToGrid = true, no stored setting read), and BOTH Snap
# toggles are gone (Settings + the long-press home menu). Static
# gates cannot prove the icons sit centred in their cells — the
# device re-test is the proof.
grep -F 'fun regridCanvasToGrid(grid: DrawerGridSize)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no regridCanvasToGrid — the F15 migration is not in"
grep -F 'LaunchedEffect(settings.canvasGridSize)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never runs the migration on grid change — free icons never snap"
grep -F 'nearestFreeCell(next, item.page' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt migration does not place by nearest free cell — collisions have no rule"
grep -F 'snapToGrid = true,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt still reads the stored snap setting — the D161 always-snap rule is not in"
if grep -F 'Snap to grid' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null; then
  fail "SettingsScreen.kt still has a Snap to grid toggle — D161 is not in"
fi
# The home menu's toggle labels were "Snap to grid: on/off" — the
# absence check is scoped to those labels, not the bare phrase:
# HomeMenu.kt:30 still mentions "Snap to grid" in a historical
# P5 (D23) KDoc line about where the toggle used to land.
if grep -F '"Snap to grid: on"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null; then
  fail "HomeMenu.kt still has a Snap to grid: on label — D161 is not in"
fi
if grep -F '"Snap to grid: off"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null; then
  fail "HomeMenu.kt still has a Snap to grid: off label — D161 is not in"
fi
if grep -F 'snapToGrid = settings.canvasSnap' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still passes the stored snap setting to the Canvas — D161 is not in"
fi
FOUND_F15=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'regridCanvasToGrid' > /dev/null; then FOUND_F15="$dex"; break; fi
done
[ -n "$FOUND_F15" ] || fail "no classes*.dex references regridCanvasToGrid — the F15 migration is not in the APK"
echo "ok: F15 + D161 — re-grid migration in, Canvas always snaps, both Snap toggles gone"
# (h) F16 — the popup frost diagnosis: the popup keeps the
# DELIBERATE P4.7 distinction (frostStrong, 24dp blur + the
# denser menuFill), NOT the kit frost — Frost.kt is byte-identical
# since P5.27, ThemeKit.kt changed only for light tones in P5.28
# (dark unchanged), and DrawerAppMenu.kt changed only for the F1
# comment + the F12 row since P101. Nothing drifted; the popup
# already matches the kit's language (same fill tone, denser
# alpha), and the red in Robert's screenshots is the wallpaper
# showing through the blur. Device re-test (item 5) is the arbiter.
grep -F 'val MenuBlurRadius: Dp = 24.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/Frost.kt" > /dev/null \
  || fail "Frost.kt MenuBlurRadius is not 24dp — the P4.7 menu frost changed"
grep -F '.frostStrong(hazeState, fill)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt shell does not use frostStrong — the P4.7 menu frost is gone"
grep -F 'val fill = LocalOttoKit.current.menuFill' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt shell does not use menuFill — the P4.7 denser fill is gone"
if grep -F '.frost(' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null; then
  fail "DrawerAppMenu.kt uses the kit frost — the P4.7 distinction was silently reverted"
fi
echo "ok: F16 — popup keeps the deliberate P4.7 frostStrong + menuFill pairing (diagnosis: no drift)"
# (h2) Dex guard — no app method over 255 registers (the (n2)
# pattern from gate 73; PERMANENT, never removed to get a build
# green). Re-run here so gate 74 stands alone.
DEXDUMP="$(ls "$ANDROID_HOME"/build-tools/*/dexdump 2>/dev/null | sort -V | tail -1)"
[ -n "$DEXDUMP" ] || fail "dexdump not found under \$ANDROID_HOME/build-tools"
DEX_MAX=0
DEX_WORST=""
for dex in "$WORK"/classes*.dex; do
  DEX_OUT="$("$DEXDUMP" -d "$dex" 2>/dev/null | awk '
    /Class descriptor/ { cls=$0; f = (cls ~ /Lcom\/otto\/launcher\//); meth="" }
    f && /name[ ]+: / { meth=$0 }
    f && /registers[ ]+: [0-9]+/ { n=$3+0; if (n > max) { max=n; worst=cls " :: " meth } }
    END { print max+0; print worst }')"
  DEX_N="$(echo "$DEX_OUT" | head -1)"
  DEX_W="$(echo "$DEX_OUT" | tail -1)"
  if [ "$DEX_N" -gt "$DEX_MAX" ]; then DEX_MAX="$DEX_N"; DEX_WORST="$(basename "$dex"): $DEX_W"; fi
done
[ "$DEX_MAX" -le 255 ] || fail "dex guard: an app method uses $DEX_MAX registers (> 255) — $DEX_WORST"
echo "ok: dex guard — no app method over 255 registers (max $DEX_MAX)"
# (i) Startup gate present — re-grepped here so gate 74 stands
# alone (the load-bearing lines of 73(n1); PERMANENT, never
# removed to get a build green).
grep -F 'createAndroidComposeRule<MainActivity>' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest does not load MainActivity — the startup gate is missing"
grep -F 'testDebugUnitTest' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "CI does not run testDebugUnitTest — the startup gate never runs"
echo "ok: startup gate present — Robolectric test loads MainActivity, CI runs testDebugUnitTest"

echo "== 75. P104 day-one patch hotfix 3 (F17 rail hides only when a popup covers it, F18 drag glide + drop settle, F19 slider 4dp, F20 sweep narrowing) =="
# Discrimination: MUST fail on the P103 tree/APK and pass on P104.
# (a) Version: the shipped APK must be the P104 build (same BADGING
# captured in gate 10 — re-grepped here so gate 75 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
# (b) Release build: the Otto APK must NOT be debuggable — the
# mirror of the feed gate (which REQUIRES debuggable, because the
# Google app only serves its overlay to debuggable apps). A release
# APK carrying application-debuggable means the workflow still
# builds debug.
if echo "$BADGING" | grep '^application-debuggable$' > /dev/null; then
  fail "the Otto APK is debuggable — the release build still carries application-debuggable"
fi
echo "ok: release build — not debuggable"
# (c) The release build type is signed with the D58 permanent key:
# the env-gated signingConfig mirrors debug exactly (same
# OTTO_KEYSTORE_PATH conditional, same signingConfigs "otto").
# Without it the release APK ships without the permanent key and
# will NOT install over 1.1.0. The cert itself is checked by
# gate 10 (OTTO_CERT_SHA256) on the built APK.
awk '/^        release \{/{p=1} p{print} p && /^        \}/{exit}' "$ROOT/app/build.gradle.kts" > "$WORK/releaseblock.txt"
grep -F 'signingConfig = signingConfigs.getByName("otto")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release build type has no signingConfig — the release APK ships without the D58 permanent key and will not install over 1.1.0"
grep -F 'System.getenv("OTTO_KEYSTORE_PATH")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release signingConfig is not env-gated — the build breaks where the key is absent"
[ "$(grep -F -c 'signingConfig = signingConfigs.getByName("otto")' "$ROOT/app/build.gradle.kts")" = "2" ] \
  || fail "build.gradle.kts does not sign both build types with the otto config — debug and release must mirror"
echo "ok: release build type signed with the D58 key (env-gated, mirrors debug)"
# (d) F17 — the rail hides only when an open popup's placed bounds
# actually intersect the rail strip's bounds, not whenever any
# menu or sheet is open. The shell reports each popup's placed
# rect (measured size + placement offset, root space); HomeScreen
# tests it against the measured strip bounds and gates the Rail
# on that test plus the sheet-only part of fullBleedSheetOpen.
# The blanket rail gate is gone. Device re-test (item 1) is the
# proof: canvas popup → rail stays; dock popup → rail fully hidden;
# rail tile popup → rail stays; drawer popup → rail hidden.
grep -F 'var popupBounds by remember { mutableStateOf<IntRect?>(null) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no popupBounds state — the F17 overlap test has nothing to test"
grep -F 'val popupCoversRail = settings.railVisible && popupRect != null' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no popupCoversRail overlap test — the rail still uses the blanket gate"
grep -F 'val sheetHidesRail = fullBleedSheetOpen' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no sheetHidesRail — the sheet-only part of the rail gate is not split out"
grep -F 'if (settings.railVisible && !feedSettled && !sheetHidesRail && !popupCoversRail)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt rail gate does not read sheetHidesRail + popupCoversRail — the F17 overlap rule is not in"
if grep -F 'if (settings.railVisible && !feedSettled && !fullBleedSheetOpen)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still gates the rail on the blanket fullBleedSheetOpen — the F17 overlap rule is not in"
fi
grep -F 'IntRect(placement.x, placement.y, placement.x + menuSize.width, placement.y + menuSize.height)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt shell never reports the placed rect — the F17 overlap test has no popup bounds"
grep -F 'onPlacedBounds: ((IntRect) -> Unit)? = null' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no onPlacedBounds param — the floating menus do not report their bounds"
grep -F 'onPlacedBounds: ((IntRect) -> Unit)? = null' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerFolders.kt" > /dev/null \
  || fail "DrawerFolders.kt has no onPlacedBounds param — the folder menu does not report its bounds"
[ "$(grep -F -c 'onPlacedBounds = { rect -> popupBounds = rect.takeIf { it != IntRect.Zero } }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "7" ] \
  || fail "HomeScreen.kt does not wire onPlacedBounds at all 7 popup sites (drawer, folder, canvas, rail, dock, home menu, clock menu) — the F17 overlap test misses a surface"
echo "ok: F17 — rail hides only when a popup's placed bounds intersect the strip (overlap test, not the blanket gate)"
# (e) F18 — the canvas drag glides: the displaced tile travels
# from its old cell to its new cell on an animated offset, and the
# dropped item settles into its cell on release, instead of both
# snapping. The glide is NEW animation state on the item offset
# (dragGlideFromById + dragGlideProgress, 200ms) — separate from
# the widget-resize settle (resizeSettleProgress). The swap still
# fires on entry (D117) and the drop still lands on the cell.
# Static gates cannot prove a feel — the device re-test (item 2,
# same drags as the F18 video, recorded) is the proof.
grep -F 'var dragGlideFromById by remember { mutableStateOf<Map<String, Offset>>(emptyMap()) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no dragGlideFromById — the F18 drag glide is not in"
grep -F 'LaunchedEffect(dragGlideSeq)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no drag glide driver — the glide never animates"
grep -F 'fun startDragGlide(additions: Map<String, Offset>)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no startDragGlide — the swap and the drop cannot start a glide"
grep -F 'val glideOffset = dragGlideFromById[item.id]' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt render does not read the glide offset — the glide never reaches the screen"
grep -F 'onMoveSwap(dragged, occupant)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt swap no longer fires onMoveSwap on entry — the D117 swap rule is gone"
grep -F 'dropTargetCell = dropCol to dropRow' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt does not capture the drop target cell — the drop settle has no target"
grep -F '// P104 (F18): the displaced tile glides' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no F18 displaced-tile glide comment — the swap glide is not in"
grep -F '// P104 (F18): the drop settle' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no F18 drop settle comment — the release settle is not in"
echo "ok: F18 — displaced tile glides, dropped item settles (200ms drag glide, separate from the resize settle)"
# (f) F19 — the alphabet slider sits 4dp off the drawer card's
# edge (the P4.14 form), not 2dp (which read as touching). The
# panel padding is untouched. Device re-test (item 3, screenshot
# vs 150703_3_dt0d.png) is the proof: a visible gap to the edge,
# strip still clear of the icons.
grep -F '// P104 (F19): 2dp reads as touching' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no F19 slider comment — the slider nudge is not in"
grep -F '.padding(end = 4.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt slider is not at end = 4.dp — the F19 nudge is not in"
if grep -F '.padding(end = 2.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null; then
  fail "Drawer.kt still has an end = 2.dp padding — the F19 nudge is not complete"
fi
grep -F '.padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 10.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt panel padding moved — the F19 nudge touched the panel, not just the strip"
echo "ok: F19 — alphabet slider 4dp off the drawer card's edge, panel padding untouched"
# (g) F20 — the D68 sweep is narrowed until it reads as a sheen,
# P107 (F40): the sweep overlay is REMOVED — the assertions below are absence checks now.
# not a band: peak 0.08 -> 0.04, half-width 9% -> 5%, and the
# envelope is sin^4 so the light falls off faster after the turn
# settles. The sweep stays under the pager with its centre tied to
# progress; the turn itself is untouched. Static gates cannot
# prove a band is gone — the device re-test (item 4, same swipe
# as the F20 video, recorded) is the proof.
if grep -F 'val sweepAlpha = 0.01f * sweepSin * sweepSin * sweepSin * sweepSin' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep alpha — the F40 removal is incomplete"
fi
if grep -F 'val sweepHalfWidth = sweepBasisPx * 0.02f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep half-width — the F40 removal is incomplete"
fi
if grep -F '0.08f * sweepSin * sweepSin' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the 0.08 sweep peak — the F20 narrowing is not complete"
fi
if grep -F 'sweepBasisPx * 0.09f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the 9% sweep half-width — the F20 narrowing is not complete"
fi
if grep -F 'val sweepCentreX = canvasSize.width * turnFrac' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep centre — the F40 removal is incomplete"
fi
if grep -F '// P104 (F20): the queued narrowing' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the F20 sweep comment — the F40 removal is incomplete"
fi
echo "ok: F20 — sweep removed (F40); the turn is untouched"
# (h) Dex guard — no app method over 255 registers (the (h2)
# pattern from gate 74; PERMANENT, never removed to get a build
# green). Re-run here so gate 75 stands alone.
DEXDUMP="$(ls "$ANDROID_HOME"/build-tools/*/dexdump 2>/dev/null | sort -V | tail -1)"
[ -n "$DEXDUMP" ] || fail "dexdump not found under \$ANDROID_HOME/build-tools"
DEX_MAX=0
DEX_WORST=""
for dex in "$WORK"/classes*.dex; do
  DEX_OUT="$("$DEXDUMP" -d "$dex" 2>/dev/null | awk '
    /Class descriptor/ { cls=$0; f = (cls ~ /Lcom\/otto\/launcher\//); meth="" }
    f && /name[ ]+: / { meth=$0 }
    f && /registers[ ]+: [0-9]+/ { n=$3+0; if (n > max) { max=n; worst=cls " :: " meth } }
    END { print max+0; print worst }')"
  DEX_N="$(echo "$DEX_OUT" | head -1)"
  DEX_W="$(echo "$DEX_OUT" | tail -1)"
  if [ "$DEX_N" -gt "$DEX_MAX" ]; then DEX_MAX="$DEX_N"; DEX_WORST="$(basename "$dex"): $DEX_W"; fi
done
[ "$DEX_MAX" -le 255 ] || fail "dex guard: an app method uses $DEX_MAX registers (> 255) — $DEX_WORST"
echo "ok: dex guard — no app method over 255 registers (max $DEX_MAX)"
# (i) Startup gate present — re-grepped here so gate 75 stands
# alone (the load-bearing lines of 74(i); PERMANENT, never
# removed to get a build green).
grep -F 'createAndroidComposeRule<MainActivity>' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest does not load MainActivity — the startup gate is missing"
grep -F 'testDebugUnitTest' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "CI does not run testDebugUnitTest — the startup gate never runs"
echo "ok: startup gate present — Robolectric test loads MainActivity, CI runs testDebugUnitTest"
# (j) Feed byte-identical to 1.0.2 — the feed is OFF by Robert's
# word (fix deferred): the Feed APK shipped with this build must be
# the same bytes as 1.0.2. Re-grepped here so gate 75 stands alone
# (this is the check the P103 brief wrongly placed in gate 74).
if [ -n "${2:-}" ]; then
  FEED_APK="$2"
  FEED_SHA="$(sha256sum "$FEED_APK" | awk '{print $1}')"
  FEED_SIZE="$(stat -c %s "$FEED_APK")"
  [ "$FEED_SHA" = "3de71d16caf7ba9c6edebbc08d86037f13a20eda1f42adb0b0baec2a96710a0e" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: SHA-256 $FEED_SHA"
  [ "$FEED_SIZE" = "2454002" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: size $FEED_SIZE B (want 2454002)"
echo "ok: Feed byte-identical to 1.0.2 (SHA-256 + 2454002 B)"
else
echo "ok: Feed byte-identical check skipped (no Feed APK passed as \$2)"
fi

echo "== 76. P105 1.1.0 (D162 separate drawer/home-screen icon packs, in-app updater, F21 pills hide with the rail, F22 sweep narrowing) =="
# Discrimination: MUST fail on the P104 tree/APK and pass on P105.
# (a) Version: the shipped APK must be the P105 build (same BADGING
# captured in gate 10 — re-grepped here so gate 76 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
# (b) Release build: the Otto APK must NOT be debuggable — the
# mirror of the feed gate (which REQUIRES debuggable, because the
# Google app only serves its overlay to debuggable apps). A release
# APK carrying application-debuggable means the workflow still
# builds debug.
if echo "$BADGING" | grep '^application-debuggable$' > /dev/null; then
  fail "the Otto APK is debuggable — the release build still carries application-debuggable"
fi
echo "ok: release build — not debuggable"
# (c) The release build type is signed with the D58 permanent key:
# the env-gated signingConfig mirrors debug exactly (same
# OTTO_KEYSTORE_PATH conditional, same signingConfigs "otto").
# Without it the release APK ships without the permanent key and
# will NOT install over 1.1.0. The cert itself is checked by
# gate 10 (OTTO_CERT_SHA256) on the built APK.
awk '/^        release \{/{p=1} p{print} p && /^        \}/{exit}' "$ROOT/app/build.gradle.kts" > "$WORK/releaseblock.txt"
grep -F 'signingConfig = signingConfigs.getByName("otto")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release build type has no signingConfig — the release APK ships without the D58 permanent key and will not install over 1.1.0"
grep -F 'System.getenv("OTTO_KEYSTORE_PATH")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release signingConfig is not env-gated — the build breaks where the key is absent"
[ "$(grep -F -c 'signingConfig = signingConfigs.getByName("otto")' "$ROOT/app/build.gradle.kts")" = "2" ] \
  || fail "build.gradle.kts does not sign both build types with the otto config — debug and release must mirror"
echo "ok: release build type signed with the D58 key (env-gated, mirrors debug)"
# (d) D162 — separate icon packs for drawer and home screen
# (Robert, 2026-12-06 20:43 EST; corrected 20:52 EST from his
# Settings screenshot): the bundled "App drawer & home screen" row
# is split — Dock / App drawer / Home screen / Rail, each with its
# own picker ("App drawer icons", "Home screen icons"). The Default
# row stays as the fallback: a canvas with no pack of its own reads
# the default pack (the Q1 migration answer). Device re-test
# (item 1) is the proof: a canvas pack changes only the canvas.
grep -F 'const val ICON_PACK_CANVAS = "iconPackCanvas"' "$ROOT/app/src/main/kotlin/com/otto/launcher/Assignments.kt" > /dev/null \
  || fail "Assignments.kt has no ICON_PACK_CANVAS slot — the canvas has no pack of its own"
grep -F '"iconPackCanvas"' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs has no iconPackCanvas slot — the Rust core rejects the canvas pack"
grep -F 'canvas = all[AssignmentSlots.ICON_PACK_CANVAS],' "$ROOT/app/src/main/kotlin/com/otto/launcher/IconPack.kt" > /dev/null \
  || fail "IconPack.kt never reads the canvas slot — the canvas pack is never selected"
grep -F 'IconSurface.CANVAS -> sel.canvas ?: sel.default' "$ROOT/app/src/main/kotlin/com/otto/launcher/IconPack.kt" > /dev/null \
  || fail "IconPack.kt canvas does not fall back to the default pack — the Q1 migration answer is not in"
grep -F 'AssignmentSlots.ICON_PACK_DRAWER to "App drawer",' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no separate App drawer row — the bundled row is still there"
grep -F 'AssignmentSlots.ICON_PACK_CANVAS to "Home screen",' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no separate Home screen row — the bundled row is still there"
grep -F 'AssignmentSlots.ICON_PACK_DRAWER -> "App drawer icons"' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no App drawer picker title — the split pickers are not in"
grep -F 'AssignmentSlots.ICON_PACK_CANVAS -> "Home screen icons"' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no Home screen picker title — the split pickers are not in"
grep -F 'title = "Default icon pack",' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt lost the Default row — the fallback is gone"
if grep -rF 'App drawer & home screen' "$ROOT/app/src/main/kotlin" "$ROOT/rust" > /dev/null; then
  fail "the bundled 'App drawer & home screen' string is still in source — the D162 split is not complete"
fi
echo "ok: D162 — drawer and home screen have separate icon packs, Default stays the fallback"
# (e) In-app updater (Robert, 2026-12-06 17:45 EST; Q2–Q8 answered
# 2026-12-06 ~23:22–23:27 EST): About-menu "Check for updates" —
# manual by default, automatic behind a toggle that is off by
# default (Q2); the state line reads Up to date / Update available /
# Couldn't check / No connection (Q3); the available state shows the
# update's contents; the download shows in-app progress (Q4);
# installing needs the unknown-sources permission — explained +
# deep-linked when not granted (Q5), offered in onboarding too;
# published releases only, never drafts/prereleases (Q6); Otto only,
# never the Feed (Q7); a failed download or a bad SHA shows a
# message with a retry, never silent (Q8). The download-and-install
# path and the contents display CANNOT be device-proved on 1.1.0
# itself — no newer release exists yet — so they are code-verified
# here and device-proved at the next release. Device re-test
# (item 2) is the proof of the row, the toggle and the states.
[ -f "$ROOT/app/src/main/kotlin/com/otto/launcher/OttoUpdater.kt" ] \
  || fail "OttoUpdater.kt is missing — the updater is not in"
grep -F 'android.permission.INTERNET' "$ROOT/app/src/main/AndroidManifest.xml" > /dev/null \
  || fail "the manifest has no INTERNET — the updater cannot check GitHub or download"
grep -F 'android.permission.REQUEST_INSTALL_PACKAGES' "$ROOT/app/src/main/AndroidManifest.xml" > /dev/null \
  || fail "the manifest has no REQUEST_INSTALL_PACKAGES — the updater cannot install what it downloads"
grep -F 'android:authorities="com.otto.launcher.fileprovider"' "$ROOT/app/src/main/AndroidManifest.xml" > /dev/null \
  || fail "the manifest has no FileProvider — the installer cannot read the downloaded APK"
[ -f "$ROOT/app/src/main/res/xml/file_paths.xml" ] \
  || fail "file_paths.xml is missing — the FileProvider serves nothing"
grep -F '<cache-path name="updates" path="updates/" />' "$ROOT/app/src/main/res/xml/file_paths.xml" > /dev/null \
  || fail "file_paths.xml has no updates cache-path — the download has nowhere to go"
grep -F 'fun checkForUpdate(' "$ROOT/app/src/main/kotlin/com/otto/launcher/OttoUpdater.kt" > /dev/null \
  || fail "OttoUpdater.kt has no checkForUpdate — the updater never checks"
grep -F 'fun downloadUpdate(' "$ROOT/app/src/main/kotlin/com/otto/launcher/OttoUpdater.kt" > /dev/null \
  || fail "OttoUpdater.kt has no downloadUpdate — the updater never downloads"
grep -F 'fun canInstallPackages(' "$ROOT/app/src/main/kotlin/com/otto/launcher/OttoUpdater.kt" > /dev/null \
  || fail "OttoUpdater.kt has no canInstallPackages — the updater never checks the install permission"
grep -F 'fun openInstallUnknownSourcesSettings(' "$ROOT/app/src/main/kotlin/com/otto/launcher/OttoUpdater.kt" > /dev/null \
  || fail "OttoUpdater.kt has no openInstallUnknownSourcesSettings — the updater never deep-links to Settings"
grep -F 'fun installUpdate(' "$ROOT/app/src/main/kotlin/com/otto/launcher/OttoUpdater.kt" > /dev/null \
  || fail "OttoUpdater.kt has no installUpdate — the updater never installs"
grep -F 'json.optBoolean("draft", false) || json.optBoolean("prerelease", false)' "$ROOT/app/src/main/kotlin/com/otto/launcher/OttoUpdater.kt" > /dev/null \
  || fail "OttoUpdater.kt has no draft/prerelease guard — the updater could offer an unpublished release (Q6)"
grep -F 'MessageDigest.getInstance("SHA-256")' "$ROOT/app/src/main/kotlin/com/otto/launcher/OttoUpdater.kt" > /dev/null \
  || fail "OttoUpdater.kt never verifies the download SHA-256 — a bad download could install (Q8)"
grep -F 'val updateAutoCheck: Boolean = false,' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsStore.kt" > /dev/null \
  || fail "SettingsStore.kt updateAutoCheck does not default OFF — automatic checking is on by default (Q2)"
grep -F '"updateAutoCheck"' "$ROOT/rust/otto-core/src/lib.rs" > /dev/null \
  || fail "lib.rs has no updateAutoCheck key — the Rust core rejects the auto-check setting"
grep -F '"Check for updates"' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no Check for updates row — the updater has no UI"
grep -F '"Check automatically"' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no Check automatically toggle — automatic checking cannot be turned on (Q2)"
grep -F '"Allow installing updates"' "$ROOT/app/src/main/kotlin/com/otto/launcher/Onboarding.kt" > /dev/null \
  || fail "Onboarding.kt has no install-permission option — the updater permission is never offered in onboarding (Q5)"
grep -F 'onGrantInstall = { openInstallUnknownSourcesSettings(this) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/MainActivity.kt" > /dev/null \
  || fail "MainActivity.kt never wires onGrantInstall — the onboarding option opens nothing"
echo "ok: updater — About row + auto-check toggle (off by default), published-only, SHA-verified download, install permission explained + offered in onboarding"
# (f) F21 — the pills hide when a popup hides the rail (Robert,
# 2026-12-06 ~22:10 EST: "Basically if the rail hides those [pills]
# should too"). The StatusBubbles visible gate gains the same
# popupCoversRail test the rail uses, hoisted above the clock block
# so the call can use it. One-directional: a canvas popup hides the
# pills while the rail stays (1.0.3 behaviour, unchanged). Device
# re-test (item 3) is the proof: dock popup → pills gone with the
# rail; canvas popup → pills gone, rail stays.
grep -F 'visible = !(sheetOnlyOpen || drawerOpen || settingsOpen || renameApp != null || popupCoversRail || canvasFolderItem != null || canvasMenuItem != null && popupCoversBubbles),' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt bubbles do not hide on popupCoversRail — the F21 gate is not in"
if grep -F 'visible = !(fullBleedSheetOpen || drawerOpen || settingsOpen || renameApp != null),' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still has the old bubbles visible line — the F21 gate is not in"
fi
grep -F '// P105 (F21): popupCoversRail is hoisted above the clock' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no F21 hoist note — the gate is not hoisted above the clock block"
echo "ok: F21 — pills hide when a popup hides the rail (same gate as the rail)"
# (g) F22 — the D68 sweep is narrowed further (Robert, 2026-12-06
# P107 (F40): the sweep overlay is REMOVED — the assertions below are absence checks now.
# ~22:12 EST, re-test video: "Still visible. Not as bad."): peak
# 0.04 -> 0.02, half-width 5% -> 3%. The sweep stays under the
# content with its centre tied to progress; the turn itself
# (rotation/scale/fade, dip 16dp, hinge) is untouched. Static gates
# cannot prove a band is gone — the device re-test (item 4, same
# swipe as the F22 video, recorded) is the proof.
if grep -F 'val sweepAlpha = 0.01f * sweepSin * sweepSin * sweepSin * sweepSin' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep alpha — the F40 removal is incomplete"
fi
if grep -F 'val sweepHalfWidth = sweepBasisPx * 0.02f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep half-width — the F40 removal is incomplete"
fi
if grep -F '0.04f * sweepSin' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the 0.04 sweep peak — the F22 narrowing is not complete"
fi
if grep -F 'sweepBasisPx * 0.05f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the 5% sweep half-width — the F22 narrowing is not complete"
fi
if grep -F 'val sweepCentreX = canvasSize.width * turnFrac' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep centre — the F40 removal is incomplete"
fi
if grep -F '// P105 (F22):' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the F22 sweep comment — the F40 removal is incomplete"
fi
echo "ok: F22 — sweep removed (F40); the turn is untouched"
# (h) Dex guard — no app method over 255 registers (the (h2)
# pattern from gate 74; PERMANENT, never removed to get a build
# green). Re-run here so gate 76 stands alone.
DEXDUMP="$(ls "$ANDROID_HOME"/build-tools/*/dexdump 2>/dev/null | sort -V | tail -1)"
[ -n "$DEXDUMP" ] || fail "dexdump not found under \$ANDROID_HOME/build-tools"
DEX_MAX=0
DEX_WORST=""
for dex in "$WORK"/classes*.dex; do
  DEX_OUT="$("$DEXDUMP" -d "$dex" 2>/dev/null | awk '
    /Class descriptor/ { cls=$0; f = (cls ~ /Lcom\/otto\/launcher\//); meth="" }
    f && /name[ ]+: / { meth=$0 }
    f && /registers[ ]+: [0-9]+/ { n=$3+0; if (n > max) { max=n; worst=cls " :: " meth } }
    END { print max+0; print worst }')"
  DEX_N="$(echo "$DEX_OUT" | head -1)"
  DEX_W="$(echo "$DEX_OUT" | tail -1)"
  if [ "$DEX_N" -gt "$DEX_MAX" ]; then DEX_MAX="$DEX_N"; DEX_WORST="$(basename "$dex"): $DEX_W"; fi
done
[ "$DEX_MAX" -le 255 ] || fail "dex guard: an app method uses $DEX_MAX registers (> 255) — $DEX_WORST"
echo "ok: dex guard — no app method over 255 registers (max $DEX_MAX)"
# (i) Startup gate present — re-grepped here so gate 75 stands
# alone (the load-bearing lines of 74(i); PERMANENT, never
# removed to get a build green).
grep -F 'createAndroidComposeRule<MainActivity>' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest does not load MainActivity — the startup gate is missing"
grep -F 'testDebugUnitTest' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "CI does not run testDebugUnitTest — the startup gate never runs"
echo "ok: startup gate present — Robolectric test loads MainActivity, CI runs testDebugUnitTest"
# (j) Feed byte-identical to 1.0.2 — the feed is OFF by Robert's
# word (fix deferred): the Feed APK shipped with this build must be
# the same bytes as 1.0.2. Re-grepped here so gate 76 stands alone
# (this is the check the P103 brief wrongly placed in gate 74).
if [ -n "${2:-}" ]; then
  FEED_APK="$2"
  FEED_SHA="$(sha256sum "$FEED_APK" | awk '{print $1}')"
  FEED_SIZE="$(stat -c %s "$FEED_APK")"
  [ "$FEED_SHA" = "3de71d16caf7ba9c6edebbc08d86037f13a20eda1f42adb0b0baec2a96710a0e" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: SHA-256 $FEED_SHA"
  [ "$FEED_SIZE" = "2454002" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: size $FEED_SIZE B (want 2454002)"
echo "ok: Feed byte-identical to 1.0.2 (SHA-256 + 2454002 B)"
else
echo "ok: Feed byte-identical check skipped (no Feed APK passed as \$2)"
fi

echo "ALL P105 APK GATES PASSED"

echo "== 77. P106 1.2.0 (D163 rail-off canvas expansion, F23 canvas CANVAS slot, F24-F26 popup cluster, F27/F28 home-menu popup, F29 battery never hides, F30 sweep narrowing, workflow release upload) =="
# Discrimination: MUST fail on the P105 tree/APK and pass on P106.
# (a) Version: the shipped APK must be the P106 build (same BADGING
# captured in gate 10 — re-grepped here so gate 77 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
# (b) Release build: the Otto APK must NOT be debuggable — the
# mirror of the feed gate (which REQUIRES debuggable, because the
# Google app only serves its overlay to debuggable apps). A release
# APK carrying application-debuggable means the workflow still
# builds debug.
if echo "$BADGING" | grep '^application-debuggable$' > /dev/null; then
  fail "the Otto APK is debuggable — the release build still carries application-debuggable"
fi
echo "ok: release build — not debuggable"
# (c) The release build type is signed with the D58 permanent key:
# the env-gated signingConfig mirrors debug exactly (same
# OTTO_KEYSTORE_PATH conditional, same signingConfigs "otto").
# Without it the release APK ships without the permanent key and
# will NOT install over 1.1.0. The cert itself is checked by
# gate 10 (OTTO_CERT_SHA256) on the built APK.
awk '/^        release \{/{p=1} p{print} p && /^        \}/{exit}' "$ROOT/app/build.gradle.kts" > "$WORK/releaseblock.txt"
grep -F 'signingConfig = signingConfigs.getByName("otto")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release build type has no signingConfig — the release APK ships without the D58 permanent key and will not install over 1.1.0"
grep -F 'System.getenv("OTTO_KEYSTORE_PATH")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release signingConfig is not env-gated — the build breaks where the key is absent"
[ "$(grep -F -c 'signingConfig = signingConfigs.getByName("otto")' "$ROOT/app/build.gradle.kts")" = "2" ] \
  || fail "build.gradle.kts does not sign both build types with the otto config — debug and release must mirror"
echo "ok: release build type signed with the D58 key (env-gated, mirrors debug)"
# (d) D163 — rail-off canvas expansion (Robert, 2026-12-06 ~23:17
# EST, APPROVED "I want to do it"; autohide INCLUDED; clock ~10%
# bigger; animation 2026-12-06 20:53-20:55 EST, Robert said
# "Perfect" to both): the canvas widens into the rail's space when
# the rail is off OR auto-hidden, and the clock grows ~10% with it.
# The driver is the SETTING + AUTOHIDE state — NOT the popup-cover
# state (popupCoversRail) and NOT sheetHidesRail: the rail also
# hides transiently when a popup covers the strip or a sheet opens,
# and the canvas must NOT reflow for those. Both values animate on
# the shared 300ms tween, so the clock slide + scale and the canvas
# widening move together, no jumps. The grid keeps its column count;
# the cells widen. Drag math reads the LIVE animated width (the
# canvas measures its own size). Reverses F7 (P102). Device re-test
# (items 12-14) is the proof: rail off, the canvas widens and the
# clock grows; rail back on, both return; a popup over the strip
# does NOT reflow the canvas.
grep -F 'val railExpanded = !settings.railVisible || !railAutohideVisible' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no railExpanded — the D163 driver is not the setting + autohide state"
grep -F 'targetValue = if (railExpanded) 0.0625f else 0.256f' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt canvasEndFrac does not widen to 0.0625f with the rail off — the D163 expansion is not in"
grep -F 'targetValue = if (railExpanded) 1.1f else 1f' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clockScale does not grow to 1.1f with the rail off — the D163 clock growth is not in"
grep -F 'label = "canvasEndPadding"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no canvasEndPadding animation — the D163 widening is not animated"
grep -F 'label = "clockScale"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no clockScale animation — the D163 clock growth is not animated"
grep -F 'end = maxWidth * canvasEndFrac' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt canvas end padding does not follow the animated fraction — the D163 expansion is not wired"
if grep -F 'end = maxWidth * 0.256f' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still has the F7 fixed 0.256f end padding — the D163 expansion is not in"
fi
grep -F 'scaleX = clockScale' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock does not scale with clockScale — the D163 clock growth is not applied"
grep -F 'transformOrigin = TransformOrigin(0f, 0f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock scale does not pivot on the top-start corner — the clock would drift from its centre"
echo "ok: D163 — canvas widens into the rail space (setting + autohide), clock grows ~10%, both on the shared 300ms tween"
# (e) F23 — the D162 canvas still reads the drawer slot (P105 item 1
# FAIL, Robert 2026-12-07 00:03 EST): the slot exists and
# packForSurface CANVAS is correct, but NO call site passed
# IconSurface.CANVAS — resolveDrawerApps resolved every app's icon
# once with DRAWER and the canvas drew that shared bitmap. The fix
# resolves the canvas icons with CANVAS at the point of use (a
# second list in the same LaunchedEffect, under the same keys, so a
# pack change re-resolves the canvas too) and passes the
# canvas-resolved map to HomeCanvas — which fixes every canvas draw
# site (cells + folder previews flow through appsById). The
# per-app refresh and the rename path patch the canvas copy too.
# Device re-test (item 1) is the proof: a canvas pack changes only
# the canvas.
grep -F 'surface: IconSurface = IconSurface.DRAWER' "$ROOT/app/src/main/kotlin/com/otto/launcher/AppResolve.kt" > /dev/null \
  || fail "AppResolve.kt resolveDrawerApps takes no surface — the canvas cannot resolve CANVAS"
grep -F 'resolver.resolveIcon(ComponentName(pkg, cls), systemIcon, surface, 192)' "$ROOT/app/src/main/kotlin/com/otto/launcher/AppResolve.kt" > /dev/null \
  || fail "AppResolve.kt still resolves with a hardcoded surface — the surface parameter is not used"
if grep -F 'resolver.resolveIcon(ComponentName(pkg, cls), systemIcon, IconSurface.DRAWER, 192)' "$ROOT/app/src/main/kotlin/com/otto/launcher/AppResolve.kt" > /dev/null; then
  fail "AppResolve.kt still hardcodes IconSurface.DRAWER — the F23 fix is not in"
fi
grep -F 'resolveDrawerApps(context, iconResolver, labelStore, IconSurface.CANVAS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never resolves a CANVAS list — the canvas still reads the drawer slot"
grep -F 'val canvasAppById = remember(canvasApps)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no canvasAppById — the canvas has no CANVAS-resolved map"
grep -F 'appsById = canvasAppById' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeCanvas still reads appById — the canvas still draws the drawer-resolved bitmap"
grep -F 'iconResolver.resolveIcon(component, systemIcon, IconSurface.CANVAS, 192)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt refreshDrawerAppIcon never patches the canvas copy — a pack change leaves the canvas stale"
echo "ok: F23 — canvas icons resolve with CANVAS (own list, own map, refresh + rename patched)"
# (f) F24 + F25 + F26 — the popup cluster (Robert, 2026-12-07 00:09
# EST). F24: the App drawer dock popup shifts slightly left — the
# centre dock tile's popup opens rightward onto the rail strip, so
# the CENTRE slot opens leftward and clears the strip (the rail +
# bubbles stay visible). F25: popup content delay — shortcuts load
# via loadAppShortcuts in a LaunchedEffect + Dispatchers.IO AFTER
# the shell composes, so the contents arrive a beat late; the
# long-press preloads them into a cache and all three menus read
# the cache first. F26: the dock never hides for floating popups —
# the Dock gate reads the sheet-only set now (fullBleedSheetOpen
# minus the floating popups and the home menu); it still hides for
# full-bleed sheets (D105). P107 (F39): the bubbles' visible gate
# reads sheetOnlyOpen + the explicit canvas/folder terms — a rail
# popup leaves the pills visible; a canvas popup still hides them.
grep -F 'openLeftward = slot == AssignmentSlots.CENTRE' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt centre dock popup does not open leftward — the F24 shift is not in"
grep -F 'openLeftward = openLeftward' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DockSlotMenu never passes openLeftward to the shell — the F24 shift is not wired"
grep -F 'fun preloadAppShortcuts(context: Context, app: DrawerApp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no preloadAppShortcuts — the F25 preload is not in"
[ "$(grep -F -c 'preloadAppShortcuts(context, app)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "3" ] \
  || fail "HomeScreen.kt does not preload at all three long-press sites — the F25 preload is incomplete"
grep -F 'cachedAppShortcuts(app)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "the drawer menu never reads the shortcut cache — its contents still load after the shell"
grep -F 'cachedAppShortcuts(it)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "the canvas menu never reads the shortcut cache — its contents still load after the shell"
grep -F 'assignedApp?.let { cachedAppShortcuts(it) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "the dock menu never reads the shortcut cache — its contents still load after the shell"
grep -F 'val sheetOnlyOpen = pickerSlot != null ||' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no sheetOnlyOpen — the F26 dock gate is not split out"
grep -F 'if (!sheetOnlyOpen && !feedSettled)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt Dock gate does not read sheetOnlyOpen — the dock still hides for floating popups"
if grep -F 'if (!fullBleedSheetOpen && !feedSettled)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt Dock gate still reads fullBleedSheetOpen — the F26 split is not in"
fi
grep -F 'visible = !(sheetOnlyOpen || drawerOpen || settingsOpen || renameApp != null || popupCoversRail || canvasFolderItem != null || canvasMenuItem != null && popupCoversBubbles),' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt bubbles visible gate is not the F39/F53/F55 form — a rail popup still hides the pills"
echo "ok: F24/F25/F26 — centre dock popup opens left, shortcuts preloaded + cache-first in all three menus, dock hides only for sheets"
# (g) F27 + F28 — the home menu becomes a floating popup (Robert,
# 2026-12-07 00:11 EST). F27: the Home menu (Settings / Add app /
# Add widget / Lock layout) was a full-bleed bottom sheet; it is a
# FloatingMenuShell now, anchored left of the press, vertically
# centred, clamped inside the screen — the same placement the other
# floating menus use, so it never covers the rail strip. Both
# long-press paths capture the press Offset (wallpaper detector in
# root coordinates, canvas detector converted via
# canvasCoords.localToRoot). F28: when the layout is locked the Add
# app / Add widget rows hide — the lock row stays, so the menu is
# still the way back out of a locked layout.
grep -F 'fun HomeMenuPopup(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null \
  || fail "HomeMenu.kt has no HomeMenuPopup — the F27 popup is not in"
grep -F 'HomeMenuPopup(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never opens HomeMenuPopup — the home menu is still a sheet"
if grep -rF 'HomeMenuSheet' "$ROOT/app/src/main/kotlin" > /dev/null; then
  fail "HomeMenuSheet is still referenced — the F27 sheet is not gone"
fi
grep -F 'openLeftward = true' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null \
  || fail "HomeMenuPopup does not open leftward — the menu could still cover the rail strip"
grep -F 'onEmptyCanvasLongPress: (Offset) -> Unit' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt onEmptyCanvasLongPress takes no offset — the F27 anchor has nothing to anchor to"
grep -F 'onEmptyCanvasLongPress(offset)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never passes the press offset — the F27 anchor is not threaded"
[ "$(grep -F -c 'homeMenuAnchor = IntRect(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "2" ] \
  || fail "HomeScreen.kt does not capture the press anchor in both long-press paths — the F27 anchor is incomplete"
grep -F 'anchor = homeMenuAnchor' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeMenuPopup gets no anchor — the menu cannot place itself at the press"
grep -F 'if (!layoutLocked) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null \
  || fail "HomeMenu.kt never hides rows when locked — the F28 lock rule is not in"
grep -F 'label = "Add app"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null \
  || fail "HomeMenu.kt lost the Add app row — the F28 wrap removed it instead of gating it"
echo "ok: F27/F28 — home menu is a leftward floating popup anchored at the press; Add app/widget hide when locked"
# (h) F29 — the battery bubble never hides (Robert, 2026-12-07
# 00:12 EST, rule). Supersedes F21 for the battery only; the signal
# group + notification pill still follow F21. The battery is drawn
# BEFORE the early return (its own dependencies hoisted above it),
# so it stays on screen whenever a popup or sheet covers the group
# and the pill. P107 (F39) changes the HomeScreen visible
# expression deliberately (sheetOnlyOpen + canvas/folder terms)
# so a rail popup leaves the pills visible; the battery
# structure (drawn before the early return) is untouched.
BATTERY_LINE=$(grep -n '(1) The battery bubble' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" | head -1 | cut -d: -f1)
RETURN_LINE=$(grep -n 'if (!visible) return' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" | head -1 | cut -d: -f1)
GROUP_LINE=$(grep -n '(2) The signal bubble' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" | head -1 | cut -d: -f1)
[ -n "$BATTERY_LINE" ] && [ -n "$RETURN_LINE" ] && [ -n "$GROUP_LINE" ] \
  || fail "StatusBubbles.kt is missing the battery / early-return / group markers — the F29 structure is not in"
[ "$BATTERY_LINE" -lt "$RETURN_LINE" ] \
  || fail "StatusBubbles.kt battery bubble is not drawn before the early return — the battery still hides (F29)"
[ "$RETURN_LINE" -lt "$GROUP_LINE" ] \
  || fail "StatusBubbles.kt signal group is not drawn after the early return — the group no longer hides (F21)"
grep -F 'visible = !(sheetOnlyOpen || drawerOpen || settingsOpen || renameApp != null || popupCoversRail || canvasFolderItem != null || canvasMenuItem != null && popupCoversBubbles),' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt visible expression is not the F39/F53/F55 form — the F39 fix is not in"
echo "ok: F29 — battery drawn before the early return (never hides); group + pill still gated"
# (i) F30 — the sweep band still visible mid-turn (Robert,
# P107 (F40): the sweep overlay is REMOVED — the assertions below are absence checks now.
# 2026-12-07 00:14 EST, P105 item 4 PARTIAL PASS: "Still there's
# thinner and almost gone."): peak 0.02 -> 0.01, half-width 3% ->
# 2%. The turn itself (rotation/scale/fade, dip 16dp, hinge) is
# untouched. Static gates cannot prove a band is gone — the device
# re-test (item 4, same swipe as the F22 video, recorded) is the
# proof.
if grep -F 'val sweepAlpha = 0.01f * sweepSin * sweepSin * sweepSin * sweepSin' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep alpha — the F40 removal is incomplete"
fi
if grep -F 'val sweepHalfWidth = sweepBasisPx * 0.02f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep half-width — the F40 removal is incomplete"
fi
if grep -F 'val sweepAlpha = 0.02f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the 0.02 sweep peak — the F30 narrowing is not complete"
fi
if grep -F 'val sweepCentreX = canvasSize.width * turnFrac' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the sweep centre — the F40 removal is incomplete"
fi
if grep -F '// P106 (F30):' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has the F30 sweep comment — the F40 removal is incomplete"
fi
echo "ok: F30 — sweep removed (F40); the turn is untouched"
# (j) Dex guard + startup gate + Feed byte-identical — re-grepped
# here so gate 77 stands alone (the (h2)/(i) pattern from gate 74;
# PERMANENT, never removed to get a build green).
DEXDUMP="$(ls "$ANDROID_HOME"/build-tools/*/dexdump 2>/dev/null | sort -V | tail -1)"
[ -n "$DEXDUMP" ] || fail "dexdump not found under \$ANDROID_HOME/build-tools"
DEX_MAX=0
DEX_WORST=""
for dex in "$WORK"/classes*.dex; do
  DEX_OUT="$("$DEXDUMP" -d "$dex" 2>/dev/null | awk '
    /Class descriptor/ { cls=$0; f = (cls ~ /Lcom\/otto\/launcher\//); meth="" }
    f && /name[ ]+: / { meth=$0 }
    f && /registers[ ]+: [0-9]+/ { n=$3+0; if (n > max) { max=n; worst=cls " :: " meth } }
    END { print max+0; print worst }')"
  DEX_N="$(echo "$DEX_OUT" | head -1)"
  DEX_W="$(echo "$DEX_OUT" | tail -1)"
  if [ "$DEX_N" -gt "$DEX_MAX" ]; then DEX_MAX="$DEX_N"; DEX_WORST="$(basename "$dex"): $DEX_W"; fi
done
[ "$DEX_MAX" -le 255 ] || fail "dex guard: an app method uses $DEX_MAX registers (> 255) — $DEX_WORST"
echo "ok: dex guard — no app method over 255 registers (max $DEX_MAX)"
grep -F 'createAndroidComposeRule<MainActivity>' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest does not load MainActivity — the startup gate is missing"
grep -F 'testDebugUnitTest' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "CI does not run testDebugUnitTest — the startup gate never runs"
echo "ok: startup gate present — Robolectric test loads MainActivity, CI runs testDebugUnitTest"
if [ -n "${2:-}" ]; then
  FEED_APK="$2"
  FEED_SHA="$(sha256sum "$FEED_APK" | awk '{print $1}')"
  FEED_SIZE="$(stat -c %s "$FEED_APK")"
  [ "$FEED_SHA" = "3de71d16caf7ba9c6edebbc08d86037f13a20eda1f42adb0b0baec2a96710a0e" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: SHA-256 $FEED_SHA"
  [ "$FEED_SIZE" = "2454002" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: size $FEED_SIZE B (want 2454002)"
echo "ok: Feed byte-identical to 1.0.2 (SHA-256 + 2454002 B)"
else
echo "ok: Feed byte-identical check skipped (no Feed APK passed as \$2)"
fi
# (k) Workflow release upload (Robert, 2026-12-07 00:36 EST): the
# workflow itself uploads both APKs to the draft release — the tag
# ref is created by the early "Create release tag" step right after
# checkout (P106 push 6; the create command does not create it, and
# creating it in the release step raced the release service — P106
# push 5). ONE release step at the END of the
# build job, push-only, with contents: write on the job token; the
# step deletes any previous draft for the tag (so the tag and the
# assets agree across multiple pushes) and creates the draft with
# both APKs. DRAFT ONLY — publish stays Robert's release gate. The
# draft itself is verified by tag after CI goes green (draft true,
# tag -> tip commit, both assets exact sizes + SHAs, body with both
# SHAs + the ## sections) — that check lives in the coordinator's
# verification, not here.
grep -F 'contents: write' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no contents: write — the release step cannot create the draft"
grep -F 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no release-upload step — the workflow does not upload to the draft"
grep -F "if: github.event_name == 'push'" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step has no push-only gate — PRs would create releases"
grep -F 'GH_TOKEN: ${{ github.token }}' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step has no GH_TOKEN — gh cannot authenticate"
grep -F 'gh release delete' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never deletes the previous draft — the tag and assets could disagree across pushes"
grep -F 'gh release create' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never creates the draft — the workflow uploads nothing"
# P106 push 6: the tag ref is created by an EARLY step ("Create
# release tag", right after checkout), not in the release step —
# push 5 created it ~0.2s before the release create and the
# release service had not seen it yet, so the draft was created
# untagged (no link to the tag, by-tag lookup 404). The release
# step must NOT delete the tag and must verify the tag points at
# this push before creating the release.
grep -F 'name: Create release tag' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no early tag-creation step — the release step would race the release service (P106 push 5)"
TAGSTEP_LINE=$(grep -n 'name: Create release tag' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
RELSTEP_LINE=$(grep -n 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
[ "$TAGSTEP_LINE" -lt "$RELSTEP_LINE" ] \
  || fail "android.yml tag-creation step is not before the release step — the tag would not be visible in time"
grep -F 'gh api "repos/$GITHUB_REPOSITORY/git/refs"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml never creates the tag ref via the git-refs API — the draft would be untagged"
grep -F 'ref="refs/tags/$TAG"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml tag creation does not target refs/tags/\$TAG — the tag would be wrong"
grep -F 'sha="$GITHUB_SHA"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml tag creation is not anchored at \$GITHUB_SHA — the tag could point at the wrong commit"
if grep -F -q -- '--cleanup-tag' "$ROOT/.github/workflows/android.yml"; then
  fail "android.yml still uses --cleanup-tag in the release step — it would delete the tag the early step created"
fi
grep -F "TAG_SHA=\$(gh api" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not verify the tag points at this push before creating the release"
grep -F -- '--draft' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not create a DRAFT — it would publish"
grep -F 'app/build/outputs/apk/release/app-release.apk' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never uploads the Otto APK — the draft would have no release build"
grep -F 'otto-feed/build/outputs/apk/debug/otto-feed-debug.apk' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never uploads the Feed APK — the draft would have no Feed build"
grep -F "VERSION=\$(grep -m1 'versionName = ' app/build.gradle.kts | awk -F'\"' '{print \$2}')" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not read the version from build.gradle.kts — the tag could be wrong"
REL_LINE=$(grep -n 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
FEED_UPLOAD_LINE=$(grep -n 'name: Upload Otto Feed companion APK' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
[ "$REL_LINE" -gt "$FEED_UPLOAD_LINE" ] \
  || fail "android.yml release step is not after the artifact uploads — it is not the last step"
echo "ok: workflow release upload — draft-only, push-only, both APKs, delete+recreate, last step"
# (l) F31 — canvas page indicator sits slightly lower (Robert,
# 2026-12-07 01:02 EST): the indicator Popup's offset is 5dp, not
# 8dp, and the canvas bottom padding is the rail-independent fixed
# fraction, so the nudge holds with the rail on and off (D163 only
# animates the END padding).
grep -F '5.dp.roundToPx()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt indicator offset is not 5dp — F31 nudge missing"
grep -F '8.dp.roundToPx()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  && fail "Canvas.kt still has an 8dp indicator offset — F31 nudge not applied"
grep -F 'P106 (F31):' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no F31 comment on the indicator"
grep -F 'bottom = maxHeight * 0.195f' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt canvas bottom padding changed — the F31 nudge is no longer rail-independent"
echo "ok: F31 — page indicator 5dp above the canvas bottom (was 8dp), rail-independent"
# (m) F32 — swiping between pages never opens the popup (Robert,
# 2026-12-07 01:02 EST): the four cell sites use the slop-aware
# canvasItemGestures, not combinedClickable; the helper cancels the
# pending long-press on touch-slop breach and claims the down (P107,
# F36 — the way combinedClickable did) but never consumes the moves,
# so the pager takes the swipe and the move-drag detectors take a
# drag exactly as before (D123/D126, F18, D90 untouched). The
# widget frame already cancels on slop breach explicitly — no
# change there, and its cancellation must still be present. P107
# (F41): both long-press paths hold the standard timeout + 100 ms.
grep -F 'private fun Modifier.canvasItemGestures(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no canvasItemGestures — F32 detector missing"
[ "$(grep -c 'else Modifier.canvasItemGestures(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")" -eq 4 ] \
  || fail "Canvas.kt does not use canvasItemGestures at all four cell sites"
grep -F 'combinedClickable(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  && fail "Canvas.kt still uses combinedClickable on a cell — F32 not applied at every site"
grep -F '.getDistance() > slop' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt helper has no slop-breach cancellation — F32 does not cancel the long-press on a swipe"
grep -F 'removeCallbacks(longPressRunnable)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame lost its slop cancellation — F32 must not touch the widget frame"
grep -F 'down.consume()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector never claims the down — the ancestor still wins the race (F36)"
grep -F 'if (change.position == change.previousPosition && change.pressed) continue' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector has no re-delivered-down skip — the consumed down still cancels the gesture (F36)"
grep -F 'private const val LONG_PRESS_EXTRA_MS = 100L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no shared long-press extra — the F41 longer hold is not in"
grep -F 'withTimeout(viewConfiguration.longPressTimeoutMillis + LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector does not use the longer hold — slow swipes still fire the app popup (F41)"
grep -F 'postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong() + WIDGET_LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame does not use the longer hold — slow swipes still fire the widget popup (F41)"
echo "ok: F32 — slop-aware cell gestures at all four sites, no combinedClickable left, widget frame slop check intact; F36 claims the down, F41 holds +100 ms on both paths"
# (n) F33 — widget configure activity (Robert, 2026-12-07 01:35 EST):
# after a bind succeeds (both branches) a provider with a configure
# activity gets its settings opened before the widget is placed;
# the widget lands only on RESULT_OK, and a cancel deletes the
# allocated id so nothing leaks and no empty widget lands.
# Already-placed widgets get a Settings row in the canvas menu
# (only when the provider declares configure). BIND_APPWIDGET is
# NOT declared — a signature permission Otto cannot hold; the
# ACTION_APPWIDGET_BIND flow is correct as-is.
grep -F 'ACTION_APPWIDGET_CONFIGURE' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never launches ACTION_APPWIDGET_CONFIGURE — F33 configure step missing"
grep -F 'info.configure' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never checks info.configure — F33 would open settings for widgets that have none"
grep -F 'val widgetConfigureLauncher' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no widgetConfigureLauncher — F33 result handling missing"
grep -F 'fun maybeConfigureWidget(widgetId: Int, info: AppWidgetProviderInfo)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no maybeConfigureWidget — F33 does not gate placement on configure"
[ "$(grep -c 'maybeConfigureWidget(id, info)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" -eq 2 ] \
  || fail "maybeConfigureWidget is not called from both bind branches — F33 covers only one path"
if ! sed -n '/val widgetConfigureLauncher/,/^        }$/p' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" | grep -F 'deleteAppWidgetId' > /dev/null; then
  fail "widgetConfigureLauncher never deletes the id on cancel — F33 would leak the id"
fi
grep -F 'if (item.kind == "widget" && widgetHasConfigure)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt Settings row is not gated on widget + configure — F33 would offer Settings on apps or unconfigurable widgets"
grep -F 'label = "Settings"' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no Settings row — F33 re-configure path missing"
if grep -q 'BIND_APPWIDGET' "$ROOT/app/src/main/AndroidManifest.xml"; then
  fail "AndroidManifest declares BIND_APPWIDGET — a signature permission Otto cannot hold (F33)"
fi
echo "ok: F33 — configure activity opens after bind (both branches), place only on RESULT_OK, cancel deletes the id, Settings row in the widget menu"

echo "== 78. P107 1.2.1 (F34 adjacent-page bleed, F35 clock slide, F36/F41 canvas gestures, F37 centre dock popup, F38 clock menu popup, F39 rail popup bubbles, F40 sweep removal, D17 dock haptics/sound regrouping, workflow release upload) =="
# Discrimination: MUST fail on the P106 tree/APK and pass on P107.
# (a) Version: the shipped APK must be the P107 build (same BADGING
# captured in gate 10 — re-grepped here so gate 78 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
# (b) Release build: the Otto APK must NOT be debuggable — the
# mirror of the feed gate (which REQUIRES debuggable, because the
# Google app only serves its overlay to debuggable apps). A release
# APK carrying application-debuggable means the workflow still
# builds debug.
if echo "$BADGING" | grep '^application-debuggable$' > /dev/null; then
  fail "the Otto APK is debuggable — the release build still carries application-debuggable"
fi
echo "ok: release build — not debuggable"
# (c) The release build type is signed with the D58 permanent key:
# the env-gated signingConfig mirrors debug exactly (same
# OTTO_KEYSTORE_PATH conditional, same signingConfigs "otto").
# Without it the release APK ships without the permanent key and
# will NOT install over 1.2.0. The cert itself is checked by
# gate 10 (OTTO_CERT_SHA256) on the built APK.
awk '/^        release \{/{p=1} p{print} p && /^        \}/{exit}' "$ROOT/app/build.gradle.kts" > "$WORK/releaseblock.txt"
grep -F 'signingConfig = signingConfigs.getByName("otto")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release build type has no signingConfig — the release APK ships without the D58 permanent key and will not install over 1.2.0"
grep -F 'System.getenv("OTTO_KEYSTORE_PATH")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release signingConfig is not env-gated — the build breaks where the key is absent"
[ "$(grep -F -c 'signingConfig = signingConfigs.getByName("otto")' "$ROOT/app/build.gradle.kts")" = "2" ] \
  || fail "build.gradle.kts does not sign both build types with the otto config — debug and release must mirror"
echo "ok: release build type signed with the D58 key (env-gated, mirrors debug)"
# (d) F34 — settled-away page fades out over the last 5% of travel.
grep -F 'val restFade = 1f - ((absOffset - 0.95f) / 0.05f).coerceIn(0f, 1f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no F34 rest fade — the settled-away page still paints its sliver"
grep -F 'alpha = (1f - 0.3f * absOffset) * restFade' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt page alpha does not apply the rest fade — the F34 fix is not wired"
grep -F 'rotationY = (-35f * pageOffset * sqrt(absOffset)).coerceIn(-30f, 30f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt lost the -35 degree turn — the F34 fix broke the turn"
grep -F 'translationY = dipPx * sin(absOffset * PI).toFloat()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt lost the page dip — the F34 fix broke the turn"
grep -F 'beyondViewportPageCount = 1' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt lost beyondViewportPageCount — the overview can no longer snapshot page 2 (D118)"
echo "ok: F34 — settled-away page fades out over the last 5% of travel; turn, dip, hinge, D118 untouched"
# (e) F35/F42 — clock slide, centred form: the clock's centre lands
# on the wider canvas's centre, derived from the measured clock
# width on the shared 300ms tween, grows ~10%, replacement centres
# too. (P108 rewrites the P107 half-freed-width slide; 78(e)
# asserts the same literals as 79(d) so gate 78 stands alone on
# the new tree.)
grep -F 'val clockExpandFrac = ((0.256f - canvasEndFrac) / (0.256f - 0.0625f)).coerceIn(0f, 1f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no clockExpandFrac — the F42 centred slide is not derived from the canvas tween"
grep -F 'clockExpandFrac * (maxWidthPx * 0.5f - clockAnchorPx - clockSlotSizePx.width * clockScale / 2f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock slide is not derived from the measured clock width — the F42 fix is not in"
grep -F 'clockExpandFrac * (maxWidthPx * 0.5f - clockAnchorPx - clockSlotSizePx.width / 2f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt replacement slide is not derived from the measured clock width — the F42 fix is incomplete"
grep -F 'translationX = clockSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock never translates — the F42 slide is not applied"
[ "$(grep -F -c 'translationX = clockSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "1" ] \
  || fail "HomeScreen.kt clock slide count is not 1 — the F42 slide is wired to the wrong site"
grep -F 'translationX = clockReplacementSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt replacement never translates — the F42 slide is not applied to the replacement"
if grep -F 'val clockSlidePx = (0.256f - canvasEndFrac) * 0.5f * with(density) { maxWidth.toPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still has the P107 half-freed-width slide — the F42 fix is not in"
fi
grep -F 'label = "clockScale"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt lost the clockScale animation — the F42 fix broke the D163 growth"
grep -F 'scaleX = clockScale' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock does not scale with clockScale — the F42 fix broke the D163 growth"
grep -F 'transformOrigin = TransformOrigin(0f, 0f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock scale does not pivot on the top-start corner — the clock would drift from its centre"
echo "ok: F35/F42 — clock centres on the wider canvas from its measured width, grows ~10%, replacement centres too"
# (f) F36 — cell claims the down, skips its re-delivery, all four
# sites on the slop-aware detector.
grep -F 'down.consume()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector never claims the down — the ancestor still wins the race (F36)"
grep -F 'if (change.position == change.previousPosition && change.pressed) continue' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector has no re-delivered-down skip — the consumed down still cancels the gesture (F36)"
[ "$(grep -F -c 'else Modifier.canvasItemGestures(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")" = "4" ] \
  || fail "Canvas.kt does not use canvasItemGestures at all four cell sites — the F36 fix is incomplete"
grep -F 'combinedClickable(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  && fail "Canvas.kt still uses combinedClickable on a cell — the F36 fix regressed to the old detector"
echo "ok: F36 — cell claims the down, skips its re-delivery, all four sites on the slop-aware detector"
# (g) F37 — openLeftward clamps left when the menu does not fit;
# centre popup clears the rail strip.
grep -F 'if (x < marginPx) x = marginPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt openLeftward still falls back right — the centre popup still covers the rail (F37)"
if grep -F 'x = anchor.right + gapPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null; then
  fail "DrawerAppMenu.kt still has the rightward fallback — the F37 fix is incomplete"
fi
grep -F 'openLeftward = slot == AssignmentSlots.CENTRE' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt centre dock popup does not open leftward — the F24 wiring is gone"
echo "ok: F37 — openLeftward clamps left when the menu does not fit; centre popup clears the rail strip"
# (h) F38 — clock menu is a leftward floating popup anchored at the
# clock; same rows; dock/rail stay.
grep -F 'fun ClockMenuPopup(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null \
  || fail "HomeMenu.kt has no ClockMenuPopup — the F38 popup is not in"
grep -F 'ClockMenuPopup(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never opens ClockMenuPopup — the clock menu is still a sheet"
if grep -F 'FrostedSheet(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" | grep -q 'clockMenuOpen'; then
  fail "HomeScreen.kt clock menu is still a FrostedSheet — the F38 conversion is incomplete"
fi
grep -F 'openLeftward = true' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null \
  || fail "ClockMenuPopup does not open leftward — the menu could still cover the rail strip"
grep -F 'label = if (isReplacement) "Restore clock" else "Replace with widget…"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null \
  || fail "ClockMenuPopup lost a row — the F38 conversion dropped an action"
if grep -F 'widgetPickerOpen || clockMenuOpen' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt sheet sets still contain clockMenuOpen — the dock/rail still hide for a floating popup (F38)"
fi
echo "ok: F38 — clock menu is a leftward floating popup anchored at the clock; same rows; dock/rail stay"
# (i) F39 — bubbles hide for sheets/drawer/Settings/rename and for a
# popup only when it covers the rail strip; battery never hides.
# (Corrected per the P107 F39 addendum — the bubbles' visible gate
# reads sheetOnlyOpen + the explicit canvas/folder terms.)
grep -F 'visible = !(sheetOnlyOpen || drawerOpen || settingsOpen || renameApp != null || popupCoversRail || canvasFolderItem != null || canvasMenuItem != null && popupCoversBubbles),' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt bubbles still read fullBleedSheetOpen — any rail popup still hides the pills (F39)"
if grep -F 'visible = !(fullBleedSheetOpen || drawerOpen || settingsOpen || renameApp != null || popupCoversRail),' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt bubbles still use the old visible expression — the F39 fix is incomplete"
fi
BATTERY_LINE=$(grep -n '(1) The battery bubble' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" | head -1 | cut -d: -f1)
RETURN_LINE=$(grep -n 'if (!visible) return' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" | head -1 | cut -d: -f1)
GROUP_LINE=$(grep -n '(2) The signal bubble' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" | head -1 | cut -d: -f1)
[ -n "$BATTERY_LINE" ] && [ -n "$RETURN_LINE" ] && [ -n "$GROUP_LINE" ] \
  || fail "StatusBubbles.kt is missing the battery / early-return / group markers — the F29 structure is not in"
[ "$BATTERY_LINE" -lt "$RETURN_LINE" ] \
  || fail "StatusBubbles.kt battery bubble is not drawn before the early return — the battery still hides (F29)"
[ "$RETURN_LINE" -lt "$GROUP_LINE" ] \
  || fail "StatusBubbles.kt signal group is not drawn after the early return — the group no longer hides (F21)"
echo "ok: F39 — bubbles hide for sheets/drawer/Settings/rename and for a popup only when it covers the rail strip; battery never hides"
# (j) F40 — sweep overlay removed entirely; turn, dip, hinge
# untouched. Any sweep literal left in Canvas.kt fails the gate.
if grep -q 'sweepAlpha\|sweepHalfWidth\|sweepSin\|sweepCentreX\|sweepBasisPx\|linearGradient\|colorStops' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt"; then
  fail "Canvas.kt still contains a sweep literal — the F40 removal is incomplete"
fi
grep -F 'screenWidthPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  && fail "Canvas.kt still takes screenWidthPx — the F40 cleanup left the sweep parameter"
grep -F 'screenWidthPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  && fail "HomeScreen.kt still passes screenWidthPx — the F40 cleanup left the sweep argument"
grep -F 'rotationY = (-35f * pageOffset * sqrt(absOffset)).coerceIn(-30f, 30f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt lost the turn — the F40 removal cut too deep"
echo "ok: F40 — sweep overlay removed entirely; turn, dip, hinge untouched"
# (k) F41 — both long-press paths hold the standard timeout + 100 ms;
# slop cancellation kept on both.
grep -F 'private const val LONG_PRESS_EXTRA_MS = 100L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no shared long-press extra — the F41 longer hold is not in"
grep -F 'withTimeout(viewConfiguration.longPressTimeoutMillis + LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector does not use the longer hold — slow swipes still fire the app popup (F41)"
grep -F 'postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong() + WIDGET_LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame does not use the longer hold — slow swipes still fire the widget popup (F41)"
grep -F 'removeCallbacks(longPressRunnable)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame lost its slop cancellation — the F41 fix removed the fast-swipe guard"
grep -F '.getDistance() > slop' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell helper lost its slop-breach cancellation — the F41 fix removed the fast-swipe guard"
echo "ok: F41 — both long-press paths hold the standard timeout + 100 ms; slop cancellation kept on both"
# (l) D17 — Talk+empty share one click, softkeys share one, centre
# keeps its own; split filter (body ~2 kHz, snap ~5.5 kHz);
# MASTER_GAIN 0.12. (P108 F44 splits the P107 single 2.5 kHz
# low-pass; 78(l) asserts the same split constants as 79(g).)
grep -F 'private const val BODY_CUTOFF_HZ = 2000.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt has no split body filter — the F44 filter split is not in"
grep -F 'private const val SNAP_CUTOFF_HZ = 5500.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt has no split snap filter — the F44 filter split is not in"
if grep -F 'private const val FILTER_CUTOFF_HZ = 2500.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null; then
  fail "ClickSounds.kt still has the single 2.5 kHz filter — the F44 filter split is incomplete"
fi
grep -F 'MASTER_GAIN = 0.12f' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt MASTER_GAIN is not 0.12 — the D17 level change is not in"
if grep -q 'EMPTY_PRESS_UNSET\|EMPTY_PRESS_SET\|EMPTY_RELEASE_UNSET\|EMPTY_RELEASE_SET' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt"; then
  fail "ClickSounds.kt / Haptics.kt still have empty-pill rows — the unset/set distinction is not gone (D17)"
fi
grep -F 'pressEffect = HapticEffect.TALK_PRESS' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt empty pill does not share Talk's haptics — the D17 regrouping is not wired"
grep -F 'CENTRE_PRESS' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt lost CENTRE_PRESS — the D17 regrouping removed the centre's unique sound"
grep -F 'SOFTKEY_PRESS' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt lost SOFTKEY_PRESS — the D17 regrouping removed the softkey group"
echo "ok: D17 — Talk+empty share one click, softkeys share one, centre keeps its own; split filter; MASTER_GAIN 0.12"
# (m) Dex guard + startup gate — re-grepped here so gate 78 stands
# alone (PERMANENT, never removed to get a build green).
DEXDUMP="$(ls "$ANDROID_HOME"/build-tools/*/dexdump 2>/dev/null | sort -V | tail -1)"
[ -n "$DEXDUMP" ] || fail "dexdump not found under \$ANDROID_HOME/build-tools"
DEX_MAX=0
DEX_WORST=""
for dex in "$WORK"/classes*.dex; do
  DEX_OUT="$("$DEXDUMP" -d "$dex" 2>/dev/null | awk '
    /Class descriptor/ { cls=$0; f = (cls ~ /Lcom\/otto\/launcher\//); meth="" }
    f && /name[ ]+: / { meth=$0 }
    f && /registers[ ]+: [0-9]+/ { n=$3+0; if (n > max) { max=n; worst=cls " :: " meth } }
    END { print max+0; print worst }')"
  DEX_N="$(echo "$DEX_OUT" | head -1)"
  DEX_W="$(echo "$DEX_OUT" | tail -1)"
  if [ "$DEX_N" -gt "$DEX_MAX" ]; then DEX_MAX="$DEX_N"; DEX_WORST="$(basename "$dex"): $DEX_W"; fi
done
[ "$DEX_MAX" -le 255 ] || fail "dex guard: an app method uses $DEX_MAX registers (> 255) — $DEX_WORST"
echo "ok: dex guard — no app method over 255 registers (max $DEX_MAX)"
grep -F 'createAndroidComposeRule<MainActivity>' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest does not load MainActivity — the startup gate is missing"
grep -F 'testDebugUnitTest' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "CI does not run testDebugUnitTest — the startup gate never runs"
echo "ok: startup gate present — Robolectric test loads MainActivity, CI runs testDebugUnitTest"
# (n) Feed byte-identical 1.0.2 — re-grepped here so gate 78 stands
# alone. No feed code changes in this build.
if [ -n "${2:-}" ]; then
  FEED_APK="$2"
  FEED_SHA="$(sha256sum "$FEED_APK" | awk '{print $1}')"
  FEED_SIZE="$(stat -c %s "$FEED_APK")"
  [ "$FEED_SHA" = "3de71d16caf7ba9c6edebbc08d86037f13a20eda1f42adb0b0baec2a96710a0e" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: SHA-256 $FEED_SHA"
  [ "$FEED_SIZE" = "2454002" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: size $FEED_SIZE B (want 2454002)"
echo "ok: Feed byte-identical to 1.0.2 (SHA-256 + 2454002 B)"
else
echo "ok: Feed byte-identical check skipped (no Feed APK passed as \$2)"
fi
# (o) Workflow release upload — copied from gate 77(k) verbatim
# (Robert, 2026-12-07 00:36 EST): the workflow itself uploads both
# APKs to the draft release — the tag ref is created by the early
# "Create release tag" step right after checkout (P106 push 6; the
# create command does not create it, and creating it in the release
# step raced the release service — P106 push 5). ONE release step
# at the END of the build job, push-only, with contents: write on
# the job token; the step deletes any previous draft for the tag
# (so the tag and the assets agree across multiple pushes) and
# creates the draft with both APKs. DRAFT ONLY — publish stays
# Robert's release gate. The draft itself is verified by tag after
# CI goes green (draft true, tag -> tip commit, both assets exact
# sizes + SHAs, body with both SHAs + the ## sections) — that
# check lives in the coordinator's verification, not here.
grep -F 'contents: write' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no contents: write — the release step cannot create the draft"
grep -F 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no release-upload step — the workflow does not upload to the draft"
grep -F "if: github.event_name == 'push'" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step has no push-only gate — PRs would create releases"
grep -F 'GH_TOKEN: ${{ github.token }}' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step has no GH_TOKEN — gh cannot authenticate"
grep -F 'gh release delete' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never deletes the previous draft — the tag and assets could disagree across pushes"
grep -F 'gh release create' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never creates the draft — the workflow uploads nothing"
# P106 push 6: the tag ref is created by an EARLY step ("Create
# release tag", right after checkout), not in the release step —
# push 5 created it ~0.2s before the release create and the
# release service had not seen it yet, so the draft was created
# untagged (no link to the tag, by-tag lookup 404). The release
# step must NOT delete the tag and must verify the tag points at
# this push before creating the release.
grep -F 'name: Create release tag' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no early tag-creation step — the release step would race the release service (P106 push 5)"
TAGSTEP_LINE=$(grep -n 'name: Create release tag' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
RELSTEP_LINE=$(grep -n 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
[ "$TAGSTEP_LINE" -lt "$RELSTEP_LINE" ] \
  || fail "android.yml tag-creation step is not before the release step — the tag would not be visible in time"
grep -F 'gh api "repos/$GITHUB_REPOSITORY/git/refs"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml never creates the tag ref via the git-refs API — the draft would be untagged"
grep -F 'ref="refs/tags/$TAG"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml tag creation does not target refs/tags/\$TAG — the tag would be wrong"
grep -F 'sha="$GITHUB_SHA"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml tag creation is not anchored at \$GITHUB_SHA — the tag could point at the wrong commit"
if grep -F -q -- '--cleanup-tag' "$ROOT/.github/workflows/android.yml"; then
  fail "android.yml still uses --cleanup-tag in the release step — it would delete the tag the early step created"
fi
grep -F "TAG_SHA=\$(gh api" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not verify the tag points at this push before creating the release"
grep -F -- '--draft' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not create a DRAFT — it would publish"
grep -F 'app/build/outputs/apk/release/app-release.apk' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never uploads the Otto APK — the draft would have no release build"
grep -F 'otto-feed/build/outputs/apk/debug/otto-feed-debug.apk' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never uploads the Feed APK — the draft would have no Feed build"
grep -F "VERSION=\$(grep -m1 'versionName = ' app/build.gradle.kts | awk -F'\"' '{print \$2}')" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not read the version from build.gradle.kts — the tag could be wrong"
REL_LINE=$(grep -n 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
FEED_UPLOAD_LINE=$(grep -n 'name: Upload Otto Feed companion APK' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
[ "$REL_LINE" -gt "$FEED_UPLOAD_LINE" ] \
  || fail "android.yml release step is not after the artifact uploads — it is not the last step"
echo "ok: workflow release upload — draft-only, push-only, both APKs, delete+recreate, last step"
# (p) Item-13 regression — canvas move/drag, snap, refused drop
# keeps the editor open + pager returns to the edit-start page.
# Move-drag rework (gate 51(d), items 10/14): swap on leaving an
# occupied cell, folder only on the drop, full-page drop refused
# (the item returns to its origin), free-drop fractions clamped so
# the whole item stays on-canvas, and free-placed items occupy
# their cells.
grep -F 'fun onCanvasMoveSwap' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no onCanvasMoveSwap — the move swap (P5.11) has no handler"
grep -F 'onMoveSwap = ::onCanvasMoveSwap' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never passes onMoveSwap — the move swap (P5.11) has no path"
grep -F 'onMoveSwap(dragged, occupant)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never calls onMoveSwap — the drag (P5.11) never swaps"
grep -F 'fun onCanvasMoveDropRefused' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no onCanvasMoveDropRefused — the refused drop (P5.11) has no handler"
grep -F 'onMoveDropRefused = ::onCanvasMoveDropRefused' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never passes onMoveDropRefused — the refused drop (P5.11) has no path"
grep -F 'val dropped = dropCanvasItem(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never reads the drop result — the full-page drop (P5.11) cannot be refused"
if grep -F 'val freeOther = nearestFreeCell(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still falls back to the other page on drop — the full-page drop (P5.11) is not refused"
fi
grep -F 'hoverCellFor' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no hoverCellFor — the swap (P5.11) has no hover cell"
grep -F 'clampDragOffset' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no clampDragOffset — the dragged item (P5.11) can still hang half off the edge"
grep -F 'item.x * cols - item.spanCols / 2f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never counts free-placed items in canvasCellFree — a full page (P5.11) still accepts a drop"
echo "ok: the move-drag rework — swap, folder-on-drop-only, full-page drop refused, clamped drag (items 10/14)"
# Snap (gate 74(g), F15 + D161): the re-grid migration maps free
# items to their nearest cell on grid change (and once on launch),
# the Canvas always snaps (snapToGrid = true, no stored setting
# read), and BOTH Snap toggles are gone (Settings + the long-press
# home menu).
grep -F 'fun regridCanvasToGrid(grid: DrawerGridSize)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no regridCanvasToGrid — the F15 migration is not in"
grep -F 'LaunchedEffect(settings.canvasGridSize)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never runs the migration on grid change — free icons never snap"
grep -F 'nearestFreeCell(next, item.page' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt migration does not place by nearest free cell — collisions have no rule"
grep -F 'snapToGrid = true,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt still reads the stored snap setting — the D161 always-snap rule is not in"
if grep -F 'Snap to grid' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null; then
  fail "SettingsScreen.kt still has a Snap to grid toggle — D161 is not in"
fi
# The home menu's toggle labels were "Snap to grid: on/off" — the
# absence check is scoped to those labels, not the bare phrase:
# HomeMenu.kt:30 still mentions "Snap to grid" in a historical
# P5 (D23) KDoc line about where the toggle used to land.
if grep -F '"Snap to grid: on"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null; then
  fail "HomeMenu.kt still has a Snap to grid: on label — D161 is not in"
fi
if grep -F '"Snap to grid: off"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null; then
  fail "HomeMenu.kt still has a Snap to grid: off label — D161 is not in"
fi
if grep -F 'snapToGrid = settings.canvasSnap' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still passes the stored snap setting to the Canvas — D161 is not in"
fi
FOUND_F15=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'regridCanvasToGrid' > /dev/null; then FOUND_F15="$dex"; break; fi
done
[ -n "$FOUND_F15" ] || fail "no classes*.dex references regridCanvasToGrid — the F15 migration is not in the APK"
echo "ok: F15 + D161 — re-grid migration in, Canvas always snaps, both Snap toggles gone"
# (c1) D123 REVISED — a refused drop does NOT close edit mode: the
# refused-drop return in HomeScreen sets no moveItemId = null (the
# manual Done exit still does — that is the only moveItemId = null
# outside the BackHandler). Piped check (the replay lists piped
# greps as UNPARSED; accounted here by hand).
REFUSED_LAMBDA="$(sed -n '/onMoveModeExitRefused = {/,/^            },/p' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")"
if echo "$REFUSED_LAMBDA" | grep -F 'moveItemId = null' > /dev/null; then
  fail "HomeScreen.kt still exits edit mode on a refused drop — D123 REVISED is not in"
fi
echo "ok: D123 REVISED — refused drop does not close edit mode"
# (c2) D126 REVISED — the refused-drop return still scrolls to the
# edit-start page (with the editor open there, per (c1)).
grep -F 'val target = editStartPage + feedOffset' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never targets the edit-start page on a refused drop — D126 REVISED is not in"
grep -F 'pagerState.animateScrollToPage(target)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never scrolls back on a refused drop — D126 REVISED is not in"
echo "ok: D126 REVISED — refused drop returns to the edit-start page, editor open"
# (q) Rail autohide + reorder regression — D163 (gate 77(d)) plus
# the rail drag-to-reorder (gate 50, D57).
grep -F 'val railExpanded = !settings.railVisible || !railAutohideVisible' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no railExpanded — the D163 driver is not the setting + autohide state"
grep -F 'targetValue = if (railExpanded) 0.0625f else 0.256f' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt canvasEndFrac does not widen to 0.0625f with the rail off — the D163 expansion is not in"
grep -F 'targetValue = if (railExpanded) 1.1f else 1f' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clockScale does not grow to 1.1f with the rail off — the D163 clock growth is not in"
grep -F 'label = "canvasEndPadding"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no canvasEndPadding animation — the D163 widening is not animated"
grep -F 'label = "clockScale"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no clockScale animation — the D163 clock growth is not animated"
grep -F 'end = maxWidth * canvasEndFrac' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt canvas end padding does not follow the animated fraction — the D163 expansion is not wired"
if grep -F 'end = maxWidth * 0.256f' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still has the F7 fixed 0.256f end padding — the D163 expansion is not in"
fi
grep -F 'scaleX = clockScale' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock does not scale with clockScale — the D163 clock growth is not applied"
grep -F 'transformOrigin = TransformOrigin(0f, 0f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock scale does not pivot on the top-start corner — the clock would drift from its centre"
echo "ok: D163 — canvas widens into the rail space (setting + autohide), clock grows ~10%, both on the shared 300ms tween"
grep -F 'fun RailTileMenu(' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no RailTileMenu — the rail tile menu (D57) is missing"
if grep -F 'RailTileMenuSheet' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null; then
  fail "Rail.kt still has RailTileMenuSheet — the rail popup is still a full-bleed sheet"
fi
grep -F 'reorderMode' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt has no reorderMode — the rail drag-to-reorder (D57) is missing"
grep -F 'fun saveRailOrder' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no saveRailOrder — the rail reorder (D57) never saves"
grep -F 'onTileMenu' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt has no onTileMenu — a rail long-press never opens the menu (D57)"
echo "ok: the rail long-press menu (Set app / Change icon / Move) and drag-to-reorder with live-save (D57)"
# (r) Drawer regression — the drawer opens from the dock centre
# button, its AnimatedVisibility reads drawerOpen, and the
# suggestions row still exists in the drawer (D50, hidden behind
# SUGGESTIONS_VISIBLE per D158 — gate 60 proves the gating).
grep -F 'drawerOpen = true' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never opens the drawer — the dock centre button is dead"
grep -F 'visible = drawerOpen,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt drawer visibility does not read drawerOpen — the drawer never shows"
grep -F 'data class Suggestions(val apps: List<DrawerApp>) : DrawerItem' "$ROOT/app/src/main/kotlin/com/otto/launcher/Drawer.kt" > /dev/null \
  || fail "Drawer.kt has no Suggestions row — the D50 suggestions have nowhere to show"
echo "ok: drawer — opens from the centre button, visibility reads drawerOpen, suggestions row present"
# (s) Settings rows regression — D162 separate icon-pack rows
# (gate 76(d)), suggestions rows gated (D158, gate 60), feed trace
# row gone (P6, gate 49).
grep -F 'AssignmentSlots.ICON_PACK_DRAWER to "App drawer",' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no separate App drawer row — the bundled row is still there"
grep -F 'AssignmentSlots.ICON_PACK_CANVAS to "Home screen",' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no separate Home screen row — the bundled row is still there"
grep -F 'AssignmentSlots.ICON_PACK_DRAWER -> "App drawer icons"' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no App drawer picker title — the split pickers are not in"
grep -F 'AssignmentSlots.ICON_PACK_CANVAS -> "Home screen icons"' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt has no Home screen picker title — the split pickers are not in"
grep -F 'title = "Default icon pack",' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt lost the Default row — the fallback is gone"
if grep -rF 'App drawer & home screen' "$ROOT/app/src/main/kotlin" "$ROOT/rust" > /dev/null; then
  fail "the bundled 'App drawer & home screen' string is still in source — the D162 split is not complete"
fi
grep -F 'const val SUGGESTIONS_VISIBLE = false' "$ROOT/app/src/main/kotlin/com/otto/launcher/Suggestions.kt" > /dev/null \
  || fail "Suggestions.kt has no SUGGESTIONS_VISIBLE = false — the D158 hide is not in"
grep -F 'if (SUGGESTIONS_VISIBLE) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt never gates the suggestions rows on SUGGESTIONS_VISIBLE — the D158 hide is not wired"
if grep -F 'Feed diagnostics (temporary)' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null; then
  fail "SettingsScreen.kt still has the Feed diagnostics row — the temporary trace is not removed"
fi
echo "ok: Settings — separate drawer/home icon-pack rows, suggestions gated, trace row gone"
# (t) Cold launch + install-over, About reads 1.2.8 (code 81) — the
# startup gate (same lines as gate 77(j)) proves the app launches;
# the About row reads the version from BuildConfig, which follows
# the build.gradle.kts sweep; install-over is proven by (c) (D58
# signing).
grep -F 'createAndroidComposeRule<MainActivity>' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest does not load MainActivity — the startup gate is missing"
grep -F 'testDebugUnitTest' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "CI does not run testDebugUnitTest — the startup gate never runs"
grep -F 'text = "Version ${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})"' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt About row does not read BuildConfig — the About version is stale"
echo "ok: cold launch + About reads 1.2.8 (code 81) from BuildConfig; install-over via (c)"
# (u) F26 split, unchanged — the Dock never hides for floating
# popups, hides for full-bleed sheets. (F38's removal of
# clockMenuOpen from the sheet sets strengthens this; the
# assertions still hold.)
grep -F 'val sheetOnlyOpen = pickerSlot != null ||' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no sheetOnlyOpen — the F26 dock gate is not split out"
grep -F 'if (!sheetOnlyOpen && !feedSettled)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt Dock gate does not read sheetOnlyOpen — the dock still hides for floating popups"
if grep -F 'if (!fullBleedSheetOpen && !feedSettled)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt Dock gate still reads fullBleedSheetOpen — the F26 split is not in"
fi
echo "ok: F26 — dock hides only for sheets, never for floating popups"
# (v) F27 + F28 — the home menu becomes a floating popup (Robert,
# 2026-12-07 00:11 EST). F27: the Home menu (Settings / Add app /
# Add widget / Lock layout) was a full-bleed bottom sheet; it is a
# FloatingMenuShell now, anchored left of the press, vertically
# centred, clamped inside the screen — the same placement the other
# floating menus use, so it never covers the rail strip. Both
# long-press paths capture the press Offset (wallpaper detector in
# root coordinates, canvas detector converted via
# canvasCoords.localToRoot). F28: when the layout is locked the Add
# app / Add widget rows hide — the lock row stays, so the menu is
# still the way back out of a locked layout.
grep -F 'fun HomeMenuPopup(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null \
  || fail "HomeMenu.kt has no HomeMenuPopup — the F27 popup is not in"
grep -F 'HomeMenuPopup(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never opens HomeMenuPopup — the home menu is still a sheet"
if grep -rF 'HomeMenuSheet' "$ROOT/app/src/main/kotlin" > /dev/null; then
  fail "HomeMenuSheet is still referenced — the F27 sheet is not gone"
fi
grep -F 'openLeftward = true' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null \
  || fail "HomeMenuPopup does not open leftward — the menu could still cover the rail strip"
grep -F 'onEmptyCanvasLongPress: (Offset) -> Unit' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt onEmptyCanvasLongPress takes no offset — the F27 anchor has nothing to anchor to"
grep -F 'onEmptyCanvasLongPress(offset)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never passes the press offset — the F27 anchor is not threaded"
[ "$(grep -F -c 'homeMenuAnchor = IntRect(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "2" ] \
  || fail "HomeScreen.kt does not capture the press anchor in both long-press paths — the F27 anchor is incomplete"
grep -F 'anchor = homeMenuAnchor' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeMenuPopup gets no anchor — the menu cannot place itself at the press"
grep -F 'if (!layoutLocked) {' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null \
  || fail "HomeMenu.kt never hides rows when locked — the F28 lock rule is not in"
grep -F 'label = "Add app"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null \
  || fail "HomeMenu.kt lost the Add app row — the F28 wrap removed it instead of gating it"
echo "ok: F27/F28 — home menu is a leftward floating popup anchored at the press; Add app/widget hide when locked"
# (w) F29 — the battery bubble never hides (Robert, 2026-12-07
# 00:12 EST, rule). Supersedes F21 for the battery only; the signal
# group + notification pill still follow F21. The battery is drawn
# BEFORE the early return (its own dependencies hoisted above it),
# so it stays on screen whenever a popup or sheet covers the group
# and the pill. P107 (F39) changes the HomeScreen visible
# expression deliberately (sheetOnlyOpen + canvas/folder terms)
# so a rail popup leaves the pills visible; the battery
# structure (drawn before the early return) is untouched.
BATTERY_LINE=$(grep -n '(1) The battery bubble' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" | head -1 | cut -d: -f1)
RETURN_LINE=$(grep -n 'if (!visible) return' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" | head -1 | cut -d: -f1)
GROUP_LINE=$(grep -n '(2) The signal bubble' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" | head -1 | cut -d: -f1)
[ -n "$BATTERY_LINE" ] && [ -n "$RETURN_LINE" ] && [ -n "$GROUP_LINE" ] \
  || fail "StatusBubbles.kt is missing the battery / early-return / group markers — the F29 structure is not in"
[ "$BATTERY_LINE" -lt "$RETURN_LINE" ] \
  || fail "StatusBubbles.kt battery bubble is not drawn before the early return — the battery still hides (F29)"
[ "$RETURN_LINE" -lt "$GROUP_LINE" ] \
  || fail "StatusBubbles.kt signal group is not drawn after the early return — the group no longer hides (F21)"
grep -F 'visible = !(sheetOnlyOpen || drawerOpen || settingsOpen || renameApp != null || popupCoversRail || canvasFolderItem != null || canvasMenuItem != null && popupCoversBubbles),' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt visible expression is not the F39/F53/F55 form — the F39 fix is not in"
echo "ok: F29 — battery drawn before the early return (never hides); group + pill still gated"

echo "== 79. P108 1.2.2 (F42 clock centred, F43 canvas long-press Initial-pass, F44 real-click sounds) =="
# Discrimination: MUST fail on the P107 tree/APK and pass on P108.
# (a) Version: the shipped APK must be the P108 build (same BADGING
# captured in gate 10 — re-grepped here so gate 79 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
# (b) Release build: the Otto APK must NOT be debuggable — the
# mirror of the feed gate (which REQUIRES debuggable, because the
# Google app only serves its overlay to debuggable apps). A release
# APK carrying application-debuggable means the workflow still
# builds debug.
if echo "$BADGING" | grep '^application-debuggable$' > /dev/null; then
  fail "the Otto APK is debuggable — the release build still carries application-debuggable"
fi
echo "ok: release build — not debuggable"
# (c) The release build type is signed with the D58 permanent key:
# the env-gated signingConfig mirrors debug exactly (same
# OTTO_KEYSTORE_PATH conditional, same signingConfigs "otto").
# Without it the release APK ships without the permanent key and
# will NOT install over 1.2.1. The cert itself is checked by
# gate 10 (OTTO_CERT_SHA256) on the built APK.
awk '/^        release \{/{p=1} p{print} p && /^        \}/{exit}' "$ROOT/app/build.gradle.kts" > "$WORK/releaseblock.txt"
grep -F 'signingConfig = signingConfigs.getByName("otto")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release build type has no signingConfig — the release APK ships without the D58 permanent key and will not install over 1.2.1"
grep -F 'System.getenv("OTTO_KEYSTORE_PATH")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release signingConfig is not env-gated — the build breaks where the key is absent"
[ "$(grep -F -c 'signingConfig = signingConfigs.getByName("otto")' "$ROOT/app/build.gradle.kts")" = "2" ] \
  || fail "build.gradle.kts does not sign both build types with the otto config — debug and release must mirror"
echo "ok: release build type signed with the D58 key (env-gated, mirrors debug)"
# (d) F42 — clock centres on the wider canvas, width-derived slide, grows ~10%, replacement centres too.
grep -F 'val clockExpandFrac = ((0.256f - canvasEndFrac) / (0.256f - 0.0625f)).coerceIn(0f, 1f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no clockExpandFrac — the F42 centred slide is not derived from the canvas tween"
grep -F 'clockExpandFrac * (maxWidthPx * 0.5f - clockAnchorPx - clockSlotSizePx.width * clockScale / 2f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock slide is not derived from the measured clock width — the F42 fix is not in"
grep -F 'clockExpandFrac * (maxWidthPx * 0.5f - clockAnchorPx - clockSlotSizePx.width / 2f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt replacement slide is not derived from the measured clock width — the F42 fix is incomplete"
grep -F 'translationX = clockSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock never translates — the F42 slide is not applied"
[ "$(grep -F -c 'translationX = clockSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "1" ] \
  || fail "HomeScreen.kt clock slide count is not 1 — the F42 slide is wired to the wrong site"
grep -F 'translationX = clockReplacementSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt replacement never translates — the F42 slide is not applied to the replacement"
if grep -F 'val clockSlidePx = (0.256f - canvasEndFrac) * 0.5f * with(density) { maxWidth.toPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still has the P107 half-freed-width slide — the F42 fix is not in"
fi
grep -F 'label = "clockScale"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt lost the clockScale animation — the F42 fix broke the D163 growth"
grep -F 'scaleX = clockScale' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock does not scale with clockScale — the F42 fix broke the D163 growth"
grep -F 'transformOrigin = TransformOrigin(0f, 0f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock scale does not pivot on the top-start corner — the clock would drift from its centre"
echo "ok: F42 — clock centres on the wider canvas from its measured width, grows ~10%, replacement centres too"
# (e) F43 — cell detector awaits on Initial, isConsumed break gone, claim/skip/slop/four sites kept.
grep -F 'PointerEventPass.Initial' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector never awaits on Initial — the F43 fix is not in"
[ "$(grep -F -c 'awaitPointerEvent(PointerEventPass.Initial)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")" = "3" ] \
  || fail "Canvas.kt cell detector does not await on Initial in its loop AND for its first down — the F43 fix is incomplete (explicit-loop form: the first-down wait spells the await twice — initial + repeat — plus the in-loop wait; awaitFirstDownOnPass does not exist in Compose 1.7.5 — see PLAN-FIXES-ADDENDUM-F43.md)"
# The isConsumed break must be gone from the cell detector only — scoped to the function span (cf. 78(c1) sed-range pattern).
CELL_FN="$(sed -n '/private fun Modifier.canvasItemGestures/,/^}/p' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")"
if echo "$CELL_FN" | grep -F 'isConsumed' > /dev/null; then
  fail "Canvas.kt cell detector still breaks on isConsumed — the F43 fix is incomplete"
fi
grep -F 'down.consume()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector never claims the down — the F43 fix removed the claim"
grep -F 'if (change.position == change.previousPosition && change.pressed) continue' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector has no re-delivered-down skip — the F43 fix removed the skip"
grep -F '.getDistance() > slop' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell helper lost its slop-breach cancellation — the F43 fix removed the fast-swipe guard"
[ "$(grep -F -c 'else Modifier.canvasItemGestures(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")" = "4" ] \
  || fail "Canvas.kt does not use canvasItemGestures at all four cell sites — the F43 fix is incomplete"
grep -F 'combinedClickable(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  && fail "Canvas.kt still uses combinedClickable on a cell — the F43 fix regressed to the old detector"
grep -F 'import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt does not import PointerEventTimeoutCancellationException — the F46 catch cannot match the scope timeout (F46)"
grep -F 'catch (_: PointerEventTimeoutCancellationException)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector does not catch PointerEventTimeoutCancellationException — the timeout still escapes to awaitEachGesture (F46)"
if grep -F 'import kotlinx.coroutines.TimeoutCancellationException' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still imports kotlinx TimeoutCancellationException — the F46 import swap is incomplete"
fi
if grep -F 'catch (_: TimeoutCancellationException)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt cell detector still catches TimeoutCancellationException — the F46 fix is not in (the pointer timeout is not a TimeoutCancellationException)"
fi
echo "ok: F43 — cell detector awaits on Initial, no isConsumed break, claim/skip/slop kept, all four sites; F46 pointer-timeout catch"
# (f) F41 — both long-press paths hold the standard timeout + 100 ms;
# slop cancellation kept on both.
grep -F 'private const val LONG_PRESS_EXTRA_MS = 100L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no shared long-press extra — the F41 longer hold is not in"
grep -F 'withTimeout(viewConfiguration.longPressTimeoutMillis + LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector does not use the longer hold — slow swipes still fire the app popup (F41)"
grep -F 'postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong() + WIDGET_LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame does not use the longer hold — slow swipes still fire the widget popup (F41)"
grep -F 'removeCallbacks(longPressRunnable)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame lost its slop cancellation — the F41 fix removed the fast-swipe guard"
grep -F '.getDistance() > slop' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell helper lost its slop-breach cancellation — the F41 fix removed the fast-swipe guard"
echo "ok: F41 — both long-press paths hold the standard timeout + 100 ms; slop cancellation kept on both"
# (g) F44 — real-click rows, split filter, body level, thump, variants; groups intact; releases echo.
grep -F 'TALK_PRESS(1100.0, 5, 1.6, 0.85, 0.9)' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt has no retuned TALK_PRESS — the F44 short-body click is not in"
grep -F 'CENTRE_PRESS(1700.0, 4, 1.3, 0.85, 0.85)' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt has no retuned CENTRE_PRESS — the F44 short-body click is not in"
grep -F 'SOFTKEY_PRESS(2800.0, 3, 1.0, 0.85, 0.7)' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt has no retuned SOFTKEY_PRESS — the F44 short-body click is not in"
grep -F 'TALK_RELEASE(1400.0, 4, 2.0, 0.65, 0.45)' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt has no retuned TALK_RELEASE — the F44 release is not shorter/quieter"
grep -F 'CENTRE_RELEASE(1900.0, 3, 1.6, 0.65, 0.4)' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt has no retuned CENTRE_RELEASE — the F44 release is not shorter/quieter"
grep -F 'SOFTKEY_RELEASE(3000.0, 2, 1.2, 0.65, 0.35)' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt has no retuned SOFTKEY_RELEASE — the F44 release is not shorter/quieter"
grep -F 'LONG_TICK(3600.0, 5, 1.2, 0.65, 0.6)' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt lost LONG_TICK — the F44 rework cut the long-press tick"
grep -F 'LONG_CLICK(1400.0, 14, 3.5, 0.65, 0.9)' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt lost LONG_CLICK — the F44 rework cut the long-press click"
grep -F 'private const val BODY_CUTOFF_HZ = 2000.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt has no split body filter — the F44 filter split is not in"
grep -F 'private const val SNAP_CUTOFF_HZ = 5500.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt has no split snap filter — the F44 filter split is not in"
if grep -F 'private const val FILTER_CUTOFF_HZ = 2500.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null; then
  fail "ClickSounds.kt still has the single 2.5 kHz filter — the F44 filter split is incomplete"
fi
grep -F 'BODY_LEVEL = 0.6f' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt has no BODY_LEVEL — the F44 body-level drop is not in"
grep -F 'THUMP_DELAY_MS = 3.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt has no thump delay — the F44 two-stage click is not in"
grep -F 'THUMP_FREQ_HZ = 180.0' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt has no thump frequency — the F44 two-stage click is not in"
grep -F 'VARIANTS_PER_SOUND = 4' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt has no variant pool — the F44 per-press variation is not in"
grep -F 'private const val MASTER_GAIN = 0.12f' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" > /dev/null \
  || fail "ClickSounds.kt MASTER_GAIN is not 0.12 — the F44 rework moved the level"
grep -F 'pressEffect = HapticEffect.TALK_PRESS' "$ROOT/app/src/main/kotlin/com/otto/launcher/Dock.kt" > /dev/null \
  || fail "Dock.kt empty pill does not share Talk's haptics — the D17 regrouping is not wired"
if grep -q 'EMPTY_PRESS_UNSET\|EMPTY_PRESS_SET\|EMPTY_RELEASE_UNSET\|EMPTY_RELEASE_SET' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClickSounds.kt" "$ROOT/app/src/main/kotlin/com/otto/launcher/Haptics.kt"; then
  fail "ClickSounds.kt / Haptics.kt still have empty-pill rows — the unset/set distinction is not gone (D17)"
fi
echo "ok: F44 — short body + snap/thump, split filter, 4 variants, releases echo at half level; groups intact, centre unique"
# (h) Dex guard + startup gate — re-grepped here so gate 79 stands
# alone (PERMANENT, never removed to get a build green).
DEXDUMP="$(ls "$ANDROID_HOME"/build-tools/*/dexdump 2>/dev/null | sort -V | tail -1)"
[ -n "$DEXDUMP" ] || fail "dexdump not found under \$ANDROID_HOME/build-tools"
DEX_MAX=0
DEX_WORST=""
for dex in "$WORK"/classes*.dex; do
  DEX_OUT="$("$DEXDUMP" -d "$dex" 2>/dev/null | awk '
    /Class descriptor/ { cls=$0; f = (cls ~ /Lcom\/otto\/launcher\//); meth="" }
    f && /name[ ]+: / { meth=$0 }
    f && /registers[ ]+: [0-9]+/ { n=$3+0; if (n > max) { max=n; worst=cls " :: " meth } }
    END { print max+0; print worst }')"
  DEX_N="$(echo "$DEX_OUT" | head -1)"
  DEX_W="$(echo "$DEX_OUT" | tail -1)"
  if [ "$DEX_N" -gt "$DEX_MAX" ]; then DEX_MAX="$DEX_N"; DEX_WORST="$(basename "$dex"): $DEX_W"; fi
done
[ "$DEX_MAX" -le 255 ] || fail "dex guard: an app method uses $DEX_MAX registers (> 255) — $DEX_WORST"
echo "ok: dex guard — no app method over 255 registers (max $DEX_MAX)"
grep -F 'createAndroidComposeRule<MainActivity>' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest does not load MainActivity — the startup gate is missing"
grep -F 'testDebugUnitTest' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "CI does not run testDebugUnitTest — the startup gate never runs"
echo "ok: startup gate present — Robolectric test loads MainActivity, CI runs testDebugUnitTest"
# (i) Feed byte-identical 1.0.2 — re-grepped here so gate 79 stands
# alone. No feed code changes in this build.
if [ -n "${2:-}" ]; then
  FEED_APK="$2"
  FEED_SHA="$(sha256sum "$FEED_APK" | awk '{print $1}')"
  FEED_SIZE="$(stat -c %s "$FEED_APK")"
  [ "$FEED_SHA" = "3de71d16caf7ba9c6edebbc08d86037f13a20eda1f42adb0b0baec2a96710a0e" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: SHA-256 $FEED_SHA"
  [ "$FEED_SIZE" = "2454002" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: size $FEED_SIZE B (want 2454002)"
echo "ok: Feed byte-identical to 1.0.2 (SHA-256 + 2454002 B)"
else
echo "ok: Feed byte-identical check skipped (no Feed APK passed as \$2)"
fi
# (j) Workflow release upload — copied from gate 78(o) verbatim
# (Robert, 2026-12-07 00:36 EST): the workflow itself uploads both
# APKs to the draft release — the tag ref is created by the early
# "Create release tag" step right after checkout (P106 push 6; the
# create command does not create it, and creating it in the release
# step raced the release service — P106 push 5). ONE release step
# at the END of the build job, push-only, with contents: write on
# the job token; the step deletes any previous draft for the tag
# (so the tag and the assets agree across multiple pushes) and
# creates the draft with both APKs. DRAFT ONLY — publish stays
# Robert's release gate. The draft itself is verified by tag after
# CI goes green (draft true, tag -> tip commit, both assets exact
# sizes + SHAs, body with both SHAs + the ## sections) — that
# check lives in the coordinator's verification, not here.
grep -F 'contents: write' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no contents: write — the release step cannot create the draft"
grep -F 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no release-upload step — the workflow does not upload to the draft"
grep -F "if: github.event_name == 'push'" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step has no push-only gate — PRs would create releases"
grep -F 'GH_TOKEN: ${{ github.token }}' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step has no GH_TOKEN — gh cannot authenticate"
grep -F 'gh release delete' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never deletes the previous draft — the tag and assets could disagree across pushes"
grep -F 'gh release create' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never creates the draft — the workflow uploads nothing"
# P106 push 6: the tag ref is created by an EARLY step ("Create
# release tag", right after checkout), not in the release step —
# push 5 created it ~0.2s before the release create and the
# release service had not seen it yet, so the draft was created
# untagged (no link to the tag, by-tag lookup 404). The release
# step must NOT delete the tag and must verify the tag points at
# this push before creating the release.
grep -F 'name: Create release tag' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no early tag-creation step — the release step would race the release service (P106 push 5)"
TAGSTEP_LINE=$(grep -n 'name: Create release tag' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
RELSTEP_LINE=$(grep -n 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
[ "$TAGSTEP_LINE" -lt "$RELSTEP_LINE" ] \
  || fail "android.yml tag-creation step is not before the release step — the tag would not be visible in time"
grep -F 'gh api "repos/$GITHUB_REPOSITORY/git/refs"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml never creates the tag ref via the git-refs API — the draft would be untagged"
grep -F 'ref="refs/tags/$TAG"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml tag creation does not target refs/tags/\$TAG — the tag would be wrong"
grep -F 'sha="$GITHUB_SHA"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml tag creation is not anchored at \$GITHUB_SHA — the tag could point at the wrong commit"
if grep -F -q -- '--cleanup-tag' "$ROOT/.github/workflows/android.yml"; then
  fail "android.yml still uses --cleanup-tag in the release step — it would delete the tag the early step created"
fi
grep -F "TAG_SHA=\$(gh api" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not verify the tag points at this push before creating the release"
grep -F -- '--draft' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not create a DRAFT — it would publish"
grep -F 'app/build/outputs/apk/release/app-release.apk' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never uploads the Otto APK — the draft would have no release build"
grep -F 'otto-feed/build/outputs/apk/debug/otto-feed-debug.apk' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never uploads the Feed APK — the draft would have no Feed build"
grep -F "VERSION=\$(grep -m1 'versionName = ' app/build.gradle.kts | awk -F'\"' '{print \$2}')" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not read the version from build.gradle.kts — the tag could be wrong"
REL_LINE=$(grep -n 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
FEED_UPLOAD_LINE=$(grep -n 'name: Upload Otto Feed companion APK' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
[ "$REL_LINE" -gt "$FEED_UPLOAD_LINE" ] \
  || fail "android.yml release step is not after the artifact uploads — it is not the last step"
echo "ok: workflow release upload — draft-only, push-only, both APKs, delete+recreate, last step"
# (k) Item-13 regression — canvas move/drag, snap, refused drop
# keeps the editor open + pager returns to the edit-start page.
# Move-drag rework (gate 51(d), items 10/14): swap on leaving an
# occupied cell, folder only on the drop, full-page drop refused
# (the item returns to its origin), free-drop fractions clamped so
# the whole item stays on-canvas, and free-placed items occupy
# their cells.
grep -F 'fun onCanvasMoveSwap' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no onCanvasMoveSwap — the move swap (P5.11) has no handler"
grep -F 'onMoveSwap = ::onCanvasMoveSwap' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never passes onMoveSwap — the move swap (P5.11) has no path"
grep -F 'onMoveSwap(dragged, occupant)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never calls onMoveSwap — the drag (P5.11) never swaps"
grep -F 'fun onCanvasMoveDropRefused' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no onCanvasMoveDropRefused — the refused drop (P5.11) has no handler"
grep -F 'onMoveDropRefused = ::onCanvasMoveDropRefused' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never passes onMoveDropRefused — the refused drop (P5.11) has no path"
grep -F 'val dropped = dropCanvasItem(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never reads the drop result — the full-page drop (P5.11) cannot be refused"
if grep -F 'val freeOther = nearestFreeCell(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still falls back to the other page on drop — the full-page drop (P5.11) is not refused"
fi
grep -F 'hoverCellFor' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no hoverCellFor — the swap (P5.11) has no hover cell"
grep -F 'clampDragOffset' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no clampDragOffset — the dragged item (P5.11) can still hang half off the edge"
grep -F 'item.x * cols - item.spanCols / 2f' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt never counts free-placed items in canvasCellFree — a full page (P5.11) still accepts a drop"
echo "ok: the move-drag rework — swap, folder-on-drop-only, full-page drop refused, clamped drag (items 10/14)"
# Snap (gate 74(g), F15 + D161): the re-grid migration maps free
# items to their nearest cell on grid change (and once on launch),
# the Canvas always snaps (snapToGrid = true, no stored setting
# read), and BOTH Snap toggles are gone (Settings + the long-press
# home menu).
grep -F 'fun regridCanvasToGrid(grid: DrawerGridSize)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no regridCanvasToGrid — the F15 migration is not in"
grep -F 'LaunchedEffect(settings.canvasGridSize)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never runs the migration on grid change — free icons never snap"
grep -F 'nearestFreeCell(next, item.page' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt migration does not place by nearest free cell — collisions have no rule"
grep -F 'snapToGrid = true,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt still reads the stored snap setting — the D161 always-snap rule is not in"
if grep -F 'Snap to grid' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null; then
  fail "SettingsScreen.kt still has a Snap to grid toggle — D161 is not in"
fi
# The home menu's toggle labels were "Snap to grid: on/off" — the
# absence check is scoped to those labels, not the bare phrase:
# HomeMenu.kt:30 still mentions "Snap to grid" in a historical
# P5 (D23) KDoc line about where the toggle used to land.
if grep -F '"Snap to grid: on"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null; then
  fail "HomeMenu.kt still has a Snap to grid: on label — D161 is not in"
fi
if grep -F '"Snap to grid: off"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null; then
  fail "HomeMenu.kt still has a Snap to grid: off label — D161 is not in"
fi
if grep -F 'snapToGrid = settings.canvasSnap' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still passes the stored snap setting to the Canvas — D161 is not in"
fi
FOUND_F15=""
for dex in "$WORK"/classes*.dex; do
  if strings "$dex" | grep -F 'regridCanvasToGrid' > /dev/null; then FOUND_F15="$dex"; break; fi
done
[ -n "$FOUND_F15" ] || fail "no classes*.dex references regridCanvasToGrid — the F15 migration is not in the APK"
echo "ok: F15 + D161 — re-grid migration in, Canvas always snaps, both Snap toggles gone"
# (c1) D123 REVISED — a refused drop does NOT close edit mode: the
# refused-drop return in HomeScreen sets no moveItemId = null (the
# manual Done exit still does — that is the only moveItemId = null
# outside the BackHandler). Piped check (the replay lists piped
# greps as UNPARSED; accounted here by hand).
REFUSED_LAMBDA="$(sed -n '/onMoveModeExitRefused = {/,/^            },/p' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")"
if echo "$REFUSED_LAMBDA" | grep -F 'moveItemId = null' > /dev/null; then
  fail "HomeScreen.kt still exits edit mode on a refused drop — D123 REVISED is not in"
fi
echo "ok: D123 REVISED — refused drop does not close edit mode"
# (c2) D126 REVISED — the refused-drop return still scrolls to the
# edit-start page (with the editor open there, per (c1)).
grep -F 'val target = editStartPage + feedOffset' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never targets the edit-start page on a refused drop — D126 REVISED is not in"
grep -F 'pagerState.animateScrollToPage(target)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never scrolls back on a refused drop — D126 REVISED is not in"
echo "ok: D126 REVISED — refused drop returns to the edit-start page, editor open"
# (l) Rail autohide + reorder regression — D163 (gate 77(d)) plus
# the rail drag-to-reorder (gate 50, D57).
grep -F 'val railExpanded = !settings.railVisible || !railAutohideVisible' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no railExpanded — the D163 driver is not the setting + autohide state"
grep -F 'targetValue = if (railExpanded) 0.0625f else 0.256f' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt canvasEndFrac does not widen to 0.0625f with the rail off — the D163 expansion is not in"
grep -F 'targetValue = if (railExpanded) 1.1f else 1f' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clockScale does not grow to 1.1f with the rail off — the D163 clock growth is not in"
grep -F 'label = "canvasEndPadding"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no canvasEndPadding animation — the D163 widening is not animated"
grep -F 'label = "clockScale"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no clockScale animation — the D163 clock growth is not animated"
grep -F 'end = maxWidth * canvasEndFrac' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt canvas end padding does not follow the animated fraction — the D163 expansion is not wired"
if grep -F 'end = maxWidth * 0.256f' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still has the F7 fixed 0.256f end padding — the D163 expansion is not in"
fi
grep -F 'scaleX = clockScale' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock does not scale with clockScale — the D163 clock growth is not applied"
grep -F 'transformOrigin = TransformOrigin(0f, 0f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock scale does not pivot on the top-start corner — the clock would drift from its centre"
echo "ok: D163 — canvas widens into the rail space (setting + autohide), clock grows ~10%, both on the shared 300ms tween"
grep -F 'fun RailTileMenu(' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt has no RailTileMenu — the rail tile menu (D57) is missing"
if grep -F 'RailTileMenuSheet' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null; then
  fail "Rail.kt still has RailTileMenuSheet — the rail popup is still a full-bleed sheet"
fi
grep -F 'reorderMode' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt has no reorderMode — the rail drag-to-reorder (D57) is missing"
grep -F 'fun saveRailOrder' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no saveRailOrder — the rail reorder (D57) never saves"
grep -F 'onTileMenu' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt has no onTileMenu — a rail long-press never opens the menu (D57)"
echo "ok: the rail long-press menu (Set app / Change icon / Move) and drag-to-reorder with live-save (D57)"
# (m) Cold launch + install-over, About reads 1.2.8 (code 81) — the
# startup gate (same lines as gate 77(j)) proves the app launches;
# the About row reads the version from BuildConfig, which follows
# the build.gradle.kts sweep; install-over is proven by (c) (D58
# signing).
grep -F 'createAndroidComposeRule<MainActivity>' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest does not load MainActivity — the startup gate is missing"
grep -F 'testDebugUnitTest' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "CI does not run testDebugUnitTest — the startup gate never runs"
grep -F 'text = "Version ${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})"' "$ROOT/app/src/main/kotlin/com/otto/launcher/SettingsScreen.kt" > /dev/null \
  || fail "SettingsScreen.kt About row does not read BuildConfig — the About version is stale"
echo "ok: cold launch + About reads 1.2.8 (code 81) from BuildConfig; install-over via (c)"
# (n) F40 — sweep overlay removed entirely; turn, dip, hinge
# untouched. Any sweep literal left in Canvas.kt fails the gate.
if grep -q 'sweepAlpha\|sweepHalfWidth\|sweepSin\|sweepCentreX\|sweepBasisPx\|linearGradient\|colorStops' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt"; then
  fail "Canvas.kt still contains a sweep literal — the F40 removal is incomplete"
fi
grep -F 'screenWidthPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  && fail "Canvas.kt still takes screenWidthPx — the F40 cleanup left the sweep parameter"
grep -F 'screenWidthPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  && fail "HomeScreen.kt still passes screenWidthPx — the F40 cleanup left the sweep argument"
grep -F 'rotationY = (-35f * pageOffset * sqrt(absOffset)).coerceIn(-30f, 30f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt lost the turn — the F40 removal cut too deep"
echo "ok: F40 — sweep overlay removed entirely; turn, dip, hinge untouched"
# (o) F37/F38/F39 regressions — copied from gate 78(g)/(h)/(i)/(w) verbatim
# (centre popup leftward, clock menu floating popup, rail popup
# bubbles, battery never hides).
# (g) F37 — openLeftward clamps left when the menu does not fit;
# centre popup clears the rail strip.
grep -F 'if (x < marginPx) x = marginPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "DrawerAppMenu.kt openLeftward still falls back right — the centre popup still covers the rail (F37)"
if grep -F 'x = anchor.right + gapPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null; then
  fail "DrawerAppMenu.kt still has the rightward fallback — the F37 fix is incomplete"
fi
grep -F 'openLeftward = slot == AssignmentSlots.CENTRE' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt centre dock popup does not open leftward — the F24 wiring is gone"
echo "ok: F37 — openLeftward clamps left when the menu does not fit; centre popup clears the rail strip"
# (h) F38 — clock menu is a leftward floating popup anchored at the
# clock; same rows; dock/rail stay.
grep -F 'fun ClockMenuPopup(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null \
  || fail "HomeMenu.kt has no ClockMenuPopup — the F38 popup is not in"
grep -F 'ClockMenuPopup(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt never opens ClockMenuPopup — the clock menu is still a sheet"
if grep -F 'FrostedSheet(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" | grep -q 'clockMenuOpen'; then
  fail "HomeScreen.kt clock menu is still a FrostedSheet — the F38 conversion is incomplete"
fi
grep -F 'openLeftward = true' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null \
  || fail "ClockMenuPopup does not open leftward — the menu could still cover the rail strip"
grep -F 'label = if (isReplacement) "Restore clock" else "Replace with widget…"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeMenu.kt" > /dev/null \
  || fail "ClockMenuPopup lost a row — the F38 conversion dropped an action"
if grep -F 'widgetPickerOpen || clockMenuOpen' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt sheet sets still contain clockMenuOpen — the dock/rail still hide for a floating popup (F38)"
fi
echo "ok: F38 — clock menu is a leftward floating popup anchored at the clock; same rows; dock/rail stay"
# (i) F39 — bubbles hide for sheets/drawer/Settings/rename and for a
# popup only when it covers the rail strip; battery never hides.
# (Corrected per the P107 F39 addendum — the bubbles' visible gate
# reads sheetOnlyOpen + the explicit canvas/folder terms.)
grep -F 'visible = !(sheetOnlyOpen || drawerOpen || settingsOpen || renameApp != null || popupCoversRail || canvasFolderItem != null || canvasMenuItem != null && popupCoversBubbles),' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt bubbles still read fullBleedSheetOpen — any rail popup still hides the pills (F39)"
if grep -F 'visible = !(fullBleedSheetOpen || drawerOpen || settingsOpen || renameApp != null || popupCoversRail),' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt bubbles still use the old visible expression — the F39 fix is incomplete"
fi
BATTERY_LINE=$(grep -n '(1) The battery bubble' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" | head -1 | cut -d: -f1)
RETURN_LINE=$(grep -n 'if (!visible) return' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" | head -1 | cut -d: -f1)
GROUP_LINE=$(grep -n '(2) The signal bubble' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" | head -1 | cut -d: -f1)
[ -n "$BATTERY_LINE" ] && [ -n "$RETURN_LINE" ] && [ -n "$GROUP_LINE" ] \
  || fail "StatusBubbles.kt is missing the battery / early-return / group markers — the F29 structure is not in"
[ "$BATTERY_LINE" -lt "$RETURN_LINE" ] \
  || fail "StatusBubbles.kt battery bubble is not drawn before the early return — the battery still hides (F29)"
[ "$RETURN_LINE" -lt "$GROUP_LINE" ] \
  || fail "StatusBubbles.kt signal group is not drawn after the early return — the group no longer hides (F21)"
echo "ok: F39 — bubbles hide for sheets/drawer/Settings/rename and for a popup only when it covers the rail strip; battery never hides"
# (w) F29 — the battery bubble never hides (Robert, 2026-12-07
# 00:12 EST, rule). Supersedes F21 for the battery only; the signal
# group + notification pill still follow F21. The battery is drawn
# BEFORE the early return (its own dependencies hoisted above it),
# so it stays on screen whenever a popup or sheet covers the group
# and the pill. P107 (F39) changes the HomeScreen visible
# expression deliberately (sheetOnlyOpen + canvas/folder terms)
# so a rail popup leaves the pills visible; the battery
# structure (drawn before the early return) is untouched.
BATTERY_LINE=$(grep -n '(1) The battery bubble' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" | head -1 | cut -d: -f1)
RETURN_LINE=$(grep -n 'if (!visible) return' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" | head -1 | cut -d: -f1)
GROUP_LINE=$(grep -n '(2) The signal bubble' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" | head -1 | cut -d: -f1)
[ -n "$BATTERY_LINE" ] && [ -n "$RETURN_LINE" ] && [ -n "$GROUP_LINE" ] \
  || fail "StatusBubbles.kt is missing the battery / early-return / group markers — the F29 structure is not in"
[ "$BATTERY_LINE" -lt "$RETURN_LINE" ] \
  || fail "StatusBubbles.kt battery bubble is not drawn before the early return — the battery still hides (F29)"
[ "$RETURN_LINE" -lt "$GROUP_LINE" ] \
  || fail "StatusBubbles.kt signal group is not drawn after the early return — the group no longer hides (F21)"
grep -F 'visible = !(sheetOnlyOpen || drawerOpen || settingsOpen || renameApp != null || popupCoversRail || canvasFolderItem != null || canvasMenuItem != null && popupCoversBubbles),' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt visible expression is not the F39/F53/F55 form — the F39 fix is not in"
echo "ok: F29 — battery drawn before the early return (never hides); group + pill still gated"

echo "== 80. P109 1.2.3 (F46 canvas long-press timeout catch, F45 rail-off composition, F42 held, F41 held) =="
# Discrimination: MUST fail on the P108 tree/APK and pass on P109.
# (a) Version: the shipped APK must be the P109 build (same BADGING
# captured in gate 10 — re-grepped here so gate 80 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
# (b) Release build: the Otto APK must NOT be debuggable — the
# mirror of the feed gate (which REQUIRES debuggable, because the
# Google app only serves its overlay to debuggable apps). A release
# APK carrying application-debuggable means the workflow still
# builds debug.
if echo "$BADGING" | grep '^application-debuggable$' > /dev/null; then
  fail "the Otto APK is debuggable — the release build still carries application-debuggable"
fi
echo "ok: release build — not debuggable"
# (c) The release build type is signed with the D58 permanent key:
# the env-gated signingConfig mirrors debug exactly (same
# OTTO_KEYSTORE_PATH conditional, same signingConfigs "otto").
# Without it the release APK ships without the permanent key and
# will NOT install over 1.2.2. The cert itself is checked by
# gate 10 (OTTO_CERT_SHA256) on the built APK.
awk '/^        release \{/{p=1} p{print} p && /^        \}/{exit}' "$ROOT/app/build.gradle.kts" > "$WORK/releaseblock.txt"
grep -F 'signingConfig = signingConfigs.getByName("otto")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release build type has no signingConfig — the release APK ships without the D58 permanent key and will not install over 1.2.2"
grep -F 'System.getenv("OTTO_KEYSTORE_PATH")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release signingConfig is not env-gated — the build breaks where the key is absent"
[ "$(grep -F -c 'signingConfig = signingConfigs.getByName("otto")' "$ROOT/app/build.gradle.kts")" = "2" ] \
  || fail "build.gradle.kts does not sign both build types with the otto config — debug and release must mirror"
echo "ok: release build type signed with the D58 key (env-gated, mirrors debug)"
# (d) F46 — cell detector catches the pointer timeout exception.
grep -F 'import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt does not import PointerEventTimeoutCancellationException — the F46 catch cannot match the scope timeout (F46)"
grep -F 'catch (_: PointerEventTimeoutCancellationException)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector does not catch PointerEventTimeoutCancellationException — the timeout still escapes to awaitEachGesture (F46)"
if grep -F 'import kotlinx.coroutines.TimeoutCancellationException' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still imports kotlinx TimeoutCancellationException — the F46 import swap is incomplete"
fi
if grep -F 'catch (_: TimeoutCancellationException)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt cell detector still catches TimeoutCancellationException — the F46 fix is not in (the pointer timeout is not a TimeoutCancellationException)"
fi
grep -F 'PointerEventPass.Initial' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector lost its Initial-pass awaits — the F46 fix broke the F43 repair"
[ "$(grep -F -c 'awaitPointerEvent(PointerEventPass.Initial)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")" = "3" ] \
  || fail "Canvas.kt Initial-pass await count is not 3 — the F46 fix changed the F43 loop shape"
grep -F 'down.consume()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector lost the down claim — the F46 fix removed the claim"
grep -F 'if (change.position == change.previousPosition && change.pressed) continue' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector lost the re-delivered-down skip — the F46 fix removed the skip"
grep -F '.getDistance() > slop' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell helper lost its slop-breach cancellation — the F46 fix removed the fast-swipe guard"
[ "$(grep -F -c 'else Modifier.canvasItemGestures(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")" = "4" ] \
  || fail "Canvas.kt does not use canvasItemGestures at all four cell sites — the F46 fix is incomplete"
grep -F 'combinedClickable(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  && fail "Canvas.kt still uses combinedClickable on a cell — the F46 fix regressed to the old detector"
grep -F 'private const val LONG_PRESS_EXTRA_MS = 100L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt lost the shared long-press extra — the F46 fix broke the F41 hold"
echo "ok: F46 — cell detector catches PointerEventTimeoutCancellationException; F43 loop, slop, four sites, +100ms kept"
# (e) Tap launches a canvas app (H1/H2 — code half; the device half is checklist item 1).
grep -F 'onTap = { onLaunchApp(app) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt app cell does not launch on tap — the F46 fix broke the tap path"
grep -F 'CellGestureOutcome.TAP ->' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector has no TAP outcome — the tap path is gone"
grep -F 'currentOnTap()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector never fires onTap — the tap path is dead"
echo "ok: tap path wired (app cell launches on tap); device check (checklist item 1) decides H1/H2"
# (f) F41 — both long-press paths hold the standard timeout + 100 ms;
# slop cancellation kept on both.
grep -F 'private const val LONG_PRESS_EXTRA_MS = 100L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no shared long-press extra — the F41 longer hold is not in"
grep -F 'withTimeout(viewConfiguration.longPressTimeoutMillis + LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector does not use the longer hold — slow swipes still fire the app popup (F41)"
grep -F 'postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong() + WIDGET_LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame does not use the longer hold — slow swipes still fire the widget popup (F41)"
grep -F 'removeCallbacks(longPressRunnable)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame lost its slop cancellation — the F41 fix removed the fast-swipe guard"
grep -F '.getDistance() > slop' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell helper lost its slop-breach cancellation — the F41 fix removed the fast-swipe guard"
echo "ok: F41 — both long-press paths hold the standard timeout + 100 ms; slop cancellation kept on both"
# (g) F42 — clock centres on the wider canvas, width-derived slide, grows ~10%, replacement centres too.
grep -F 'val clockExpandFrac = ((0.256f - canvasEndFrac) / (0.256f - 0.0625f)).coerceIn(0f, 1f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no clockExpandFrac — the F42 centred slide is not derived from the canvas tween"
grep -F 'clockExpandFrac * (maxWidthPx * 0.5f - clockAnchorPx - clockSlotSizePx.width * clockScale / 2f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock slide is not derived from the measured clock width — the F42 fix is not in"
grep -F 'clockExpandFrac * (maxWidthPx * 0.5f - clockAnchorPx - clockSlotSizePx.width / 2f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt replacement slide is not derived from the measured clock width — the F42 fix is incomplete"
grep -F 'translationX = clockSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock never translates — the F42 slide is not applied"
[ "$(grep -F -c 'translationX = clockSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "1" ] \
  || fail "HomeScreen.kt clock slide count is not 1 — the F42 slide is wired to the wrong site"
grep -F 'translationX = clockReplacementSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt replacement never translates — the F42 slide is not applied to the replacement"
if grep -F 'val clockSlidePx = (0.256f - canvasEndFrac) * 0.5f * with(density) { maxWidth.toPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still has the P107 half-freed-width slide — the F42 fix is not in"
fi
grep -F 'label = "clockScale"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt lost the clockScale animation — the F42 fix broke the D163 growth"
grep -F 'scaleX = clockScale' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock does not scale with clockScale — the F42 fix broke the D163 growth"
grep -F 'transformOrigin = TransformOrigin(0f, 0f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock scale does not pivot on the top-start corner — the clock would drift from its centre"
echo "ok: F42 — clock centres on the wider canvas from its measured width, grows ~10%, replacement centres too"
# (h) Dex guard + startup gate — re-grepped here so gate 80 stands
# alone (PERMANENT, never removed to get a build green).
DEXDUMP="$(ls "$ANDROID_HOME"/build-tools/*/dexdump 2>/dev/null | sort -V | tail -1)"
[ -n "$DEXDUMP" ] || fail "dexdump not found under \$ANDROID_HOME/build-tools"
DEX_MAX=0
DEX_WORST=""
for dex in "$WORK"/classes*.dex; do
  DEX_OUT="$("$DEXDUMP" -d "$dex" 2>/dev/null | awk '
    /Class descriptor/ { cls=$0; f = (cls ~ /Lcom\/otto\/launcher\//); meth="" }
    f && /name[ ]+: / { meth=$0 }
    f && /registers[ ]+: [0-9]+/ { n=$3+0; if (n > max) { max=n; worst=cls " :: " meth } }
    END { print max+0; print worst }')"
  DEX_N="$(echo "$DEX_OUT" | head -1)"
  DEX_W="$(echo "$DEX_OUT" | tail -1)"
  if [ "$DEX_N" -gt "$DEX_MAX" ]; then DEX_MAX="$DEX_N"; DEX_WORST="$(basename "$dex"): $DEX_W"; fi
done
[ "$DEX_MAX" -le 255 ] || fail "dex guard: an app method uses $DEX_MAX registers (> 255) — $DEX_WORST"
echo "ok: dex guard — no app method over 255 registers (max $DEX_MAX)"
grep -F 'createAndroidComposeRule<MainActivity>' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest does not load MainActivity — the startup gate is missing"
grep -F 'testDebugUnitTest' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "CI does not run testDebugUnitTest — the startup gate never runs"
echo "ok: startup gate present — Robolectric test loads MainActivity, CI runs testDebugUnitTest"
# (i) Feed byte-identical 1.0.2 — re-grepped here so gate 80 stands
# alone. No feed code changes in this build.
if [ -n "${2:-}" ]; then
  FEED_APK="$2"
  FEED_SHA="$(sha256sum "$FEED_APK" | awk '{print $1}')"
  FEED_SIZE="$(stat -c %s "$FEED_APK")"
  [ "$FEED_SHA" = "3de71d16caf7ba9c6edebbc08d86037f13a20eda1f42adb0b0baec2a96710a0e" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: SHA-256 $FEED_SHA"
  [ "$FEED_SIZE" = "2454002" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: size $FEED_SIZE B (want 2454002)"
echo "ok: Feed byte-identical to 1.0.2 (SHA-256 + 2454002 B)"
else
echo "ok: Feed byte-identical check skipped (no Feed APK passed as \$2)"
fi
# (j) Workflow release upload — copied from gate 79(j) verbatim
# (Robert, 2026-12-07 00:36 EST): the workflow itself uploads both
# APKs to the draft release — the tag ref is created by the early
# "Create release tag" step right after checkout (P106 push 6; the
# create command does not create it, and creating it in the release
# step raced the release service — P106 push 5). ONE release step
# at the END of the build job, push-only, with contents: write on
# the job token; the step deletes any previous draft for the tag
# (so the tag and the assets agree across multiple pushes) and
# creates the draft with both APKs. DRAFT ONLY — publish stays
# Robert's release gate. The draft itself is verified by tag after
# CI goes green (draft true, tag -> tip commit, both assets exact
# sizes + SHAs, body with both SHAs + the ## sections) — that
# check lives in the coordinator's verification, not here.
grep -F 'contents: write' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no contents: write — the release step cannot create the draft"
grep -F 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no release-upload step — the workflow does not upload to the draft"
grep -F "if: github.event_name == 'push'" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step has no push-only gate — PRs would create releases"
grep -F 'GH_TOKEN: ${{ github.token }}' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step has no GH_TOKEN — gh cannot authenticate"
grep -F 'gh release delete' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never deletes the previous draft — the tag and assets could disagree across pushes"
grep -F 'gh release create' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never creates the draft — the workflow uploads nothing"
# P106 push 6: the tag ref is created by an EARLY step ("Create
# release tag", right after checkout), not in the release step —
# push 5 created it ~0.2s before the release create and the
# release service had not seen it yet, so the draft was created
# untagged (no link to the tag, by-tag lookup 404). The release
# step must NOT delete the tag and must verify the tag points at
# this push before creating the release.
grep -F 'name: Create release tag' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no early tag-creation step — the release step would race the release service (P106 push 5)"
TAGSTEP_LINE=$(grep -n 'name: Create release tag' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
RELSTEP_LINE=$(grep -n 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
[ "$TAGSTEP_LINE" -lt "$RELSTEP_LINE" ] \
  || fail "android.yml tag-creation step is not before the release step — the tag would not be visible in time"
grep -F 'gh api "repos/$GITHUB_REPOSITORY/git/refs"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml never creates the tag ref via the git-refs API — the draft would be untagged"
grep -F 'ref="refs/tags/$TAG"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml tag creation does not target refs/tags/\$TAG — the tag would be wrong"
grep -F 'sha="$GITHUB_SHA"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml tag creation is not anchored at \$GITHUB_SHA — the tag could point at the wrong commit"
if grep -F -q -- '--cleanup-tag' "$ROOT/.github/workflows/android.yml"; then
  fail "android.yml still uses --cleanup-tag in the release step — it would delete the tag the early step created"
fi
grep -F "TAG_SHA=\$(gh api" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not verify the tag points at this push before creating the release"
grep -F -- '--draft' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not create a DRAFT — it would publish"
grep -F 'app/build/outputs/apk/release/app-release.apk' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never uploads the Otto APK — the draft would have no release build"
grep -F 'otto-feed/build/outputs/apk/debug/otto-feed-debug.apk' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never uploads the Feed APK — the draft would have no Feed build"
grep -F "VERSION=\$(grep -m1 'versionName = ' app/build.gradle.kts | awk -F'\"' '{print \$2}')" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not read the version from build.gradle.kts — the tag could be wrong"
REL_LINE=$(grep -n 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
FEED_UPLOAD_LINE=$(grep -n 'name: Upload Otto Feed companion APK' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
[ "$REL_LINE" -gt "$FEED_UPLOAD_LINE" ] \
  || fail "android.yml release step is not after the artifact uploads — it is not the last step"
echo "ok: workflow release upload — draft-only, push-only, both APKs, delete+recreate, last step"
# (k) F45 — rail off: clock centred + down-shift present + pill centred-above-clock placement present.
grep -F 'val clockDropDp = 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no clockDropDp — the F45 clock down-shift is not in"
grep -F 'val clockDropPx = clockExpandFrac * with(density) { clockDropDp.toPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock drop is not driven by clockExpandFrac — the F45 drop is not on the shared tween"
[ "$(grep -F -c 'translationY = clockDropPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "2" ] \
  || fail "HomeScreen.kt does not drop both the clock and its replacement — the F45 drop is not applied"
grep -F 'val pillRailOffOffset = run {' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no pillRailOffOffset — the F45/F54 pill anchor is not in"
grep -F 'val pillOffsetNow = IntOffset(' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no pillOffsetNow lerp — the F45 centred pill is not in"
grep -F '.offset { pillOffsetNow }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt pill does not use its tweened offset — the F45 placement is not wired"
echo "ok: F45 — clock drops rail-off (8.dp — F56); pill top-right, level with the battery and signal bubbles (F54)"
# (l) F45 — battery + signal/Wi-Fi bubbles unmoved vs rail-on.
grep -F '.padding(start = 18.dp, top = 26.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt battery bubble moved — the F45 fix moved the battery"
grep -F 'val railOffStart = 18.dp + batteryWidthDp + 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt signal group rail-off start moved — the F45 fix moved the group"
grep -F '.padding(start = railOffStart, top = 26.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt signal group rail-off placement moved — the F45 fix moved the group"
grep -F 'targetValue = if (!railEnabled || railVisible) 0.dp else 90.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt groupSlideX moved — the F45 fix moved the autohide slide"
echo "ok: F45 — battery + signal/Wi-Fi bubbles unmoved (battery top-left, group next to it rail-off)"
# (m) F45 — all three movements share the one tween; rail-on return + autohide same.
grep -F 'railExpandFrac = clockExpandFrac,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt does not pass the clock tween fraction to StatusBubbles — the pill is not on the shared tween"
grep -F '(pillAnchor.x + (pillRailOffOffset.x - pillAnchor.x) * railExpandFrac).roundToInt(),' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt pill lerp does not use railExpandFrac — the pill is not on the shared tween"
grep -F 'val railExpanded = !settings.railVisible || !railAutohideVisible' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt railExpanded driver is gone — autohide no longer shares the rail-off arrangement"
if grep -F 'val pillSlide = remember { Animatable(0.dp, Dp.VectorConverter) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has pillSlide — the pill has a second animation, not the one tween"
fi
if grep -F 'LaunchedEffect(railEnabled, railVisible)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has the rail-state effect — the pill has a second animation, not the one tween"
fi
echo "ok: F45 — clock drop, pill move and canvas share the one 300ms tween; return + autohide same"

echo "== 81. P110 1.2.4 (F47 no shaded box on long-press, F48 rounded bottom corners on long popups, F49 pill below the cutout, F41/F42/F45/F46 held) =="
# Discrimination: MUST fail on the P109 tree/APK and pass on P110.
# (a) Version: the shipped APK must be the P110 build (same BADGING
# captured in gate 10 — re-grepped here so gate 81 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
# (b) Release build: the Otto APK must NOT be debuggable — the
# mirror of the feed gate (which REQUIRES debuggable, because the
# Google app only serves its overlay to debuggable apps). A release
# APK carrying application-debuggable means the workflow still
# builds debug.
if echo "$BADGING" | grep '^application-debuggable$' > /dev/null; then
  fail "the Otto APK is debuggable — the release build still carries application-debuggable"
fi
echo "ok: release build — not debuggable"
# (c) The release build type is signed with the D58 permanent key:
# the env-gated signingConfig mirrors debug exactly (same
# OTTO_KEYSTORE_PATH conditional, same signingConfigs "otto").
# Without it the release APK ships without the permanent key and
# will NOT install over 1.2.3. The cert itself is checked by
# gate 10 (OTTO_CERT_SHA256) on the built APK.
awk '/^        release \{/{p=1} p{print} p && /^        \}/{exit}' "$ROOT/app/build.gradle.kts" > "$WORK/releaseblock.txt"
grep -F 'signingConfig = signingConfigs.getByName("otto")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release build type has no signingConfig — the release APK ships without the D58 permanent key and will not install over 1.2.3"
grep -F 'System.getenv("OTTO_KEYSTORE_PATH")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release signingConfig is not env-gated — the build breaks where the key is absent"
[ "$(grep -F -c 'signingConfig = signingConfigs.getByName("otto")' "$ROOT/app/build.gradle.kts")" = "2" ] \
  || fail "build.gradle.kts does not sign both build types with the otto config — debug and release must mirror"
echo "ok: release build type signed with the D58 key (env-gated, mirrors debug)"
# (d) F47 — no shaded box on long-press: the canvas icon-cell
# indication is suppressed. canvasItemGestures no longer applies
# .indication(...) at all (zero hits for 'indication(' in Canvas.kt),
# and the dead press machinery is gone with it (the remembered
# interactionSource, the PressInteraction emissions, the four
# imports). The detector itself is untouched — tap still launches,
# long-press still opens the popup. Device re-test is the proof:
# long-press an icon, no shaded box, popup opens, tap launches.
[ "$(grep -F -c 'indication(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")" = "0" ] \
  || fail "Canvas.kt still applies an indication to a cell — the F47 shaded box is not gone"
if grep -F 'LocalIndication.current' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still references LocalIndication.current — the F47 suppression is incomplete"
fi
if grep -F 'PressInteraction' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has PressInteraction machinery — the F47 cleanup is incomplete"
fi
if grep -F 'MutableInteractionSource' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has an interactionSource — the F47 cleanup is incomplete"
fi
grep -F 'onTap = { onLaunchApp(app) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt app cell does not launch on tap — the F47 fix broke the tap path"
grep -F 'CellGestureOutcome.TAP ->' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector has no TAP outcome — the tap path is gone"
grep -F 'currentOnTap()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector never fires onTap — the tap path is dead"
grep -F 'currentOnLongPress()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector never fires onLongPress — the popup path is dead"
echo "ok: F47 — no indication on canvas cells; tap launches, long-press opens the popup"
# (e) F48 — square bottom corners on long popups: the shell's clip is
# the outermost visual constraint on the scrolling content. In
# FloatingMenuShell the clip + frost + border sit BEFORE
# .verticalScroll (outside the scroll node), so the clip's outline is
# viewport-sized and the bottom corners stay rounded on long menus.
# The 12dp shape, 1.5dp border and 75% height cap are kept.
# Device re-test is the proof: Messenger long popup, corners rounded
# top and bottom, menu stays above the dock.
CLIP_LINE=$(grep -n '.clip(RoundedCornerShape(12.dp))' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" | head -1 | cut -d: -f1)
BORDER_LINE=$(grep -n '.border(1.5.dp, border, RoundedCornerShape(12.dp))' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" | head -1 | cut -d: -f1)
SCROLL_LINE=$(grep -n '.verticalScroll(rememberScrollState())' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" | head -1 | cut -d: -f1)
[ -n "$CLIP_LINE" ] && [ -n "$BORDER_LINE" ] && [ -n "$SCROLL_LINE" ] \
  || fail "FloatingMenuShell is missing its clip, border or verticalScroll — the F48 shell shape is gone"
[ "$CLIP_LINE" -lt "$SCROLL_LINE" ] \
  || fail "FloatingMenuShell clips AFTER verticalScroll — the clip is inside the scroll node and long menus go square at the bottom (F48)"
[ "$BORDER_LINE" -lt "$SCROLL_LINE" ] \
  || fail "FloatingMenuShell borders AFTER verticalScroll — the border outline is content-sized and its bottom stroke sits below the viewport (F48)"
grep -F '.frostStrong(hazeState, fill)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "FloatingMenuShell lost its frost — the F48 reorder dropped the haze background"
grep -F '.heightIn(max = screenHeight * 0.75f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "FloatingMenuShell lost its 75% height cap — the F48 reorder dropped the cap"
echo "ok: F48 — clip + frost + border before verticalScroll; 12dp shape, border, 75% cap kept"
# (f) F49 — rail-off pill clear of the camera cutout at its NEW
# top-right spot (P112 F54): the centred-above-clock anchor is gone,
# so the cutout floor dies with it — the pill sits at top 26.dp,
# right-anchored 18.dp from the screen edge, the rightmost groupWidth.
# The cutout is centred; the pill's span never overlaps it — the same
# horizontal-clearance argument that already covers the battery and
# the signal group at top 26.dp. The clock drop is 8.dp (F56);
# the shared tween is held (see (i) F45).
# Device re-test is the proof: rail off, pill fully clear of the
# cutout at the top-right, level with the battery and signal bubbles.
grep -F 'val top = with(density) { 26.dp.roundToPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt rail-off pill top is not 26.dp — the F54 top-right anchor is not in"
grep -F 'val left = (homeSize.width - with(density) { 18.dp.roundToPx() } - widthPx).coerceAtLeast(0)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt rail-off pill is not right-anchored at 18.dp — the F54 top-right anchor is not in"
if grep -F 'cutoutFloorPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has a cutout floor — the F54 relocation removed the centred anchor"
fi
if grep -F 'clockRailOffTopPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still anchors the pill to the derived clock top — the F54 relocation is incomplete"
fi
grep -F 'val clockDropDp = 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock drop is not 8.dp — the F56 fix is not in"
echo "ok: F49 — rail-off pill top-right at 26.dp, 18.dp from the right edge, clear of the centred cutout; clock drop 8.dp (F56)"
# (g) Dex guard + startup gate — re-grepped here so gate 81 stands
# alone (PERMANENT, never removed to get a build green).
DEXDUMP="$(ls "$ANDROID_HOME"/build-tools/*/dexdump 2>/dev/null | sort -V | tail -1)"
[ -n "$DEXDUMP" ] || fail "dexdump not found under \$ANDROID_HOME/build-tools"
DEX_MAX=0
DEX_WORST=""
for dex in "$WORK"/classes*.dex; do
  DEX_OUT="$("$DEXDUMP" -d "$dex" 2>/dev/null | awk '
    /Class descriptor/ { cls=$0; f = (cls ~ /Lcom\/otto\/launcher\//); meth="" }
    f && /name[ ]+: / { meth=$0 }
    f && /registers[ ]+: [0-9]+/ { n=$3+0; if (n > max) { max=n; worst=cls " :: " meth } }
    END { print max+0; print worst }')"
  DEX_N="$(echo "$DEX_OUT" | head -1)"
  DEX_W="$(echo "$DEX_OUT" | tail -1)"
  if [ "$DEX_N" -gt "$DEX_MAX" ]; then DEX_MAX="$DEX_N"; DEX_WORST="$(basename "$dex"): $DEX_W"; fi
done
[ "$DEX_MAX" -le 255 ] || fail "dex guard: an app method uses $DEX_MAX registers (> 255) — $DEX_WORST"
echo "ok: dex guard — no app method over 255 registers (max $DEX_MAX)"
grep -F 'createAndroidComposeRule<MainActivity>' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest does not load MainActivity — the startup gate is missing"
grep -F 'testDebugUnitTest' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "CI does not run testDebugUnitTest — the startup gate never runs"
echo "ok: startup gate present — Robolectric test loads MainActivity, CI runs testDebugUnitTest"
# (h) Feed byte-identical 1.0.2 — re-grepped here so gate 81 stands
# alone. No feed code changes in this build.
if [ -n "${2:-}" ]; then
  FEED_APK="$2"
  FEED_SHA="$(sha256sum "$FEED_APK" | awk '{print $1}')"
  FEED_SIZE="$(stat -c %s "$FEED_APK")"
  [ "$FEED_SHA" = "3de71d16caf7ba9c6edebbc08d86037f13a20eda1f42adb0b0baec2a96710a0e" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: SHA-256 $FEED_SHA"
  [ "$FEED_SIZE" = "2454002" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: size $FEED_SIZE B (want 2454002)"
echo "ok: Feed byte-identical to 1.0.2 (SHA-256 + 2454002 B)"
else
echo "ok: Feed byte-identical check skipped (no Feed APK passed as \$2)"
fi
# (i) F41/F42/F45/F46 behaviour held — the P109 repairs, re-grepped
# here so gate 81 stands alone (verbatim from gate 80 (f)/(g)/(d)/
# (k)/(l)/(m), relabelled (i)). No popup on repeated swipes; clock
# centred rail-off; pill centred above the clock; long-press opens
# the popup; move drags. Device re-test is the proof.
# (i) F41 (held) — both long-press paths hold the standard timeout + 100 ms;
# slop cancellation kept on both.
grep -F 'private const val LONG_PRESS_EXTRA_MS = 100L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no shared long-press extra — the F41 longer hold is not in"
grep -F 'withTimeout(viewConfiguration.longPressTimeoutMillis + LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector does not use the longer hold — slow swipes still fire the app popup (F41)"
grep -F 'postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong() + WIDGET_LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame does not use the longer hold — slow swipes still fire the widget popup (F41)"
grep -F 'removeCallbacks(longPressRunnable)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame lost its slop cancellation — the F41 fix removed the fast-swipe guard"
grep -F '.getDistance() > slop' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell helper lost its slop-breach cancellation — the F41 fix removed the fast-swipe guard"
echo "ok: F41 — both long-press paths hold the standard timeout + 100 ms; slop cancellation kept on both"
# (i) F42 (held) — clock centres on the wider canvas, width-derived slide, grows ~10%, replacement centres too.
grep -F 'val clockExpandFrac = ((0.256f - canvasEndFrac) / (0.256f - 0.0625f)).coerceIn(0f, 1f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no clockExpandFrac — the F42 centred slide is not derived from the canvas tween"
grep -F 'clockExpandFrac * (maxWidthPx * 0.5f - clockAnchorPx - clockSlotSizePx.width * clockScale / 2f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock slide is not derived from the measured clock width — the F42 fix is not in"
grep -F 'clockExpandFrac * (maxWidthPx * 0.5f - clockAnchorPx - clockSlotSizePx.width / 2f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt replacement slide is not derived from the measured clock width — the F42 fix is incomplete"
grep -F 'translationX = clockSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock never translates — the F42 slide is not applied"
[ "$(grep -F -c 'translationX = clockSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "1" ] \
  || fail "HomeScreen.kt clock slide count is not 1 — the F42 slide is wired to the wrong site"
grep -F 'translationX = clockReplacementSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt replacement never translates — the F42 slide is not applied to the replacement"
if grep -F 'val clockSlidePx = (0.256f - canvasEndFrac) * 0.5f * with(density) { maxWidth.toPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still has the P107 half-freed-width slide — the F42 fix is not in"
fi
grep -F 'label = "clockScale"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt lost the clockScale animation — the F42 fix broke the D163 growth"
grep -F 'scaleX = clockScale' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock does not scale with clockScale — the F42 fix broke the D163 growth"
grep -F 'transformOrigin = TransformOrigin(0f, 0f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock scale does not pivot on the top-start corner — the clock would drift from its centre"
echo "ok: F42 — clock centres on the wider canvas from its measured width, grows ~10%, replacement centres too"
# (i) F46 (held) — cell detector catches the pointer timeout exception.
grep -F 'import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt does not import PointerEventTimeoutCancellationException — the F46 catch cannot match the scope timeout (F46)"
grep -F 'catch (_: PointerEventTimeoutCancellationException)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector does not catch PointerEventTimeoutCancellationException — the timeout still escapes to awaitEachGesture (F46)"
if grep -F 'import kotlinx.coroutines.TimeoutCancellationException' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still imports kotlinx TimeoutCancellationException — the F46 import swap is incomplete"
fi
if grep -F 'catch (_: TimeoutCancellationException)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt cell detector still catches TimeoutCancellationException — the F46 fix is not in (the pointer timeout is not a TimeoutCancellationException)"
fi
grep -F 'PointerEventPass.Initial' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector lost its Initial-pass awaits — the F46 fix broke the F43 repair"
[ "$(grep -F -c 'awaitPointerEvent(PointerEventPass.Initial)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")" = "3" ] \
  || fail "Canvas.kt Initial-pass await count is not 3 — the F46 fix changed the F43 loop shape"
grep -F 'down.consume()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector lost the down claim — the F46 fix removed the claim"
grep -F 'if (change.position == change.previousPosition && change.pressed) continue' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector lost the re-delivered-down skip — the F46 fix removed the skip"
grep -F '.getDistance() > slop' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell helper lost its slop-breach cancellation — the F46 fix removed the fast-swipe guard"
[ "$(grep -F -c 'else Modifier.canvasItemGestures(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")" = "4" ] \
  || fail "Canvas.kt does not use canvasItemGestures at all four cell sites — the F46 fix is incomplete"
grep -F 'combinedClickable(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  && fail "Canvas.kt still uses combinedClickable on a cell — the F46 fix regressed to the old detector"
grep -F 'private const val LONG_PRESS_EXTRA_MS = 100L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt lost the shared long-press extra — the F46 fix broke the F41 hold"
echo "ok: F46 — cell detector catches PointerEventTimeoutCancellationException; F43 loop, slop, four sites, +100ms kept"
# (i) F45 (held) — rail off: clock centred + down-shift present + pill centred-above-clock placement present.
grep -F 'val clockDropDp = 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no clockDropDp — the F45 clock down-shift is not in"
grep -F 'val clockDropPx = clockExpandFrac * with(density) { clockDropDp.toPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock drop is not driven by clockExpandFrac — the F45 drop is not on the shared tween"
[ "$(grep -F -c 'translationY = clockDropPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "2" ] \
  || fail "HomeScreen.kt does not drop both the clock and its replacement — the F45 drop is not applied"
grep -F 'val pillRailOffOffset = run {' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no pillRailOffOffset — the F45/F54 pill anchor is not in"
grep -F 'val pillOffsetNow = IntOffset(' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no pillOffsetNow lerp — the F45 centred pill is not in"
grep -F '.offset { pillOffsetNow }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt pill does not use its tweened offset — the F45 placement is not wired"
echo "ok: F45 — clock drops rail-off (8.dp — F56); pill top-right, level with the battery and signal bubbles (F54)"
# (i) F45 (held) — battery + signal/Wi-Fi bubbles unmoved vs rail-on.
grep -F '.padding(start = 18.dp, top = 26.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt battery bubble moved — the F45 fix moved the battery"
grep -F 'val railOffStart = 18.dp + batteryWidthDp + 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt signal group rail-off start moved — the F45 fix moved the group"
grep -F '.padding(start = railOffStart, top = 26.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt signal group rail-off placement moved — the F45 fix moved the group"
grep -F 'targetValue = if (!railEnabled || railVisible) 0.dp else 90.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt groupSlideX moved — the F45 fix moved the autohide slide"
echo "ok: F45 — battery + signal/Wi-Fi bubbles unmoved (battery top-left, group next to it rail-off)"
# (i) F45 (held) — all three movements share the one tween; rail-on return + autohide same.
grep -F 'railExpandFrac = clockExpandFrac,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt does not pass the clock tween fraction to StatusBubbles — the pill is not on the shared tween"
grep -F '(pillAnchor.x + (pillRailOffOffset.x - pillAnchor.x) * railExpandFrac).roundToInt(),' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt pill lerp does not use railExpandFrac — the pill is not on the shared tween"
grep -F 'val railExpanded = !settings.railVisible || !railAutohideVisible' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt railExpanded driver is gone — autohide no longer shares the rail-off arrangement"
if grep -F 'val pillSlide = remember { Animatable(0.dp, Dp.VectorConverter) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has pillSlide — the pill has a second animation, not the one tween"
fi
if grep -F 'LaunchedEffect(railEnabled, railVisible)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has the rail-state effect — the pill has a second animation, not the one tween"
fi
echo "ok: F45 — clock drop, pill move and canvas share the one 300ms tween; return + autohide same"
# (j) Workflow release upload — copied from gate 80(j) verbatim
# (Robert, 2026-12-07 00:36 EST): the workflow itself uploads both
# APKs to the draft release — the tag ref is created by the early
# "Create release tag" step right after checkout (P106 push 6; the
# create command does not create it, and creating it in the release
# step raced the release service — P106 push 5). ONE release step
# at the END of the build job, push-only, with contents: write on
# the job token; the step deletes any previous draft for the tag
# (so the tag and the assets agree across multiple pushes) and
# creates the draft with both APKs. DRAFT ONLY — publish stays
# Robert's release gate. The draft itself is verified by tag after
# CI goes green (draft true, tag -> tip commit, both assets exact
# sizes + SHAs, body with both SHAs + the ## sections) — that
# check lives in the coordinator's verification, not here.
grep -F 'contents: write' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no contents: write — the release step cannot create the draft"
grep -F 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no release-upload step — the workflow does not upload to the draft"
grep -F "if: github.event_name == 'push'" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step has no push-only gate — PRs would create releases"
grep -F 'GH_TOKEN: ${{ github.token }}' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step has no GH_TOKEN — gh cannot authenticate"
grep -F 'gh release delete' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never deletes the previous draft — the tag and assets could disagree across pushes"
grep -F 'gh release create' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never creates the draft — the workflow uploads nothing"
# P106 push 6: the tag ref is created by an EARLY step ("Create
# release tag", right after checkout), not in the release step —
# push 5 created it ~0.2s before the release create and the
# release service had not seen it yet, so the draft was created
# untagged (no link to the tag, by-tag lookup 404). The release
# step must NOT delete the tag and must verify the tag points at
# this push before creating the release.
grep -F 'name: Create release tag' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no early tag-creation step — the release step would race the release service (P106 push 5)"
TAGSTEP_LINE=$(grep -n 'name: Create release tag' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
RELSTEP_LINE=$(grep -n 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
[ "$TAGSTEP_LINE" -lt "$RELSTEP_LINE" ] \
  || fail "android.yml tag-creation step is not before the release step — the tag would not be visible in time"
grep -F 'gh api "repos/$GITHUB_REPOSITORY/git/refs"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml never creates the tag ref via the git-refs API — the draft would be untagged"
grep -F 'ref="refs/tags/$TAG"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml tag creation does not target refs/tags/\$TAG — the tag would be wrong"
grep -F 'sha="$GITHUB_SHA"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml tag creation is not anchored at \$GITHUB_SHA — the tag could point at the wrong commit"
if grep -F -q -- '--cleanup-tag' "$ROOT/.github/workflows/android.yml"; then
  fail "android.yml still uses --cleanup-tag in the release step — it would delete the tag the early step created"
fi
grep -F "TAG_SHA=\$(gh api" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not verify the tag points at this push before creating the release"
grep -F -- '--draft' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not create a DRAFT — it would publish"
grep -F 'app/build/outputs/apk/release/app-release.apk' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never uploads the Otto APK — the draft would have no release build"
grep -F 'otto-feed/build/outputs/apk/debug/otto-feed-debug.apk' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never uploads the Feed APK — the draft would have no Feed build"
grep -F "VERSION=\$(grep -m1 'versionName = ' app/build.gradle.kts | awk -F'\"' '{print \$2}')" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not read the version from build.gradle.kts — the tag could be wrong"
REL_LINE=$(grep -n 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
FEED_UPLOAD_LINE=$(grep -n 'name: Upload Otto Feed companion APK' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
[ "$REL_LINE" -gt "$FEED_UPLOAD_LINE" ] \
  || fail "android.yml release step is not after the artifact uploads — it is not the last step"
echo "ok: workflow release upload — draft-only, push-only, both APKs, delete+recreate, last step"

echo "== 82. P111 1.2.5 (F50 shorter long-press hold, F51 popup inside the screen, F52 thinner rail-off clock + 8dp pill gap, F53 bubbles hide only on coverage, F47/F48/F49 held) =="
# Discrimination: MUST fail on the P110 tree/APK and pass on P111.
# (a) Version: the shipped APK must be the P111 build (same BADGING
# captured in gate 10 — re-grepped here so gate 82 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
# (b) Release build: the Otto APK must NOT be debuggable — the
# mirror of the feed gate (which REQUIRES debuggable, because the
# Google app only serves its overlay to debuggable apps). A release
# APK carrying application-debuggable means the workflow still
# builds debug.
if echo "$BADGING" | grep '^application-debuggable$' > /dev/null; then
  fail "the Otto APK is debuggable — the release build still carries application-debuggable"
fi
echo "ok: release build — not debuggable"
# (c) The release build type is signed with the D58 permanent key:
# the env-gated signingConfig mirrors debug exactly (same
# OTTO_KEYSTORE_PATH conditional, same signingConfigs "otto").
# Without it the release APK ships without the permanent key and
# will NOT install over 1.2.4. The cert itself is checked by
# gate 10 (OTTO_CERT_SHA256) on the built APK.
awk '/^        release \{/{p=1} p{print} p && /^        \}/{exit}' "$ROOT/app/build.gradle.kts" > "$WORK/releaseblock.txt"
grep -F 'signingConfig = signingConfigs.getByName("otto")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release build type has no signingConfig — the release APK ships without the D58 permanent key and will not install over 1.2.4"
grep -F 'System.getenv("OTTO_KEYSTORE_PATH")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release signingConfig is not env-gated — the build breaks where the key is absent"
[ "$(grep -F -c 'signingConfig = signingConfigs.getByName("otto")' "$ROOT/app/build.gradle.kts")" = "2" ] \
  || fail "build.gradle.kts does not sign both build types with the otto config — debug and release must mirror"
echo "ok: release build type signed with the D58 key (env-gated, mirrors debug)"
# (d) F50/F58 — the long-press hold is split: cells keep the F50 extra
# of 100 ms (total ~500 ms), widgets take their own 200 ms extra (total
# ~600 ms, the pre-F50 value — P113 F58). F41 still holds: both paths
# still use an extra, and the slop cancellation is kept on both — only
# the widget value changed, never to zero on either path. Device
# re-test is the proof: hold an icon, the popup appears after the
# shorter hold; hold a widget, it takes clearly longer; repeated slow
# swipes never open a popup; tap still launches.
grep -F 'private const val LONG_PRESS_EXTRA_MS = 100L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt long-press extra is not 100 ms — the F50 retune is not in"
grep -F 'private const val WIDGET_LONG_PRESS_EXTRA_MS = 200L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no 200 ms widget long-press extra — the F58 split is not in"
if grep -F 'private const val LONG_PRESS_EXTRA_MS = 200L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt cell long-press extra is 200 ms — the F58 split put the widget value on the cell path"
fi
grep -F 'withTimeout(viewConfiguration.longPressTimeoutMillis + LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector does not use the longer hold — slow swipes still fire the app popup (F41)"
grep -F 'postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong() + WIDGET_LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame does not use the longer hold — slow swipes still fire the widget popup (F41)"
grep -F 'removeCallbacks(longPressRunnable)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame lost its slop cancellation — the F50 retune removed the fast-swipe guard"
grep -F '.getDistance() > slop' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell helper lost its slop-breach cancellation — the F50 retune removed the fast-swipe guard"
echo "ok: F50/F58 — long-press extra 100 ms cells, 200 ms widgets; F41 slop guards kept"
# (e) F51 — the popup never draws off-screen: all five canvas call
# sites pass the cutout-aware drawerTop as their topInset (the P102
# F1 defect again — the bare statusBarTop is 0 while the status bar
# is hidden, so the clamp sat at 8.dp and the menu's top-left corner
# landed in the display's rounded corner). The clamped top is now
# drawerTop + 8.dp (~53-55.dp on Robert's device): clear of the
# corner curve and ~8.dp below the cutout. The 75% height cap is
# UNCHANGED — it can never bind (band bottomPx - topPx ~= 729.dp vs
# cap 692.dp; bottomInset + topInset + 16 <= 231.dp with ~28-30.dp
# to spare), so a capped menu flipped up always lands with its
# bottom above the dock and its top at topPx. Device re-test is the
# proof: Messenger long popup, all four corners visible inside the
# screen with margin, rail on and rail off.
[ "$(grep -F -c 'topInset = drawerTop,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "7" ] \
  || fail "HomeScreen.kt does not pass drawerTop at all seven popup call sites — the F51 clamp input is not in"
[ "$(grep -F -c 'topInset = statusBarTop,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "0" ] \
  || fail "HomeScreen.kt still passes the bare statusBarTop at a popup call site — the F51 clamp input is defeated"
grep -F '.heightIn(max = screenHeight * 0.75f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "FloatingMenuShell lost its 75% height cap — the F51 fix shrank the cap"
echo "ok: F51 — all seven popup sites pass drawerTop; 75% cap kept"
# (f) F52 — the rail-off clock is thinner: ClockBox takes a
# verticalPadding param, animated on the shared 300 ms tween from
# railExpanded (8.dp rail-off, 12.dp rail-on); the rail-off drop is
# the 8.dp drop (P113 F56, Robert 2026-12-07 19:40 EST): clockTop =
# 62 + 8 = 70.dp, clock bottom ~178.6.dp against a canvas top of
# ~186.4.dp — ~8.dp clearance, a real gap. On Robert's device the derived drop was
# ~35.dp (cutoutTop ~59.dp), the clock top ~97.dp, the overlap ~19.dp.
# The 8dp pill-to-clock gap is SUPERSEDED by the P112
# (F54) relocation — the pill no longer sits above the clock, it
# sits top-right at 26.dp, level with the battery and signal
# bubbles, so the gap assertions die with the centred anchor and
# the pill formula is the new top-right anchor (below). Device
# re-test is the proof: rail off, clock visibly thinner, pill
# top-right level with the other bubbles, no overlap; pill fully
# clear of the cutout.
grep -F 'verticalPadding: Dp = 12.dp,' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClockBox.kt" > /dev/null \
  || fail "ClockBox.kt has no verticalPadding param — the F52 thinning has no input"
grep -F '.padding(horizontal = 20.dp, vertical = verticalPadding)' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClockBox.kt" > /dev/null \
  || fail "ClockBox.kt does not use the verticalPadding param — the F52 thinning is not wired"
grep -F 'val clockVerticalPadding by animateDpAsState(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no clockVerticalPadding animation — the F52 thinning is not on the shared tween"
grep -F 'targetValue = if (railExpanded) 8.dp else 12.dp,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock padding is not 8.dp rail-off / 12.dp rail-on — the F52 thinning value is wrong"
grep -F 'verticalPadding = clockVerticalPadding,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt does not pass verticalPadding to ClockBox — the F52 thinning is not wired"
grep -F 'val clockDropDp = 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock drop is not 8.dp — the F56 fix is not in"
grep -F 'val top = with(density) { 26.dp.roundToPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt rail-off pill top is not 26.dp — the F54 top-right anchor is not in"
grep -F 'val left = (homeSize.width - with(density) { 18.dp.roundToPx() } - widthPx).coerceAtLeast(0)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt rail-off pill is not right-anchored at 18.dp — the F54 top-right anchor is not in"
if grep -F 'maxOf(clockRailOffTopPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still anchors the pill to the derived clock top — the F54 relocation is incomplete"
fi
if grep -F 'cutoutFloorPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has a cutout floor — the F54 relocation removed the centred anchor"
fi
echo "ok: F52 — rail-off clock padding 8dp on the shared tween; 8.dp drop (F56); pill top-right at 26.dp (F54, 8dp gap superseded)"
# (g) F53/F55 — the bubbles hide only when a popup actually covers
# them, in BOTH rail states: StatusBubbles measures the signal group
# + pill and reports their union via onBubblesBounds (battery
# excluded — it never hides); HomeScreen tests the open popup's
# placed rect against that union with the F17 cover test
# (popupCoversBubbles), and the canvas-menu term in the visible gate
# fires only on coverage — the P105/1.0.3 always-hide-when-by-the-rail
# decision is overturned (P112 F55, Robert 2026-12-07 17:22 EST).
# The ghost pill rect is guarded too: the pill joins the union only
# while it is drawn, so a rail-off + zero-notifications popup cannot
# hide the bubbles through a frozen rail-on pill rect. The folder
# sheet stays unconditional (full-bleed, always covers the top). A
# second hide path stays closed: popupCoversRail is gated on the rail
# actually being shown, so a popup over the stale strip rect cannot
# hide the rail-off bubbles. Device re-test is the proof: rail off
# AND rail on, a popup not covering the bubbles leaves them visible;
# a popup covering them hides them.
grep -F 'var bubblesBounds by remember { mutableStateOf<IntRect?>(null) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no bubblesBounds state — the F53 cover test has nothing to test"
grep -F 'val popupCoversBubbles = popupRect != null && bubblesBounds != null &&' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no popupCoversBubbles cover test — the F53 gate is not in"
grep -F 'onBubblesBounds: (IntRect) -> Unit = {},' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no onBubblesBounds param — the F53 measurement has nowhere to go"
grep -F 'LaunchedEffect(groupBounds, pillBounds)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt does not report the bubbles union — the F53 measurement is not in"
grep -F 'onBubblesBounds = { rect -> bubblesBounds = rect },' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt does not wire onBubblesBounds — the F53 measurement never reaches the gate"
grep -F 'visible = !(sheetOnlyOpen || drawerOpen || settingsOpen || renameApp != null || popupCoversRail || canvasFolderItem != null || canvasMenuItem != null && popupCoversBubbles),' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt visible gate is not coverage-gated — a canvas popup still hides the bubbles whatever it covers (F53/F55)"
grep -F 'val popupCoversRail = settings.railVisible && popupRect != null && strip != null &&' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt popupCoversRail is not gated on the rail being shown — a popup over the stale strip rect still hides the rail-off bubbles (F53)"
grep -F 'val p = if (railEnabled || totalNotifications > 0) pillBounds else null' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt union still includes the pill when it is not drawn — the F55 ghost rect defeats the cover test"
if grep -F 'bubblesByRail' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still has the rail-on always-hide term — the F55 fix is not in"
fi
echo "ok: F53/F55 — bubble hide gated on actual popup coverage in both rail states; ghost pill rect guarded; folder sheet unconditional; popupCoversRail gated on the rail shown"
# (h) Dex guard + startup gate — re-grepped here so gate 82 stands
# alone (PERMANENT, never removed to get a build green).
DEXDUMP="$(ls "$ANDROID_HOME"/build-tools/*/dexdump 2>/dev/null | sort -V | tail -1)"
[ -n "$DEXDUMP" ] || fail "dexdump not found under \$ANDROID_HOME/build-tools"
DEX_MAX=0
DEX_WORST=""
for dex in "$WORK"/classes*.dex; do
  DEX_OUT="$("$DEXDUMP" -d "$dex" 2>/dev/null | awk '
    /Class descriptor/ { cls=$0; f = (cls ~ /Lcom\/otto\/launcher\//); meth="" }
    f && /name[ ]+: / { meth=$0 }
    f && /registers[ ]+: [0-9]+/ { n=$3+0; if (n > max) { max=n; worst=cls " :: " meth } }
    END { print max+0; print worst }')"
  DEX_N="$(echo "$DEX_OUT" | head -1)"
  DEX_W="$(echo "$DEX_OUT" | tail -1)"
  if [ "$DEX_N" -gt "$DEX_MAX" ]; then DEX_MAX="$DEX_N"; DEX_WORST="$(basename "$dex"): $DEX_W"; fi
done
[ "$DEX_MAX" -le 255 ] || fail "dex guard: an app method uses $DEX_MAX registers (> 255) — $DEX_WORST"
echo "ok: dex guard — no app method over 255 registers (max $DEX_MAX)"
grep -F 'createAndroidComposeRule<MainActivity>' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest does not load MainActivity — the startup gate is missing"
grep -F 'testDebugUnitTest' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "CI does not run testDebugUnitTest — the startup gate never runs"
echo "ok: startup gate present — Robolectric test loads MainActivity, CI runs testDebugUnitTest"
# (i) Feed byte-identical 1.0.2 — re-grepped here so gate 82 stands
# alone. No feed code changes in this build.
if [ -n "${2:-}" ]; then
  FEED_APK="$2"
  FEED_SHA="$(sha256sum "$FEED_APK" | awk '{print $1}')"
  FEED_SIZE="$(stat -c %s "$FEED_APK")"
  [ "$FEED_SHA" = "3de71d16caf7ba9c6edebbc08d86037f13a20eda1f42adb0b0baec2a96710a0e" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: SHA-256 $FEED_SHA"
  [ "$FEED_SIZE" = "2454002" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: size $FEED_SIZE B (want 2454002)"
echo "ok: Feed byte-identical to 1.0.2 (SHA-256 + 2454002 B)"
else
echo "ok: Feed byte-identical check skipped (no Feed APK passed as \$2)"
fi
# Held behaviour — the P110 repairs, re-grepped here so gate 82
# stands alone (verbatim from gate 81 (d)/(e)/(f)/(i), relabelled).
# No shaded box on hold; rounded corners top and bottom on long
# menus; pill below the cutout (re-tested — the F52 gap moved the
# clock, the pill is unmoved); F41/F42/F45/F46 as before.
# Device re-test is the proof.
# Held F47 — no shaded box on long-press: the canvas icon-cell
# indication is suppressed. canvasItemGestures no longer applies
# .indication(...) at all (zero hits for 'indication(' in Canvas.kt),
# and the dead press machinery is gone with it (the remembered
# interactionSource, the PressInteraction emissions, the four
# imports). The detector itself is untouched — tap still launches,
# long-press still opens the popup. Device re-test is the proof:
# long-press an icon, no shaded box, popup opens, tap launches.
[ "$(grep -F -c 'indication(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")" = "0" ] \
  || fail "Canvas.kt still applies an indication to a cell — the F47 shaded box is not gone"
if grep -F 'LocalIndication.current' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still references LocalIndication.current — the F47 suppression is incomplete"
fi
if grep -F 'PressInteraction' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has PressInteraction machinery — the F47 cleanup is incomplete"
fi
if grep -F 'MutableInteractionSource' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has an interactionSource — the F47 cleanup is incomplete"
fi
grep -F 'onTap = { onLaunchApp(app) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt app cell does not launch on tap — the F47 fix broke the tap path"
grep -F 'CellGestureOutcome.TAP ->' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector has no TAP outcome — the tap path is gone"
grep -F 'currentOnTap()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector never fires onTap — the tap path is dead"
grep -F 'currentOnLongPress()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector never fires onLongPress — the popup path is dead"
echo "ok: F47 — no indication on canvas cells; tap launches, long-press opens the popup"
# Held F48 — square bottom corners on long popups: the shell's clip is
# the outermost visual constraint on the scrolling content. In
# FloatingMenuShell the clip + frost + border sit BEFORE
# .verticalScroll (outside the scroll node), so the clip's outline is
# viewport-sized and the bottom corners stay rounded on long menus.
# The 12dp shape, 1.5dp border and 75% height cap are kept.
# Device re-test is the proof: Messenger long popup, corners rounded
# top and bottom, menu stays above the dock.
CLIP_LINE=$(grep -n '.clip(RoundedCornerShape(12.dp))' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" | head -1 | cut -d: -f1)
BORDER_LINE=$(grep -n '.border(1.5.dp, border, RoundedCornerShape(12.dp))' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" | head -1 | cut -d: -f1)
SCROLL_LINE=$(grep -n '.verticalScroll(rememberScrollState())' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" | head -1 | cut -d: -f1)
[ -n "$CLIP_LINE" ] && [ -n "$BORDER_LINE" ] && [ -n "$SCROLL_LINE" ] \
  || fail "FloatingMenuShell is missing its clip, border or verticalScroll — the F48 shell shape is gone"
[ "$CLIP_LINE" -lt "$SCROLL_LINE" ] \
  || fail "FloatingMenuShell clips AFTER verticalScroll — the clip is inside the scroll node and long menus go square at the bottom (F48)"
[ "$BORDER_LINE" -lt "$SCROLL_LINE" ] \
  || fail "FloatingMenuShell borders AFTER verticalScroll — the border outline is content-sized and its bottom stroke sits below the viewport (F48)"
grep -F '.frostStrong(hazeState, fill)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "FloatingMenuShell lost its frost — the F48 reorder dropped the haze background"
grep -F '.heightIn(max = screenHeight * 0.75f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "FloatingMenuShell lost its 75% height cap — the F48 reorder dropped the cap"
echo "ok: F48 — clip + frost + border before verticalScroll; 12dp shape, border, 75% cap kept"
# Held F49 — rail-off pill clear of the camera cutout at its NEW
# top-right spot (P112 F54): the centred-above-clock anchor is gone,
# so the cutout floor dies with it — the pill sits at top 26.dp,
# right-anchored 18.dp from the screen edge, the rightmost groupWidth.
# The cutout is centred; the pill's span never overlaps it — the same
# horizontal-clearance argument that already covers the battery and
# the signal group at top 26.dp. The clock drop is 8.dp (F56);
# the shared tween is held (see Held F45 below).
# Device re-test is the proof: rail off, pill fully clear of the
# cutout at the top-right, level with the battery and signal bubbles.
grep -F 'val top = with(density) { 26.dp.roundToPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt rail-off pill top is not 26.dp — the F54 top-right anchor is not in"
grep -F 'val left = (homeSize.width - with(density) { 18.dp.roundToPx() } - widthPx).coerceAtLeast(0)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt rail-off pill is not right-anchored at 18.dp — the F54 top-right anchor is not in"
if grep -F 'cutoutFloorPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has a cutout floor — the F54 relocation removed the centred anchor"
fi
if grep -F 'clockRailOffTopPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still anchors the pill to the derived clock top — the F54 relocation is incomplete"
fi
grep -F 'val clockDropDp = 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock drop is not 8.dp — the F56 fix is not in"
echo "ok: F49 — rail-off pill top-right at 26.dp, 18.dp from the right edge, clear of the centred cutout; clock drop 8.dp (F56)"
# Held F41 — both long-press paths hold the standard timeout + 100 ms;
# slop cancellation kept on both.
grep -F 'private const val LONG_PRESS_EXTRA_MS = 100L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no shared long-press extra — the F41 longer hold is not in"
grep -F 'withTimeout(viewConfiguration.longPressTimeoutMillis + LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector does not use the longer hold — slow swipes still fire the app popup (F41)"
grep -F 'postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong() + WIDGET_LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame does not use the longer hold — slow swipes still fire the widget popup (F41)"
grep -F 'removeCallbacks(longPressRunnable)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame lost its slop cancellation — the F41 fix removed the fast-swipe guard"
grep -F '.getDistance() > slop' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell helper lost its slop-breach cancellation — the F41 fix removed the fast-swipe guard"
echo "ok: F41 — both long-press paths hold the standard timeout + 100 ms; slop cancellation kept on both"
# Held F42 — clock centres on the wider canvas, width-derived slide, grows ~10%, replacement centres too.
grep -F 'val clockExpandFrac = ((0.256f - canvasEndFrac) / (0.256f - 0.0625f)).coerceIn(0f, 1f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no clockExpandFrac — the F42 centred slide is not derived from the canvas tween"
grep -F 'clockExpandFrac * (maxWidthPx * 0.5f - clockAnchorPx - clockSlotSizePx.width * clockScale / 2f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock slide is not derived from the measured clock width — the F42 fix is not in"
grep -F 'clockExpandFrac * (maxWidthPx * 0.5f - clockAnchorPx - clockSlotSizePx.width / 2f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt replacement slide is not derived from the measured clock width — the F42 fix is incomplete"
grep -F 'translationX = clockSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock never translates — the F42 slide is not applied"
[ "$(grep -F -c 'translationX = clockSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "1" ] \
  || fail "HomeScreen.kt clock slide count is not 1 — the F42 slide is wired to the wrong site"
grep -F 'translationX = clockReplacementSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt replacement never translates — the F42 slide is not applied to the replacement"
if grep -F 'val clockSlidePx = (0.256f - canvasEndFrac) * 0.5f * with(density) { maxWidth.toPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still has the P107 half-freed-width slide — the F42 fix is not in"
fi
grep -F 'label = "clockScale"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt lost the clockScale animation — the F42 fix broke the D163 growth"
grep -F 'scaleX = clockScale' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock does not scale with clockScale — the F42 fix broke the D163 growth"
grep -F 'transformOrigin = TransformOrigin(0f, 0f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock scale does not pivot on the top-start corner — the clock would drift from its centre"
echo "ok: F42 — clock centres on the wider canvas from its measured width, grows ~10%, replacement centres too"
# Held F46 — cell detector catches the pointer timeout exception.
grep -F 'import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt does not import PointerEventTimeoutCancellationException — the F46 catch cannot match the scope timeout (F46)"
grep -F 'catch (_: PointerEventTimeoutCancellationException)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector does not catch PointerEventTimeoutCancellationException — the timeout still escapes to awaitEachGesture (F46)"
if grep -F 'import kotlinx.coroutines.TimeoutCancellationException' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still imports kotlinx TimeoutCancellationException — the F46 import swap is incomplete"
fi
if grep -F 'catch (_: TimeoutCancellationException)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt cell detector still catches TimeoutCancellationException — the F46 fix is not in (the pointer timeout is not a TimeoutCancellationException)"
fi
grep -F 'PointerEventPass.Initial' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector lost its Initial-pass awaits — the F46 fix broke the F43 repair"
[ "$(grep -F -c 'awaitPointerEvent(PointerEventPass.Initial)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")" = "3" ] \
  || fail "Canvas.kt Initial-pass await count is not 3 — the F46 fix changed the F43 loop shape"
grep -F 'down.consume()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector lost the down claim — the F46 fix removed the claim"
grep -F 'if (change.position == change.previousPosition && change.pressed) continue' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector lost the re-delivered-down skip — the F46 fix removed the skip"
grep -F '.getDistance() > slop' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell helper lost its slop-breach cancellation — the F46 fix removed the fast-swipe guard"
[ "$(grep -F -c 'else Modifier.canvasItemGestures(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")" = "4" ] \
  || fail "Canvas.kt does not use canvasItemGestures at all four cell sites — the F46 fix is incomplete"
grep -F 'combinedClickable(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  && fail "Canvas.kt still uses combinedClickable on a cell — the F46 fix regressed to the old detector"
grep -F 'private const val LONG_PRESS_EXTRA_MS = 100L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt lost the shared long-press extra — the F46 fix broke the F41 hold"
echo "ok: F46 — cell detector catches PointerEventTimeoutCancellationException; F43 loop, slop, four sites, +100ms kept"
# Held F45 — rail off: clock centred + down-shift present + pill centred-above-clock placement present.
grep -F 'val clockDropDp = 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no clockDropDp — the F45 clock down-shift is not in"
grep -F 'val clockDropPx = clockExpandFrac * with(density) { clockDropDp.toPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock drop is not driven by clockExpandFrac — the F45 drop is not on the shared tween"
[ "$(grep -F -c 'translationY = clockDropPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "2" ] \
  || fail "HomeScreen.kt does not drop both the clock and its replacement — the F45 drop is not applied"
grep -F 'val pillRailOffOffset = run {' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no pillRailOffOffset — the F45/F54 pill anchor is not in"
grep -F 'val pillOffsetNow = IntOffset(' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no pillOffsetNow lerp — the F45 centred pill is not in"
grep -F '.offset { pillOffsetNow }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt pill does not use its tweened offset — the F45 placement is not wired"
echo "ok: F45 — clock drops rail-off (8.dp — F56); pill top-right, level with the battery and signal bubbles (F54)"
# Held F45 — battery + signal/Wi-Fi bubbles unmoved vs rail-on.
grep -F '.padding(start = 18.dp, top = 26.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt battery bubble moved — the F45 fix moved the battery"
grep -F 'val railOffStart = 18.dp + batteryWidthDp + 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt signal group rail-off start moved — the F45 fix moved the group"
grep -F '.padding(start = railOffStart, top = 26.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt signal group rail-off placement moved — the F45 fix moved the group"
grep -F 'targetValue = if (!railEnabled || railVisible) 0.dp else 90.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt groupSlideX moved — the F45 fix moved the autohide slide"
echo "ok: F45 — battery + signal/Wi-Fi bubbles unmoved (battery top-left, group next to it rail-off)"
# Held F45 — all three movements share the one tween; rail-on return + autohide same.
grep -F 'railExpandFrac = clockExpandFrac,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt does not pass the clock tween fraction to StatusBubbles — the pill is not on the shared tween"
grep -F '(pillAnchor.x + (pillRailOffOffset.x - pillAnchor.x) * railExpandFrac).roundToInt(),' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt pill lerp does not use railExpandFrac — the pill is not on the shared tween"
grep -F 'val railExpanded = !settings.railVisible || !railAutohideVisible' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt railExpanded driver is gone — autohide no longer shares the rail-off arrangement"
if grep -F 'val pillSlide = remember { Animatable(0.dp, Dp.VectorConverter) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has pillSlide — the pill has a second animation, not the one tween"
fi
if grep -F 'LaunchedEffect(railEnabled, railVisible)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has the rail-state effect — the pill has a second animation, not the one tween"
fi
echo "ok: F45 — clock drop, pill move and canvas share the one 300ms tween; return + autohide same"
# (j) Workflow release upload — copied from gate 81(j) verbatim
# (Robert, 2026-12-07 00:36 EST): the workflow itself uploads both
# APKs to the draft release — the tag ref is created by the early
# "Create release tag" step right after checkout (P106 push 6; the
# create command does not create it, and creating it in the release
# step raced the release service — P106 push 5). ONE release step
# at the END of the build job, push-only, with contents: write on
# the job token; the step deletes any previous draft for the tag
# (so the tag and the assets agree across multiple pushes) and
# creates the draft with both APKs. DRAFT ONLY — publish stays
# Robert's release gate. The draft itself is verified by tag after
# CI goes green (draft true, tag -> tip commit, both assets exact
# sizes + SHAs, body with both SHAs + the ## sections) — that
# check lives in the coordinator's verification, not here.
grep -F 'contents: write' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no contents: write — the release step cannot create the draft"
grep -F 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no release-upload step — the workflow does not upload to the draft"
grep -F "if: github.event_name == 'push'" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step has no push-only gate — PRs would create releases"
grep -F 'GH_TOKEN: ${{ github.token }}' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step has no GH_TOKEN — gh cannot authenticate"
grep -F 'gh release delete' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never deletes the previous draft — the tag and assets could disagree across pushes"
grep -F 'gh release create' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never creates the draft — the workflow uploads nothing"
# P106 push 6: the tag ref is created by an EARLY step ("Create
# release tag", right after checkout), not in the release step —
# push 5 created it ~0.2s before the release create and the
# release service had not seen it yet, so the draft was created
# untagged (no link to the tag, by-tag lookup 404). The release
# step must NOT delete the tag and must verify the tag points at
# this push before creating the release.
grep -F 'name: Create release tag' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no early tag-creation step — the release step would race the release service (P106 push 5)"
TAGSTEP_LINE=$(grep -n 'name: Create release tag' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
RELSTEP_LINE=$(grep -n 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
[ "$TAGSTEP_LINE" -lt "$RELSTEP_LINE" ] \
  || fail "android.yml tag-creation step is not before the release step — the tag would not be visible in time"
grep -F 'gh api "repos/$GITHUB_REPOSITORY/git/refs"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml never creates the tag ref via the git-refs API — the draft would be untagged"
grep -F 'ref="refs/tags/$TAG"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml tag creation does not target refs/tags/\$TAG — the tag would be wrong"
grep -F 'sha="$GITHUB_SHA"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml tag creation is not anchored at \$GITHUB_SHA — the tag could point at the wrong commit"
if grep -F -q -- '--cleanup-tag' "$ROOT/.github/workflows/android.yml"; then
  fail "android.yml still uses --cleanup-tag in the release step — it would delete the tag the early step created"
fi
grep -F "TAG_SHA=\$(gh api" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not verify the tag points at this push before creating the release"
grep -F -- '--draft' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not create a DRAFT — it would publish"
grep -F 'app/build/outputs/apk/release/app-release.apk' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never uploads the Otto APK — the draft would have no release build"
grep -F 'otto-feed/build/outputs/apk/debug/otto-feed-debug.apk' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never uploads the Feed APK — the draft would have no Feed build"
grep -F "VERSION=\$(grep -m1 'versionName = ' app/build.gradle.kts | awk -F'\"' '{print \$2}')" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not read the version from build.gradle.kts — the tag could be wrong"
REL_LINE=$(grep -n 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
FEED_UPLOAD_LINE=$(grep -n 'name: Upload Otto Feed companion APK' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
[ "$REL_LINE" -gt "$FEED_UPLOAD_LINE" ] \
  || fail "android.yml release step is not after the artifact uploads — it is not the last step"
echo "ok: workflow release upload — draft-only, push-only, both APKs, delete+recreate, last step"

echo "== 83. P112 1.2.6 (F54 rail-off pill top-right level with the bubbles, F55 bubbles hide only on coverage in both rail states, F50/F51/F52 held, F47/F48/F49 held) =="
# Discrimination: MUST fail on the P111 tree/APK and pass on P112.
# (a) Version: the shipped APK must be the P112 build (same BADGING
# captured in gate 10 — re-grepped here so gate 83 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
# (b) Release build: the Otto APK must NOT be debuggable — the
# mirror of the feed gate (which REQUIRES debuggable, because the
# Google app only serves its overlay to debuggable apps). A release
# APK carrying application-debuggable means the workflow still
# builds debug.
if echo "$BADGING" | grep '^application-debuggable$' > /dev/null; then
  fail "the Otto APK is debuggable — the release build still carries application-debuggable"
fi
echo "ok: release build — not debuggable"
# (c) The release build type is signed with the D58 permanent key:
# the env-gated signingConfig mirrors debug exactly (same
# OTTO_KEYSTORE_PATH conditional, same signingConfigs "otto").
# Without it the release APK ships without the permanent key and
# will NOT install over 1.2.4. The cert itself is checked by
# gate 10 (OTTO_CERT_SHA256) on the built APK.
awk '/^        release \{/{p=1} p{print} p && /^        \}/{exit}' "$ROOT/app/build.gradle.kts" > "$WORK/releaseblock.txt"
grep -F 'signingConfig = signingConfigs.getByName("otto")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release build type has no signingConfig — the release APK ships without the D58 permanent key and will not install over 1.2.4"
grep -F 'System.getenv("OTTO_KEYSTORE_PATH")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release signingConfig is not env-gated — the build breaks where the key is absent"
[ "$(grep -F -c 'signingConfig = signingConfigs.getByName("otto")' "$ROOT/app/build.gradle.kts")" = "2" ] \
  || fail "build.gradle.kts does not sign both build types with the otto config — debug and release must mirror"
echo "ok: release build type signed with the D58 key (env-gated, mirrors debug)"
# (d) F54 — the rail-off pill sits top-right, level with the battery
# and the signal/Wi-Fi bubbles: the SAME top edge, 26.dp, the literal
# both neighbours already use, and the same 26.dp height, so same top
# edge means one true row. Right edge 18.dp from the screen edge.
# The centred-above-clock anchor is gone — no derived clock top, no
# cutout floor, no maxOf in the pill path. The pill still tweens
# back below the rail on rail return, on the shared 300 ms tween.
# The cutout floor does NOT apply at the new spot: the cutout is
# centred, the pill's span (rightmost groupWidth, ending 18.dp from
# the right edge) never overlaps it — the floor rule binds only
# where the pill horizontally overlaps the cutout (see (j) F49).
# Device re-test is the proof: rail off, pill top-right, level with
# the battery and signal bubbles, clear of the cutout; rail on, pill
# back below the rail, tween on return.
grep -F 'val top = with(density) { 26.dp.roundToPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt rail-off pill top is not 26.dp — the F54 top-right anchor is not in"
grep -F 'val left = (homeSize.width - with(density) { 18.dp.roundToPx() } - widthPx).coerceAtLeast(0)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt rail-off pill is not right-anchored at 18.dp — the F54 top-right anchor is not in"
grep -F '.padding(start = 18.dp, top = 26.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt battery bubble moved — the F54 row has no 26.dp top edge to share"
grep -F '.padding(start = railOffStart, top = 26.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt signal group rail-off placement moved — the F54 row has no 26.dp top edge to share"
if grep -F 'clockRailOffTopPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still anchors the pill to the derived clock top — the centred-above-clock anchor is not gone (F54)"
fi
if grep -F 'maxOf(clockRailOffTopPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still computes the pill top from the derived clock top — the centred-above-clock anchor is not gone (F54)"
fi
if grep -F 'centred just above' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still describes the pill as centred just above the clock — the centred-above-clock anchor is not gone (F54)"
fi
grep -F 'val pillOffsetNow = IntOffset(' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no pillOffsetNow lerp — the F54 pill does not tween back below the rail"
grep -F '(pillAnchor.x + (pillRailOffOffset.x - pillAnchor.x) * railExpandFrac).roundToInt(),' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt pill lerp does not use railExpandFrac — the F54 pill is not on the shared tween"
grep -F 'railExpandFrac = clockExpandFrac,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt does not pass the clock tween fraction to StatusBubbles — the F54 pill is not on the shared tween"
echo "ok: F54 — rail-off pill top-right at 26.dp, 18.dp from the right edge, level with the battery and signal bubbles; centred anchor gone; return tween kept"
# (e) F55 — the signal/Wi-Fi bubble hides ONLY when the popup's placed
# rect actually covers it, in BOTH rail states (the F17 rule
# everywhere). The P105/1.0.3 always-hide-when-by-the-rail decision is
# overturned (Robert, 2026-12-07 17:22 EST). The ghost pill rect is
# guarded too: the pill joins the cover-test union only while it is
# drawn, so a rail-off + zero-notifications popup cannot hide the
# bubbles through a frozen rail-on pill rect. The folder sheet stays
# unconditional (full-bleed, always covers the top). Battery never
# hides (F29 — drawn before the early return). The D150 autohide
# slide is NOT in scope: if the rail was autohidden (not disabled)
# the group slides 90.dp off-screen with no popup at all — pill
# absent in the shot means ghost, pill present + 14.dp edge tab
# means autohide slide, pill present + no tab means check build
# identity. Device re-test is the proof: rail off AND rail on, a
# short popup not covering the bubbles leaves signal/Wi-Fi visible;
# a tall popup covering them hides them; battery never hides.
grep -F 'visible = !(sheetOnlyOpen || drawerOpen || settingsOpen || renameApp != null || popupCoversRail || canvasFolderItem != null || canvasMenuItem != null && popupCoversBubbles),' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt visible gate is not coverage-gated in both rail states — a canvas popup still hides the bubbles whatever it covers (F55)"
if grep -F 'bubblesByRail' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still has the rail-on always-hide term — the F55 fix is not in"
fi
grep -F 'val popupCoversBubbles = popupRect != null && bubblesBounds != null &&' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no popupCoversBubbles cover test — the F55 gate is not in"
grep -F 'val p = if (railEnabled || totalNotifications > 0) pillBounds else null' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt union still includes the pill when it is not drawn — the F55 ghost rect defeats the cover test"
grep -F 'LaunchedEffect(groupBounds, pillBounds)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt does not report the bubbles union — the F55 measurement is not in"
grep -F 'onBubblesBounds = { rect -> bubblesBounds = rect },' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt does not wire onBubblesBounds — the F55 measurement never reaches the gate"
grep -F 'canvasFolderItem != null' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt folder sheet is no longer unconditional — the F55 fix moved the full-bleed term"
grep -F 'val popupCoversRail = settings.railVisible && popupRect != null && strip != null &&' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt popupCoversRail is not gated on the rail being shown — a popup over the stale strip rect still hides the bubbles (F53)"
BATTERY_LINE=$(grep -n '// (1) The battery bubble' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" | head -1 | cut -d: -f1)
RETURN_LINE=$(grep -n 'if (!visible) return' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" | head -1 | cut -d: -f1)
[ -n "$BATTERY_LINE" ] && [ -n "$RETURN_LINE" ] \
  || fail "StatusBubbles.kt battery draw or early return is gone — the F29 battery-never-hides shape is not in"
[ "$BATTERY_LINE" -lt "$RETURN_LINE" ] \
  || fail "StatusBubbles.kt battery draws after the early return — the battery would hide with the group (F29)"
echo "ok: F55 — bubble hide gated on actual popup coverage in both rail states; ghost pill rect guarded; folder sheet unconditional; battery never hides"
# (f) F50/F51/F52 held — the long-press hold stays split (cells 100 ms,
# widgets 200 ms — F58; slop guards kept, slow swipes never open a
# popup); all seven popup sites still pass drawerTop with the 75% cap
# kept; the rail-off clock stays thinner (8.dp rail-off / 12.dp rail-on
# on the shared tween, 8.dp drop — F56). The 8dp
# pill-to-clock gap is SUPERSEDED by the F54 relocation — it is
# asserted nowhere here (see (d) F54 / Held F49 below).
grep -F 'private const val LONG_PRESS_EXTRA_MS = 100L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt long-press extra is not 100 ms — the F50 retune is not in"
grep -F 'private const val WIDGET_LONG_PRESS_EXTRA_MS = 200L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no 200 ms widget long-press extra — the F58 split is not in"
if grep -F 'private const val LONG_PRESS_EXTRA_MS = 200L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt cell long-press extra is 200 ms — the F58 split put the widget value on the cell path"
fi
grep -F 'withTimeout(viewConfiguration.longPressTimeoutMillis + LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector does not use the longer hold — slow swipes still fire the app popup (F41)"
grep -F 'postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong() + WIDGET_LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame does not use the longer hold — slow swipes still fire the widget popup (F41)"
grep -F 'removeCallbacks(longPressRunnable)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame lost its slop cancellation — the F50 retune removed the fast-swipe guard"
grep -F '.getDistance() > slop' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell helper lost its slop-breach cancellation — the F41 fix removed the fast-swipe guard"
[ "$(grep -F -c 'topInset = drawerTop,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "7" ] \
  || fail "HomeScreen.kt does not pass drawerTop at all seven popup call sites — the F51 clamp input is not in"
[ "$(grep -F -c 'topInset = statusBarTop,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "0" ] \
  || fail "HomeScreen.kt still passes the bare statusBarTop at a popup call site — the F51 clamp input is defeated"
grep -F '.heightIn(max = screenHeight * 0.75f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "FloatingMenuShell lost its 75% height cap — the F51 fix shrank the cap"
grep -F 'verticalPadding: Dp = 12.dp,' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClockBox.kt" > /dev/null \
  || fail "ClockBox.kt has no verticalPadding param — the F52 thinning has no input"
grep -F '.padding(horizontal = 20.dp, vertical = verticalPadding)' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClockBox.kt" > /dev/null \
  || fail "ClockBox.kt does not use the verticalPadding param — the F52 thinning is not wired"
grep -F 'val clockVerticalPadding by animateDpAsState(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no clockVerticalPadding animation — the F52 thinning is not on the shared tween"
grep -F 'targetValue = if (railExpanded) 8.dp else 12.dp,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock padding is not 8.dp rail-off / 12.dp rail-on — the F52 thinning value is wrong"
grep -F 'verticalPadding = clockVerticalPadding,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt does not pass verticalPadding to ClockBox — the F52 thinning is not wired"
grep -F 'val clockDropDp = 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock drop is not 8.dp — the F56 fix is not in"
echo "ok: F50/F51/F52 held — long-press extra 100 ms cells, 200 ms widgets + slop guards; drawerTop x7 + 75% cap; clock padding 8dp rail-off + 8.dp drop (F56, 8dp pill gap superseded by F54)"
# (g) Dex guard + startup gate — re-grepped here so gate 83 stands
# alone (PERMANENT, never removed to get a build green).
DEXDUMP="$(ls "$ANDROID_HOME"/build-tools/*/dexdump 2>/dev/null | sort -V | tail -1)"
[ -n "$DEXDUMP" ] || fail "dexdump not found under \$ANDROID_HOME/build-tools"
DEX_MAX=0
DEX_WORST=""
for dex in "$WORK"/classes*.dex; do
  DEX_OUT="$("$DEXDUMP" -d "$dex" 2>/dev/null | awk '
    /Class descriptor/ { cls=$0; f = (cls ~ /Lcom\/otto\/launcher\//); meth="" }
    f && /name[ ]+: / { meth=$0 }
    f && /registers[ ]+: [0-9]+/ { n=$3+0; if (n > max) { max=n; worst=cls " :: " meth } }
    END { print max+0; print worst }')"
  DEX_N="$(echo "$DEX_OUT" | head -1)"
  DEX_W="$(echo "$DEX_OUT" | tail -1)"
  if [ "$DEX_N" -gt "$DEX_MAX" ]; then DEX_MAX="$DEX_N"; DEX_WORST="$(basename "$dex"): $DEX_W"; fi
done
[ "$DEX_MAX" -le 255 ] || fail "dex guard: an app method uses $DEX_MAX registers (> 255) — $DEX_WORST"
echo "ok: dex guard — no app method over 255 registers (max $DEX_MAX)"
grep -F 'createAndroidComposeRule<MainActivity>' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest does not load MainActivity — the startup gate is missing"
grep -F 'testDebugUnitTest' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "CI does not run testDebugUnitTest — the startup gate never runs"
echo "ok: startup gate present — Robolectric test loads MainActivity, CI runs testDebugUnitTest"
# (h) Feed byte-identical 1.0.2 — re-grepped here so gate 83 stands
# alone. No feed code changes in this build.
if [ -n "${2:-}" ]; then
  FEED_APK="$2"
  FEED_SHA="$(sha256sum "$FEED_APK" | awk '{print $1}')"
  FEED_SIZE="$(stat -c %s "$FEED_APK")"
  [ "$FEED_SHA" = "3de71d16caf7ba9c6edebbc08d86037f13a20eda1f42adb0b0baec2a96710a0e" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: SHA-256 $FEED_SHA"
  [ "$FEED_SIZE" = "2454002" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: size $FEED_SIZE B (want 2454002)"
echo "ok: Feed byte-identical to 1.0.2 (SHA-256 + 2454002 B)"
else
echo "ok: Feed byte-identical check skipped (no Feed APK passed as \$2)"
fi
# (i) Workflow release upload — copied from gate 82(j) verbatim
# (Robert, 2026-12-07 00:36 EST): the workflow itself uploads both
# APKs to the draft release — the tag ref is created by the early
# "Create release tag" step right after checkout (P106 push 6; the
# create command does not create it, and creating it in the release
# step raced the release service — P106 push 5). ONE release step
# at the END of the build job, push-only, with contents: write on
# the job token; the step deletes any previous draft for the tag
# (so the tag and the assets agree across multiple pushes) and
# creates the draft with both APKs. DRAFT ONLY — publish stays
# Robert's release gate. The draft itself is verified by tag after
# CI goes green (draft true, tag -> tip commit, both assets exact
# sizes + SHAs, body with both SHAs + the ## sections) — that
# check lives in the coordinator's verification, not here.
grep -F 'contents: write' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no contents: write — the release step cannot create the draft"
grep -F 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no release-upload step — the workflow does not upload to the draft"
grep -F "if: github.event_name == 'push'" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step has no push-only gate — PRs would create releases"
grep -F 'GH_TOKEN: ${{ github.token }}' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step has no GH_TOKEN — gh cannot authenticate"
grep -F 'gh release delete' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never deletes the previous draft — the tag and assets could disagree across pushes"
grep -F 'gh release create' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never creates the draft — the workflow uploads nothing"
# P106 push 6: the tag ref is created by an EARLY step ("Create
# release tag", right after checkout), not in the release step —
# push 5 created it ~0.2s before the release create and the
# release service had not seen it yet, so the draft was created
# untagged (no link to the tag, by-tag lookup 404). The release
# step must NOT delete the tag and must verify the tag points at
# this push before creating the release.
grep -F 'name: Create release tag' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no early tag-creation step — the release step would race the release service (P106 push 5)"
TAGSTEP_LINE=$(grep -n 'name: Create release tag' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
RELSTEP_LINE=$(grep -n 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
[ "$TAGSTEP_LINE" -lt "$RELSTEP_LINE" ] \
  || fail "android.yml tag-creation step is not before the release step — the tag would not be visible in time"
grep -F 'gh api "repos/$GITHUB_REPOSITORY/git/refs"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml never creates the tag ref via the git-refs API — the draft would be untagged"
grep -F 'ref="refs/tags/$TAG"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml tag creation does not target refs/tags/\$TAG — the tag would be wrong"
grep -F 'sha="$GITHUB_SHA"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml tag creation is not anchored at \$GITHUB_SHA — the tag could point at the wrong commit"
if grep -F -q -- '--cleanup-tag' "$ROOT/.github/workflows/android.yml"; then
  fail "android.yml still uses --cleanup-tag in the release step — it would delete the tag the early step created"
fi
grep -F "TAG_SHA=\$(gh api" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not verify the tag points at this push before creating the release"
grep -F -- '--draft' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not create a DRAFT — it would publish"
grep -F 'app/build/outputs/apk/release/app-release.apk' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never uploads the Otto APK — the draft would have no release build"
grep -F 'otto-feed/build/outputs/apk/debug/otto-feed-debug.apk' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never uploads the Feed APK — the draft would have no Feed build"
grep -F "VERSION=\$(grep -m1 'versionName = ' app/build.gradle.kts | awk -F'\"' '{print \$2}')" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not read the version from build.gradle.kts — the tag could be wrong"
REL_LINE=$(grep -n 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
FEED_UPLOAD_LINE=$(grep -n 'name: Upload Otto Feed companion APK' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
[ "$REL_LINE" -gt "$FEED_UPLOAD_LINE" ] \
  || fail "android.yml release step is not after the artifact uploads — it is not the last step"
echo "ok: workflow release upload — draft-only, push-only, both APKs, delete+recreate, last step"
# Held behaviour — the P110 repairs, re-grepped here so gate 83
# stands alone (verbatim from gate 82 held, relabelled).
# No shaded box on hold; rounded corners top and bottom on long
# menus; pill below the cutout (re-tested — the F52 gap moved the
# clock, the pill is unmoved); F41/F42/F45/F46 as before.
# Device re-test is the proof.
# Held F47 — no shaded box on long-press: the canvas icon-cell
# indication is suppressed. canvasItemGestures no longer applies
# .indication(...) at all (zero hits for 'indication(' in Canvas.kt),
# and the dead press machinery is gone with it (the remembered
# interactionSource, the PressInteraction emissions, the four
# imports). The detector itself is untouched — tap still launches,
# long-press still opens the popup. Device re-test is the proof:
# long-press an icon, no shaded box, popup opens, tap launches.
[ "$(grep -F -c 'indication(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")" = "0" ] \
  || fail "Canvas.kt still applies an indication to a cell — the F47 shaded box is not gone"
if grep -F 'LocalIndication.current' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still references LocalIndication.current — the F47 suppression is incomplete"
fi
if grep -F 'PressInteraction' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has PressInteraction machinery — the F47 cleanup is incomplete"
fi
if grep -F 'MutableInteractionSource' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has an interactionSource — the F47 cleanup is incomplete"
fi
grep -F 'onTap = { onLaunchApp(app) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt app cell does not launch on tap — the F47 fix broke the tap path"
grep -F 'CellGestureOutcome.TAP ->' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector has no TAP outcome — the tap path is gone"
grep -F 'currentOnTap()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector never fires onTap — the tap path is dead"
grep -F 'currentOnLongPress()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector never fires onLongPress — the popup path is dead"
echo "ok: F47 — no indication on canvas cells; tap launches, long-press opens the popup"
# Held F48 — square bottom corners on long popups: the shell's clip is
# the outermost visual constraint on the scrolling content. In
# FloatingMenuShell the clip + frost + border sit BEFORE
# .verticalScroll (outside the scroll node), so the clip's outline is
# viewport-sized and the bottom corners stay rounded on long menus.
# The 12dp shape, 1.5dp border and 75% height cap are kept.
# Device re-test is the proof: Messenger long popup, corners rounded
# top and bottom, menu stays above the dock.
CLIP_LINE=$(grep -n '.clip(RoundedCornerShape(12.dp))' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" | head -1 | cut -d: -f1)
BORDER_LINE=$(grep -n '.border(1.5.dp, border, RoundedCornerShape(12.dp))' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" | head -1 | cut -d: -f1)
SCROLL_LINE=$(grep -n '.verticalScroll(rememberScrollState())' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" | head -1 | cut -d: -f1)
[ -n "$CLIP_LINE" ] && [ -n "$BORDER_LINE" ] && [ -n "$SCROLL_LINE" ] \
  || fail "FloatingMenuShell is missing its clip, border or verticalScroll — the F48 shell shape is gone"
[ "$CLIP_LINE" -lt "$SCROLL_LINE" ] \
  || fail "FloatingMenuShell clips AFTER verticalScroll — the clip is inside the scroll node and long menus go square at the bottom (F48)"
[ "$BORDER_LINE" -lt "$SCROLL_LINE" ] \
  || fail "FloatingMenuShell borders AFTER verticalScroll — the border outline is content-sized and its bottom stroke sits below the viewport (F48)"
grep -F '.frostStrong(hazeState, fill)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "FloatingMenuShell lost its frost — the F48 reorder dropped the haze background"
grep -F '.heightIn(max = screenHeight * 0.75f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "FloatingMenuShell lost its 75% height cap — the F48 reorder dropped the cap"
echo "ok: F48 — clip + frost + border before verticalScroll; 12dp shape, border, 75% cap kept"
# Held F49 — rail-off pill clear of the camera cutout at its NEW
# top-right spot (P112 F54): the centred-above-clock anchor is gone,
# so the cutout floor dies with it — the pill sits at top 26.dp,
# right-anchored 18.dp from the screen edge, the rightmost groupWidth.
# The cutout is centred; the pill's span never overlaps it — the same
# horizontal-clearance argument that already covers the battery and
# the signal group at top 26.dp. The clock drop is 8.dp (F56);
# the shared tween is held (see Held F45 below).
# Device re-test is the proof: rail off, pill fully clear of the
# cutout at the top-right, level with the battery and signal bubbles.
grep -F 'val top = with(density) { 26.dp.roundToPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt rail-off pill top is not 26.dp — the F54 top-right anchor is not in"
grep -F 'val left = (homeSize.width - with(density) { 18.dp.roundToPx() } - widthPx).coerceAtLeast(0)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt rail-off pill is not right-anchored at 18.dp — the F54 top-right anchor is not in"
if grep -F 'cutoutFloorPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has a cutout floor — the F54 relocation removed the centred anchor"
fi
if grep -F 'clockRailOffTopPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still anchors the pill to the derived clock top — the F54 relocation is incomplete"
fi
grep -F 'val clockDropDp = 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock drop is not 8.dp — the F56 fix is not in"
echo "ok: F49 — rail-off pill top-right at 26.dp, 18.dp from the right edge, clear of the centred cutout; clock drop 8.dp (F56)"
# Held F41 — both long-press paths hold the standard timeout + 100 ms;
# slop cancellation kept on both.
grep -F 'private const val LONG_PRESS_EXTRA_MS = 100L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no shared long-press extra — the F41 longer hold is not in"
grep -F 'withTimeout(viewConfiguration.longPressTimeoutMillis + LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector does not use the longer hold — slow swipes still fire the app popup (F41)"
grep -F 'postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong() + WIDGET_LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame does not use the longer hold — slow swipes still fire the widget popup (F41)"
grep -F 'removeCallbacks(longPressRunnable)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame lost its slop cancellation — the F41 fix removed the fast-swipe guard"
grep -F '.getDistance() > slop' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell helper lost its slop-breach cancellation — the F41 fix removed the fast-swipe guard"
echo "ok: F41 — both long-press paths hold the standard timeout + 100 ms; slop cancellation kept on both"
# Held F42 — clock centres on the wider canvas, width-derived slide, grows ~10%, replacement centres too.
grep -F 'val clockExpandFrac = ((0.256f - canvasEndFrac) / (0.256f - 0.0625f)).coerceIn(0f, 1f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no clockExpandFrac — the F42 centred slide is not derived from the canvas tween"
grep -F 'clockExpandFrac * (maxWidthPx * 0.5f - clockAnchorPx - clockSlotSizePx.width * clockScale / 2f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock slide is not derived from the measured clock width — the F42 fix is not in"
grep -F 'clockExpandFrac * (maxWidthPx * 0.5f - clockAnchorPx - clockSlotSizePx.width / 2f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt replacement slide is not derived from the measured clock width — the F42 fix is incomplete"
grep -F 'translationX = clockSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock never translates — the F42 slide is not applied"
[ "$(grep -F -c 'translationX = clockSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "1" ] \
  || fail "HomeScreen.kt clock slide count is not 1 — the F42 slide is wired to the wrong site"
grep -F 'translationX = clockReplacementSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt replacement never translates — the F42 slide is not applied to the replacement"
if grep -F 'val clockSlidePx = (0.256f - canvasEndFrac) * 0.5f * with(density) { maxWidth.toPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still has the P107 half-freed-width slide — the F42 fix is not in"
fi
grep -F 'label = "clockScale"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt lost the clockScale animation — the F42 fix broke the D163 growth"
grep -F 'scaleX = clockScale' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock does not scale with clockScale — the F42 fix broke the D163 growth"
grep -F 'transformOrigin = TransformOrigin(0f, 0f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock scale does not pivot on the top-start corner — the clock would drift from its centre"
echo "ok: F42 — clock centres on the wider canvas from its measured width, grows ~10%, replacement centres too"
# Held F46 — cell detector catches the pointer timeout exception.
grep -F 'import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt does not import PointerEventTimeoutCancellationException — the F46 catch cannot match the scope timeout (F46)"
grep -F 'catch (_: PointerEventTimeoutCancellationException)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector does not catch PointerEventTimeoutCancellationException — the timeout still escapes to awaitEachGesture (F46)"
if grep -F 'import kotlinx.coroutines.TimeoutCancellationException' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still imports kotlinx TimeoutCancellationException — the F46 import swap is incomplete"
fi
if grep -F 'catch (_: TimeoutCancellationException)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt cell detector still catches TimeoutCancellationException — the F46 fix is not in (the pointer timeout is not a TimeoutCancellationException)"
fi
grep -F 'PointerEventPass.Initial' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector lost its Initial-pass awaits — the F46 fix broke the F43 repair"
[ "$(grep -F -c 'awaitPointerEvent(PointerEventPass.Initial)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")" = "3" ] \
  || fail "Canvas.kt Initial-pass await count is not 3 — the F46 fix changed the F43 loop shape"
grep -F 'down.consume()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector lost the down claim — the F46 fix removed the claim"
grep -F 'if (change.position == change.previousPosition && change.pressed) continue' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector lost the re-delivered-down skip — the F46 fix removed the skip"
grep -F '.getDistance() > slop' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell helper lost its slop-breach cancellation — the F46 fix removed the fast-swipe guard"
[ "$(grep -F -c 'else Modifier.canvasItemGestures(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")" = "4" ] \
  || fail "Canvas.kt does not use canvasItemGestures at all four cell sites — the F46 fix is incomplete"
grep -F 'combinedClickable(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  && fail "Canvas.kt still uses combinedClickable on a cell — the F46 fix regressed to the old detector"
grep -F 'private const val LONG_PRESS_EXTRA_MS = 100L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt lost the shared long-press extra — the F46 fix broke the F41 hold"
echo "ok: F46 — cell detector catches PointerEventTimeoutCancellationException; F43 loop, slop, four sites, +100ms kept"
# Held F45 — rail off: clock centred + down-shift present + pill centred-above-clock placement present.
grep -F 'val clockDropDp = 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no clockDropDp — the F45 clock down-shift is not in"
grep -F 'val clockDropPx = clockExpandFrac * with(density) { clockDropDp.toPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock drop is not driven by clockExpandFrac — the F45 drop is not on the shared tween"
[ "$(grep -F -c 'translationY = clockDropPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "2" ] \
  || fail "HomeScreen.kt does not drop both the clock and its replacement — the F45 drop is not applied"
grep -F 'val pillRailOffOffset = run {' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no pillRailOffOffset — the F45/F54 pill anchor is not in"
grep -F 'val pillOffsetNow = IntOffset(' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no pillOffsetNow lerp — the F45 centred pill is not in"
grep -F '.offset { pillOffsetNow }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt pill does not use its tweened offset — the F45 placement is not wired"
echo "ok: F45 — clock drops rail-off (8.dp — F56); pill top-right, level with the battery and signal bubbles (F54)"
# Held F45 — battery + signal/Wi-Fi bubbles unmoved vs rail-on.
grep -F '.padding(start = 18.dp, top = 26.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt battery bubble moved — the F45 fix moved the battery"
grep -F 'val railOffStart = 18.dp + batteryWidthDp + 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt signal group rail-off start moved — the F45 fix moved the group"
grep -F '.padding(start = railOffStart, top = 26.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt signal group rail-off placement moved — the F45 fix moved the group"
grep -F 'targetValue = if (!railEnabled || railVisible) 0.dp else 90.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt groupSlideX moved — the F45 fix moved the autohide slide"
echo "ok: F45 — battery + signal/Wi-Fi bubbles unmoved (battery top-left, group next to it rail-off)"
# Held F45 — all three movements share the one tween; rail-on return + autohide same.
grep -F 'railExpandFrac = clockExpandFrac,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt does not pass the clock tween fraction to StatusBubbles — the pill is not on the shared tween"
grep -F '(pillAnchor.x + (pillRailOffOffset.x - pillAnchor.x) * railExpandFrac).roundToInt(),' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt pill lerp does not use railExpandFrac — the pill is not on the shared tween"
grep -F 'val railExpanded = !settings.railVisible || !railAutohideVisible' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt railExpanded driver is gone — autohide no longer shares the rail-off arrangement"
if grep -F 'val pillSlide = remember { Animatable(0.dp, Dp.VectorConverter) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has pillSlide — the pill has a second animation, not the one tween"
fi
if grep -F 'LaunchedEffect(railEnabled, railVisible)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has the rail-state effect — the pill has a second animation, not the one tween"
fi
echo "ok: F45 — clock drop, pill move and canvas share the one 300ms tween; return + autohide same"
echo "== 84. P113 1.2.7 (F56 rail-off/hidden clock drop 8dp, F57 rail scroll clips tiles to the viewport, F58 widget long-press hold 200 ms, F54/F55/F50/F51/F52 held, F47/F48/F49 held) =="
# Discrimination: MUST fail on the P112 tree/APK and pass on P113.
# (a) Version: the shipped APK must be the P113 build (same BADGING
# captured in gate 10 — re-grepped here so gate 84 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
# (b) Release build: the Otto APK must NOT be debuggable — the
# mirror of the feed gate (which REQUIRES debuggable, because the
# Google app only serves its overlay to debuggable apps). A release
# APK carrying application-debuggable means the workflow still
# builds debug.
if echo "$BADGING" | grep '^application-debuggable$' > /dev/null; then
  fail "the Otto APK is debuggable — the release build still carries application-debuggable"
fi
echo "ok: release build — not debuggable"
# (c) The release build type is signed with the D58 permanent key:
# the env-gated signingConfig mirrors debug exactly (same
# OTTO_KEYSTORE_PATH conditional, same signingConfigs "otto").
# Without it the release APK ships without the permanent key and
# will NOT install over 1.2.4. The cert itself is checked by
# gate 10 (OTTO_CERT_SHA256) on the built APK.
awk '/^        release \{/{p=1} p{print} p && /^        \}/{exit}' "$ROOT/app/build.gradle.kts" > "$WORK/releaseblock.txt"
grep -F 'signingConfig = signingConfigs.getByName("otto")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release build type has no signingConfig — the release APK ships without the D58 permanent key and will not install over 1.2.4"
grep -F 'System.getenv("OTTO_KEYSTORE_PATH")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release signingConfig is not env-gated — the build breaks where the key is absent"
[ "$(grep -F -c 'signingConfig = signingConfigs.getByName("otto")' "$ROOT/app/build.gradle.kts")" = "2" ] \
  || fail "build.gradle.kts does not sign both build types with the otto config — debug and release must mirror"
echo "ok: release build type signed with the D58 key (env-gated, mirrors debug)"
# (d) F56 — the rail-off/hidden clock drop is 8.dp (Robert,
# 2026-12-07 19:40 EST: "Go with 8dp for a real gap"), NOT the F52
# derived maxOf and NOT the push-1 16.dp restore. Arithmetic on
# Robert's device (cutoutTop ~59.dp, clock visual height ~109.dp):
# clock top = 62 + 8 = 70.dp, clock bottom = 70 + 108.6 = ~178.6.dp
# against a canvas top of maxHeight * 0.202 = ~186.4.dp — ~7.8.dp
# clearance, a real gap. The clock top (70.dp) still clears the
# cutout bottom (~59.dp) by ~11.dp. The F52 thinning stays (8.dp
# rail-off / 12.dp rail-on); the F54 pill anchor stays top-right;
# the shared 300 ms tween stays. Device re-test is the proof: rail
# off AND rail hidden, edit mode and normal mode, the clock sits
# higher with a visible ~8.dp gap below it to the canvas outline;
# clock still thinner and centred.
grep -F 'val clockDropDp = 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock drop is not 8.dp — the F56 fix is not in"
if grep -F 'val clockDropDp = 16.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt clock drop is still the push-1 16.dp — the F56 8.dp decision is not in"
fi
if grep -F 'val clockDropDp = maxOf(16.dp, cutoutTop - 24.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still has the F52 derived clock drop — the F56 8.dp fix is not in"
fi
grep -F 'val clockDropPx = clockExpandFrac * with(density) { clockDropDp.toPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock drop is not driven by clockExpandFrac — the F56 drop is not on the shared tween"
[ "$(grep -F -c 'translationY = clockDropPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "2" ] \
  || fail "HomeScreen.kt does not drop both the clock and its replacement — the F56 drop is not applied"
grep -F '.padding(start = 18.dp, top = 62.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock anchor moved — the F56 arithmetic (62 + drop) has no anchor"
grep -F 'top = if (settings.clockVisible) maxHeight * 0.202f else statusBarTop + 16.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt canvas top moved — the F56 arithmetic (canvas top 20.2% of height) has no edge"
grep -F 'targetValue = if (railExpanded) 8.dp else 12.dp,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock padding is not 8.dp rail-off / 12.dp rail-on — the F52 thinning is not held (F56)"
grep -F 'verticalPadding = clockVerticalPadding,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt does not pass verticalPadding to ClockBox — the F52 thinning is not held (F56)"
grep -F 'val top = with(density) { 26.dp.roundToPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt rail-off pill top is not 26.dp — the F54 anchor moved (F56)"
grep -F 'val left = (homeSize.width - with(density) { 18.dp.roundToPx() } - widthPx).coerceAtLeast(0)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt rail-off pill is not right-anchored at 18.dp — the F54 anchor moved (F56)"
if grep -F 'clockRailOffTopPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still anchors the pill to the derived clock top — the F54 anchor is not held (F56)"
fi
echo "ok: F56 — clock drop 8.dp (bottom ~178.6.dp vs canvas top ~186.4.dp, ~8.dp clear); F52 thinning + F54 pill anchor held"
# (e) F59 — SUPERSEDES F57 (P114): the rail's scrolling content is
# clipped to a ROUNDED viewport (3dp on the start corners, square on
# the end), on the list's wrapping Box. The F57 rectangular
# clipToBounds() was a no-op (the LazyColumn's own viewport clip
# already cuts at the same rectangle) and the rectangle IS the
# defect: a tile cut square at the viewport's corner sits
# essentially ON the strip's rounded boundary (model inside ~1.2dp,
# pixels on/outside ~1px — Robert's 1.2.7 re-test), so the square
# corner reads as a dark tab poking past the rounded corner, top and
# bottom. The 3dp arc sits ~2.8dp inside the strip's curve at both
# ends and nicks ~0.2dp off the at-rest tile's corner tip. Strip +
# tile clips, animateItem and fades untouched. Device re-test is the
# proof: scroll up and down with 6+ apps — no cell remnant above
# the rail's top edge or below its bottom edge, rounded corners
# clean, both directions.
grep -F '.clip(RoundedCornerShape(topStart = 3.dp, bottomStart = 3.dp))' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt list wrapper has no rounded viewport clip — the F59 clip is not in"
if grep -F '.clipToBounds()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null; then
  fail "Rail.kt still has the rectangular clipToBounds — the F57 no-op clip was not replaced (F59)"
fi
if grep -F 'import androidx.compose.ui.draw.clipToBounds' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null; then
  fail "Rail.kt still imports clipToBounds — the F57 clip is not fully removed (F59)"
fi
grep -F '.clip(stripShapeScaled)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt strip lost its clip(stripShapeScaled) — the F59 fix moved the strip clip"
[ "$(grep -F -c '.shadow(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt")" = "0" ] \
  || fail "Rail.kt has a .shadow() — the P2.7 no-shadow shape is broken (F59)"
grep -F '.clip(tileShape)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt tile lost its .clip(tileShape) — the F59 fix moved the tile clip"
grep -F 'animateItem(placementSpec = tween(250))' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt tile lost its animateItem — the F59 fix moved the reorder animation"
echo "ok: F59 — rail scroll viewport rounded (3dp) at both ends; rectangular clipToBounds gone; strip + tile clips kept; no shadow"
# (f) F58 — the widget long-press hold is extended to its own 200 ms
# extra (total ~600 ms, the pre-F50 value — the last known-good,
# P107's F41-proven value for this path), while the app-icon hold
# stays at the F50 value (100 ms extra, total ~500 ms). Widgets are
# large swipe-start surfaces; at 100 ms a page swipe dwelling >~500 ms
# inside slop fired the widget popup by accident. The longer hold gives
# a slow swipe more time to breach touch slop and cancel the runnable
# before it fires (F41 strengthened for widgets, not weakened). Both
# slop guards stay. Device re-test is the proof: slow page swipes
# starting on a widget never open its popup; a genuine ~600 ms widget
# hold still opens it; an app-icon hold still feels as short as 1.2.6.
grep -F 'private const val WIDGET_LONG_PRESS_EXTRA_MS = 200L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no 200 ms widget long-press extra — the F58 split is not in"
grep -F 'postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong() + WIDGET_LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame does not use the widget extra — slow swipes still fire the widget popup (F58)"
grep -F 'private const val LONG_PRESS_EXTRA_MS = 100L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell long-press extra is not 100 ms — the F50 retune is not held (F58)"
grep -F 'withTimeout(viewConfiguration.longPressTimeoutMillis + LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector does not use the cell extra — the F50 hold moved (F58)"
if grep -F 'private const val LONG_PRESS_EXTRA_MS = 200L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt cell long-press extra is 200 ms — the F58 split put the widget value on the cell path"
fi
grep -F 'removeCallbacks(longPressRunnable)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame lost its slop cancellation — the F58 split removed the fast-swipe guard"
grep -F '.getDistance() > slop' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell helper lost its slop-breach cancellation — the F58 split removed the fast-swipe guard"
echo "ok: F58 — widget hold 200 ms extra (~600 ms), app-icon hold still 100 ms (~500 ms); slop guards kept"
# (g) F54 held — the rail-off pill sits top-right, level with the battery
# and the signal/Wi-Fi bubbles: the SAME top edge, 26.dp, the literal
# both neighbours already use, and the same 26.dp height, so same top
# edge means one true row. Right edge 18.dp from the screen edge.
# The centred-above-clock anchor is gone — no derived clock top, no
# cutout floor, no maxOf in the pill path. The pill still tweens
# back below the rail on rail return, on the shared 300 ms tween.
# The cutout floor does NOT apply at the new spot: the cutout is
# centred, the pill's span (rightmost groupWidth, ending 18.dp from
# the right edge) never overlaps it — the floor rule binds only
# where the pill horizontally overlaps the cutout (see Held F49 below).
# Device re-test is the proof: rail off, pill top-right, level with
# the battery and signal bubbles, clear of the cutout; rail on, pill
# back below the rail, tween on return.
grep -F 'val top = with(density) { 26.dp.roundToPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt rail-off pill top is not 26.dp — the F54 top-right anchor is not in"
grep -F 'val left = (homeSize.width - with(density) { 18.dp.roundToPx() } - widthPx).coerceAtLeast(0)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt rail-off pill is not right-anchored at 18.dp — the F54 top-right anchor is not in"
grep -F '.padding(start = 18.dp, top = 26.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt battery bubble moved — the F54 row has no 26.dp top edge to share"
grep -F '.padding(start = railOffStart, top = 26.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt signal group rail-off placement moved — the F54 row has no 26.dp top edge to share"
if grep -F 'clockRailOffTopPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still anchors the pill to the derived clock top — the centred-above-clock anchor is not gone (F54)"
fi
if grep -F 'maxOf(clockRailOffTopPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still computes the pill top from the derived clock top — the centred-above-clock anchor is not gone (F54)"
fi
if grep -F 'centred just above' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still describes the pill as centred just above the clock — the centred-above-clock anchor is not gone (F54)"
fi
grep -F 'val pillOffsetNow = IntOffset(' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no pillOffsetNow lerp — the F54 pill does not tween back below the rail"
grep -F '(pillAnchor.x + (pillRailOffOffset.x - pillAnchor.x) * railExpandFrac).roundToInt(),' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt pill lerp does not use railExpandFrac — the F54 pill is not on the shared tween"
grep -F 'railExpandFrac = clockExpandFrac,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt does not pass the clock tween fraction to StatusBubbles — the F54 pill is not on the shared tween"
echo "ok: F54 — rail-off pill top-right at 26.dp, 18.dp from the right edge, level with the battery and signal bubbles; centred anchor gone; return tween kept"
# (h) F55 held — the signal/Wi-Fi bubble hides ONLY when the popup's placed
# rect actually covers it, in BOTH rail states (the F17 rule
# everywhere). The P105/1.0.3 always-hide-when-by-the-rail decision is
# overturned (Robert, 2026-12-07 17:22 EST). The ghost pill rect is
# guarded too: the pill joins the cover-test union only while it is
# drawn, so a rail-off + zero-notifications popup cannot hide the
# bubbles through a frozen rail-on pill rect. The folder sheet stays
# unconditional (full-bleed, always covers the top). Battery never
# hides (F29 — drawn before the early return). The D150 autohide
# slide is NOT in scope: if the rail was autohidden (not disabled)
# the group slides 90.dp off-screen with no popup at all — pill
# absent in the shot means ghost, pill present + 14.dp edge tab
# means autohide slide, pill present + no tab means check build
# identity. Device re-test is the proof: rail off AND rail on, a
# short popup not covering the bubbles leaves signal/Wi-Fi visible;
# a tall popup covering them hides them; battery never hides.
grep -F 'visible = !(sheetOnlyOpen || drawerOpen || settingsOpen || renameApp != null || popupCoversRail || canvasFolderItem != null || canvasMenuItem != null && popupCoversBubbles),' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt visible gate is not coverage-gated in both rail states — a canvas popup still hides the bubbles whatever it covers (F55)"
if grep -F 'bubblesByRail' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still has the rail-on always-hide term — the F55 fix is not in"
fi
grep -F 'val popupCoversBubbles = popupRect != null && bubblesBounds != null &&' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no popupCoversBubbles cover test — the F55 gate is not in"
grep -F 'val p = if (railEnabled || totalNotifications > 0) pillBounds else null' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt union still includes the pill when it is not drawn — the F55 ghost rect defeats the cover test"
grep -F 'LaunchedEffect(groupBounds, pillBounds)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt does not report the bubbles union — the F55 measurement is not in"
grep -F 'onBubblesBounds = { rect -> bubblesBounds = rect },' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt does not wire onBubblesBounds — the F55 measurement never reaches the gate"
grep -F 'canvasFolderItem != null' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt folder sheet is no longer unconditional — the F55 fix moved the full-bleed term"
grep -F 'val popupCoversRail = settings.railVisible && popupRect != null && strip != null &&' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt popupCoversRail is not gated on the rail being shown — a popup over the stale strip rect still hides the bubbles (F53)"
BATTERY_LINE=$(grep -n '// (1) The battery bubble' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" | head -1 | cut -d: -f1)
RETURN_LINE=$(grep -n 'if (!visible) return' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" | head -1 | cut -d: -f1)
[ -n "$BATTERY_LINE" ] && [ -n "$RETURN_LINE" ] \
  || fail "StatusBubbles.kt battery draw or early return is gone — the F29 battery-never-hides shape is not in"
[ "$BATTERY_LINE" -lt "$RETURN_LINE" ] \
  || fail "StatusBubbles.kt battery draws after the early return — the battery would hide with the group (F29)"
echo "ok: F55 — bubble hide gated on actual popup coverage in both rail states; ghost pill rect guarded; folder sheet unconditional; battery never hides"
# (i) F50/F51/F52 held — the long-press hold stays split (cells 100 ms,
# widgets 200 ms — F58; slop guards kept, slow swipes never open a
# popup); all seven popup sites still pass drawerTop with the 75% cap
# kept; the rail-off clock stays thinner (8.dp rail-off / 12.dp rail-on
# on the shared tween, 8.dp drop — F56). The 8dp
# pill-to-clock gap is SUPERSEDED by the F54 relocation — it is
# asserted nowhere here (see (g) F54 held / Held F49 below).
grep -F 'private const val LONG_PRESS_EXTRA_MS = 100L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt long-press extra is not 100 ms — the F50 retune is not in"
grep -F 'private const val WIDGET_LONG_PRESS_EXTRA_MS = 200L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no 200 ms widget long-press extra — the F58 split is not in"
if grep -F 'private const val LONG_PRESS_EXTRA_MS = 200L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt cell long-press extra is 200 ms — the F58 split put the widget value on the cell path"
fi
grep -F 'withTimeout(viewConfiguration.longPressTimeoutMillis + LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector does not use the longer hold — slow swipes still fire the app popup (F41)"
grep -F 'postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong() + WIDGET_LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame does not use the longer hold — slow swipes still fire the widget popup (F41)"
grep -F 'removeCallbacks(longPressRunnable)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame lost its slop cancellation — the F50 retune removed the fast-swipe guard"
grep -F '.getDistance() > slop' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell helper lost its slop-breach cancellation — the F41 fix removed the fast-swipe guard"
[ "$(grep -F -c 'topInset = drawerTop,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "7" ] \
  || fail "HomeScreen.kt does not pass drawerTop at all seven popup call sites — the F51 clamp input is not in"
[ "$(grep -F -c 'topInset = statusBarTop,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "0" ] \
  || fail "HomeScreen.kt still passes the bare statusBarTop at a popup call site — the F51 clamp input is defeated"
grep -F '.heightIn(max = screenHeight * 0.75f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "FloatingMenuShell lost its 75% height cap — the F51 fix shrank the cap"
grep -F 'verticalPadding: Dp = 12.dp,' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClockBox.kt" > /dev/null \
  || fail "ClockBox.kt has no verticalPadding param — the F52 thinning has no input"
grep -F '.padding(horizontal = 20.dp, vertical = verticalPadding)' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClockBox.kt" > /dev/null \
  || fail "ClockBox.kt does not use the verticalPadding param — the F52 thinning is not wired"
grep -F 'val clockVerticalPadding by animateDpAsState(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no clockVerticalPadding animation — the F52 thinning is not on the shared tween"
grep -F 'targetValue = if (railExpanded) 8.dp else 12.dp,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock padding is not 8.dp rail-off / 12.dp rail-on — the F52 thinning value is wrong"
grep -F 'verticalPadding = clockVerticalPadding,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt does not pass verticalPadding to ClockBox — the F52 thinning is not wired"
grep -F 'val clockDropDp = 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock drop is not 8.dp — the F56 fix is not in"
echo "ok: F50/F51/F52 held — long-press extra 100 ms cells, 200 ms widgets + slop guards; drawerTop x7 + 75% cap; clock padding 8dp rail-off + 8.dp drop (F56, 8dp pill gap superseded by F54)"
# (j) Dex guard + startup gate — re-grepped here so gate 84 stands
# alone (PERMANENT, never removed to get a build green).
DEXDUMP="$(ls "$ANDROID_HOME"/build-tools/*/dexdump 2>/dev/null | sort -V | tail -1)"
[ -n "$DEXDUMP" ] || fail "dexdump not found under \$ANDROID_HOME/build-tools"
DEX_MAX=0
DEX_WORST=""
for dex in "$WORK"/classes*.dex; do
  DEX_OUT="$("$DEXDUMP" -d "$dex" 2>/dev/null | awk '
    /Class descriptor/ { cls=$0; f = (cls ~ /Lcom\/otto\/launcher\//); meth="" }
    f && /name[ ]+: / { meth=$0 }
    f && /registers[ ]+: [0-9]+/ { n=$3+0; if (n > max) { max=n; worst=cls " :: " meth } }
    END { print max+0; print worst }')"
  DEX_N="$(echo "$DEX_OUT" | head -1)"
  DEX_W="$(echo "$DEX_OUT" | tail -1)"
  if [ "$DEX_N" -gt "$DEX_MAX" ]; then DEX_MAX="$DEX_N"; DEX_WORST="$(basename "$dex"): $DEX_W"; fi
done
[ "$DEX_MAX" -le 255 ] || fail "dex guard: an app method uses $DEX_MAX registers (> 255) — $DEX_WORST"
echo "ok: dex guard — no app method over 255 registers (max $DEX_MAX)"
grep -F 'createAndroidComposeRule<MainActivity>' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest does not load MainActivity — the startup gate is missing"
grep -F 'testDebugUnitTest' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "CI does not run testDebugUnitTest — the startup gate never runs"
echo "ok: startup gate present — Robolectric test loads MainActivity, CI runs testDebugUnitTest"
# (k) Feed byte-identical 1.0.2 — re-grepped here so gate 84 stands
# alone. No feed code changes in this build.
if [ -n "${2:-}" ]; then
  FEED_APK="$2"
  FEED_SHA="$(sha256sum "$FEED_APK" | awk '{print $1}')"
  FEED_SIZE="$(stat -c %s "$FEED_APK")"
  [ "$FEED_SHA" = "3de71d16caf7ba9c6edebbc08d86037f13a20eda1f42adb0b0baec2a96710a0e" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: SHA-256 $FEED_SHA"
  [ "$FEED_SIZE" = "2454002" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: size $FEED_SIZE B (want 2454002)"
echo "ok: Feed byte-identical to 1.0.2 (SHA-256 + 2454002 B)"
else
echo "ok: Feed byte-identical check skipped (no Feed APK passed as \$2)"
fi
# (l) Workflow release upload — copied from gate 83(i) verbatim
# (Robert, 2026-12-07 00:36 EST): the workflow itself uploads both
# APKs to the draft release — the tag ref is created by the early
# "Create release tag" step right after checkout (P106 push 6; the
# create command does not create it, and creating it in the release
# step raced the release service — P106 push 5). ONE release step
# at the END of the build job, push-only, with contents: write on
# the job token; the step deletes any previous draft for the tag
# (so the tag and the assets agree across multiple pushes) and
# creates the draft with both APKs. DRAFT ONLY — publish stays
# Robert's release gate. The draft itself is verified by tag after
# CI goes green (draft true, tag -> tip commit, both assets exact
# sizes + SHAs, body with both SHAs + the ## sections) — that
# check lives in the coordinator's verification, not here.
grep -F 'contents: write' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no contents: write — the release step cannot create the draft"
grep -F 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no release-upload step — the workflow does not upload to the draft"
grep -F "if: github.event_name == 'push'" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step has no push-only gate — PRs would create releases"
grep -F 'GH_TOKEN: ${{ github.token }}' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step has no GH_TOKEN — gh cannot authenticate"
grep -F 'gh release delete' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never deletes the previous draft — the tag and assets could disagree across pushes"
grep -F 'gh release create' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never creates the draft — the workflow uploads nothing"
# P106 push 6: the tag ref is created by an EARLY step ("Create
# release tag", right after checkout), not in the release step —
# push 5 created it ~0.2s before the release create and the
# release service had not seen it yet, so the draft was created
# untagged (no link to the tag, by-tag lookup 404). The release
# step must NOT delete the tag and must verify the tag points at
# this push before creating the release.
grep -F 'name: Create release tag' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no early tag-creation step — the release step would race the release service (P106 push 5)"
TAGSTEP_LINE=$(grep -n 'name: Create release tag' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
RELSTEP_LINE=$(grep -n 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
[ "$TAGSTEP_LINE" -lt "$RELSTEP_LINE" ] \
  || fail "android.yml tag-creation step is not before the release step — the tag would not be visible in time"
grep -F 'gh api "repos/$GITHUB_REPOSITORY/git/refs"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml never creates the tag ref via the git-refs API — the draft would be untagged"
grep -F 'ref="refs/tags/$TAG"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml tag creation does not target refs/tags/\$TAG — the tag would be wrong"
grep -F 'sha="$GITHUB_SHA"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml tag creation is not anchored at \$GITHUB_SHA — the tag could point at the wrong commit"
if grep -F -q -- '--cleanup-tag' "$ROOT/.github/workflows/android.yml"; then
  fail "android.yml still uses --cleanup-tag in the release step — it would delete the tag the early step created"
fi
grep -F "TAG_SHA=\$(gh api" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not verify the tag points at this push before creating the release"
grep -F -- '--draft' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not create a DRAFT — it would publish"
grep -F 'app/build/outputs/apk/release/app-release.apk' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never uploads the Otto APK — the draft would have no release build"
grep -F 'otto-feed/build/outputs/apk/debug/otto-feed-debug.apk' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never uploads the Feed APK — the draft would have no Feed build"
grep -F "VERSION=\$(grep -m1 'versionName = ' app/build.gradle.kts | awk -F'\"' '{print \$2}')" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not read the version from build.gradle.kts — the tag could be wrong"
REL_LINE=$(grep -n 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
FEED_UPLOAD_LINE=$(grep -n 'name: Upload Otto Feed companion APK' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
[ "$REL_LINE" -gt "$FEED_UPLOAD_LINE" ] \
  || fail "android.yml release step is not after the artifact uploads — it is not the last step"
echo "ok: workflow release upload — draft-only, push-only, both APKs, delete+recreate, last step"
# Held behaviour — the P110 repairs, re-grepped here so gate 84
# stands alone (verbatim from gate 83 held, relabelled).
# No shaded box on hold; rounded corners top and bottom on long
# menus; pill below the cutout (re-tested — the F52 gap moved the
# clock, the pill is unmoved); F41/F42/F45/F46 as before.
# Device re-test is the proof.
# Held F47 — no shaded box on long-press: the canvas icon-cell
# indication is suppressed. canvasItemGestures no longer applies
# .indication(...) at all (zero hits for 'indication(' in Canvas.kt),
# and the dead press machinery is gone with it (the remembered
# interactionSource, the PressInteraction emissions, the four
# imports). The detector itself is untouched — tap still launches,
# long-press still opens the popup. Device re-test is the proof:
# long-press an icon, no shaded box, popup opens, tap launches.
[ "$(grep -F -c 'indication(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")" = "0" ] \
  || fail "Canvas.kt still applies an indication to a cell — the F47 shaded box is not gone"
if grep -F 'LocalIndication.current' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still references LocalIndication.current — the F47 suppression is incomplete"
fi
if grep -F 'PressInteraction' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has PressInteraction machinery — the F47 cleanup is incomplete"
fi
if grep -F 'MutableInteractionSource' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has an interactionSource — the F47 cleanup is incomplete"
fi
grep -F 'onTap = { onLaunchApp(app) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt app cell does not launch on tap — the F47 fix broke the tap path"
grep -F 'CellGestureOutcome.TAP ->' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector has no TAP outcome — the tap path is gone"
grep -F 'currentOnTap()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector never fires onTap — the tap path is dead"
grep -F 'currentOnLongPress()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector never fires onLongPress — the popup path is dead"
echo "ok: F47 — no indication on canvas cells; tap launches, long-press opens the popup"
# Held F48 — square bottom corners on long popups: the shell's clip is
# the outermost visual constraint on the scrolling content. In
# FloatingMenuShell the clip + frost + border sit BEFORE
# .verticalScroll (outside the scroll node), so the clip's outline is
# viewport-sized and the bottom corners stay rounded on long menus.
# The 12dp shape, 1.5dp border and 75% height cap are kept.
# Device re-test is the proof: Messenger long popup, corners rounded
# top and bottom, menu stays above the dock.
CLIP_LINE=$(grep -n '.clip(RoundedCornerShape(12.dp))' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" | head -1 | cut -d: -f1)
BORDER_LINE=$(grep -n '.border(1.5.dp, border, RoundedCornerShape(12.dp))' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" | head -1 | cut -d: -f1)
SCROLL_LINE=$(grep -n '.verticalScroll(rememberScrollState())' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" | head -1 | cut -d: -f1)
[ -n "$CLIP_LINE" ] && [ -n "$BORDER_LINE" ] && [ -n "$SCROLL_LINE" ] \
  || fail "FloatingMenuShell is missing its clip, border or verticalScroll — the F48 shell shape is gone"
[ "$CLIP_LINE" -lt "$SCROLL_LINE" ] \
  || fail "FloatingMenuShell clips AFTER verticalScroll — the clip is inside the scroll node and long menus go square at the bottom (F48)"
[ "$BORDER_LINE" -lt "$SCROLL_LINE" ] \
  || fail "FloatingMenuShell borders AFTER verticalScroll — the border outline is content-sized and its bottom stroke sits below the viewport (F48)"
grep -F '.frostStrong(hazeState, fill)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "FloatingMenuShell lost its frost — the F48 reorder dropped the haze background"
grep -F '.heightIn(max = screenHeight * 0.75f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "FloatingMenuShell lost its 75% height cap — the F48 reorder dropped the cap"
echo "ok: F48 — clip + frost + border before verticalScroll; 12dp shape, border, 75% cap kept"
# Held F49 — rail-off pill clear of the camera cutout at its NEW
# top-right spot (P112 F54): the centred-above-clock anchor is gone,
# so the cutout floor dies with it — the pill sits at top 26.dp,
# right-anchored 18.dp from the screen edge, the rightmost groupWidth.
# The cutout is centred; the pill's span never overlaps it — the same
# horizontal-clearance argument that already covers the battery and
# the signal group at top 26.dp. The clock drop is 8.dp (F56);
# the shared tween is held (see Held F45 below).
# Device re-test is the proof: rail off, pill fully clear of the
# cutout at the top-right, level with the battery and signal bubbles.
grep -F 'val top = with(density) { 26.dp.roundToPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt rail-off pill top is not 26.dp — the F54 top-right anchor is not in"
grep -F 'val left = (homeSize.width - with(density) { 18.dp.roundToPx() } - widthPx).coerceAtLeast(0)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt rail-off pill is not right-anchored at 18.dp — the F54 top-right anchor is not in"
if grep -F 'cutoutFloorPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has a cutout floor — the F54 relocation removed the centred anchor"
fi
if grep -F 'clockRailOffTopPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still anchors the pill to the derived clock top — the F54 relocation is incomplete"
fi
grep -F 'val clockDropDp = 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock drop is not 8.dp — the F56 fix is not in"
echo "ok: F49 — rail-off pill top-right at 26.dp, 18.dp from the right edge, clear of the centred cutout; clock drop 8.dp (F56)"
# Held F41 — cells hold the standard timeout + 100 ms, widgets + 200 ms (F58 split);
# slop cancellation kept on both.
grep -F 'private const val LONG_PRESS_EXTRA_MS = 100L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no shared long-press extra — the F41 longer hold is not in"
grep -F 'withTimeout(viewConfiguration.longPressTimeoutMillis + LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector does not use the longer hold — slow swipes still fire the app popup (F41)"
grep -F 'postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong() + WIDGET_LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame does not use the longer hold — slow swipes still fire the widget popup (F41)"
grep -F 'removeCallbacks(longPressRunnable)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame lost its slop cancellation — the F41 fix removed the fast-swipe guard"
grep -F '.getDistance() > slop' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell helper lost its slop-breach cancellation — the F41 fix removed the fast-swipe guard"
echo "ok: F41 — cells +100 ms, widgets +200 ms (F58 split); slop cancellation kept on both"
# Held F42 — clock centres on the wider canvas, width-derived slide, grows ~10%, replacement centres too.
grep -F 'val clockExpandFrac = ((0.256f - canvasEndFrac) / (0.256f - 0.0625f)).coerceIn(0f, 1f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no clockExpandFrac — the F42 centred slide is not derived from the canvas tween"
grep -F 'clockExpandFrac * (maxWidthPx * 0.5f - clockAnchorPx - clockSlotSizePx.width * clockScale / 2f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock slide is not derived from the measured clock width — the F42 fix is not in"
grep -F 'clockExpandFrac * (maxWidthPx * 0.5f - clockAnchorPx - clockSlotSizePx.width / 2f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt replacement slide is not derived from the measured clock width — the F42 fix is incomplete"
grep -F 'translationX = clockSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock never translates — the F42 slide is not applied"
[ "$(grep -F -c 'translationX = clockSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "1" ] \
  || fail "HomeScreen.kt clock slide count is not 1 — the F42 slide is wired to the wrong site"
grep -F 'translationX = clockReplacementSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt replacement never translates — the F42 slide is not applied to the replacement"
if grep -F 'val clockSlidePx = (0.256f - canvasEndFrac) * 0.5f * with(density) { maxWidth.toPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still has the P107 half-freed-width slide — the F42 fix is not in"
fi
grep -F 'label = "clockScale"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt lost the clockScale animation — the F42 fix broke the D163 growth"
grep -F 'scaleX = clockScale' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock does not scale with clockScale — the F42 fix broke the D163 growth"
grep -F 'transformOrigin = TransformOrigin(0f, 0f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock scale does not pivot on the top-start corner — the clock would drift from its centre"
echo "ok: F42 — clock centres on the wider canvas from its measured width, grows ~10%, replacement centres too"
# Held F46 — cell detector catches the pointer timeout exception.
grep -F 'import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt does not import PointerEventTimeoutCancellationException — the F46 catch cannot match the scope timeout (F46)"
grep -F 'catch (_: PointerEventTimeoutCancellationException)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector does not catch PointerEventTimeoutCancellationException — the timeout still escapes to awaitEachGesture (F46)"
if grep -F 'import kotlinx.coroutines.TimeoutCancellationException' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still imports kotlinx TimeoutCancellationException — the F46 import swap is incomplete"
fi
if grep -F 'catch (_: TimeoutCancellationException)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt cell detector still catches TimeoutCancellationException — the F46 fix is not in (the pointer timeout is not a TimeoutCancellationException)"
fi
grep -F 'PointerEventPass.Initial' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector lost its Initial-pass awaits — the F46 fix broke the F43 repair"
[ "$(grep -F -c 'awaitPointerEvent(PointerEventPass.Initial)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")" = "3" ] \
  || fail "Canvas.kt Initial-pass await count is not 3 — the F46 fix changed the F43 loop shape"
grep -F 'down.consume()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector lost the down claim — the F46 fix removed the claim"
grep -F 'if (change.position == change.previousPosition && change.pressed) continue' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector lost the re-delivered-down skip — the F46 fix removed the skip"
grep -F '.getDistance() > slop' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell helper lost its slop-breach cancellation — the F46 fix removed the fast-swipe guard"
[ "$(grep -F -c 'else Modifier.canvasItemGestures(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")" = "4" ] \
  || fail "Canvas.kt does not use canvasItemGestures at all four cell sites — the F46 fix is incomplete"
grep -F 'combinedClickable(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  && fail "Canvas.kt still uses combinedClickable on a cell — the F46 fix regressed to the old detector"
grep -F 'private const val LONG_PRESS_EXTRA_MS = 100L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt lost the shared long-press extra — the F46 fix broke the F41 hold"
echo "ok: F46 — cell detector catches PointerEventTimeoutCancellationException; F43 loop, slop, four sites, +100ms kept"
# Held F45 — rail off: clock centred + down-shift present + pill top-right placement present (F54).
grep -F 'val clockDropDp = 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no clockDropDp — the F45 clock down-shift is not in"
grep -F 'val clockDropPx = clockExpandFrac * with(density) { clockDropDp.toPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock drop is not driven by clockExpandFrac — the F45 drop is not on the shared tween"
[ "$(grep -F -c 'translationY = clockDropPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "2" ] \
  || fail "HomeScreen.kt does not drop both the clock and its replacement — the F45 drop is not applied"
grep -F 'val pillRailOffOffset = run {' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no pillRailOffOffset — the F45/F54 pill anchor is not in"
grep -F 'val pillOffsetNow = IntOffset(' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no pillOffsetNow lerp — the F45/F54 pill lerp is not in"
grep -F '.offset { pillOffsetNow }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt pill does not use its tweened offset — the F45 placement is not wired"
echo "ok: F45 — clock drops rail-off (8.dp — F56); pill top-right, level with the battery and signal bubbles (F54)"
# Held F45 — battery + signal/Wi-Fi bubbles unmoved vs rail-on.
grep -F '.padding(start = 18.dp, top = 26.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt battery bubble moved — the F45 fix moved the battery"
grep -F 'val railOffStart = 18.dp + batteryWidthDp + 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt signal group rail-off start moved — the F45 fix moved the group"
grep -F '.padding(start = railOffStart, top = 26.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt signal group rail-off placement moved — the F45 fix moved the group"
grep -F 'targetValue = if (!railEnabled || railVisible) 0.dp else 90.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt groupSlideX moved — the F45 fix moved the autohide slide"
echo "ok: F45 — battery + signal/Wi-Fi bubbles unmoved (battery top-left, group next to it rail-off)"
# Held F45 — all three movements share the one tween; rail-on return + autohide same.
grep -F 'railExpandFrac = clockExpandFrac,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt does not pass the clock tween fraction to StatusBubbles — the pill is not on the shared tween"
grep -F '(pillAnchor.x + (pillRailOffOffset.x - pillAnchor.x) * railExpandFrac).roundToInt(),' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt pill lerp does not use railExpandFrac — the pill is not on the shared tween"
grep -F 'val railExpanded = !settings.railVisible || !railAutohideVisible' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt railExpanded driver is gone — autohide no longer shares the rail-off arrangement"
if grep -F 'val pillSlide = remember { Animatable(0.dp, Dp.VectorConverter) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has pillSlide — the pill has a second animation, not the one tween"
fi
if grep -F 'LaunchedEffect(railEnabled, railVisible)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has the rail-state effect — the pill has a second animation, not the one tween"
fi
echo "ok: F45 — clock drop, pill move and canvas share the one 300ms tween; return + autohide same"
echo "== 85. P114 1.2.8 (F59 rail scroll viewport rounded 3dp at both ends, F60 hide-mode signal group moves to the top row in two 300ms phases, F54/F55/F56/F58/F50/F51/F52 held, F47/F48/F49 held) =="
# Discrimination: MUST fail on the P113 tree/APK and pass on P114.
# (a) Version: the shipped APK must be the P114 build (same BADGING
# captured in gate 10 — re-grepped here so gate 85 stands alone).
echo "$BADGING" | grep "versionName='1.2.8'" > /dev/null \
  || fail "versionName is not 1.2.8: $(echo "$BADGING" | head -1)"
echo "$BADGING" | grep "versionCode='81'" > /dev/null \
  || fail "versionCode is not 81: $(echo "$BADGING" | head -1)"
echo "ok: version 1.2.8 (code 81)"
# (b) Release build: the Otto APK must NOT be debuggable — the
# mirror of the feed gate (which REQUIRES debuggable, because the
# Google app only serves its overlay to debuggable apps). A release
# APK carrying application-debuggable means the workflow still
# builds debug.
if echo "$BADGING" | grep '^application-debuggable$' > /dev/null; then
  fail "the Otto APK is debuggable — the release build still carries application-debuggable"
fi
echo "ok: release build — not debuggable"
# (c) The release build type is signed with the D58 permanent key:
# the env-gated signingConfig mirrors debug exactly (same
# OTTO_KEYSTORE_PATH conditional, same signingConfigs "otto").
# Without it the release APK ships without the permanent key and
# will NOT install over 1.2.4. The cert itself is checked by
# gate 10 (OTTO_CERT_SHA256) on the built APK.
awk '/^        release \{/{p=1} p{print} p && /^        \}/{exit}' "$ROOT/app/build.gradle.kts" > "$WORK/releaseblock.txt"
grep -F 'signingConfig = signingConfigs.getByName("otto")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release build type has no signingConfig — the release APK ships without the D58 permanent key and will not install over 1.2.4"
grep -F 'System.getenv("OTTO_KEYSTORE_PATH")' "$WORK/releaseblock.txt" > /dev/null \
  || fail "the release signingConfig is not env-gated — the build breaks where the key is absent"
[ "$(grep -F -c 'signingConfig = signingConfigs.getByName("otto")' "$ROOT/app/build.gradle.kts")" = "2" ] \
  || fail "build.gradle.kts does not sign both build types with the otto config — debug and release must mirror"
echo "ok: release build type signed with the D58 key (env-gated, mirrors debug)"
# (d) F59 — the rail's scrolling content is clipped to a ROUNDED
# viewport (3dp on the start corners, square on the end), on the
# list's wrapping Box — the F57 rectangular clipToBounds() was a
# no-op (the LazyColumn's own viewport clip already cuts at the
# same rectangle) and the rectangle IS the defect: a tile cut
# square at the viewport's corner sits essentially ON the strip's
# rounded boundary (model inside ~1.2dp, pixels on/outside ~1px —
# Robert's 1.2.7 re-test), so the square corner reads as a dark
# tab poking past the rounded corner, top and bottom. The 3dp arc
# sits ~2.8dp inside the strip's curve at both ends and nicks
# ~0.2dp off the at-rest tile's corner tip. Strip + tile clips,
# animateItem and fades untouched. Device re-test is the proof:
# scroll up and down with 6+ apps — no cell remnant above the
# rail's top edge or below its bottom edge, rounded corners clean,
# both directions.
grep -F '.clip(RoundedCornerShape(topStart = 3.dp, bottomStart = 3.dp))' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt list wrapper has no rounded viewport clip — the F59 clip is not in"
if grep -F '.clipToBounds()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null; then
  fail "Rail.kt still has the rectangular clipToBounds — the F57 no-op clip was not replaced (F59)"
fi
if grep -F 'import androidx.compose.ui.draw.clipToBounds' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null; then
  fail "Rail.kt still imports clipToBounds — the F57 clip is not fully removed (F59)"
fi
grep -F '.clip(stripShapeScaled)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt strip lost its clip(stripShapeScaled) — the F59 fix moved the strip clip"
[ "$(grep -F -c '.shadow(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt")" = "0" ] \
  || fail "Rail.kt has a .shadow() — the P2.7 no-shadow shape is broken (F59)"
grep -F '.clip(tileShape)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt tile lost its .clip(tileShape) — the F59 fix moved the tile clip"
grep -F 'animateItem(placementSpec = tween(250))' "$ROOT/app/src/main/kotlin/com/otto/launcher/Rail.kt" > /dev/null \
  || fail "Rail.kt tile lost its animateItem — the F59 fix moved the reorder animation"
echo "ok: F59 — rail scroll viewport rounded (3dp) at both ends; rectangular clipToBounds gone; strip + tile clips kept; no shadow"
# (e) F60 — in hide mode the signal/Wi-Fi group moves to the top
# row, just right of the battery (the railOffStart placement, top
# 26dp — the same spot as rail-off D156), instead of sliding
# off-screen with the rail (D150). Two-phase move, both phases
# 300ms tweens on the shared rhythm: slide out right (the existing
# groupSlideX 90dp, phase 1), then slide in from above (groupDropY
# -56dp -> 0dp, phase 2); the return mirrors it. The pill keeps
# the one-tween rule (no two-phase pill slide — F14 superseded);
# the group is the documented exception because it relocates
# across the screen. Rail-off D156 branch held. Device re-test is
# the proof: rail off AND hide mode, the group sits just right of
# the battery (same row, top 26dp), the move is two-phase (out
# right, then in from above); rail-on group still above the rail;
# battery never hides.
grep -F 'val groupShouldBeAtTop = !railEnabled || !railVisible' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no top-placement target — the hide-mode group has no rail-off placement (F60)"
grep -F 'var placedAtTop by remember { mutableStateOf(false) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no placedAtTop — the hide-mode placement flips with no sequencer (F60)"
grep -F 'val groupDropY by animateDpAsState(' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no groupDropY — the slide-in-from-above phase is not in (F60)"
grep -F 'targetValue = if (placedAtTop && groupShouldBeAtTop) 0.dp else -56.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt group drop target is not 0dp placed / -56dp parked — the from-above phase does not clear the screen top (F60)"
grep -F 'LaunchedEffect(groupShouldBeAtTop)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no hide/return sequencer — the two phases are not ordered one beat apart (F60)"
grep -F 'if (groupOffset != null && !placedAtTop)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt rail placement does not yield to placedAtTop — the hide-mode group never leaves the rail anchor (F60)"
grep -F 'else if (placedAtTop || !railEnabled)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt top placement does not cover hide mode — the group does not join rail-off at the top row (F60)"
grep -F 'if (placedAtTop) IntOffset(0, groupDropY.roundToPx())' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt top placement does not drop in from above — phase 2 is not applied (F60)"
[ "$(grep -F -c 'IntOffset(groupSlideX.roundToPx(), 0)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt")" = "1" ] \
  || fail "StatusBubbles.kt groupSlideX application count is not 1 — the F60 restructure moved the shared slide (gate 74(f))"
grep -F 'val outerShape = if (!railEnabled || placedAtTop) batteryShape else RoundedCornerShape(stripRadius)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt outer shape does not match the battery bubble at the top in hide mode — the group keeps the rail radius next to the battery (F60)"
grep -F 'targetValue = if (!railEnabled || railVisible) 0.dp else 90.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt groupSlideX moved — the F60 fix moved the autohide slide"
grep -F '.padding(start = railOffStart, top = 26.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt signal group rail-off placement moved — the F60 fix moved the group"
echo "ok: F60 — hide-mode signal group moves to the top row (railOffStart, top 26dp) in two 300ms phases (out right, in from above); rail-off D156 branch held; pill one-tween rule held"
# (f) F54 held — the rail-off pill sits top-right, level with the battery
# and the signal/Wi-Fi bubbles: the SAME top edge, 26.dp, the literal
# both neighbours already use, and the same 26.dp height, so same top
# edge means one true row. Right edge 18.dp from the screen edge.
# The centred-above-clock anchor is gone — no derived clock top, no
# cutout floor, no maxOf in the pill path. The pill still tweens
# back below the rail on rail return, on the shared 300 ms tween.
# The cutout floor does NOT apply at the new spot: the cutout is
# centred, the pill's span (rightmost groupWidth, ending 18.dp from
# the right edge) never overlaps it — the floor rule binds only
# where the pill horizontally overlaps the cutout (see Held F49 below).
# Device re-test is the proof: rail off, pill top-right, level with
# the battery and signal bubbles, clear of the cutout; rail on, pill
# back below the rail, tween on return.
grep -F 'val top = with(density) { 26.dp.roundToPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt rail-off pill top is not 26.dp — the F54 top-right anchor is not in"
grep -F 'val left = (homeSize.width - with(density) { 18.dp.roundToPx() } - widthPx).coerceAtLeast(0)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt rail-off pill is not right-anchored at 18.dp — the F54 top-right anchor is not in"
grep -F '.padding(start = 18.dp, top = 26.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt battery bubble moved — the F54 row has no 26.dp top edge to share"
grep -F '.padding(start = railOffStart, top = 26.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt signal group rail-off placement moved — the F54 row has no 26.dp top edge to share"
if grep -F 'clockRailOffTopPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still anchors the pill to the derived clock top — the centred-above-clock anchor is not gone (F54)"
fi
if grep -F 'maxOf(clockRailOffTopPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still computes the pill top from the derived clock top — the centred-above-clock anchor is not gone (F54)"
fi
if grep -F 'centred just above' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still describes the pill as centred just above the clock — the centred-above-clock anchor is not gone (F54)"
fi
grep -F 'val pillOffsetNow = IntOffset(' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no pillOffsetNow lerp — the F54 pill does not tween back below the rail"
grep -F '(pillAnchor.x + (pillRailOffOffset.x - pillAnchor.x) * railExpandFrac).roundToInt(),' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt pill lerp does not use railExpandFrac — the F54 pill is not on the shared tween"
grep -F 'railExpandFrac = clockExpandFrac,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt does not pass the clock tween fraction to StatusBubbles — the F54 pill is not on the shared tween"
echo "ok: F54 — rail-off pill top-right at 26.dp, 18.dp from the right edge, level with the battery and signal bubbles; centred anchor gone; return tween kept"
# (g) F55 held — the signal/Wi-Fi bubble hides ONLY when the popup's placed
# rect actually covers it, in BOTH rail states (the F17 rule
# everywhere). The P105/1.0.3 always-hide-when-by-the-rail decision is
# overturned (Robert, 2026-12-07 17:22 EST). The ghost pill rect is
# guarded too: the pill joins the cover-test union only while it is
# drawn, so a rail-off + zero-notifications popup cannot hide the
# bubbles through a frozen rail-on pill rect. The folder sheet stays
# unconditional (full-bleed, always covers the top). Battery never
# hides (F29 — drawn before the early return).
# P114 (F60): in hide mode the group NO LONGER slides off-screen
# with the rail — it moves to the top row next to the battery (the
# railOffStart placement, top 26.dp) in two 300ms phases (out right,
# then in from above). The cover test still applies with the group
# parked at the top: a popup covering the top row hides the bubbles
# exactly as F55 requires. Pill absent in the shot means ghost,
# pill present + 14.dp edge tab means autohide slide, pill present
# + no tab means check build identity. Device re-test is the proof: rail off, rail on AND rail hidden (group parked at the top), a
# short popup not covering the bubbles leaves signal/Wi-Fi visible;
# a tall popup covering them hides them; battery never hides.
grep -F 'visible = !(sheetOnlyOpen || drawerOpen || settingsOpen || renameApp != null || popupCoversRail || canvasFolderItem != null || canvasMenuItem != null && popupCoversBubbles),' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt visible gate is not coverage-gated in both rail states — a canvas popup still hides the bubbles whatever it covers (F55)"
if grep -F 'bubblesByRail' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still has the rail-on always-hide term — the F55 fix is not in"
fi
grep -F 'val popupCoversBubbles = popupRect != null && bubblesBounds != null &&' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no popupCoversBubbles cover test — the F55 gate is not in"
grep -F 'val p = if (railEnabled || totalNotifications > 0) pillBounds else null' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt union still includes the pill when it is not drawn — the F55 ghost rect defeats the cover test"
grep -F 'LaunchedEffect(groupBounds, pillBounds)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt does not report the bubbles union — the F55 measurement is not in"
grep -F 'onBubblesBounds = { rect -> bubblesBounds = rect },' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt does not wire onBubblesBounds — the F55 measurement never reaches the gate"
grep -F 'canvasFolderItem != null' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt folder sheet is no longer unconditional — the F55 fix moved the full-bleed term"
grep -F 'val popupCoversRail = settings.railVisible && popupRect != null && strip != null &&' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt popupCoversRail is not gated on the rail being shown — a popup over the stale strip rect still hides the bubbles (F53)"
BATTERY_LINE=$(grep -n '// (1) The battery bubble' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" | head -1 | cut -d: -f1)
RETURN_LINE=$(grep -n 'if (!visible) return' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" | head -1 | cut -d: -f1)
[ -n "$BATTERY_LINE" ] && [ -n "$RETURN_LINE" ] \
  || fail "StatusBubbles.kt battery draw or early return is gone — the F29 battery-never-hides shape is not in"
[ "$BATTERY_LINE" -lt "$RETURN_LINE" ] \
  || fail "StatusBubbles.kt battery draws after the early return — the battery would hide with the group (F29)"
echo "ok: F55 — bubble hide gated on actual popup coverage in both rail states; ghost pill rect guarded; folder sheet unconditional; battery never hides"
# (h) F56/F58/F50/F51/F52 held — the long-press hold stays split (cells 100 ms,
# widgets 200 ms — F58; slop guards kept, slow swipes never open a
# popup); all seven popup sites still pass drawerTop with the 75% cap
# kept; the rail-off clock stays thinner (8.dp rail-off / 12.dp rail-on
# on the shared tween, 8.dp drop — F56). The 8dp
# pill-to-clock gap is SUPERSEDED by the F54 relocation — it is
# asserted nowhere here (see (f) F54 held / Held F49 below).
grep -F 'private const val LONG_PRESS_EXTRA_MS = 100L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt long-press extra is not 100 ms — the F50 retune is not in"
grep -F 'private const val WIDGET_LONG_PRESS_EXTRA_MS = 200L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no 200 ms widget long-press extra — the F58 split is not in"
if grep -F 'private const val LONG_PRESS_EXTRA_MS = 200L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt cell long-press extra is 200 ms — the F58 split put the widget value on the cell path"
fi
grep -F 'withTimeout(viewConfiguration.longPressTimeoutMillis + LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector does not use the longer hold — slow swipes still fire the app popup (F41)"
grep -F 'postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong() + WIDGET_LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame does not use the longer hold — slow swipes still fire the widget popup (F41)"
grep -F 'removeCallbacks(longPressRunnable)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame lost its slop cancellation — the F50 retune removed the fast-swipe guard"
grep -F '.getDistance() > slop' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell helper lost its slop-breach cancellation — the F41 fix removed the fast-swipe guard"
[ "$(grep -F -c 'topInset = drawerTop,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "7" ] \
  || fail "HomeScreen.kt does not pass drawerTop at all seven popup call sites — the F51 clamp input is not in"
[ "$(grep -F -c 'topInset = statusBarTop,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "0" ] \
  || fail "HomeScreen.kt still passes the bare statusBarTop at a popup call site — the F51 clamp input is defeated"
grep -F '.heightIn(max = screenHeight * 0.75f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "FloatingMenuShell lost its 75% height cap — the F51 fix shrank the cap"
grep -F 'verticalPadding: Dp = 12.dp,' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClockBox.kt" > /dev/null \
  || fail "ClockBox.kt has no verticalPadding param — the F52 thinning has no input"
grep -F '.padding(horizontal = 20.dp, vertical = verticalPadding)' "$ROOT/app/src/main/kotlin/com/otto/launcher/ClockBox.kt" > /dev/null \
  || fail "ClockBox.kt does not use the verticalPadding param — the F52 thinning is not wired"
grep -F 'val clockVerticalPadding by animateDpAsState(' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no clockVerticalPadding animation — the F52 thinning is not on the shared tween"
grep -F 'targetValue = if (railExpanded) 8.dp else 12.dp,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock padding is not 8.dp rail-off / 12.dp rail-on — the F52 thinning value is wrong"
grep -F 'verticalPadding = clockVerticalPadding,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt does not pass verticalPadding to ClockBox — the F52 thinning is not wired"
grep -F 'val clockDropDp = 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock drop is not 8.dp — the F56 fix is not in"
echo "ok: F56/F58/F50/F51/F52 held — long-press extra 100 ms cells, 200 ms widgets + slop guards; drawerTop x7 + 75% cap; clock padding 8dp rail-off + 8.dp drop (F56, 8dp pill gap superseded by F54)"
# F57 held as SUPERSEDED by F59 (see (d) above): the rectangular
# clipToBounds() is gone, replaced by the rounded viewport clip —
# asserted nowhere here; the F59 assertions live in (d).
# (i) Dex guard + startup gate — re-grepped here so gate 85 stands
# alone (PERMANENT, never removed to get a build green).
DEXDUMP="$(ls "$ANDROID_HOME"/build-tools/*/dexdump 2>/dev/null | sort -V | tail -1)"
[ -n "$DEXDUMP" ] || fail "dexdump not found under \$ANDROID_HOME/build-tools"
DEX_MAX=0
DEX_WORST=""
for dex in "$WORK"/classes*.dex; do
  DEX_OUT="$("$DEXDUMP" -d "$dex" 2>/dev/null | awk '
    /Class descriptor/ { cls=$0; f = (cls ~ /Lcom\/otto\/launcher\//); meth="" }
    f && /name[ ]+: / { meth=$0 }
    f && /registers[ ]+: [0-9]+/ { n=$3+0; if (n > max) { max=n; worst=cls " :: " meth } }
    END { print max+0; print worst }')"
  DEX_N="$(echo "$DEX_OUT" | head -1)"
  DEX_W="$(echo "$DEX_OUT" | tail -1)"
  if [ "$DEX_N" -gt "$DEX_MAX" ]; then DEX_MAX="$DEX_N"; DEX_WORST="$(basename "$dex"): $DEX_W"; fi
done
[ "$DEX_MAX" -le 255 ] || fail "dex guard: an app method uses $DEX_MAX registers (> 255) — $DEX_WORST"
echo "ok: dex guard — no app method over 255 registers (max $DEX_MAX)"
grep -F 'createAndroidComposeRule<MainActivity>' "$ROOT/app/src/test/java/com/otto/launcher/MainActivityStartupTest.kt" > /dev/null \
  || fail "MainActivityStartupTest does not load MainActivity — the startup gate is missing"
grep -F 'testDebugUnitTest' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "CI does not run testDebugUnitTest — the startup gate never runs"
echo "ok: startup gate present — Robolectric test loads MainActivity, CI runs testDebugUnitTest"
# (j) Feed byte-identical 1.0.2 — re-grepped here so gate 85 stands
# alone. No feed code changes in this build.
if [ -n "${2:-}" ]; then
  FEED_APK="$2"
  FEED_SHA="$(sha256sum "$FEED_APK" | awk '{print $1}')"
  FEED_SIZE="$(stat -c %s "$FEED_APK")"
  [ "$FEED_SHA" = "3de71d16caf7ba9c6edebbc08d86037f13a20eda1f42adb0b0baec2a96710a0e" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: SHA-256 $FEED_SHA"
  [ "$FEED_SIZE" = "2454002" ] \
    || fail "the Feed APK is not byte-identical to 1.0.2: size $FEED_SIZE B (want 2454002)"
echo "ok: Feed byte-identical to 1.0.2 (SHA-256 + 2454002 B)"
else
echo "ok: Feed byte-identical check skipped (no Feed APK passed as \$2)"
fi
# (k) Workflow release upload — copied from gate 84(l) verbatim
# (Robert, 2026-12-07 00:36 EST): the workflow itself uploads both
# APKs to the draft release — the tag ref is created by the early
# "Create release tag" step right after checkout (P106 push 6; the
# create command does not create it, and creating it in the release
# step raced the release service — P106 push 5). ONE release step
# at the END of the build job, push-only, with contents: write on
# the job token; the step deletes any previous draft for the tag
# (so the tag and the assets agree across multiple pushes) and
# creates the draft with both APKs. DRAFT ONLY — publish stays
# Robert's release gate. The draft itself is verified by tag after
# CI goes green (draft true, tag -> tip commit, both assets exact
# sizes + SHAs, body with both SHAs + the ## sections) — that
# check lives in the coordinator's verification, not here.
grep -F 'contents: write' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no contents: write — the release step cannot create the draft"
grep -F 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no release-upload step — the workflow does not upload to the draft"
grep -F "if: github.event_name == 'push'" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step has no push-only gate — PRs would create releases"
grep -F 'GH_TOKEN: ${{ github.token }}' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step has no GH_TOKEN — gh cannot authenticate"
grep -F 'gh release delete' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never deletes the previous draft — the tag and assets could disagree across pushes"
grep -F 'gh release create' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never creates the draft — the workflow uploads nothing"
# P106 push 6: the tag ref is created by an EARLY step ("Create
# release tag", right after checkout), not in the release step —
# push 5 created it ~0.2s before the release create and the
# release service had not seen it yet, so the draft was created
# untagged (no link to the tag, by-tag lookup 404). The release
# step must NOT delete the tag and must verify the tag points at
# this push before creating the release.
grep -F 'name: Create release tag' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml has no early tag-creation step — the release step would race the release service (P106 push 5)"
TAGSTEP_LINE=$(grep -n 'name: Create release tag' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
RELSTEP_LINE=$(grep -n 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
[ "$TAGSTEP_LINE" -lt "$RELSTEP_LINE" ] \
  || fail "android.yml tag-creation step is not before the release step — the tag would not be visible in time"
grep -F 'gh api "repos/$GITHUB_REPOSITORY/git/refs"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml never creates the tag ref via the git-refs API — the draft would be untagged"
grep -F 'ref="refs/tags/$TAG"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml tag creation does not target refs/tags/\$TAG — the tag would be wrong"
grep -F 'sha="$GITHUB_SHA"' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml tag creation is not anchored at \$GITHUB_SHA — the tag could point at the wrong commit"
if grep -F -q -- '--cleanup-tag' "$ROOT/.github/workflows/android.yml"; then
  fail "android.yml still uses --cleanup-tag in the release step — it would delete the tag the early step created"
fi
grep -F "TAG_SHA=\$(gh api" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not verify the tag points at this push before creating the release"
grep -F -- '--draft' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not create a DRAFT — it would publish"
grep -F 'app/build/outputs/apk/release/app-release.apk' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never uploads the Otto APK — the draft would have no release build"
grep -F 'otto-feed/build/outputs/apk/debug/otto-feed-debug.apk' "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step never uploads the Feed APK — the draft would have no Feed build"
grep -F "VERSION=\$(grep -m1 'versionName = ' app/build.gradle.kts | awk -F'\"' '{print \$2}')" "$ROOT/.github/workflows/android.yml" > /dev/null \
  || fail "android.yml release step does not read the version from build.gradle.kts — the tag could be wrong"
REL_LINE=$(grep -n 'name: Upload release APKs to draft release' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
FEED_UPLOAD_LINE=$(grep -n 'name: Upload Otto Feed companion APK' "$ROOT/.github/workflows/android.yml" | head -1 | cut -d: -f1)
[ "$REL_LINE" -gt "$FEED_UPLOAD_LINE" ] \
  || fail "android.yml release step is not after the artifact uploads — it is not the last step"
echo "ok: workflow release upload — draft-only, push-only, both APKs, delete+recreate, last step"
# Held behaviour — the P110 repairs, re-grepped here so gate 85
# stands alone (verbatim from gate 84 held, relabelled).
# No shaded box on hold; rounded corners top and bottom on long
# menus; pill below the cutout (re-tested — the F52 gap moved the
# clock, the pill is unmoved); F41/F42/F45/F46 as before.
# Device re-test is the proof.
# Held F47 — no shaded box on long-press: the canvas icon-cell
# indication is suppressed. canvasItemGestures no longer applies
# .indication(...) at all (zero hits for 'indication(' in Canvas.kt),
# and the dead press machinery is gone with it (the remembered
# interactionSource, the PressInteraction emissions, the four
# imports). The detector itself is untouched — tap still launches,
# long-press still opens the popup. Device re-test is the proof:
# long-press an icon, no shaded box, popup opens, tap launches.
[ "$(grep -F -c 'indication(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")" = "0" ] \
  || fail "Canvas.kt still applies an indication to a cell — the F47 shaded box is not gone"
if grep -F 'LocalIndication.current' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still references LocalIndication.current — the F47 suppression is incomplete"
fi
if grep -F 'PressInteraction' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has PressInteraction machinery — the F47 cleanup is incomplete"
fi
if grep -F 'MutableInteractionSource' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still has an interactionSource — the F47 cleanup is incomplete"
fi
grep -F 'onTap = { onLaunchApp(app) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt app cell does not launch on tap — the F47 fix broke the tap path"
grep -F 'CellGestureOutcome.TAP ->' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector has no TAP outcome — the tap path is gone"
grep -F 'currentOnTap()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector never fires onTap — the tap path is dead"
grep -F 'currentOnLongPress()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector never fires onLongPress — the popup path is dead"
echo "ok: F47 — no indication on canvas cells; tap launches, long-press opens the popup"
# Held F48 — square bottom corners on long popups: the shell's clip is
# the outermost visual constraint on the scrolling content. In
# FloatingMenuShell the clip + frost + border sit BEFORE
# .verticalScroll (outside the scroll node), so the clip's outline is
# viewport-sized and the bottom corners stay rounded on long menus.
# The 12dp shape, 1.5dp border and 75% height cap are kept.
# Device re-test is the proof: Messenger long popup, corners rounded
# top and bottom, menu stays above the dock.
CLIP_LINE=$(grep -n '.clip(RoundedCornerShape(12.dp))' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" | head -1 | cut -d: -f1)
BORDER_LINE=$(grep -n '.border(1.5.dp, border, RoundedCornerShape(12.dp))' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" | head -1 | cut -d: -f1)
SCROLL_LINE=$(grep -n '.verticalScroll(rememberScrollState())' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" | head -1 | cut -d: -f1)
[ -n "$CLIP_LINE" ] && [ -n "$BORDER_LINE" ] && [ -n "$SCROLL_LINE" ] \
  || fail "FloatingMenuShell is missing its clip, border or verticalScroll — the F48 shell shape is gone"
[ "$CLIP_LINE" -lt "$SCROLL_LINE" ] \
  || fail "FloatingMenuShell clips AFTER verticalScroll — the clip is inside the scroll node and long menus go square at the bottom (F48)"
[ "$BORDER_LINE" -lt "$SCROLL_LINE" ] \
  || fail "FloatingMenuShell borders AFTER verticalScroll — the border outline is content-sized and its bottom stroke sits below the viewport (F48)"
grep -F '.frostStrong(hazeState, fill)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "FloatingMenuShell lost its frost — the F48 reorder dropped the haze background"
grep -F '.heightIn(max = screenHeight * 0.75f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/DrawerAppMenu.kt" > /dev/null \
  || fail "FloatingMenuShell lost its 75% height cap — the F48 reorder dropped the cap"
echo "ok: F48 — clip + frost + border before verticalScroll; 12dp shape, border, 75% cap kept"
# Held F49 — rail-off pill clear of the camera cutout at its NEW
# top-right spot (P112 F54): the centred-above-clock anchor is gone,
# so the cutout floor dies with it — the pill sits at top 26.dp,
# right-anchored 18.dp from the screen edge, the rightmost groupWidth.
# The cutout is centred; the pill's span never overlaps it — the same
# horizontal-clearance argument that already covers the battery and
# the signal group at top 26.dp. The clock drop is 8.dp (F56);
# the shared tween is held (see Held F45 below).
# Device re-test is the proof: rail off, pill fully clear of the
# cutout at the top-right, level with the battery and signal bubbles.
grep -F 'val top = with(density) { 26.dp.roundToPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt rail-off pill top is not 26.dp — the F54 top-right anchor is not in"
grep -F 'val left = (homeSize.width - with(density) { 18.dp.roundToPx() } - widthPx).coerceAtLeast(0)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt rail-off pill is not right-anchored at 18.dp — the F54 top-right anchor is not in"
if grep -F 'cutoutFloorPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has a cutout floor — the F54 relocation removed the centred anchor"
fi
if grep -F 'clockRailOffTopPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still anchors the pill to the derived clock top — the F54 relocation is incomplete"
fi
grep -F 'val clockDropDp = 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock drop is not 8.dp — the F56 fix is not in"
echo "ok: F49 — rail-off pill top-right at 26.dp, 18.dp from the right edge, clear of the centred cutout; clock drop 8.dp (F56)"
# Held F41 — cells hold the standard timeout + 100 ms, widgets + 200 ms (F58 split);
# slop cancellation kept on both.
grep -F 'private const val LONG_PRESS_EXTRA_MS = 100L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt has no shared long-press extra — the F41 longer hold is not in"
grep -F 'withTimeout(viewConfiguration.longPressTimeoutMillis + LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector does not use the longer hold — slow swipes still fire the app popup (F41)"
grep -F 'postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong() + WIDGET_LONG_PRESS_EXTRA_MS)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame does not use the longer hold — slow swipes still fire the widget popup (F41)"
grep -F 'removeCallbacks(longPressRunnable)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt widget frame lost its slop cancellation — the F41 fix removed the fast-swipe guard"
grep -F '.getDistance() > slop' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell helper lost its slop-breach cancellation — the F41 fix removed the fast-swipe guard"
echo "ok: F41 — cells +100 ms, widgets +200 ms (F58 split); slop cancellation kept on both"
# Held F42 — clock centres on the wider canvas, width-derived slide, grows ~10%, replacement centres too.
grep -F 'val clockExpandFrac = ((0.256f - canvasEndFrac) / (0.256f - 0.0625f)).coerceIn(0f, 1f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no clockExpandFrac — the F42 centred slide is not derived from the canvas tween"
grep -F 'clockExpandFrac * (maxWidthPx * 0.5f - clockAnchorPx - clockSlotSizePx.width * clockScale / 2f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock slide is not derived from the measured clock width — the F42 fix is not in"
grep -F 'clockExpandFrac * (maxWidthPx * 0.5f - clockAnchorPx - clockSlotSizePx.width / 2f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt replacement slide is not derived from the measured clock width — the F42 fix is incomplete"
grep -F 'translationX = clockSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock never translates — the F42 slide is not applied"
[ "$(grep -F -c 'translationX = clockSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "1" ] \
  || fail "HomeScreen.kt clock slide count is not 1 — the F42 slide is wired to the wrong site"
grep -F 'translationX = clockReplacementSlidePx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt replacement never translates — the F42 slide is not applied to the replacement"
if grep -F 'val clockSlidePx = (0.256f - canvasEndFrac) * 0.5f * with(density) { maxWidth.toPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null; then
  fail "HomeScreen.kt still has the P107 half-freed-width slide — the F42 fix is not in"
fi
grep -F 'label = "clockScale"' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt lost the clockScale animation — the F42 fix broke the D163 growth"
grep -F 'scaleX = clockScale' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock does not scale with clockScale — the F42 fix broke the D163 growth"
grep -F 'transformOrigin = TransformOrigin(0f, 0f)' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock scale does not pivot on the top-start corner — the clock would drift from its centre"
echo "ok: F42 — clock centres on the wider canvas from its measured width, grows ~10%, replacement centres too"
# Held F46 — cell detector catches the pointer timeout exception.
grep -F 'import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt does not import PointerEventTimeoutCancellationException — the F46 catch cannot match the scope timeout (F46)"
grep -F 'catch (_: PointerEventTimeoutCancellationException)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector does not catch PointerEventTimeoutCancellationException — the timeout still escapes to awaitEachGesture (F46)"
if grep -F 'import kotlinx.coroutines.TimeoutCancellationException' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt still imports kotlinx TimeoutCancellationException — the F46 import swap is incomplete"
fi
if grep -F 'catch (_: TimeoutCancellationException)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null; then
  fail "Canvas.kt cell detector still catches TimeoutCancellationException — the F46 fix is not in (the pointer timeout is not a TimeoutCancellationException)"
fi
grep -F 'PointerEventPass.Initial' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector lost its Initial-pass awaits — the F46 fix broke the F43 repair"
[ "$(grep -F -c 'awaitPointerEvent(PointerEventPass.Initial)' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")" = "3" ] \
  || fail "Canvas.kt Initial-pass await count is not 3 — the F46 fix changed the F43 loop shape"
grep -F 'down.consume()' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector lost the down claim — the F46 fix removed the claim"
grep -F 'if (change.position == change.previousPosition && change.pressed) continue' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell detector lost the re-delivered-down skip — the F46 fix removed the skip"
grep -F '.getDistance() > slop' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt cell helper lost its slop-breach cancellation — the F46 fix removed the fast-swipe guard"
[ "$(grep -F -c 'else Modifier.canvasItemGestures(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt")" = "4" ] \
  || fail "Canvas.kt does not use canvasItemGestures at all four cell sites — the F46 fix is incomplete"
grep -F 'combinedClickable(' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  && fail "Canvas.kt still uses combinedClickable on a cell — the F46 fix regressed to the old detector"
grep -F 'private const val LONG_PRESS_EXTRA_MS = 100L' "$ROOT/app/src/main/kotlin/com/otto/launcher/Canvas.kt" > /dev/null \
  || fail "Canvas.kt lost the shared long-press extra — the F46 fix broke the F41 hold"
echo "ok: F46 — cell detector catches PointerEventTimeoutCancellationException; F43 loop, slop, four sites, +100ms kept"
# Held F45 — rail off: clock centred + down-shift present + pill top-right placement present (F54).
grep -F 'val clockDropDp = 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt has no clockDropDp — the F45 clock down-shift is not in"
grep -F 'val clockDropPx = clockExpandFrac * with(density) { clockDropDp.toPx() }' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt clock drop is not driven by clockExpandFrac — the F45 drop is not on the shared tween"
[ "$(grep -F -c 'translationY = clockDropPx' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt")" = "2" ] \
  || fail "HomeScreen.kt does not drop both the clock and its replacement — the F45 drop is not applied"
grep -F 'val pillRailOffOffset = run {' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no pillRailOffOffset — the F45/F54 pill anchor is not in"
grep -F 'val pillOffsetNow = IntOffset(' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt has no pillOffsetNow lerp — the F45/F54 pill lerp is not in"
grep -F '.offset { pillOffsetNow }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt pill does not use its tweened offset — the F45 placement is not wired"
echo "ok: F45 — clock drops rail-off (8.dp — F56); pill top-right, level with the battery and signal bubbles (F54)"
# Held F45 — battery + signal/Wi-Fi bubbles unmoved vs rail-on.
grep -F '.padding(start = 18.dp, top = 26.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt battery bubble moved — the F45 fix moved the battery"
grep -F 'val railOffStart = 18.dp + batteryWidthDp + 8.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt signal group rail-off start moved — the F45 fix moved the group"
grep -F '.padding(start = railOffStart, top = 26.dp)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt signal group rail-off placement moved — the F45 fix moved the group"
grep -F 'targetValue = if (!railEnabled || railVisible) 0.dp else 90.dp' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt groupSlideX moved — the F45 fix moved the autohide slide"
echo "ok: F45 — battery + signal/Wi-Fi bubbles unmoved (battery top-left, group next to it rail-off)"
# Held F45 — all three movements share the one tween; rail-on return + autohide same.
# P114 (F60): the GROUP is the documented exception — it relocates
# across the screen in hide mode on two 300ms beats; the pill, clock
# and canvas still move on the one tween.
grep -F 'railExpandFrac = clockExpandFrac,' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt does not pass the clock tween fraction to StatusBubbles — the pill is not on the shared tween"
grep -F '(pillAnchor.x + (pillRailOffOffset.x - pillAnchor.x) * railExpandFrac).roundToInt(),' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null \
  || fail "StatusBubbles.kt pill lerp does not use railExpandFrac — the pill is not on the shared tween"
grep -F 'val railExpanded = !settings.railVisible || !railAutohideVisible' "$ROOT/app/src/main/kotlin/com/otto/launcher/HomeScreen.kt" > /dev/null \
  || fail "HomeScreen.kt railExpanded driver is gone — autohide no longer shares the rail-off arrangement"
if grep -F 'val pillSlide = remember { Animatable(0.dp, Dp.VectorConverter) }' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has pillSlide — the pill has a second animation, not the one tween"
fi
if grep -F 'LaunchedEffect(railEnabled, railVisible)' "$ROOT/app/src/main/kotlin/com/otto/launcher/StatusBubbles.kt" > /dev/null; then
  fail "StatusBubbles.kt still has the rail-state effect — the pill has a second animation, not the one tween"
fi
echo "ok: F45 — clock drop, pill move and canvas share the one 300ms tween; return + autohide same"
echo "ALL P114 APK GATES PASSED"
