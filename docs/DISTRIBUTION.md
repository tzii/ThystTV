# Distribution

Where ThystTV is published, which version each channel gets, and what each one needs from us.
Checked against the IzzyOnDroid inclusion policy and the F-Droid build metadata reference on
2026-11-30.

## Two versions, one package name

The app builds in two versions (Gradle product flavors). Both use the package name
`com.tzii.thysttv`.

| | `full` | `foss` |
|---|---|---|
| Features | Everything, including chat translation (ML Kit), Google Cast, Cronet from Google Play services and the in-app updater | Everything else. No translation, no Cast button, no updater. Networking uses Android's built-in HTTP engine where the device has one, otherwise OkHttp, instead of Google's Cronet |
| Google libraries | Yes | None. CI fails if one reaches it (`scripts/check-foss-build.sh`) |
| Built and signed by | Our release workflow, with the official ThystTV key | F-Droid, with F-Droid's key |
| Release APK size | ~34.5 MB (1.7.1 is 34.7 MB) | ~15.3 MB |

| Channel | Version | Signed by |
|---|---|---|
| GitHub Releases | full | ThystTV |
| Obtainium | full (from GitHub Releases) | ThystTV |
| IzzyOnDroid | full (from GitHub Releases) | ThystTV |
| F-Droid main repository | foss (built from source) | F-Droid |
| Droid-ify, Neo Store and other F-Droid clients | whichever repo the user enables | as above |

### Switching between them

Android refuses an update signed with a different key. GitHub, Obtainium and IzzyOnDroid
all ship the same APK with the same signature, so users can move between those three freely.
F-Droid's build has F-Droid's signature, so moving between F-Droid and any other channel
means uninstalling first. Uninstalling deletes local data (watch stats, settings, downloads).
Settings → "Backup settings and data" and "Restore settings and data" carry them across the reinstall.

We don't publish a foss APK ourselves, so F-Droid can't ship one with our signature. A
reproducible build (F-Droid verifies its own build matches our signed APK, then ships ours)
would remove the reinstall step. It needs us to publish a signed foss APK and to make the
build byte-identical on F-Droid's servers. That is out of scope for now.

## GitHub Releases

The release workflow (`.github/workflows/release.yml`) builds only the full version
(`assembleFullRelease`) and requires exactly one APK. The foss unit tests still run in the
release test step. In short ([`RELEASE_PROCESS.md`](RELEASE_PROCESS.md) has the full
procedure):

1. After release changes merge, a `workflow_dispatch` run on `master` binds the exact
   post-merge commit, runs unit tests and lint, builds and signs the APK, verifies its package,
   version and pinned signing certificate, then uploads an RC bundle
   (`ThystTV-X.Y.Z.apk`, its checksum, `rc-manifest.json` and the manifest checksum).
2. The maintainer pushes an annotated `vX.Y.Z` tag that names the approved RC run and
   manifest digest. The tag job verifies the binding read-only and does not publish.
3. The maintainer runs `node scripts/release/publish-release.mjs vX.Y.Z --publish` locally.
   It downloads the exact RC bundle, verifies it again and publishes `ThystTV-X.Y.Z.apk`,
   `ThystTV-X.Y.Z.apk.sha256` and `rc-manifest.json`. Nothing is rebuilt or re-signed.

Users verify builds with [`APK_VERIFICATION.md`](APK_VERIFICATION.md). The in-app updater
(full only, opt-in) checks GitHub Releases.

## Obtainium

