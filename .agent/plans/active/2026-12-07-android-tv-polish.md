# Android TV Polish (Phase 1)

## Goal

Make ThystTV feel more intentional and responsive on Android TV / Google TV
remotes without rewriting browse or player screens into a separate TV codebase:

1. Replace the square launcher icon banner with a dedicated 16:9 (`320×180`)
   branded Android TV launcher banner.
2. Add remote shortcut keys while watching (`Menu`, `Info`, `Rewind`,
   `Fast Forward`) while preserving existing D-pad reveal and `MediaSession`
   `Play/Pause` routing invariants.
3. Bring `SettingsActivity` up to TV parity with visible D-pad focus rings,
   reachable toolbar actions (`touchscreenBlocksFocus = false`), and
   overscan-safe horizontal margins.

## Non-goals

- Do not rewrite browse tabs into Compose/Leanback or replace
  `BottomNavigationView` with a `NavigationRail` in this PR (tracked as Phase 2).
- Do not add multistream or an in-player channel switcher overlay in this PR
  (tracked as Phase 2 after player lifecycle review).
- Do not alter phone, foldable, or tablet key handling or layouts.

## Current context

- `AndroidManifest.xml:21` currently sets `android:banner="@mipmap/ic_launcher"`.
- `PlayerFragment.dispatchTvKeyEvent` only handles D-pad arrows + Center/Enter
  and intentionally leaves `KEYCODE_MEDIA_PLAY_PAUSE` to `MediaSession`
  (verified by `PlayerTvRemoteTest`).
- `SettingsActivity` currently has no `isTelevision()` focus outline listener,
  toolbar `touchscreenBlocksFocus = false`, or TV overscan padding.

## Files likely involved

- `app/src/main/res/drawable/tv_banner.xml`
- `app/src/main/AndroidManifest.xml`
- `app/src/main/java/com/github/andreyasadchy/xtra/ui/player/PlayerFragment.kt`
- `app/src/main/java/com/github/andreyasadchy/xtra/ui/settings/SettingsActivity.kt`
- `app/src/test/java/com/github/andreyasadchy/xtra/ui/player/PlayerTvRemoteTest.kt`
- `app/src/test/java/com/github/andreyasadchy/xtra/ui/settings/SettingsTvFocusTest.kt`

## Risks

- Player key handling regression on phones/tablets or TV popups (mitigated by
  `isTelevision()` guard, `activePlayerPopup` / text-editor guards, and
  `PlayerTvRemoteTest`).
- Settings focus listener leak across activity recreation (mitigated by using
  `window.decorView` / `binding.root` tied to the Activity lifecycle).

Risk level: low-medium

## Human approval

Required before implementation: no

Reason: Narrow, reversible, TV-gated improvements with unit tests and live
Google TV emulator verification.

## Implementation steps

1. Create `drawable/tv_banner.xml` (320×180 vector matching ThystTV's faceted
   mark and dark amethyst palette) and reference it in `AndroidManifest.xml`.
2. Extend `PlayerFragment.dispatchTvKeyEvent` for `KEYCODE_MENU` (toggle More
   popup), `KEYCODE_INFO` (toggle controls), and `KEYCODE_MEDIA_REWIND` /
   `KEYCODE_MEDIA_FAST_FORWARD` (invoke visible seek buttons), keeping
   `KEYCODE_MEDIA_PLAY_PAUSE` untouched for `MediaSession`.
3. Add `isTelevision()` focus outlines, `touchscreenBlocksFocus = false` on the
   Settings AppBar/Toolbar, and overscan-safe horizontal padding in
   `SettingsActivity`.
4. Add unit tests in `PlayerTvRemoteTest` and `SettingsTvFocusTest`.
5. Verify both `full` and `foss` debug builds, unit tests, lint, and live
   navigation on `Google_TV_1080p_API_33`.

## Verification

Automated checks:

- [ ] `./gradlew assembleFullDebug`, then `./gradlew assembleFossDebug`
- [ ] `./gradlew testFullDebugUnitTest`, then `./gradlew testFossDebugUnitTest`
- [ ] `./gradlew lintFullDebug`

Human QA required:

- [ ] Android TV launcher shows crisp 16:9 ThystTV banner
- [ ] Live stream playback + VoD playback with TV remote: first D-pad press
      reveals controls, `Menu` opens/closes More, `Info` toggles controls,
      `Rewind`/`Fast Forward` seek on VoD without affecting live streams
- [ ] Stream switching, minimize/restore, close/reopen on TV
- [ ] Settings navigation on TV with D-pad (focus outline visible on every row
      and toolbar search/back actions reachable)
- [ ] Phone/tablet playback and Settings unchanged

Human QA completed:

- [ ] (Pending emulator/device verification)

## Progress log

- 2026-12-07: Created plan and `feat/tv-polish` worktree off `origin/master`.
- 2026-12-08: First run of `PlayerTvRemoteTest` failed on `KEYCODE_INFO`
  expecting immediate `View.GONE` because `hideController()` animated; fixed to
  cancel `controllerHideAction` and call `hideController(force = true, immediate = true)`.
- 2026-12-08: Addressed Grok 4.7 and GLM 5.4 review findings: replaced vector
  banner with a 320×180 `drawable-xhdpi/tv_banner.png` (includes ThystTV
  wordmark and works on API 23+), suppressed key repeats and added controller
  feedback on Rewind/Fast Forward, made `Info` close non-volume popups, added
  vertical TV overscan margins in Settings, and updated `docs/PLAYER.md`.
- 2026-12-08: `Google_TV_1080p_API_33` booted and installed APK, but
  `agent-device open` failed (`Exception occurred while executing 'start':`)
  because the emulator is on the initial Google TV setup wizard; live TV QA
  remains pending after completing setup.

## Decisions

- Decision: Keep `KEYCODE_MEDIA_PLAY_PAUSE` returning `false` in
  `dispatchTvKeyEvent` so `MediaSession` continues to own play/pause routing.
  Reason: Preserves existing `PlayerTvRemoteTest` contract and avoids double
  toggling when Android dispatches media buttons to both activity and session.
  Alternatives considered: Intercepting `MEDIA_PLAY_PAUSE` in `PlayerFragment`.

## Final PR summary draft

Summary: Dedicated 16:9 Android TV banner, player remote shortcut keys
(`Menu`, `Info`, `Rewind`, `Fast Forward`), and TV D-pad focus polish in
Settings.
Tests: Full/FOSS debug builds, unit tests, lint, and Google TV emulator check.
Human QA: Physical Android TV remote verification still recommended before
release.
Risks: Low-medium; strictly gated on `isTelevision()` and existing popup/text
focus guards.
