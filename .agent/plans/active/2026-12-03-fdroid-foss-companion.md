# F-Droid FOSS companion for ThystTV 1.7.2

## Goal

Provide F-Droid with a public, officially signed FOSS APK from the exact `v1.7.2` source so it can verify its independent build for !60245.

## Non-goals

App code, the Full release pipeline, and APK selection in the updater are outside scope.

## Current context

The source is `6b36fb4ef530afc0be27ea1b5bf56f4a80cc0fe6` (`com.tzii.thysttv`, version 1.7.2, code 21). The official signing key is available to GitHub Actions. Full selects the first APK on `/releases/latest`. A `foss-v1.7.2` prerelease provides a public asset URL outside the stable updater and the protected `v*` tag rules.

## Files likely involved

- `.github/workflows/foss-companion.yml`
- `docs/DISTRIBUTION.md`
- `docs/fdroid/com.tzii.thysttv.yml`
- `metadata/com.tzii.thysttv.yml` in fdroiddata !60245

## Risks

Risk level is high because the companion carries the official signing identity. Full and FOSS can replace each other on a compatible version code. F-Droid can distribute the reference APK only after its independent rebuild matches. Keeping the key in a separate signing job limits credential access to the APK signing step.

## Human approval

The maintainer approved use of the existing signing identity, a separate `foss-v1.7.2` prerelease and the recipe update.

## Implementation steps

1. Review and land a dispatch-only workflow on protected master.
2. Build from the pinned source, check the FOSS dependencies and sign in a separate job. Verify the package, version and official certificate.
3. Publish the exact APK and checksum as the FOSS prerelease. Verify public download and latest stable assets.
4. Update the F-Droid recipe and check its independent rebuild outcome.

## Verification

- [x] Workflow syntax, release contract tests and diff checks
- [x] Signed Linux build, official certificate and APK checksum
- [x] Public prerelease asset and stable endpoint check
- [x] F-Droid independently verifies against the reference APK ([build job](https://gitlab.com/fdroid/fdroiddata/-/jobs/18639410019))
- [x] GLM 5.4 independent review

Human QA covers clean APK installation, launch and optional Full-to-FOSS replacement on a test device with backed-up data.

## Progress log

- 2026-12-03: Confirmed the source, F-Droid recipe and public stable assets. Prepared the dedicated workflow and metadata changes.
- 2026-12-03: GLM 5.4 reviewed PR #156. Updated the release instructions, reused the official certificate pin, and extended the workflow contract tests. Retrieved the unsigned F-Droid build from job 18606664801 for comparison.
- 2026-12-03: GitHub Actions run 47107845333 built an unsigned APK with the same SHA-256 as F-Droid's unsigned APK, `21c599b37aad2088a758184caeec1579b838ce3733a4866704b7a22b7595f770`. The signing runner already has build-tools 34.0.0, so check the tool by absolute path before running the signing step.
- 2026-12-04: F-Droid verified the published signature. Its reviewer requested canonical signing-key formatting and update detection via `foss-v*` tags. Gemini 4 Neon independently verified both requests.

## Decisions

Use the official key to support switching between flavors. Build and sign in isolated jobs. Use a top-level `Binaries` template so auto-added builds resolve the companion for their own version.

## Final PR summary draft

F-Droid verified the official signature on its independent build. The companion prerelease provides the APK, and F-Droid follows the companion tag. Device install QA remains open.
