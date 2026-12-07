# Opt-in Twitch VoD Resume Sync

## Goal

Let signed-in ThystTV viewers opt in to syncing VoD resume positions with their
Twitch account:

1. When an online VoD opens, read the account's saved Twitch position and let
   the viewer jump to it when it differs meaningfully from local progress.
2. When the viewer pauses, closes, or watches an online VoD, optionally write
   their current playback position back to Twitch so twitch.tv and official
   Twitch apps pick up where ThystTV left off.

Continue Watching (`FollowedStreamsContinueWatching`) remains out of scope until
Twitch returns populated entries for either our writes or official web playback
(see `docs/research/TWITCH_VOD_RESUME.md`).

## Non-goals

- Do not enable Twitch VoD sync by default.
- Do not silently seek the player without user consent or overwrite local Room
  progress automatically on open.
- Do not upload historical/legacy local watch positions or local Stats data.
- Do not add background periodic sync workers, telemetry (`sendSpadeEvents`), or
  Continue Watching shelf UI.
- Do not retry uncertain writes automatically.

## Current context

The manual probe on `prototype/twitch-vod-resume` (`748f63a1f`) confirmed on a
signed-in test account (2026-12-06 and 2026-12-07):

- Two-way round trip works between ThystTV and `twitch.tv` using persisted
  GraphQL operations `queryUserViewedVideo` (read) and `updateUserViewedVideo`
  (write) with the account's OAuth token validated against
  `https://id.twitch.tv/oauth2/validate`.
- Unwatched signed-in VoDs return `viewingHistory: {position: null}` (distinct
  from `position: 0`, which is a valid saved position).
- Writes at `00:00`, forward positions, and backwards positions are accepted and
  read back accurately.
- One-shot OkHttp request bodies prevent OkHttp 503 (`Retry-After: 0`) / 421
  replays; `retryOnConnectionFailure(false)`, `followRedirects(false)`,
  `CookieJar.NO_COOKIES`, and `Authenticator.NONE` are verified in unit tests
  and independent reviews (GLM 5.4 and Grok 4.7).
- Both GraphQL hashes are private Twitch APIs and can break without notice.
- Existing local VoD progress lives in Room (`VideoPosition` / player resume
  logic in `PlayerFragment.kt` / `Media3Fragment.kt`).

## Product decisions needed before implementation

Pick one option per row before code work starts on `master`:

1. **Read UX when remote position differs from local position (threshold >= 15 s)**
   - **Option A (Recommended):** Non-blocking banner / snackbar-style prompt in
     the player (*"Twitch has this VoD at 4:02 — Resume"*) that auto-dismisses
     after ~8 s and never steals focus or interrupts playback. Hidden when
     Spoiler Shield is active on that VoD (to avoid revealing how far along the
     VoD is, or show *"Resume from Twitch"* without timestamp!).
   - **Option B:** Auto-seek to whichever position is newer/further without a
     prompt (simpler, but risks unwanted jumps when multiple devices watch the
     same VoD).
2. **Write trigger & cadence**
   - **Option A (Recommended):** Write only on **pause, VoD switch, and player
     close** (minimum 10 s delta since last written position, debounced). Zero
     background polling, minimal GraphQL traffic, predictable battery/network
     footprint.
   - **Option B:** Pause/close **plus** a 20 s–60 s playback heartbeat while
     playing (matches official Twitch web/mobile cadence, survives sudden app
     kills better, more GraphQL traffic).
3. **Direction granularity in Settings → Playback**
   - **Option A (Recommended):** Single master switch *"Sync VoD position with
     Twitch"* (off by default, with an explicit disclosure dialog explaining
     that it uses private Twitch endpoints and sends your VoD timestamps to
     Twitch) plus a sub-toggle *"Also update Twitch when I watch"* (so
     read-only users can consume positions without writing).
   - **Option B:** Single on/off switch for both read and write.
4. **Flavor availability (`full` vs `foss`)**
   - **Option A (Recommended):** Available in **both** `full` and `foss`
     (strictly opt-in, off by default, zero Google dependencies, explicit consent
     dialog before enabling — compatible with F-Droid's `NonFreeNet` and avoids
     adding `Tracking` because no third-party server is contacted beyond Twitch
     itself, which the user explicitly signs into).
   - **Option B:** `full`-only behind `BuildFeatures` until proven stable across
     several releases.

## Files likely involved

- `app/src/main/java/com/github/andreyasadchy/xtra/repository/TwitchVodResumeRepository.kt` (graduated from `TwitchResumeProbeRepository.kt`)
- `app/src/main/java/com/github/andreyasadchy/xtra/ui/player/PlayerFragment.kt` (VoD open read hook, pause/close write hook, spoiler-aware prompt)
- `app/src/main/java/com/github/andreyasadchy/xtra/ui/player/VodResumePromptController.kt` (isolated UI/state helper so `PlayerFragment` stays lean)
- `app/src/main/java/com/github/andreyasadchy/xtra/ui/settings/SettingsActivity.kt` & `app/src/main/res/xml/playback_preferences.xml` (opt-in setting + consent disclosure + SettingsSearch entry)
- `app/src/main/java/com/github/andreyasadchy/xtra/util/C.kt` & `BuildFeatures.kt`
- `app/src/main/res/values/strings.xml`
- `app/src/test/java/com/github/andreyasadchy/xtra/repository/TwitchVodResumeRepositoryTest.kt`
- `app/src/test/java/com/github/andreyasadchy/xtra/ui/player/VodResumePromptControllerTest.kt`
- `docs/PLAYER.md`, `docs/DISTRIBUTION.md`, `docs/MANUAL_QA.md`

