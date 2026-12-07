# Twitch VoD resume experiment

The prototype brings the manual compatibility probe from the September
`codex/twitch-sync-probe` branch to the current post-1.7.2 source. It uses
that branch's account, client and request-identity checks. The option starts
off. It never writes progress just because a VoD opens or plays.

1. In a debug build, enable **Twitch resume test** in Settings → Debug.
   Release builds hide the setting and ignore it. Start an ordinary
   online VoD using the same account as the official Twitch app.
2. Save an identifiable position in the official app. In ThystTV open
   More → Twitch resume test and read the remote position. Check it matches,
   then choose the explicit seek action.
3. Watch further in ThystTV. Choose **Send current playback position** and
   confirm the account, video and timestamp. Confirm the new position appears
   in the probe's readback and in the official app on its next ordinary open.
4. Repeat with a backwards seek, zero, an expired or changed account, and a
   network failure. An interrupted or uncertain write must not retry itself.
5. On API 23–27, open the probe and press Home or lock the device. Repeat with
   the confirmation dialog open and Don't keep activities enabled. On return,
   any fresh write must still require an explicit confirmation.

The probe keeps its results in memory and uses private Twitch GraphQL. Unit
fixtures cannot establish live compatibility. No automatic watch reporting,
background sync, or local Stats import is part of this branch. Leave it out
of release builds until the authenticated two-way round trip is confirmed.

## QA log, 2026-12-06

FOSS debug build on the CornerTV_QA_Phone emulator (API 36), signed in to a
test account with the Android TV device grant:

- **Read on an unwatched VoD.** Twitch answers signed-in reads with
  `viewingHistory: {position: null}`, not `viewingHistory: null` (anonymous
  reads get the null form). The probe reported this as an unexpected response.
  Fixed to read as "No saved position". Unit tests cover both shapes.
- **Write and read back.** 00:57 on one VoD, then 1:05:13 and a backwards
  write to 45:13 on another, were each accepted and read back exactly.
- **Seek.** With the player at 5:02, "Seek to the Twitch position" moved it
  to the Twitch value, 00:57.
- **Continue Watching.** Still empty more than 10 minutes after writes of
  0.2% and 10% progress, and after following the VoD's channel. A write
  alone doesn't add a VoD to the list.
- **ThystTV to Twitch.** On twitch.tv, signed in as the test account, the VoD
  that ThystTV last wrote to 45:13 opened at 0:45:15.
- **Twitch to ThystTV.** After about 3 minutes of playback on twitch.tv that
  stopped at 0:04:02, ThystTV's read showed 04:02.
- **Continue Watching after official playback.** Still empty right after
  that twitch.tv session. So the telemetry hypothesis below doesn't hold
  either: official playback updated the position but didn't fill this list.

Why Continue Watching stayed empty (research by Gemini 4 Neon, same day):

- Confirmed from Twitch's web bundle: `FollowedStreamsContinueWatching`
  reads `currentUser.viewedVideos` and isn't limited to followed channels.
  The web shelf hides entries outside 0–95% progress or older than 14 days.
  So the 5% figure is an upper bound, not a minimum.
- Open-source clients report that official players send three signals while
  a VoD plays: signed HLS requests, `sendSpadeEvents` (`video-play`,
  `minute-watched` with `content_mode: "vod"`) and `updateUserViewedVideo`
  every 20 s.
- Inferred: `updateUserViewedVideo` sets the per-video position, but the
  `viewedVideos` list needs the playback telemetry as well. Tested the same
  day by playing the VoD for about 3 minutes on twitch.tv: the list stayed
  empty, so this is not confirmed. The list may be filled with a delay, or
  the persisted hash may now serve a retired backend. Don't build anything
  on Continue Watching until a populated reply has been seen.

## Review, 2026-12-06

GLM 5.4 (OpenCode `zai-coding-plan/glm-5.4`, max) reviewed 1e451a97f..32190ef86
and reported 3 medium and 7 low findings. Fixed:

