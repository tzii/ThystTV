# Public Twitch links and viewer activity

## Goal
Carry a public channel or recording time to Twitch and keep the signed-in viewer’s activity and progress accurate.

## Non-goals
No new sign-in method, inferred rewards, implicit consent, automatic retries or new playback session.

## Current context
A VoD can stay open long after another device advances. A chat milestone and a Cheer have separate fields and units. The public link must contain no credentials or private media URL.

## Files likely involved
TwitchVodResumeSync, TwitchHandoff, PlayerFragment, PlayerMorePopupBinder, ChatFragment, the chat parsers, resources and matching JVM tests.

## Risks
Medium. Guard against stale writes, cross-account or cross-room attribution, spoiler exposure and a dialog outliving its player view.

## Human approval
Use synthetic accounts for automated checks. Real account comparisons require the viewer’s consent.

## Implementation steps
1. Constrain shared URLs to validated identifiers and optional seconds. Reuse local QR rendering on TV.
2. Distinguish Twitch-provided activity from text and history. Label local watch days separately.
3. Read Twitch under the per-video lock for every candidate write. Check session and consent at transmission.
4. Bind progress to the opening account and accepted player source. Keep unverified local positions out of uploads.

## Verification
- CI runs Full and FOSS debug builds and unit tests, then Full lint.
- Human checks remain for live and VoD, switching, minimize and restore, close and reopen, PiP and background, speed and quality, gestures, floating chat, chooser and QR behavior, and cross-device progress.

## Progress log
- 2026-12-31 — Initial QA identified a TV dialog that needed an extra OK press. Move initial focus to Close and check the exact public link including zero.
- 2026-12-31 — Separated the account and handoff work from the TV remote changes and rebased onto the missed mentions feature. Kept the two sync options disabled by default.

- 2026-12-31 — Review follow-up covers a second device moving during a short session, revocation after queuing, retained media and local positions shared by accounts. Add regression cases for each boundary and check both flavors and lint in CI.
- 2026-12-31 — Keep the installed platform recording's identity during playlist lookup. Carry verified account and recording ownership into service saves, including task removal and sleep timers. Verify the exact Room timestamp independently of upload permission.
- 2027-01-01 — A recording left before Twitch answered or the service acknowledged its start could never upload again. Hand the viewer to the service with the start request and store the unverified origin beside each save, so any later read can settle it. Keep the requested position when the platform player closes before its initial seek.

## Decisions
Display only events retained in chat. Keep local watch days separate. Read again before every otherwise eligible write. Twitch does not offer a single atomic read and update here.

## Final PR summary draft
Share public links and show viewer activity from live events. Protect newer remote positions without enabling sync for anyone.
