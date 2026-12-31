# Keep reconnect attempts and TV video suppression bounded

## Goal

Recover online VoDs without endless retries. Keep TV video off until wake and prevent delayed emotes from overlapping adjacent text.

## Non-goals

Leave live recovery policy, session ownership, account state, release metadata and the default overlay setting unchanged.

## Current context

On the 1.9.2 baseline, a clean stop or expedited prepare could evade the retry limit. Quality switches could re-enable TV video. The scheduler used an optimistic width before emote decoding finished.

## Files likely involved

- `ui/player/VodPlaybackRecovery.kt`, `PlayerFragment.kt` and the three backend fragments
- `ui/danmaku/DanmakuEmoteLoader.kt`, `DanmakuRasterizer.kt` and `DanmakuOverlayView.kt`
- Corresponding unit tests and `docs/PLAYER.md`

## Risks

High. Watch for skipped resumes, multiple active sessions, video decoding behind a black screen and excess spacing for narrow emotes.

## Human approval

Approved for local implementation and verification after the audit. Keep release and device checks separate.

## Implementation steps

1. Count all automatic prepares against a shared budget. Preserve one post-exhaustion episode after an outage.
2. Keep track selection consistent with screen-off state across quality changes and wake.
3. Use a stable upper bound when measuring uncached emotes.

## Verification

- [ ] Assemble and test both debug flavors separately, run Full debug lint and assemble unsigned Full release.
- [ ] Human QA required on live and VoD playback, fluctuating connectivity, pausing, switching, minimize and restore, close and reopen, rotation, PiP, background playback, speed, quality, gestures and floating chat.
- [ ] On TV, change network cost and quality with the screen off. Inspect decoder state, sound, volume keys and wake. Test wide delayed emotes at varying speeds.
- [ ] Exhaust VoD reconnect attempts, then switch between validated Wi-Fi and mobile networks with different quality presets. Check playback waits for manual retry. Check the last deferred preset after a successful recovery.
- [ ] While long comments share one lane, resize the player in both directions. Check late emotes and the following comment remain separated throughout.

No human QA has been performed.

## Progress log

- 2026-12-30. Added implementation and regression tests in an isolated checkout.
- 2026-12-31. Keep network-driven quality changes out of idle VoD recovery and keep moving comments within the scheduled bounds after a resize.

## Decisions

Keep the existing backend-specific track selection, with a common policy for suppression. Reserve enough space immediately so comments keep their positions after image load. Moving comments retain their scheduled style on resize. Only pending and new comments adopt a larger style.

Automatic Media3 quality changes defer while a VoD is idle and never request an explicit prepare. URI changes within one playback request retain the recovery counters.

## Final PR summary draft

Bound automatic VoD prepares, preserve screen-off through track changes and keep emote layout stable. Verify backend transitions on real hardware before release.
