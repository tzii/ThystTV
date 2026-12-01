# Full and FOSS build flavors (F-Droid)

## Goal

ThystTV builds in two versions from one source tree:

- **full**: today's app, unchanged for users. It keeps ML Kit chat translation,
  experimental Google Cast, `play-services-cronet` and the opt-in in-app updater.
  It is the only APK on GitHub Releases, so Obtainium and IzzyOnDroid get it too.
- **foss**: the same app without those four non-free or F-Droid-incompatible
  parts. Only F-Droid builds it, from source, and F-Droid signs it. It is never
  attached to a GitHub release.

When this is done, `fdroiddata` can carry a recipe that builds the foss version
with no source patches.

## Non-goals

- No change to what full users see, other than build metadata in the APK.
- No new applicationId: both versions stay `com.tzii.thysttv` (see Decisions).
- No reproducible-build work. F-Droid signs the foss APK with its own key.
- No replacement for translation or Cast in foss. The features are hidden there.
- No release in this plan. The first release that ships the split gets its own
  release plan.
- No upstream Xtra sync. Upstream's `upstream/fdroid` branch is a reference only.

## Current context

Checked on `master` `54ea0a1bd` (2026-11-29).

Non-free parts in `app/build.gradle.kts`:

| Dependency | Used by |
|---|---|
| `com.google.android.gms:play-services-cronet:18.1.0` | Runtime-only Cronet provider. `di/ThystTVModule.kt` already falls back to `HttpEngine` (API 34+) or OkHttp when `CronetProvider.getAllProviders` finds no enabled provider. `org.chromium.net:cronet-api` is FOSS and stays. |
| `com.google.mlkit:language-id:17.0.6`, `com.google.mlkit:translate:17.0.3` | `ui/chat/ChatFragment.kt`, `MessageClickedDialog.kt`, `ReplyClickedDialog.kt`, `ui/settings/SettingsActivity.kt` (model manager), `proguard-rules.pro` keep rules, the `JobInfoSchedulerService` removal and the `packaging.jniLibs.excludes` list. |
| `libs.media3.cast` (pulls `play-services-cast-framework`) | `PlayerCastBridge`, `PlayerCastUi`, `CastReceiverLoad`, `CastReceiverMedia` and `settings/CastSessionPreference` import Cast classes. `CastPlaybackHandoff` and `CastStopRestart` are plain Kotlin. Shared hooks: `PlaybackService` (nullable `castBridge`), `PlaybackSessionOwner.register(player, castBridge)`, `Media3Fragment` (`PlayerCastUi`, cast strings), `SettingsActivity`, `res/xml/player_preferences.xml`, the manifest `OPTIONS_PROVIDER_CLASS_NAME` meta-data. |

The updater is not non-free, but F-Droid expects no self-installer:

- `util/update/{UpdateManager,UpdateDownloader,UpdateInstallIntents,UpdateInstallReceiver}.kt`
- `UpdateDialogController`, plus `MainViewModel` and `SettingsViewModel`, which inject `UpdateManager`
- `res/xml/update_preferences.xml` and the `root_preferences.xml` rows
- manifest `REQUEST_INSTALL_PACKAGES`, the install `<queries>` and the receiver
- `scripts/check-updater-contracts.py`

Transitive Firebase and datatransport (CCT) components come only from ML Kit and
Cast, so foss loses them with those two.

Build and CI assume a single variant:

- `ci.yml` runs `assembleDebug`, `test` and `lintDebug`, and reads
  `app/build/outputs/apk/debug/app-debug.apk`.
- `debug-build.yml` uploads `app/build/outputs/apk/debug/*.apk`.
- `release.yml` runs `test lintDebug` and `assembleRelease`, then requires exactly
  one APK under `app/build/outputs/apk/release`.
- The `:baselineprofile` test module targets `:app`. The generated profiles in
  `app/src/main/generated/baselineProfiles/` mention Cast, ML Kit and updater
  classes. Rules for classes that are missing from foss are ignored.
- AGP adds an encrypted dependency-info block and `META-INF/version-control-info.textproto`;
  IzzyOnDroid flags the first.

