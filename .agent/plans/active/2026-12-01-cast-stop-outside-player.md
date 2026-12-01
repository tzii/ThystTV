# Stop casting outside the player

## Goal

A Cast session can always be seen and stopped, even with no player open:

1. The media notification (and lock screen) has a Stop casting button while playback is on a
   Cast device.
2. Opening a download while casting offers "Stop casting and play here", like a VoD, instead
   of a dead-end toast.
3. Settings → Stop casting stops the receiver without starting the stream on the phone.
4. When a Cast session is alive and no player is open, a compact "Casting to <device>" strip
   sits above the bottom navigation, with a Stop button; tapping the strip opens the Cast
   controller dialog (volume, pause, disconnect).

Chosen by the maintainer on 2026-12-01 ("Fixes + strip") after a Gemini 4 Neon (xhigh)
review of the options.

## Non-goals

- No Cast button in the fragment toolbars, and no permanent Cast bar while the player or the
  minimized player is showing (both rejected).
- No change to what can be cast (live only; VoDs and downloads stay local).
- No reopening of a player from the strip or the notification when none is open
  (`MainActivity` INTENT_OPEN_PLAYER stays a maximize).
- No Output Switcher (`MediaTransferReceiver`) wiring.
- Nothing in the foss build: every new Cast path goes through `CastSdk`, whose foss version is
  a no-op.

## Current context

Verified against `49e8ecae9`:

- Closing or swiping away the player ends Cast (`closePlayer` → `closeSession` →
  `PlaybackService.closeSource(disconnect = true)` → `PlayerCastBridge.endSession()`), and so
  does leaving the app unless "Keep casting after closing the app" is on.
- The minimized player shows on every screen with "Playing on your Cast device".
- Gaps:
  - `PlaybackService` uses the stock media notification (Rewind, Play/Pause, Forward); no
    Stop. `strings.xml` `cast_keep_on_exit_summary` and `player_session_in_use` tell users to
    stop from the notification.
  - `MainActivity.startOfflineVideo` shows `cast_disconnect_download` and returns when remote
    media plays.
  - `CastSessionPreference` calls `SessionManager.endCurrentSession(true)` directly. Without
    `handoff.clear()` first, the transfer back to the phone can run
    `CastPlaybackHandoff.restoreFrom(remote)` and start the stream on the phone with no
    player UI (code reading; not reproduced).
  - With no player open (after keep-casting-on-exit and reopening, or after Cancel on a VoD
    offer while casting) nothing in the app shows the session except Settings.
- Existing pieces to reuse: `PlaybackService.END_CAST_SESSION` and `CastStopRestart` (clears
  receiver media, then ends the session), `PlaybackSessionOwner` (service player and bridge),
  `PlayerCastBridge.endSession()` (clears the handoff, then ends the session),
  `CastSdk` (full/foss seam), `CastSessionControl`.

## Files likely involved

- `app/src/main/java/com/github/andreyasadchy/xtra/ui/player/PlaybackService.kt`
- `app/src/main/java/com/github/andreyasadchy/xtra/ui/player/PlaybackSessionOwner.kt`
- `app/src/main/java/com/github/andreyasadchy/xtra/ui/player/CastSupport.kt`
- `app/src/{full,foss}/java/com/github/andreyasadchy/xtra/ui/player/CastSdk.kt`
- `app/src/full/java/com/github/andreyasadchy/xtra/ui/settings/CastSessionPreference.kt`
- new full-only strip controller under `app/src/full/.../ui/main/` and its layout
- `app/src/main/java/com/github/andreyasadchy/xtra/ui/main/MainActivity.kt`,
  `app/src/main/res/layout/activity_main.xml`
- `app/src/main/res/values/strings.xml`
- `docs/PLAYER.md`, `docs/MANUAL_QA.md`

## Risks

- Player lifecycle: a stop from the notification or Settings while a `Media3Fragment` is open
  in the background must not make it auto-restart on return (`lostRetainedSource`).
- Headless audio: any new stop path must clear the handoff and receiver media before ending
  the session.
- Layout: the strip must sit outside `navBarContainer`; fragments and `PlayerFragment` read
  that container's visibility and height.
- Cast must never initialize for users who don't use it: only the no-argument
  `CastContext.getSharedInstance()` accessor.
- No physical Cast device here; the GTV emulator receiver is the only local check.

Risk level: medium-high (player service and main activity).

## Human approval

Required before implementation: no. The maintainer chose this scope on 2026-12-01; the
plan is reversible and each part can ship separately.

## Implementation steps

1. One explicit stop path: `PlaybackSessionOwner.stopCasting()` (main thread) that cancels the
   pending handoff, stops and clears the service player's media, then ends the session through
   the bridge. Unit tests with fakes: the handoff is cleared before the session ends, and no
   local playback restarts.
2. Settings → Stop casting calls it (falls back to the plain session end when no service
   player exists).
3. Notification: while the player's device is remote, publish a Stop casting
   `CommandButton` through `MediaSession.setMediaButtonPreferences`, removed when local.
   Its custom command runs the same stop path and closes the source like `CLOSE_SOURCE` with
   disconnect.
4. Downloads: `startOfflineVideo` lets Media3 starts through, so the existing rejected-start
   offer ("Stop casting and play here") handles them; other backends keep the toast.
