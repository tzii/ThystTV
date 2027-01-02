# VoD chat heatmap, highlights and downloaded chat search

## Goal

Show how busy chat was along the VoD seek bar, list the busiest moments to jump to, and search
the chat of a downloaded recording offline (roadmap A3). Nothing about later parts of a
recording may leak while Spoiler Shield protects it.

## Non-goals

- No extra Twitch requests to fill the curve of an online VoD.
- No stored index, database change, setting or new dependency.
- No change to playback, chat replay timing or the chat file format.
- No search of online replay chat.

## Files

- New: `ui/player/vodheatmap/`, `ui/chat/VodChat*.kt`, their layouts and strings (English, Italian).
- Hooks: `PlayerFragment`, `PlayerMorePopupBinder`, `ChatFragment`, `ChatViewModel`,
  `ChatReplayManager`, `VodTimeBar`.

## Risks

Medium: the seek bar and the chat pane's Back handling are shared with every player session.
The curve is drawn under the existing bar and is absent without chat. The search sheet copies
the Back rules of the Missed sheet.

## Validation

Design, limits and test classes are in `docs/PLAYER.md`, manual steps in `docs/MANUAL_QA.md`
("VoD chat curve, highlights and search").

## Human approval

The pull request stays open for the maintainer's review and device checks.