Upstream Xtra (`upstream/fdroid`) removes ML Kit and `REQUEST_INSTALL_PACKAGES`
on a hand-maintained branch. We use flavors instead, so one branch builds both.

## Files likely involved

- `app/build.gradle.kts`, `baselineprofile/build.gradle.kts`, `gradle/libs.versions.toml`
- `app/src/main/AndroidManifest.xml`, new `app/src/full/AndroidManifest.xml`
- `app/proguard-rules.pro` (ML Kit rules move to `app/proguard-full.pro`, or become harmless)
- New seams in `app/src/main` (PR 1):
  - `ui/chat/translation/ChatTranslation.kt`
  - `ui/player/CastSupport.kt`
  - `util/BuildFeatures.kt` and the `SELF_UPDATER` BuildConfig flag
- `app/src/full/java/...` (moved in PR 2):
  - `ui/chat/translation/MlKitChatTranslation.kt`
  - `CastSdk`, `PlayerCastUi`, `CastReceiverLoad`, `CastReceiverMediaItemConverter`, `CastSessionPreference`
- `app/src/foss/java/...`: a null translation backend and a `CastSdk` with no-op methods
- `ChatFragment`, `MessageClickedDialog`, `ReplyClickedDialog`, `SettingsActivity`,
  `Media3Fragment`, `PlaybackService`, `PlaybackSessionOwner`, `MainViewModel`,
  `SettingsViewModel`, `UpdateDialogController`
- Tests: the Cast and updater tests move to `app/src/testFull`. Add foss
  wiring tests in `app/src/testFoss`.
- `.github/workflows/{ci,debug-build,release}.yml`, `scripts/check-updater-contracts.py`,
  `scripts/release/*` if they hardcode output paths
- Docs: `AGENTS.md`, `docs/TESTING.md`, `docs/RELEASE_PROCESS.md`, `docs/DISTRIBUTION.md`,
  `README.md` (build commands), `docs/MANUAL_QA.md`

## Risks

- **Player regression (high).** Moving Cast behind a seam touches `PlaybackService`
  session setup and teardown, `PlaybackSessionOwner` and `Media3Fragment`. A wrong
  null path can leave a stale session or break local playback when Cast is off.
- **Release regression (high).** Task and output paths change in `release.yml`.
  The signed-candidate flow must still produce exactly one full APK with the
  pinned certificate.
- **Silent behaviour drift in full (medium).** Hilt modules per flavor can wire
  a no-op into full by mistake, so tests must cover full's real bindings.
- **Build time and CI memory (medium).** `test` would run both flavors and double
  the unit-test time. CI should run full tests plus a foss compile and its small
  test set. Local runs keep tests and lint in separate invocations.
- **Cross-install confusion (low).** The F-Droid foss APK and the GitHub full APK
  share an applicationId but not a signature. Android refuses to install one over
  the other, so switching stores needs an uninstall, as with upstream Xtra.
- **Baseline profile module (medium).** The `com.android.test` module needs a
  flavor match (`missingDimensionStrategy` or matching flavors) or Gradle sync fails.

Risk level: high

## Human approval

Required before implementation: yes

Reason: this changes player session wiring and the release workflow
(AGENTS.md and `.agent/PLANS.md` require approval for both).

## Implementation steps

Three PRs, each reviewable and green on its own.

### PR 1: seams in `main`, still one variant (refactor, full behaviour unchanged)

1. Add `ChatTranslator` (identify language, translate, list languages, download,
   delete and list models, close). Move the ML Kit code out of `ChatFragment`,
   both dialogs and `SettingsActivity` into `MlKitChatTranslator`. Callers check
   `translator != null` alongside the existing arm64 check, so the existing hide
   path covers "unavailable".
2. Add a `CastSupport` factory that returns `PlayerCastBridge?` and the Cast UI
   and settings attachments. `PlaybackService` and `Media3Fragment` already treat
   the bridge as nullable. The settings screen hides `player_cast` and
   `player_cast_keep_on_exit` when the factory says Cast is unsupported.
