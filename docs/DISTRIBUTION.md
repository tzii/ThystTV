# Distribution

Where ThystTV is published, which version each channel gets, and what each one needs from us.
Checked against the IzzyOnDroid inclusion policy and the F-Droid build metadata reference on
2026-11-30.

## Two versions, one package name

The app builds in two versions (Gradle product flavors). Both use the package name
`com.tzii.thysttv`.

| | `full` | `foss` |
|---|---|---|
| Features | Everything, including chat translation (ML Kit), Google Cast, Cronet from Google Play services and the in-app updater | Everything else. No translation, no Cast button, no updater. Both versions use OkHttp by default; the Cronet choice in the debug network setting needs Google Play services, so foss offers only OkHttp and, on devices that have it, Android's HttpEngine |
| Google libraries | Yes | None. CI fails if one reaches it (`scripts/check-foss-build.sh`) |
| Built and signed by | Our release workflow, with the official ThystTV key | F-Droid, with F-Droid's key |
| Release APK size | ~34.5 MB (1.7.1 is 34.6 MB) | ~15.3 MB |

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
means uninstalling first, which deletes the app's data. Settings → "Backup settings and data"
saves the settings and the database (watch history, stats, follows, download list) to a folder,
and "Restore settings and data" brings them back after the reinstall. Downloaded videos stored
in the app's own storage are not part of the backup and are lost.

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
| No dependency-info block in the APK signing block (IzzyOnDroid's scanner reports it; not a policy rule) | ✅ `dependenciesInfo` is off |
| Self-updater: no downloads without explicit, opt-in consent | ✅ `update_check_enabled` defaults to `false`; installs need the user to confirm. The "Check for updates on startup" switch has no summary saying where APKs come from, which a reviewer may ask for |
| Fastlane metadata in the repo | ✅ `fastlane/metadata/android/en-US` |
| Per-release changelog `changelogs/<versionCode>.txt` | ✅ committed before each tag |
| APK size: "up to 30 megabytes per app" | ⚠️ ~34.5 MB, see below |
| No proprietary components, except ones essential to core functionality; no trackers | ⚠️ Google Play services Cronet, Cast and ML Kit are non-free. They are not trackers, but they are optional (foss runs without them), so expect pushback and the `NonFreeComp` anti-feature at best |
| AI policy: apps "fully or in part created by generative AI tools" are refused, and the code "should be free of it"; lack of transparency can lead to rejection | ⚠️ **Maintainer's decision before any request.** This repo documents agent-assisted development openly (`AGENTS.md`, `.agent/`, review lanes), so a request should state it up front. See "How to submit" |

### Size

IzzyOnDroid reserves "up to 30 megabytes per app" and keeps up to three versions only when
they fit in that budget. Its inclusion page says it cannot currently accept APKs over 30 MB, so
the full APK (about 34.5 MB) needs an exception and would leave room for one version only. The
largest part is ML Kit's arm64 translation library (16.4 MB uncompressed); its
x86, x86_64 and armeabi-v7a copies are already stripped, because ML Kit translation only runs
on arm64. Conscrypt's native library is the other large part, about 2 MB for each of the four
ABIs.

The foss version doesn't solve this for IzzyOnDroid: it would need a second APK on each
release, signed by us, and IzzyOnDroid would ship it instead of the GitHub file. Ask for a
size exception in the inclusion request instead, and say why: one APK per release keeps
Obtainium and the updater simple, and the extra size is ML Kit's arm64 native libraries (the language models themselves download on demand).

If they refuse, per-ABI splits are the next option: an `arm64-v8a` APK drops the other three
Conscrypt copies (about 6 MB), which should bring it under 30 MB. That means several APKs per
release, so it needs the Obtainium `apkFilterRegEx`, an updater that picks its APK by name, and
an IzzyOnDroid `ApkMatch` pattern first. Measure the split APK before proposing it.

### How to submit (maintainer, after a release)

1. Decide whether to apply at all given the AI policy above. If yes, say in the request how
   generative AI tools are used in this project; IzzyOnDroid treats discovered lack of
   transparency as grounds for rejection.
2. Make sure the latest tagged release has its APK attached and the fastlane metadata and
   changelog for its versionCode are on `master`.
3. Open an inclusion request in the IzzyOnDroid issue tracker on Codeberg
   (https://codeberg.org/IzzyOnDroid/repodata/issues), linking the repo and the
   releases page.
4. Give the `AllowedAPKSigningKeys` value. They pin our signing certificate and refuse APKs
   signed with any other key:

   ```text
   7f8a843b92561e0fff49d77589f54d95169f6b739fcf235b52d4ca6b8ab71f4a
   ```

5. Say up front: the APK is ~34.5 MB and why (size exception), the non-free components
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
- checks for updates with `UpdateCheckMode: Tags ^v\d+\.\d+\.\d+$` so `debug-*` tags are
  ignored, and adds new builds itself with `AutoUpdateMode: Version`;
- reads `versionCode` and `versionName` at each tag through `UpdateCheckData`. fdroidserver's
  own Gradle parsing looks for an `id("com.android.application")` or `apply plugin:` line,
  and this build declares the plugin as `alias(libs.plugins.android.application)`, so the
  recipe names the file and the two patterns instead.

It needs no `prebuild` or `sudo` steps:

- F-Droid's scanner only checks the dependency lines of the flavor it builds (`foss`,
  plus plain `implementation`), so the four `"fullImplementation"(...)` lines aren't flagged.
  If a scan does flag them, add `prebuild: sed -i -e '/"fullImplementation"/d'
  build.gradle.kts`; foss builds the same without them. Leave `gradle/libs.versions.toml`
  alone: the scanner checks catalog entries only through the dependency lines it scans, and
  deleting the `media3-cast` entry while a line still uses `libs.media3.cast` breaks the build.
- The build sets `jvmToolchain(21)` and Gradle may not download a JDK on the build server.
  The current server image (Debian trixie) installs JDK 21 by default. If the build reports a
  missing toolchain, add a `sudo` step that installs `openjdk-21-jdk-headless`.

The first build must be the **first release tag that contains the foss flavor** (after
1.7.1). Fill in its `versionName`, `versionCode` and `commit` before opening the merge
request.

Local check: a clean checkout of `master` built with `assembleFossRelease` and no signing
keys, also with the fallback `sed` applied, produces an unsigned 15.3 MB foss APK that passes
`scripts/check-foss-build.sh`.

### Anti-features

Xtra's entry lists `NonFreeNet` ("Uses TTV.lol API which is not libre. Twitch itself is not
libre.") and `Tracking` ("TTV.lol leaks your Twitch user ID and personal IP to their Russian
proxy."). ThystTV inherits the same proxy setting, so the draft lists both, with reasons that
describe this app:

- `NonFreeNet`: Twitch is a non-free network service, emotes load from BetterTTV,
  FrankerFaceZ and 7TV, and the optional stream proxy uses TTV.lol.
- `Tracking`: the stream proxy switch is off by default, but its URL is prefilled with
  TTV.lol's, so turning it on sends the viewer's IP address and the channel being watched to
  that service.

F-Droid's reviewers decide the final list. Removing the prefilled URL would weaken the case
for `Tracking`, but that is a separate app change and not guaranteed to drop the flag.

### Metadata

F-Droid and IzzyOnDroid both read `fastlane/metadata/android/en-US` from the tagged commit,
so the description can't promise full-only features without saying so. The feature list
names the updater as part of the APK on GitHub Releases (what Obtainium and IzzyOnDroid
install), and doesn't list translation or Cast. F-Droid also reads per-flavor metadata from
`app/src/foss/fastlane/metadata/android/`, so a foss-only description is possible later;
IzzyOnDroid reads only the root folder. F-Droid shows `changelogs/<versionCode>.txt` for each
build.

### How to submit (maintainer, after the first release with foss)

1. Fork fdroiddata on GitLab and copy the draft to `metadata/com.tzii.thysttv.yml` with the
   first build filled in.
2. Run `fdroid readmeta`, `fdroid rewritemeta com.tzii.thysttv`, `fdroid lint
   com.tzii.thysttv` and, if possible, `fdroid build -v -l com.tzii.thysttv` (fdroiddata's
   CI runs the same checks on the merge request). `fdroid build` also runs the scanner.
   Then run `fdroid checkupdates -v --allow-dirty com.tzii.thysttv`: it should log the app
   as up to date (a debug message, hence `-v`), which shows that `UpdateCheckMode` and
   `UpdateCheckData` read the tag. With `UpdateCheckMode: Tags`, `AutoUpdateMode: Version`
   fills in each new build's `commit` from the tag it found (resolved to the commit hash), so
   it needs no pattern; a `Version v%v` pattern would be ignored. New builds copy the last
   one, so check that they keep `subdir: app` and `gradle: [foss]`.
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