- **Replayable write.** OkHttp re-sends a request body on 503 with
  `Retry-After: 0` and on 421, whatever `retryOnConnectionFailure` says.
  Every probe GraphQL body is now one-shot, as in `OneShotMutation`.
- **Release exposure.** The setting showed in release builds' Debug screen
  and search. The probe now needs a debug build, and release builds hide
  the row.
- **Tests.** Added tests for:
  - one-shot bodies;
  - an account change after the write is sent;
  - wrong write acknowledgements and GraphQL errors on the write;
  - validation replies missing `user_id` or `client_id`;
  - tokens that can't be sent as a header;
  - Continue Watching entries with a null position.
- **Smaller fixes.**
  - Validation replies missing `user_id` or `client_id` now read as
    malformed, not as a mismatch.
  - A token with control characters now fails cleanly instead of crashing.
  - Seek before the VoD has loaded says to wait.
  - The menu row moved into the Stream group.
  - A doubled period and a stale "refresh" step are gone from the strings.
  - Continue Watching keeps entries that have no position.

Not changed: the notice that a write may not have finished is lost if the
screen rotates while the write is in flight. The write is cancelled and never
retried, so nothing unsafe happens. There are also no Robolectric tests for
the dialog's lifecycle; manual QA covers it (steps 4 and 5).

## Review, 2026-12-07

Grok 4.7 (`cursor/grok-4.7`, high) reviewed `1e451a97f..8324386e2` and reported
1 medium and 3 low findings. All fixed:

- **Release Debug screen exposure (Medium).** `DebugSettingsFragment` never
  called `hideUnavailablePreferences()`, so release builds still showed
  **Enable Twitch resume test** in Settings → Debug (even though search and
  the player More menu hid it). Fixed by calling `hideUnavailablePreferences()`
  in `DebugSettingsFragment.onCreatePreferences`.
- **Dialog recreation under Don't keep activities (Low).** `onStop()` runs
  after `onSaveInstanceState()`, so Don't keep activities could restore the
  dialog showing "No request has been sent." even after a write had been cut
  off. Fixed by dismissing in `onCreate` with `showsDialog = false` when
  `savedInstanceState != null`.
- **Uncertain-write flag timing and 4xx refusals (Low).** `onEnqueued` now
  runs immediately before `call.enqueue` (with an `AtomicBoolean` and an
  active-continuation guard), and pre-mutation HTTP refusals (`400`, `401`,
  `403`, `429`, matching `OneShotMutation`) clear the uncertain flag. Unit
  tests cover those refusal codes and mid-write `IOException`.
- **Stuck loading text on mid-flight session change (Low).** `runProbe` and
  `confirmPosition` now show `resume_probe_session_changed` when the account
  or player changes instead of leaving the loading text or returning silently.

## QA log, 2026-12-07

FOSS debug build on `CornerTV_QA_Phone` (API 36), signed in to the test account:

- **Zero write (`00:00`).** Scrubbed the VoD to `00:00`, confirmed send, and
  verified readback: *"Write accepted and read back at 00:00."*
- **Network failure during write.** Enabled airplane mode before confirming
  send: failed cleanly with *"The request failed or timed out. No automatic
  retry will occur."* After disabling airplane mode and reading back, Twitch
  still held the prior `45:15` position (no silent retry on reconnect).
- **Home + Don't keep activities (`always_finish_activities = 1`).** Tested both
  with the probe dialog open and with the Send confirmation dialog open. On
  return, neither dialog was restored (no stale *"No request has been sent."*
  status, no automatic request), and `logcat` had zero crashes,
  `FragmentManager` errors, or window leaks (`TwitchResumeProbeDialog` reached
  `onDestroy()` cleanly).

Still remaining for human/device QA:
- **Expired or changed account** on device (left untested to avoid signing out
  the emulator's test account; unit tests cover revoked/mismatched/changed tokens).
- **API 23–27 emulator (Conscrypt + lock/Home)** — no API 23–27 AVD is installed
  on this machine yet.
- **Release build spot-check** on `full` and `foss` release builds (confirming
  Settings → Debug, search, and player More menu all hide the probe).