3. Gate the updater with a `SELF_UPDATER` BuildConfig flag (read through
   `BuildFeatures.selfUpdater`). It hides the updater rows, the changelog's
   updater and latest-release cards, and skips the startup check. (Done this
   way instead of an `AppUpdater` interface; see Decisions.)
4. Turn off `dependenciesInfo` (APK and bundle) and `vcsInfo`. This is the only
   change in full's output; check it with `apkanalyzer`.
5. Run the checks. Run player QA on the debug build before merging, because
   the Cast wiring moved.

### PR 2: flavors, foss no-ops, CI and release paths

1. Add `flavorDimensions += "distribution"`, with `full` as the default flavor
   (`isDefault = true`) and `foss`. No applicationId or versionName suffix.
2. Use `fullImplementation` for `play-services-cronet`, ML Kit and `media3-cast`.
   Move the manifest Cast meta-data, `REQUEST_INSTALL_PACKAGES`, the install
   queries, the receiver and the ML Kit service removal into
   `src/full/AndroidManifest.xml`. Move the ML Kit proguard rules to a
   full-only file.
3. Move the full implementations to `src/full`. Add `src/foss` Hilt modules that
   bind `null` or no-op providers.
4. Make `:baselineprofile` resolve against `full`.
5. CI (`ci.yml`):
   - `assembleFullDebug` (signature check on `apk/full/debug/app-full-debug.apk`)
   - `assembleFossDebug`
   - `testFullDebugUnitTest` and `testFossDebugUnitTest` as separate steps
   - `lintFullDebug`
   - A **foss dependency guard**: fail if `:app:dependencies --configuration
     fossReleaseRuntimeClasspath` lists `com.google.android.gms`, `com.google.mlkit`,
     `com.google.firebase` or `com.google.android.datatransport`. Also fail if the
     merged foss manifest has `REQUEST_INSTALL_PACKAGES`.
6. `debug-build.yml`: upload only the full debug APK.
7. `release.yml`: `testFullDebugUnitTest`, `testFossDebugUnitTest` and
   `lintFullDebug` (AGP 9 has no Release unit-test tasks; #144 fixed the
   names PR 2 shipped), then `assembleFullRelease`, with the APK search path
   `app/build/outputs/apk/full/release`. Keep the exactly-one-APK rule.
8. Update `check-updater-contracts.py` for the new manifest location.
9. Update the build commands in `AGENTS.md`, `docs/TESTING.md`,
   `docs/RELEASE_PROCESS.md` and `README.md`.

### PR 3: distribution docs and F-Droid recipe draft

1. Rewrite `docs/DISTRIBUTION.md`:
   - channel matrix (GitHub, Obtainium and IzzyOnDroid get full; F-Droid gets foss)
   - the cross-install note
   - drop the per-ABI split and `cronet-embedded` advice, which were wrong
   - correct the publish step: `publish-release.mjs`, run locally
2. Draft the `fdroiddata` metadata in `docs/fdroid/com.tzii.thysttv.yml`:
   - `gradle: [foss]`
   - `AutoUpdateMode` on tags
   - `UpdateCheckData` for the version, because fdroidserver doesn't
     recognize the `alias(...)` plugin line; no prebuild or sudo steps
3. After the next release: submit to IzzyOnDroid with the size note (full is
   ~34 MB, over the ~30 MB guideline; expect `NonFreeComp`), then open the
   `fdroiddata` MR. Both are outward-facing and need the maintainer's go-ahead.

## Verification

Automated checks (per PR):

- [ ] `.\gradlew.bat assembleDebug` (PR 1), then `assembleFullDebug` and `assembleFossDebug` (PR 2)
- [ ] unit tests: `test` (PR 1), then `testFullDebugUnitTest` and `testFossDebugUnitTest` in separate runs (PR 2)
- [ ] `lintDebug`, then `lintFullDebug`
- [ ] `assembleRelease`, then `assembleFullRelease` and `assembleFossRelease` (unsigned)
- [ ] the foss dependency guard passes, and a deliberately added `fossImplementation` of a GMS library makes it fail
- [ ] `apkanalyzer` or `aapt2 dump`: the foss APK has no `com.google.android.gms`, `com.google.mlkit` or firebase classes, no `libtranslate_jni.so`, and no `REQUEST_INSTALL_PACKAGES`
- [ ] the full APK manifest and permissions match 1.7.1 exactly (diff of `aapt2 dump badging` and `dump permissions`)