5. Strip: `CastSdk.observeSession(...)` returns a controller (no-op in foss) that reports
   device name, title and state from an existing session only. `MainActivity` shows a
   `view_cast_strip` sibling above `navBarContainer` only when a session exists and
   `playerFragment == null`; Stop runs step 1, tapping opens the MediaRouter controller
   dialog. Refresh in `onStart`, `startPlayer` and `removePlayer`; dismiss the dialog in
   `onStop` and when a player opens.
6. Strings, `PLAYER.md`, `MANUAL_QA.md`.

## Verification

Automated checks:

- [ ] `./gradlew assembleFullDebug`, then `./gradlew assembleFossDebug`
- [ ] `./gradlew testFullDebugUnitTest`, then `./gradlew testFossDebugUnitTest`
- [ ] `./gradlew lintFullDebug`
- [ ] `scripts/check-foss-build.sh`

Human QA required:

- [ ] Live stream casting: notification and lock screen show Stop casting; it stops the
  receiver, nothing plays on the phone, and the open player closes (at once, or when the app
  returns) instead of restarting by itself.
- [ ] Keep casting after closing the app on: close, reopen; the strip shows the device and
  stream; Stop ends it; tapping opens the Cast dialog.
- [ ] Casting, open a VoD, Cancel the offer: the strip appears; Stop ends the idle session.
- [ ] Casting, open a download: "Stop casting and play here" plays it locally.
- [ ] Settings → Stop casting with no player open: receiver stops, no audio on the phone.
- [ ] Player safety matrix: live, VoD, stream switching, minimize/restore, close/reopen,
  PiP and background, speed and quality, gestures, floating chat.
- [ ] Foss build: no strip, no notification button, no Cast in Settings.

Human QA completed:

- [ ] None yet.

## Progress log

- 2026-12-01: Created plan from the maintainer's choice and the Gemini review.
- 2026-12-01: Steps 1-4 and their docs written on `fix/cast-stop-outside-player` (PR 1);
  the strip (step 5) follows as its own PR so each can be reviewed and reverted alone.
- 2026-12-01: Step 5 written on `feat/cast-strip` (PR 2, on top of PR 1): `CastStrip` seam,
  full `CastStripController` with `view_cast_strip`, a `ViewStub` between the nav host and
  `navBarContainer`, `CastStripControllerTest`, docs.
- 2026-12-01: Grok 4.7 (xhigh) and GLM 5.4 (max) reviewed both PRs on a snapshot. Fixed in
  PR 1: the stopped request is saved in preferences (a background stop followed by process
  death no longer restarts the stream on the phone); the button is set for a service created
  while already casting; the download offer reads "Downloads can only play on this device.";
  the docs say the lock screen shows the button on Android 13+ only (Media3 passes it to the
  platform session as a custom action; older lock screens show the three compact actions).
  Fixed in PR 2 (GLM's blocker): the strip's Cast dialog is `CastStripDialogFragment`, whose
  Stop casting and Disconnect use the safe stop instead of MediaRouter's unselect, which handed
  the stream to the phone with no player open; a dialog restored after recreation is dismissed
  too; the strip's bottom padding ignores the keyboard; explicit horizontal constraints.
  Not changed, with reasons in the PRs: a stop during a "play here" offer (the offer's own
  button still plays locally, as asked), TV D-pad up from the bottom bar skipping the strip,
  the strip showing under the closing player's fade.

## Decisions

- Decision: fix the stop paths and add a strip only when no player is open.
  Reason: the minimized player already covers browsing while a player is open; the gaps are
  playerless sessions and broken stop paths.
  Alternatives considered: toolbar Cast buttons on every screen (9 separate scrolling
  toolbars, invites casting VoDs), a permanent bar stacked on the minimized player, fixes
  only.

- Decision: a stop outside the player closes the open player screen instead of leaving it
  in a stopped state or handing the stream back to the phone.
  Reason: closing is what the player's own close does (it also ends Cast), it needs no new
  "stopped but restartable" fragment state, and a handoff would start phone audio, possibly
  in the background, right after the user asked to stop. The service records the stopped
  source request in `PlaybackSessionOwner`; the screen closes when it sees its media gone
  (`onMediaItemTransition(null)`) or on its next connection, before `lostRetainedSource`
  could restart it.
  Alternatives considered: keep the screen paused with a play button that restarts the
  source (YouTube-like; needs a new restart path through `startOrReplay`), or keep the old
  Settings behavior of handing playback to the phone (the headless-audio bug).
- Decision: the strip's Cast dialog stops through the playback service, and its Disconnect
  stops the TV too.
  Reason: MediaRouter's buttons only unselect the route; with no player open the service still
  owns the stream and Media3's handoff plays it on the phone with no screen. Leaving the TV
  playing on Disconnect would need a new service path; stopping is the safe reading.
  Alternatives considered: no dialog (loses volume and pause), or making the service refuse
  any handoff when no screen is attached (screens release their controller in `onStop`, so
  that would also change background disconnects).
- Decision: downloads use the VoD offer instead of a pre-check toast in `MainActivity`.
  Reason: the offer already exists for `START_OFFLINE_VIDEO` (`cast_disconnect_download`
  as its message); only the activity's early return kept downloads from reaching it.

## Final PR summary draft

Summary:
Tests:
Human QA:
Risks:
