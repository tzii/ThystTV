# Opt-in Twitch VoD Resume Sync

## Goal

Let signed-in ThystTV viewers opt in to syncing VoD resume positions with their
Twitch account:

1. When an online VoD opens, read the account's saved Twitch position once for
   that video and offer to jump to it when it is meaningfully ahead of local
   progress.
2. When the viewer pauses playback, switches VoDs, or closes/stops the player,
   optionally write their current playback position back to Twitch so twitch.tv
   and official Twitch apps pick up where ThystTV left off.

Continue Watching (`FollowedStreamsContinueWatching`) remains out of scope until
Twitch returns populated entries for either our writes or official web playback
(see `docs/research/TWITCH_VOD_RESUME.md`).

## Non-goals

- Do not enable Twitch VoD sync by default.
- Do not silently seek the player without user consent or overwrite local Room
  progress automatically on open.
- Do not upload historical/legacy local watch positions or local Stats data.
- Do not keep `recent()` / Continue Watching queries in the production
  repository.
- Do not add background periodic sync workers or telemetry (`sendSpadeEvents`).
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
- Existing local VoD progress lives in Room (`VideoPosition`), loaded in
  `PlayerFragment.startPlayer()` and persisted through the single shared funnel
  `PlayerFragment.savePosition()` across all player backends.

## Required design invariants (resolved from Grok 4.7 & GLM 5.4 reviews)

These are fixed architectural requirements regardless of the product options
chosen below:

1. **Strict session gating:** Only run for ordinary online Twitch VoDs matching
   `PlayerFragment.resumeProbeVideoId()` (explicitly skip live streams, clips,
   live rewind, offline downloads, premieres, `PLAYER_USE_VIDEOPOSITIONS == false`,
   and explicit-offset opens via `KEY_IGNORE_SAVED_POSITION` or `KEY_OFFSET`).
2. **Read-once & read-before-write gate:**
   - Read Twitch position **at most once per `videoId` per player session**
     (minimize, PiP, and rotation never refetch or re-show a dismissed prompt).
   - **Never write** a position for a VoD until that VoD's initial remote read
     has settled (prevents a quick pause/close right after open from overwriting
     a further Twitch position with an older local Room position).
3. **Accept, dismiss, and auto-dismiss state transitions:**
   - **Accepting Resume** seeks the player and immediately persists through
     `PlayerFragment.savePosition()` so reopening the VoD does not jump back to
     the stale Room position and re-prompt.
   - **Dismissing or auto-dismissing** latches for that `videoId` for the
     session so minimize/PiP/rotation do not re-show it, and **suppresses
     overwriting a further remote Twitch position** until the user explicitly
     seeks past it or chooses to sync.
   - **Prompt direction & deadband:** Treat remote `position: null` as unwatched
     (no prompt); treat `0` as a real position. Do not prompt within a 15 s
     deadband (`abs(remote - local) < 15s`). Offer forward jumps by default
     (if backwards offers are ever enabled, label them explicitly as
     *"Jump back to …"*).
4. **Touch vs Android TV prompt UX:**
   - On touch devices: non-blocking player banner/snackbar auto-dismissing after
     ~8 s without interrupting playback.
   - On Android TV (`isTelevision()`): **focusable** Resume/Dismiss controls
     that do **not** auto-dismiss while focused so D-pad users can reliably
     accept or dismiss with a remote.
5. **Spoiler Shield behavior:** When Spoiler Shield covers the VoD, **hide the
   resume prompt completely** (never reveal timestamps or imply remaining
   duration).
6. **Write lifecycle, funnel, and cross-video isolation:**
   - Hook writes through `PlayerFragment.savePosition()` (playback pause,
     switching, close) and `onStop()`—never raw activity pause or per-backend
     duplicate hooks.
   - Enforce an absolute delta threshold (`>= 10 s` since last written value), a
     minimum write interval (`>= 15 s`), 429 exponential backoff, and a near-end
     rule (clamp or skip writes within the final ~15 s so rounding does not mark
     an unfinished VoD as completed).
   - Dispatch close/stop writes in a bounded **application-scoped** coroutine
     (`withTimeout(5_000L)`) carrying an immutable snapshot of `(account, videoId,
     seconds)` with **at most one in-flight write per `videoId`**. Drop any
     response if the account changed, and never let a previous `videoId`'s
     in-flight write touch state for a newly opened VoD.
   - Disclose clearly in Settings that under Option A (no heartbeat), a sudden
     process kill mid-write can drop the last position because uncertain writes
     are never retried.