Human QA required:

- [ ] full: live playback, VoD playback, stream switching, minimize/restore, close/reopen, PiP and background audio, speed and quality controls, gestures, floating chat
- [ ] full: Cast enabled — the button appears, casting a live stream works, stop and play here works, keep-on-exit works; Cast disabled — no button and nothing changes
- [ ] full: chat translation for one message and "translate all", model download and delete in Settings
- [ ] full: updater check, the dialog with rendered notes, and download and install over an older build
- [ ] foss: no Cast rows or button, no translation rows or menu items, no updater rows, and no startup update check
- [ ] foss: live, VoD, minimize/restore, PiP and floating chat sanity pass
- [ ] foss: the network library setting still works and falls back cleanly when "Cronet" was saved

Human QA completed:

- [ ] none yet

## Progress log

- 2026-11-29: Created plan. The maintainer chose to keep translation and Cast,
  so the app gets two versions. Gemini 4 Neon's research was checked against
  the repo (non-free dependency list, `upstream/fdroid`, missing
  `dependenciesInfo`/`vcsInfo`). Waiting for approval to start PR 1.
- 2026-11-29: Approved. PR 1 (`refactor/foss-seams`) implemented:
  - `ChatTranslation`/`MlKitChatTranslation` and `CastSdk` (plus the `CastSupport` interfaces)
  - `BuildFeatures` with `SELF_UPDATER`, and `dependenciesInfo`/`vcsInfo` off
  - The updater stays in main behind the flag: its code is AOSP-only, and PR 2 drops the permission and receiver from foss.

  Checks:
  - `assembleDebug`, `test` (1,654 passed), `lintDebug` (0 errors) and `assembleRelease` passed.
  - The release APK's badging and permissions are identical to the published 1.7.1 APK. Its entries differ only by the removed `version-control-info.textproto`.
  - The debug APK has no dependency-info signing block (`0x504b4453`).

  Emulator smoke test (fold AVD, API 36, full debug build):
  - live playback and a stream switch with Cast on
  - Cast button and route chooser (no receiver available)
  - minimize/restore, swipe-close (session `NONE`) and reopen
  - Cast rows in Player settings and updater rows in settings search

  Translation can't be tested on x86_64: it is hidden there before and after.
- 2026-11-29: PR #141 opened. The maintainer asked for Grok 4.7 (xhigh, with
  the emulator available) and GLM 5.4 (max) reviews of a detached snapshot at
  `ff23b36ea`. Both found no behaviour change for the current build.

  Fixed:
  - Both lanes: `CastSdk`'s doc said a build without Cast never reaches its
    methods. `PlayerCastBridge` calls `receiverLoader()` on creation and
    `endCurrentSession()` on close for every local session, so foss must make
    them no-ops. The doc now says so, and PR 2's stub does that.
  - GLM: a translation callback after `onDestroyView` could hit `binding!!`
    (pre-existing). `showTranslation` now reads `_binding`.
  - GLM: this plan's file list named seams that were never created.

  Taken into PR 2:
  - GLM: shared tests assert full-only facts (`BuildFeatures` true, updater
    rows in search). Foss unit tests would fail.
  - Grok: the update screen's own rows leave search only because the whole
    screen is dropped. PR 2 adds a foss test that searches for them.

  Not changed:
  - GLM: foss's changelog shows only the bundled notes, not the GitHub release
    list. This is intended (see Decisions).
  - GLM: on non-arm64 devices search no longer lists the translation rows. They
    were already hidden on those screens, so search now matches them.
  - GLM: translation has no automated coverage and needs an arm64 device. It
    stays in the PR's human QA.
  - GLM nits on layering, and a no-argument `hideUnavailablePreferences`.

