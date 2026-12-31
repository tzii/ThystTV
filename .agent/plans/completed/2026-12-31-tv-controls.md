# TV controls and chapter navigation

## Goal
Let a remote close the active player and follow the category of a multi-game recording.

## Non-goals
Leave playback ownership, TV screen-off behavior, retry limits and Twitch sync unchanged.

## Current context
The chapter picker seeks correctly but the category link can still refer to the first game. A hardware key can reveal controls while the grid underneath keeps focus.

## Files likely involved
PlayerFragment, the three player clocks, PlayerGamesDialog, controller layouts and TV tests.

## Risks
Medium. Avoid taking focus from a text editor, leaking hidden chapters or changing the original title’s spoiler rules.

## Human approval
The scoped changes reuse the existing close action and position updates.

## Implementation steps
1. Route a foreground Stop press through Close and consume repeats. Label controls and focus the first chapter.
2. Resolve the category from the visible clock, including backward jumps, gaps and missing names.
3. Exercise the TV key path and exact chapter boundaries in tests.

## Verification
- CI runs separate Full and FOSS debug builds, unit suites and Full lint.
- Hardware checks remain for live and VoD playback, remote focus, switching, minimize and restore, close and reopen, PiP and background, speed and quality, gestures, floating chat and spoiler protection.

## Progress log
- 2026-12-31 — The pre-rebase Google TV walkthrough identified an unhandled Stop key, a stale chapter destination and an extra D-pad press in the picker.
- 2026-12-31 — Rebased the scoped fixes onto the playback recovery and TV video changes. Retained all three backends’ existing video suppression and recovery paths.

- 2026-12-31 — Refresh progress when the controls become visible, and clear the category cache on protection changes even if the controller is disconnected. Exercise both cases with a Media3 controller in the TV fixture.

## Decisions
Use the original category for gaps and hidden chapters. Preserve the subject used for title protection.

## Final PR summary draft
Improve TV remote controls and chapter navigation. Verify hardware focus and category selection in both directions.