[Obtainium](https://github.com/ImranR98/Obtainium) installs and updates apps straight from
GitHub Releases, so it needs nothing from us beyond the releases themselves. The README badge
links through Obtainium's redirect page (`apps.obtainium.imranr.dev/redirect`), which opens
the app with ThystTV prefilled, or offers Obtainium when it isn't installed. That page carries
Obtainium's own analytics and ad script.

What the badge relies on:

- **Debug test releases (`debug-*` tags) must be published as pre-releases.** Obtainium skips
  pre-releases by default. A debug release published as a normal release would become
  GitHub's "latest". Obtainium would then offer its `com.tzii.thysttv.debug` APK, which
  doesn't match the installed app and fails to install for every Obtainium user. The in-app
  updater isn't affected: it reads a `debug-*` tag as version 0, never newer.
- **One APK per stable release.** With several APKs, Obtainium asks the user to pick one, and
  the in-app updater takes the first `.apk` asset. The release workflow enforces exactly one.
  If a release ever ships more than one APK (an ABI split, or a foss APK for reproducible
  builds), add an `apkFilterRegEx` to the badge's app JSON and make the updater choose by name
  first.

## IzzyOnDroid

[IzzyOnDroid](https://izzyondroid.org/) ships **our signed APK** and picks it up from tagged
GitHub releases. It takes the full version, the same file as GitHub.

### Readiness (against their [inclusion policy](https://izzyondroid.org/docs/general/AppInclusionPolicy/))

| Requirement | Status |
|---|---|
| FLOSS license (SPDX) | ✅ AGPL-3.0-only |
| Public source repo | ✅ GitHub |
| Unique package name and display name | ✅ `com.tzii.thysttv` / "ThystTV" |
| Fork rules: credit the original, distinguishable name and icon | ✅ README and site credit Xtra; own name and icon |
| Developer-signed APK on tagged GitHub releases | ✅ release workflow, one APK per release |
| No `android:debuggable` / `android:testOnly` | ✅ standard release build |
| No dependency-info block in the APK signature | ✅ `dependenciesInfo` is off |
| Self-updater strictly opt-in | ✅ `update_check_enabled` defaults to `false` |
| Fastlane metadata in the repo | ✅ `fastlane/metadata/android/en-US` |
| Per-release changelog `changelogs/<versionCode>.txt` | ✅ committed before each tag |
| APK size ≤ ~30 MB (rule of thumb) | ⚠️ ~34.5 MB, see below |
| No trackers; non-free components only to a small degree | ⚠️ Google Play services Cronet, Cast and ML Kit are non-free but not trackers; expect the `NonFreeComp` anti-feature |

### Size

IzzyOnDroid budgets about 30 MB per app and keeps up to three versions. The full APK is about
34.5 MB. The largest part is ML Kit's arm64 translation library (16.4 MB uncompressed); its
x86, x86_64 and armeabi-v7a copies are already stripped, because ML Kit translation only runs
on arm64. Conscrypt's native library is the other large part, about 2 MB for each of the four
ABIs.

The foss version doesn't solve this for IzzyOnDroid: it would need a second APK on each
release, signed by us, and IzzyOnDroid would ship it instead of the GitHub file. Ask for a
size exception in the inclusion request instead, and say why: one APK per release keeps
Obtainium and the updater simple, and the extra size is the translation model runtime.

If they refuse, per-ABI splits are the next option: an `arm64-v8a` APK drops the other three
Conscrypt copies (about 6 MB), which should bring it under 30 MB. That means several APKs per
release, so it needs the Obtainium `apkFilterRegEx`, an updater that picks its APK by name, and
an IzzyOnDroid `ApkMatch` pattern first. Measure the split APK before proposing it.

### How to submit (maintainer, after a release)

1. Make sure the latest tagged release has its APK attached and the fastlane metadata and
   changelog for its versionCode are on `master`.
2. Open an issue on the IzzyOnDroid maintenance repo on Codeberg
   (https://codeberg.org/IzzyOnDroid/repo) requesting inclusion, linking the repo and the
   releases page.
3. Give the `AllowedAPKSigningKeys` value. They pin our signing certificate and refuse APKs
   signed with any other key:

   ```text
   7f8a843b92561e0fff49d77589f54d95169f6b739fcf235b52d4ca6b8ab71f4a
   ```

4. Say up front: the APK is ~34.5 MB and why (size exception), the non-free components
   (Google Play services Cronet, Cast, ML Kit translation, no trackers), and that the
   updater is off by default.

After inclusion, their updater checks the releases page daily and new tagged releases appear
within about a day.

## F-Droid (main repository)

F-Droid **builds from source** on its own servers and signs with its own key. Upstream Xtra is
already there (`com.github.andreyasadchy.xtra`). The foss version exists for F-Droid: no
Google libraries, no self-updater.

### The build recipe

[`docs/fdroid/com.tzii.thysttv.yml`](fdroid/com.tzii.thysttv.yml) is the draft for
`metadata/com.tzii.thysttv.yml` in [fdroiddata](https://gitlab.com/fdroid/fdroiddata). It:

- builds `gradle: [foss]` from `subdir: app`, so F-Droid runs `assembleFossRelease`;
- deletes the four `"fullImplementation"(...)` lines in a `prebuild` step. Foss never uses
  them, but F-Droid's scanner reads `build.gradle.kts` and may reject the non-free
  coordinates even when they belong to another flavor;
- installs JDK 21 with `sudo` because the build sets `jvmToolchain(21)`. Drop that step if the
  build server already defaults to JDK 21;
- checks for updates with `UpdateCheckMode: Tags ^v\d+\.\d+\.\d+$` so `debug-*` tags are
  ignored, and adds new builds itself with `AutoUpdateMode: Version`. F-Droid reads
  `versionCode` and `versionName` from `app/build.gradle.kts` at the tag.

The first build must be the **first release tag that contains the foss flavor** (after
1.7.1). Fill in its `versionName`, `versionCode` and `commit` before opening the merge
request.

The local check that the prebuild leaves a working build: a clean checkout of `master`, the
`sed` from the recipe, then `assembleFossRelease` with no signing keys. It produces an
unsigned foss APK that passes `scripts/check-foss-build.sh`.

### Anti-features

Expect what Xtra has, with the same reasons:

- `NonFreeNet`: the app is a client for Twitch, a non-free network service. It also loads
  emotes from BetterTTV, FrankerFaceZ and 7TV.
- `Tracking`: the optional stream proxy setting is off by default, but its prefilled URL
  points at TTV.lol, the reason F-Droid lists `Tracking` for Xtra. Dropping the prefilled
  URL would remove the reason; that is a separate app change.

F-Droid's reviewers decide the final list. The draft lists both so the merge request
starts from Xtra's precedent.

### Metadata

F-Droid and IzzyOnDroid both read `fastlane/metadata/android/en-US`. The description is
shared, so it must not promise full-only features without saying so. The feature list calls
the updater "in the GitHub build" for that reason, and doesn't list translation or Cast.
F-Droid shows `changelogs/<versionCode>.txt` for each build.

### How to submit (maintainer, after the first release with foss)

1. Fork fdroiddata on GitLab and copy the draft to `metadata/com.tzii.thysttv.yml` with the
   first build filled in.
2. Run `fdroid readmeta`, `fdroid rewritemeta com.tzii.thysttv`, `fdroid lint
   com.tzii.thysttv` and, if possible, `fdroid build -v -l com.tzii.thysttv` (fdroiddata's
   CI runs the same checks on the merge request).
3. Open the merge request. Mention that it is a fork of Xtra with a different package name,
   that the foss flavor exists for F-Droid, and that the GitHub build is signed differently.

## Droid-ify, Neo Store and other F-Droid clients

Nothing extra to do: these clients read F-Droid-format repos. Once ThystTV is on IzzyOnDroid,
Droid-ify and Neo Store users get the full version by enabling the IzzyOnDroid repo (bundled
in both); once it is on F-Droid, they get the foss version from the main repo. Add a line to
the README install section when each one is live, with the reinstall warning above.

## Release checklist additions (any channel)

- Commit `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt` **before** creating
  the tag. F-Droid and IzzyOnDroid both read it from the tagged commit.
- Keep the changelog text true for both versions: name full-only features as full-only.
- Keep `docs/APK_VERIFICATION.md` checksum table updated per release.
- Never change the release signing key silently (see APK_VERIFICATION).
- Publish every `debug-*` test release as a pre-release (see Obtainium above).
- Never move or reuse a `v*` tag. F-Droid builds from the tag, and the rulesets forbid it
  anyway.