- 2026-11-29: PR 2 (`build/full-foss-flavors`, stacked on #141) implemented
  as planned: flavors, `fullImplementation` Google libraries, `src/full` /
  `src/foss` sources, the full-only manifest, `proguard-full.pro`, the
  baseline profile module on full, CI/Debug Build/release workflow paths, and
  the flavor task names in the docs. `scripts/check-foss-build.sh` is the foss
  guard; it checks the runtime classpath report, dex, native libraries and
  manifest. Its first version passed the full APK because `grep -q` under
  `pipefail` made a match look like a miss. It now counts matches, and fails
  on full's classpath and full's APK as it should.

  Checks:
  - `assembleFullDebug assembleFossDebug`: full 60 MB, foss 31 MB (debug).
  - `testFullDebugUnitTest`: 1,654 passed.
  - `testFossDebugUnitTest`: 1,637 passed, after making the receiver-manifest test check that foss declares none.
  - `lintFullDebug`: 0 errors, 340 warnings (as 1.7.1), none in new files.
  - `assembleFullRelease`: 34.5 MB. Manifest and badging match 1.7.1 apart from element order, and the entries match.
  - `assembleFossRelease`: 15.3 MB; the guard passes.
  - Contract tests (81), `check-updater-contracts.py`.

  A JDK 21 update (21.0.13.102 to .103) mid-run killed one test daemon; the
  rerun passed.

- 2026-11-29: #141 merged (`1f52cf661`); #142 retargeted to master. Its
  first CI run failed in `assembleFullDebug assembleFossDebug` with "Not
  enough memory to run compilation": one Gradle run compiles both versions
  concurrently in the Kotlin daemon's 2 GB heap (the same failure as the first
  local build). CI, the release workflow and the docs now run one Gradle
  invocation per version instead of raising memory limits.

- 2026-11-30: PR 3 on `docs/fdroid-distribution`. `docs/DISTRIBUTION.md`
  rewritten for the two versions; `docs/fdroid/com.tzii.thysttv.yml` drafted
  (placeholders for the first tag with flavors); the shared fastlane
  description says the updater is in the GitHub build only. Measuring the
  full APK corrected one plan assumption: Conscrypt ships ~2 MB of native code
  for each of four ABIs, so an arm64-only split should fit under 30 MB. The
  doc keeps it as the fallback if IzzyOnDroid refuses a size exception. The
  stream proxy's prefilled TTV.lol URL is why Xtra carries `Tracking` on
  F-Droid, so the draft lists it too.

  Recipe check: a clean worktree of `192524e23` with the fallback `sed`
  (drop the `"fullImplementation"` lines), then `assembleFossRelease` without
  signing keys, built a 15.3 MB unsigned APK that passes
  `scripts/check-foss-build.sh`.

  GLM 5.4 (max) review: verified against fdroidserver, the build image and
  the IzzyOnDroid policy. Taken: `UpdateCheckData`; drop the unneeded
  `prebuild`/`sudo` (kept as documented fallbacks); IzzyOnDroid's AI policy
  and its essential-only rule for non-free parts as ⚠️ rows; backups don't
  include downloaded videos; the `repodata` tracker URL; the 30 MB limit
  wording; 1.7.1 is 34.6 MB; the fastlane updater wording.

  Grok 4.7 (xhigh) review: taken: both versions default to OkHttp (foss only
  loses the Cronet choice), not "HttpEngine, else OkHttp"; the backup point
  (also found by GLM); the APK's extra size is ML Kit's arm64 native
  libraries, not a model; the anti-feature reasons now quote Xtra's entry
  and mention TTV.lol under `NonFreeNet`. Scanner and build-server risks it
  couldn't check were covered by GLM's reading of fdroidserver; the submission
  steps still run `fdroid lint` and `fdroid build` before the MR.

