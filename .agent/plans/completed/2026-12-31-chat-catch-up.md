# Sender highlights and Missed chat

## Goal
Toggle a sender from their message and find mentions and highlights in the current chat, with adjacent lines.

## Non-goals
No chat archive, change to playback, new account permissions or release work.

## Current context
ChatMessageStore holds the rows released by live delay or replay. The adapter paints highlights at bind time. Moderation can remove saved messages while leaving rows in the transcript.

## Files likely involved
ChatMessageMatcher, ChatAdapter, MessageClickedDialog, ChatFragment, ChatViewModel, chat layouts and tests under app/src.

## Risks
Medium. Guard against spoilers, stale deleted text, duplicated history, list churn and losing remote focus.

## Human approval
No additional approval for this reversible shared chat UI and local matching change.

## Implementation steps
1. Edit only exact logins and refresh the adapter immediately.
2. Project matches and context from the current retained rows, honoring moderation and the rewind clock.
3. Fit the sheet to the chat pane, handle remote navigation and test both flavors.

## Verification
- [x] Assembled Full and FOSS debug in separate runs. All 2,097 Full tests and 2,076 FOSS tests passed.
- [x] Both lint runs passed with warnings. The sheet background absorbs touch events and deliberately stays out of the keyboard focus order. Close and individual messages take focus.
- [x] Checked the FOSS dependency report, DEX, native libraries and manifest. Updater contracts passed. Site and release tests passed with two platform skips on Windows.
- [x] Inspected the compact, portrait and landscape native renders.
- [ ] Human QA on phone, foldable and TV with a real live stream and replay.

## Progress log
- 2026-12-31 — Traced live, delayed, history, replay and moderation paths.

- 2026-12-31 — Added sender editing, moderation handling, the pane and remote navigation. Added tests for store updates, context, focus and size changes.

- 2026-12-31 — Fixed a binding name collision. Moved remote checks into the attached TV activity fixture after an unattached touch-mode view rejected focus. Verified the player-to-chat path and Back. Updated to the current master and addressed lint findings before final checks.

- 2026-12-31 — Follow up on Back handling. Close the channel sheet on page pause and keep the player's existing callback when it is already expanded. Verify both orderings in the TV fixture and run both flavors and lint in CI. Check tab changes and the playback notification on device.

## Decisions
Derive the count from the current session instead of saving a second chat history. Keep matching and UI shared across flavors.

## Result
Toggle sender highlights and read retained matches in chat. Check deletion, replay, focus and compact layouts. Real device coverage remains separate.