## Risks

- **Upstream breakage risk (high):** Private Twitch GraphQL persisted query
  hashes can return `PersistedQueryNotFound` or integrity errors at any time.
  Mitigation: fail silently during automatic background reads/writes after
  logging a non-sensitive diagnostic state, back off for the session on
  `UNSUPPORTED_OPERATION` / `TOKEN_REJECTED`, and never disrupt playback.
- **Player lifecycle risk (medium-high):** Pause/close writes must use an
  application-scoped bounded coroutine (`withTimeout(5_000L)`) or cancel cleanly
  on account change, without keeping a `PlayerFragment` reference alive or
  retaining stale player sessions.
- **Spoiler Shield interaction (medium):** Showing *"Resume at 3:42:10"* on a
  spoiler-shielded VoD leaks duration context. Mitigation: hide timestamps when
  Spoiler Shield applies to the VoD (show *"Resume from Twitch"* without time,
  or suppress prompt per policy).
- **F-Droid / privacy risk (low-medium):** Off by default with clear consent
  text; no new third-party endpoints.

Risk level: medium-high

## Human approval

Required before implementation: yes

Reason: Product choices (read prompt UX, write cadence, settings granularity,
and `full` vs `foss` policy) plus player lifecycle integration require explicit
maintainer sign-off before modifying `master`.

## Implementation steps

1. Finalize the four product decisions above and record them in `Decisions`.
2. Promote `TwitchResumeProbeRepository` into `TwitchVodResumeRepository`
   preserving all safety invariants: per-session token validation (with bounded
   in-memory TTL for read-only calls, strict re-check on account change),
   one-shot write bodies, no retries on uncertain writes, `REFUSED_BEFORE_RUN`
   handling, and `UNSUPPORTED_OPERATION` circuit-breaker per session.
3. Add opt-in preference(s) in `Settings → Playback` (off by default) with a
   clear disclosure dialog before enabling; remove the debug-only probe UI once
   replaced (or keep it debug-only for diagnostics).
4. Add `VodResumePromptController` and wire VoD open read + spoiler-aware prompt
   in `PlayerFragment` (never blocking playback, dismissed on manual seek,
   VoD switch, or playback end).
5. Wire pause / VoD-switch / close write trigger with minimum-delta gating,
   account snapshot capture (no `Fragment` leak), and cancellation on sign-out.
6. Add unit tests for repository circuit-breaking, prompt eligibility/threshold,
   Spoiler Shield redaction, write debounce/delta, and flavor gating.
7. Run all Gradle checks (`full` and `foss` debug builds, unit tests, lint) and
   complete full human player QA + independent reviews.

## Verification

Automated checks:

- [ ] `./gradlew assembleFullDebug`, then `./gradlew assembleFossDebug`
- [ ] `./gradlew testFullDebugUnitTest`, then `./gradlew testFossDebugUnitTest`
- [ ] `./gradlew lintFullDebug`
- [ ] `./gradlew assembleFullRelease` (if shipping in release)

Human QA required:

- [ ] Live stream playback (verify zero VoD resume calls fire on live streams)
- [ ] VoD playback: open VoD with remote position on twitch.tv → prompt offers
      resume → accepting seeks cleanly, dismissing preserves local position
- [ ] VoD playback with Spoiler Shield enabled (verify no timestamp leak)
- [ ] Pause / close VoD in ThystTV → reopen same VoD on twitch.tv and verify
      updated position
- [ ] Stream switching (VoD → VoD, VoD → live, live → VoD) with zero stale
      prompts or cross-video writes
- [ ] Minimize / restore, PiP, rotation, and offline/airplane-mode close
- [ ] Signed-out playback and expired/changed account (fails quietly, no loops)
- [ ] Floating chat, speed/quality controls, gestures (no regressions)
- [ ] Android TV VoD playback (prompt focusable with D-pad or cleanly dismissed)

Human QA completed:

- [ ] (Pending implementation)

## Progress log

- 2026-12-07: Created design plan after completing two-way probe verification
  (`prototype/twitch-vod-resume` @ `748f63a1f`), GLM 5.4 and Grok 4.7 reviews,
  and emulator checks (zero write, offline failure, Home + Don't keep activities).

## Decisions

- Pending maintainer choices on the 4 options in *Product decisions needed before
  implementation*.

## Final PR summary draft

Summary: (Pending approval and implementation)
Tests: (Pending)
Human QA: (Pending)
Risks: Private Twitch GraphQL dependency; player pause/close write lifecycle.
