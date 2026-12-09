# Android TV Phase 2: Left Navigation Rail & In-Player Channel Switcher

## Purpose / Big Picture

After `feat/tv-polish` (TV banner, remote shortcuts, Settings overscan/focus), Android TV browse navigation still uses a bottom bar (`BottomNavigationView`) and switching between live followed streams requires exiting or minimizing the player.

This plan adds two 10-foot Android TV upgrades while leaving phone and tablet layouts completely untouched:

1. **Left-edge TV Navigation Rail**: On `isTelevision()`, `MainActivity` swaps the bottom navigation bar for a vertical Material `NavigationRailView` along the left edge (`DPAD_UP`/`DPAD_DOWN` moves between destinations, `DPAD_RIGHT` enters content, `Back` returns focus to the rail).
2. **In-player Followed Live Channel Switcher**: On `isTelevision()`, pressing `KEYCODE_CHANNEL_UP`, `KEYCODE_CHANNEL_DOWN`, or `KEYCODE_GUIDE` (or choosing **Switch channel** from the More popup) opens a player-owned popup listing currently live followed channels (both signed-in Twitch follows and local follows). Selecting another channel switches directly via `MainActivity.switchLiveChannel(source, stream)` with single-active-player safety (`canReplacePlayer`).

## Progress

- [x] Inspect `activity_main.xml`, `MainActivity.kt`, `TvNavigationFocus.kt`, `PlayerFragment.kt`, `PlayerMorePopupBinder.kt`, and `FollowedStreamsDataSource.kt`.
- [ ] Add `tvNavRailContainer` / `NavigationRailView` to `activity_main.xml` and generalize `TvNavigationFocus` to `NavigationBarView`.
- [ ] Wire `MainActivity` to use `navRail` on TV and add `switchLiveChannel(source, stream)`.
- [ ] Implement `TvChannelSwitcherPolicy`, `TvChannelSwitcherBinder`, popup layouts, `PlayerViewModel.loadLiveFollowedChannels`, and `PlayerFragment` / `PlayerMorePopupBinder` wiring.
- [ ] Add Robolectric and unit tests (`TvNavigationFocusTest`, `TvChannelSwitcherPolicyTest`) and update `docs/PLAYER.md`.
- [ ] Verify with separate `assembleFossDebug`, `testFossDebugUnitTest`, `assembleFullDebug`, `testFullDebugUnitTest`, and `lintFullDebug` runs.

## Concrete Constraints & Invariants

- **Phone & tablet parity**: `tvNavRailContainer` defaults to `View.GONE` and is never shown when `!isTelevision()`. Existing bottom navigation bar behavior, insets, and Cast strip spacing on phones/tablets remain identical.
- **Single-active-player safety**: Channel switching routes through `MainActivity.switchLiveChannel(source, stream)` which validates `canReplacePlayer(source)` before calling `startStream(stream)` — rejecting stale/late callbacks after close or state save.
- **Remote focus safety**: The switcher hosts inside `PlayerFragment.showPlayerPopup(PlayerPopupType.CHANNEL_SWITCHER, ...)` so `dispatchTvKeyEvent()` automatically routes D-pad focus into the popup, `Back` dismisses it without minimizing the player, and TalkBack hides background video.
- **API 23 compatibility**: No API 26+ XML attributes (`paddingStart`/`paddingEnd`, not `paddingHorizontal`), and all new English strings carry `tools:ignore="MissingTranslation"`.

## Human QA Checklist

- Android TV / emulator:
  - Left-edge navigation rail appears on TV; bottom bar is hidden.
  - `DPAD_UP` / `DPAD_DOWN` moves rail focus; `DPAD_CENTER` navigates; `DPAD_RIGHT` enters browse grid; `Back` returns focus to the rail.
  - In-player `Ch+` / `Ch-` / `Guide` and More -> **Switch channel** open the live followed channel switcher.
  - Selecting a different live channel switches smoothly with no duplicate audio or stale player fragment.
  - Selecting the currently playing channel closes the switcher without reloading.
  - `Back` dismisses the switcher without minimizing the player.
  - Signed-out with local follows and signed-in with Twitch follows both populate; empty/offline states show clean messaging and Retry.
- Phone / tablet regression check:
  - Bottom navigation bar, Cast strip, minimize/restore, close/reopen, PiP, quality/speed/More popups, gestures, and floating chat remain unchanged.
