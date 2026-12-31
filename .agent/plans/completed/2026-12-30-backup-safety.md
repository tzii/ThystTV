# Validate settings and snapshots before replacing backups

## Goal

Reject invalid preferences, partial provider listings and incomplete database checkpoints before changing user data.

## Non-goals

Keep the existing backup format, database version, proxy settings and separate account store.

## Current context

The XML reader accepted foreign maps and incompatible value types. A legacy settings restore could clear a signed-in account on the next launch. An ambiguous directory listing or incomplete WAL checkpoint could yield an unusable backup.

## Files likely involved

- `ui/settings/PreferencesBackup.kt`, `BackupSettingsSchema.kt`, `SettingsViewModel.kt`
- The pre-version-8 account migration in `ui/main/MainActivity.kt`
- `PreferencesBackupTest.kt` and `SettingsViewModelRestoreTest.kt`

## Risks

High. Some very small legacy exports may contain too few recognized settings. Provider failures must preserve the previous pair. Continue to treat exported proxy credentials and headers as private.

## Human approval

Local implementation and verification approved after the audit. Use synthetic data only.

## Implementation steps

1. Check settings types, structure and identity. Strip legacy account entries at import and avoid empty account migrations.
2. Bind writes to the original document lookup. Reject ambiguous, loading and incomplete results.
3. Check all three TRUNCATE checkpoint fields, take the writer lock and verify an empty WAL before copying the database.

## Verification

- [ ] Assemble and test both debug flavors separately, run Full debug lint and assemble unsigned Full release.
- [ ] Human QA required for two consecutive backups on local and cloud providers, interrupted writes, rollback and legacy restore while signed in.
- [ ] While signed in, restore settings with different client IDs and with missing client IDs. Check the same account survives a cold launch and successful validation.
- [ ] Check a foreign map and an invalid portrait or landscape count with a valid database selected. Both live stores must stay unchanged.
- [ ] Interrupt cloud reads and writes, including rollback. Check the old pair or the retained private recovery copy. Back up during active writes and check the restored database has a consistent generation.

No human QA has been performed.

## Progress log

- 2026-12-30. Added validation, migration safeguards and synthetic failure tests in the isolated checkout.
- 2026-12-31. Preserve active clients, reject malformed or foreign settings, verify provider snapshots and rollback, and guard database copying against concurrent writes.

## Decisions

Require two recognized settings including an app-specific key, even for versionless files. Preserve the active login's client IDs, redirects and integrity settings, including implicit defaults. Unknown settings stay compatible.

Verify the original document size or compare a second read if the provider omits it. Compare published and rolled-back files byte for byte before dropping recovery copies. A provider returning the same incomplete stream twice without a reported length cannot be distinguished from a shorter file.

The snapshot holds SQLite's writer transaction only during the local copy. Reject a raced commit that leaves WAL pages after checkpointing. Room validation and remote provider operations run after releasing the lock.

## Final PR summary draft

Protect local settings and backup files when a selection, folder lookup or database checkpoint is incomplete. Exercise real cloud providers before release.
