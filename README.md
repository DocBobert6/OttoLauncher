# Otto Launcher

Otto is an Android launcher built around a single idea: frosted glass.
Every surface — the dock, the rail, the drawer, the menus, the sheets —
is the same matte frosted-glass kit, drawn over the live wallpaper.
No solid panels, no drop shadows, no clutter. The home screen is a clock,
a rail of apps, and a dock — and the rest is yours.

## Design language

- One kit everywhere: 16dp blur, translucent fills, 12px corners, hairline
  borders, and no drop shadow under any translucent surface.
- Neutral bases in both themes; the accent comes from the system's dynamic
  colour (Material You). No green anywhere.
- Light and dark themes follow the system theme mode, with a manual override
  in Settings.
- Status-bar icon colour follows the wallpaper in both modes.
- The launcher icon is a split circle: two frosted half-discs facing each
  other, forming one broken circle.

## Home screen

- A large digital clock in a frosted box (time and date formats changeable,
  box toggleable), over the system wallpaper.
- The dock: Talk (Phone), the centre app-drawer button, an empty button, and
  four small softkeys. Every button is reassignable by long-press and shows
  its app's icon or label inside the button shape. Talk keeps the handset
  glyph while it is Phone; the centre keeps the grid glyph.
- The right rail: five apps by default (Mail, Phone, Music, Settings,
  Clock), each changeable, expandable to fifteen, with an autohide option.
- The middle canvas is your own space — P5 adds placing apps and widgets
  there, by drag from the drawer or from the home menu.
- Long-press on empty home space opens the home menu — the only way into
  Otto Settings.

## App drawer

- Alphabetical grid (4x4, 4x6, 5x5, 5x6; default 4x4), an always-visible
  letter rail with the current letter shown inline, and search at the top.
- Pin apps to the top. Pinned apps reorder by drag, with a wiggle, a lift,
  and a short haptic tick on latch.
- User-created folders with app-icon previews. Hide apps from the drawer
  and manage them in Settings.
- Long-press an app for its menu: shortcuts, App info, Uninstall, Change
  icon, Hide, Pin, Move to folder.

## Settings

Settings is frosted-glass category pages on the live wallpaper:
Appearance, Home & drawer, Dock & rail, Sound & haptics, Apps & system.
Every row keeps its title, subtitle, and wiring.

## Sound & haptics

- Distinct press/release haptics on every dock button, toggleable, on by
  default.
- Audio clicks paired with the dock haptics: lifelike, very faint, in sync
  with the feel — off by default.
- The drag latch has its own short, light tick, distinct from the dock
  haptics.

## Onboarding

First run asks for All-files access (the real blur source), to set Otto
as the default home app, and offers an optional lock-setup step. All steps
are skippable and never reappear.

## Otto Feed companion

`otto-feed/` is a tiny debuggable companion APK that carries the real
Google Discover feed to Otto's swipe-left page. Headless, no permissions,
no internet, feed-only. See `otto-feed/README.md`. The live feed itself is
P5.1's work.

## Under the hood

- Thin Kotlin + Jetpack Compose shell (single Activity, HOME intent),
  portrait-only.
- Rust core (`rust/otto-core`) via cargo-ndk + UniFFI: app indexing, search
  and ranking, the settings and assignment stores, the hide-apps filter,
  drawer folders, drawer order, pinned apps, icon overrides, and
  suggestions ranking.
- One shared icon resolver everywhere an app icon shows: icon packs via
  appfilter.xml, per-app and per-slot overrides.
- minSdk 29, targetSdk 36.

## Building

Requirements: JDK 17, Android NDK 28.2.13676358, Rust 1.100.1,
cargo-ndk 4.1.2, UniFFI 0.29.5. Then:

```
./gradlew assembleDebug
```

CI builds on every push to main and runs `scripts/check-apk.sh`
(71 gates) against the APK, including a dex guard (no app method
over 255 registers) and a Robolectric startup gate that loads the
main activity. Builds are signed with Otto's permanent signing key,
so each build installs over the previous one.

## Status

Current version: 1.2.10 (version code 83). Decisions D1–D163 are locked;
v1 is the P6 release: the dock is back to its P5.29 form, the temporary
feed trace is out, and every decision is verified on device.

| Phase   | Version | Scope                                    | Status   |
|---------|---------|------------------------------------------|----------|
| P0–P0.1 | 1–2     | Toolchain proof                          | Shipped  |
| P1–P1.1 | 3–4     | Home screen                              | Shipped  |
| P2–P2.8 | 5–13    | Drawer + frosted kit                     | Shipped  |
| P3–P3.4 | 14–18   | Assignments, icon, rail, clock, onboarding | Shipped |
| P4–P4.10 | 19–29    | Icon packs, Settings, haptics, folders, drawer + checklist fixes | Shipped  |
| P4.11   | 30      | P4.10 fix build: drag, D99 sheets, D100 rail | Shipped  |
| P4.12   | 31      | P4.11 checklist fix build: D99 crash, drag smoothness, uninstall bug, D101–D103 | Shipped  |
| P4.13   | 32      | P4.12 checklist fix build: D99 sides, D100 5s, D104 pill, D105 dock hide, D106 onboarding | Shipped  |
| P4.14   | 33      | P4.13 checklist fix build: D106 rework, D99 corners, card position, D104 pair shift + thumb | Shipped  |
| P4.15   | 34      | P4.14 checklist fix build: corners, card, thumb, slider, D108 | Shipped |
| P4.16   | 35      | P4.15 checklist fix build: slider, D108      | Shipped |
| P5–P5.4 | 36–40   | Home canvas, feed, badges, suggestions, Material You | Shipped |
| P5.5–P5.9 | 41–45 | Feed stability, miniature experiment + revert, feed fix | Shipped |
| P5.10–P5.18 | 46–54 | Checklist fix builds (drag, sheets, rail, drawer, haptics) | Shipped |
| P5.19–P5.24 | 55–60 | Combined builds, D136–D147, Material You (D98) | Shipped |
| P5.25–P5.30 | 61–66 | Material You theme, Satoshi font, D148–D156, dock cutouts (abandoned) | Shipped |
| P6      | 67      | v1 release: D155 dock revert, feed trace out, startup gate, dex guard, full D1–D156 verification | Shipped  |

Post-release: backup and restore, universal search, wallpaper picker, and
the suggestions fix (D148). Icon shapes are abandoned, not post-release.

## Licenses

Typography: Satoshi by Indian Type Foundry, used under the ITF Free Font License — fontshare.com