7. **Repository graduation:** Graduate `TwitchResumeProbeRepository` to
   `TwitchVodResumeRepository` **without `recent()`** (drop Continue Watching
   from production code).

## Product decisions needed before implementation

Pick one option per row before code work starts on `master`:

1. **Read UX when remote position is ahead of local (>= 15 s)**
   - **Option A (Recommended):** Prompt using the touch vs TV behavior in
     Invariant #4 (*"Twitch has this VoD at 4:02 — Resume"*), hidden under
     Spoiler Shield.
   - **Option B:** Auto-seek to the further position without a prompt (simpler,
     but can surprise users switching devices).
2. **Write trigger & cadence**
   - **Option A (Recommended):** Write via `savePosition()` (playback pause,
     VoD switch, close) + `onStop()`. Minimal GraphQL traffic; disclose that a
     mid-write process kill is not retried.
   - **Option B:** Option A **plus** a 20 s–60 s playback heartbeat while
     playing (matches official clients and shrinks process-kill loss window at
     higher GraphQL volume).
3. **Direction granularity in Settings → Playback**
   - **Option A (Recommended):** Master switch *"Sync VoD position with Twitch"*
     (off by default, behind an explicit consent dialog) plus a sub-toggle
     *"Also update Twitch when I watch"* so read-only users never write.
   - **Option B:** Single on/off switch for both read and write.
4. **Flavor availability (`full` vs `foss`)**
   - **Option A (Recommended):** Available in **both** `full` and `foss`
     (opt-in, off by default, zero Google dependencies, explicit consent dialog;
     contacts only Twitch using the user's own login).
   - **Option B:** `full`-only behind `BuildFeatures` for initial soak.

## Files likely involved

- `app/src/main/java/com/github/andreyasadchy/xtra/repository/TwitchVodResumeRepository.kt`
- `app/src/main/java/com/github/andreyasadchy/xtra/ui/player/PlayerFragment.kt`
- `app/src/main/java/com/github/andreyasadchy/xtra/ui/player/VodResumePromptController.kt`
- `app/src/main/java/com/github/andreyasadchy/xtra/ui/settings/SettingsActivity.kt` & `app/src/main/res/xml/playback_preferences.xml`
- `app/src/main/java/com/github/andreyasadchy/xtra/util/C.kt` & `BuildFeatures.kt`
- `app/src/main/res/values/strings.xml`
- `app/src/test/java/com/github/andreyasadchy/xtra/repository/TwitchVodResumeRepositoryTest.kt`
- `app/src/test/java/com/github/andreyasadchy/xtra/ui/player/VodResumePromptControllerTest.kt`
- `docs/PLAYER.md`, `docs/AGENT_MAP.md`, `docs/DISTRIBUTION.md`, `docs/TESTING.md`, `docs/MANUAL_QA.md`

## Risks

- **Upstream breakage risk (high):** Private Twitch GraphQL persisted query
  hashes can return `PersistedQueryNotFound` or integrity errors at any time.
  Mitigation: fail quietly, circuit-break for the session on
  `UNSUPPORTED_OPERATION` / `TOKEN_REJECTED`, and never disrupt playback.
- **Player lifecycle & ordering risk (medium-high):** Enforced via Invariants
  #1–#6 and unit tests for read-before-write gating, dismiss suppression, and
  per-`videoId` write isolation.
- **F-Droid / privacy risk (low-medium):** Off by default with explicit consent
  text; no new third-party endpoints.

Risk level: medium-high

## Human approval

Required before implementation: approved (2026-12-08)

Approved choices (all Option A, pending Opus 5.5 sanity check):
- Read UX: Option A (prompt on forward diff >= 15 s; non-blocking on touch, focusable with no auto-dismiss while focused on TV; hidden under Spoiler Shield)
- Write trigger: Option A (`savePosition()` + `onStop()`, no heartbeat; disclose mid-write process kill is not retried)
- Settings granularity: Option A (master switch behind consent dialog + write sub-toggle)
- Flavor availability: Option A (both `full` and `foss`)

## Implementation steps

1. Finalize the 4 product options and record them in `Decisions`.
2. Graduate `TwitchResumeProbeRepository` into `TwitchVodResumeRepository`
   (drop `recent()`, preserve one-shot bodies, `REFUSED_BEFORE_RUN`, GraphQL
   pre-mutation refusals, per-session circuit breaker, and 429 backoff).
3. Add opt-in preference(s) and consent disclosure in `Settings → Playback`
   (and Settings search); decide whether to keep the debug probe for diagnostics.
4. Build `VodResumePromptController` implementing Invariants #1–#5 (session
   gating, read-once, read-before-write gate, accept→`savePosition()`,
   dismiss/auto-dismiss write suppression, TV focus, Spoiler Shield hiding).
