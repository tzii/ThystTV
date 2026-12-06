# Twitch VoD resume experiment

The prototype brings the manual compatibility probe from the September
`codex/twitch-sync-probe` branch to the current post-1.7.2 source. It uses
that branch's account, client and request-identity checks. The option starts
off. It never writes progress just because a VoD opens or plays.

1. Enable **Twitch resume test** in Settings → Debug. Start an ordinary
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