- 2026-11-30: Release-readiness check of master + #143 (Gemini 4 Neon, xhigh,
  plus local runs). Not ready. Two bugs from the flavor split, each with its own PR:
  - #144: `release.yml` called `testFullReleaseUnitTest` and
    `testFossReleaseUnitTest`. AGP 9 creates unit-test tasks only for the debug
    build type, so the first signed RC would have stopped before the keystore
    step. `release.test.mjs` had locked in the wrong name.
  - #145: every Cronet path guards on `Lazy<CronetEngine>? != null`, and Dagger
    always injects the `Lazy`. Foss has no Cronet provider, so a "Cronet" choice
    restored from a full backup made every request and the player fail. A saved
    Cronet now falls back to OkHttp at startup and after a restore. Foss's
    About text no longer mentions updates.

  Grok 4.7 (xhigh) and GLM 5.4 (max) reviewed #144, #145 and `3e9afe950` on a
  local merge of all three. Both approve #144; Grok approves #145, GLM with one
  hardening change. Taken:
  - #145 (GLM): a throwing provider lookup counts as unavailable, since it now
    runs in `Application.onCreate`; the fallback writes synchronously before a
    database restore ends the process; `AGENT_MAP.md` lists the new file.
  - #143 (both, checked in fdroidserver's `checkupdates.py` and `scanner.py`):
    - with `UpdateCheckMode: Tags`, new builds take their `commit` from the tag
      (resolved to a hash), so the `Version v%v` advice is dropped;
    - "up to date" is a debug log, so the step uses `-v`;
    - the `libs.versions.toml` fallback is dropped, because the scanner never
      reads catalog entries on their own and deleting one would break the build.

  Not taken:
  - Grok: a StrictMode log for the startup prefs read. `MainActivity` already
    loads the same file on the main thread at launch.
  - GLM: R8 might strip `PlayServicesCronetProvider` from release builds. The
    published 1.7.1 APK's dex has it.
  - GLM nits: the 20 dead `!= null` guards (out of scope), test literals, the
    test regex style, and no test-report upload in `release.yml`.

  Still open before tagging: the release prep PR (code 21) and the human QA
  above.
- 2026-12-01: the release prep PR (code 21) is tracked in
  `2026-12-01-release-1.7.2.md`; the human QA above is still open.

## Decisions

- Decision: two flavors (`full`, `foss`) on one branch.
  Reason: keeps translation and Cast for full users, and F-Droid can build foss
  without a patched fork.
  Alternatives considered: make the whole app FOSS (loses translation and Cast);
  a hand-maintained fdroid branch like upstream (drifts, doubles merge work).
- Decision: same applicationId `com.tzii.thysttv` for both, and only full on GitHub.
  Reason: one APK per GitHub release keeps the updater, Obtainium and IzzyOnDroid
  simple. F-Droid users get the expected package name. Android refuses a signature
  mismatch, so there's no silent swap between versions.
  Alternatives considered: a `.foss` suffix published next to full on
  GitHub/IzzyOnDroid (two APKs per release, updater asset picking, IzzyOnDroid
  carries two apps).
- Decision: F-Droid signs foss; no reproducible-build target for now.
  Reason: with different code in the two versions, F-Droid could never reproduce
  the GitHub APK anyway.
  Alternatives considered: reproducible foss builds published to GitHub too.
  Revisit only if users ask for cross-store updates.
- Decision: hide translation, Cast and updater UI in foss rather than offering
  FOSS replacements.
  Reason: smallest change. Replacements (for example a LibreTranslate server
  option) can come later as their own features.

- Decision: gate the in-app updater with a build flag instead of moving it
  behind an interface.
  Reason: the updater uses only AOSP `PackageInstaller` and our own code, so
  nothing non-free has to leave the build. F-Droid's concern is a live
  self-installer. Foss hides every entry point and, in PR 2, drops
  `REQUEST_INSTALL_PACKAGES` and the install receiver. An interface would
  have had to cover about a dozen `UpdateManager` calls for no gain.
  Alternatives considered: an `AppUpdater` interface with full-only
  implementations (the original step 3).

- Decision: a build without the updater shows only the bundled changelog.
  Reason: F-Droid builds from tags, so the bundled notes always match the
  installed version. The GitHub release list can describe releases F-Droid
  hasn't built yet, and loading it would add a GitHub request for nothing.
  Alternatives considered: keep loading the release history in foss.

## Final PR summary draft

Summary: (per PR)
Tests:
Human QA:
Risks:
