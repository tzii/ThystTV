# Fix Live Uptime Chronometer Freeze (Upstream Xtra #1097)

## Goal

Stop and hide the player's live uptime `Chronometer` when a broadcast ends
(via HTTP 404, PubSub `stream-down`, or offline poll response) and stop ticking
while backgrounded, without resurrecting a stale timer across `onStop`/`onStart`.

## Non-goals

- Do not alter Following → Live auto-refresh (#128).
- Do not change VoD, clip, or live rewind playback.

## Files involved

- `app/src/main/java/com/github/andreyasadchy/xtra/ui/player/PlayerUptimePolicy.kt`
- `app/src/main/java/com/github/andreyasadchy/xtra/ui/player/PlayerViewModel.kt`
- `app/src/main/java/com/github/andreyasadchy/xtra/ui/player/PlayerFragment.kt`
- `app/src/main/java/com/github/andreyasadchy/xtra/ui/player/Media3Fragment.kt`
- `app/src/main/java/com/github/andreyasadchy/xtra/ui/player/ExoPlayerFragment.kt`
- `app/src/main/java/com/github/andreyasadchy/xtra/ui/player/MediaPlayerFragment.kt`
- `app/src/test/java/com/github/andreyasadchy/xtra/ui/player/PlayerUptimePolicyTest.kt`

## Risks

Risk level: medium (live player lifecycle; verified with Grok 4.7 and GLM 5.4
reviews).

## Verification

- [x] `./gradlew assembleFullDebug`, `./gradlew assembleFossDebug`
- [x] `./gradlew testFullDebugUnitTest`, `./gradlew testFossDebugUnitTest` (`PlayerUptimePolicyTest`)
- [x] `./gradlew lintFullDebug`
- [ ] Human QA: live stream end (404 / `stream-down`), Home/return staying
      hidden, manual restart recovery, PiP/minimize/rotation.

## Progress log

- 2026-12-08: Split cleanly out of `fix/fdroid-beta-and-uptime-polish` (`be497e548`)
  after incorporating Grok 4.7 and GLM 5.4 review fixes (`streamOffline` latch,
  monotonic `streamInfoRequestId`, `CancellationException` rethrow, preserved
  `lastLiveStartMs` on reload).
