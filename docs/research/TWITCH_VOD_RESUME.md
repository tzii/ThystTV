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
