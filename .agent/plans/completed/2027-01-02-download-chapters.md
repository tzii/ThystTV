# Chapters of downloaded VoDs for Spoiler Shield

## Goal

Show the chat curve, highlights and full search on downloads that never enter a protected
category. Until now one protected category hid them on every download, because a download only
knew the category it was listed under.

## Non-goals

- No chapter list, seeking by chapter or category label for downloads.
- No tracking of category changes while recording a live stream. Recordings stay protected.
- No button to reveal a protected recording.

## Files

- New: `ui/player/vodheatmap/VodChapters.kt`, `model/ui/VodChapter.kt`, `db/DownloadChaptersMigration.kt`, schema `37.json`.
- Changed: `OfflineVideo`, `VideosDao`, `OfflineRepository`, `GraphQLRepository`, `VideoDownloadWorker`,
  `PlayerViewModel`, `PlayerFragment`.

## Risks

Medium: this is a database migration. It adds one nullable column to `videos`. An older app
version can't open the newer database or restore a backup of it, as with every version change.
Unknown, partial or failed answers from Twitch count as protected, so a mistake hides the curve
rather than leaking it.

## Validation

Design and tests are in `docs/PLAYER.md`, manual steps in `docs/MANUAL_QA.md`
("VoD chat curve, highlights and search").

## Human approval

The pull request stays open for the maintainer's review and device checks. It builds on #233.