5. Wire writes through `PlayerFragment.savePosition()` + `onStop()` using an
   application-scoped bounded dispatcher with per-`videoId` single-flight
   isolation, delta/interval/near-end rules, and account-change drop.
6. Add unit tests for read-before-write ordering, auto-dismiss suppression,
   session gating (live/clip/offline/rewind/offset/spoiler), near-end clamping,
   and cross-video isolation.
7. Update docs (`PLAYER.md`, `AGENT_MAP.md`, `TESTING.md`, `MANUAL_QA.md`,
   `DISTRIBUTION.md`), run all `full`/`foss` Gradle checks, complete human QA,
   and run default independent reviews.

## Verification

Automated checks:

- [ ] `./gradlew assembleFullDebug`, then `./gradlew assembleFossDebug`
- [ ] `./gradlew testFullDebugUnitTest`, then `./gradlew testFossDebugUnitTest`
- [ ] `./gradlew lintFullDebug`
- [ ] `./gradlew assembleFullRelease` (if shipping in release)

Human QA required:

- [ ] Live stream, clip, live rewind, offline download, and explicit-offset VoD
      (verify zero VoD resume reads or writes fire)
- [ ] Online VoD with remote position ahead on twitch.tv → prompt offers
      resume → accepting seeks and saves locally (reopen does not re-prompt);
      dismissing or letting auto-dismiss expire does not overwrite remote on
      subsequent pause
- [ ] Spoiler Shield VoD (prompt stays completely hidden)
- [ ] Pause / VoD switch / close in ThystTV → reopen on twitch.tv and verify
      position; rapid VoD A → VoD B switch produces zero cross-video writes
- [ ] Minimize / restore, PiP, rotation, and offline/airplane-mode close
- [ ] Signed-out playback and expired/changed account (fails quietly, no loops)
- [ ] Android TV VoD playback (prompt receives D-pad focus and stays open while
      focused)
- [ ] Floating chat, speed/quality controls, gestures (no regressions)

Human QA completed:

- [ ] (Pending implementation)

## Progress log

- 2026-12-07: Created initial design plan after completing two-way probe
  verification (`prototype/twitch-vod-resume` @ `748f63a1f`).
- 2026-12-08: Updated plan to resolve all High and Medium findings from Grok 4.7
  and GLM 5.4 reviews (TV focusable prompt, Room accept/dismiss wiring,
  read-before-write gate, auto-dismiss write suppression, strict session gating,
  `savePosition()`/`onStop()` write funnel, single-flight cross-video isolation,
  Spoiler Shield hiding, dropping `recent()`, and near-end/429 rules).
- 2026-12-08: Maintainer approved all four Option A product choices; requesting
  final Opus 5.5 design check before implementation.

## Decisions

- Decision: Option A for Read UX (prompt >= 15 s ahead; touch non-blocking vs
  TV focusable; hidden under Spoiler Shield).
  Reason: Avoids surprising auto-seeks while remaining usable on both touch and TV.
  Alternatives considered: Option B auto-seek.
- Decision: Option A for Write cadence (`savePosition()` + `onStop()`, no heartbeat).
  Reason: Minimal GraphQL traffic and matches existing local save funnel.
  Alternatives considered: Option B periodic 20–60 s heartbeat.
- Decision: Option A for Settings granularity (master switch + write sub-toggle).
  Reason: Lets privacy-conscious viewers consume positions without writing.
  Alternatives considered: Option B single toggle.
- Decision: Option A for Flavor availability (both `full` and `foss`).
  Reason: Opt-in, off by default, zero Google dependencies, explicit consent.
  Alternatives considered: Option B `full`-only.

## Final PR summary draft

Summary: (Pending approval and implementation)
Tests: (Pending)
Human QA: (Pending)
Risks: Private Twitch GraphQL dependency; player pause/close write lifecycle.
