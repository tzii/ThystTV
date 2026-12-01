# Vote in polls and predictions from chat (#129)

## Goal

Signed-in viewers can take part in a channel's poll or prediction from the chat card, without
leaving ThystTV:

1. **Polls:** while a poll is open, its choices are buttons. One tap casts the viewer's free
   vote; the card then shows each choice with a bar and its percentage, with a check on the
   viewer's choice.
2. **Predictions:** while a prediction is open, its outcomes are buttons. Tapping one opens a
   sheet with the viewer's Channel Points balance, amounts 10 / 100 / 1K / custom, and a
   "Predict <amount>" button that spends the points.
3. **Signed out** (or signed in without a web token): the card is the same as today, with a
   "Sign in to vote" button.

Chosen by the maintainer on 2026-12-01 ("Inline in the card") after a survey of other
clients. Ships in 1.7.2.

## Non-goals

- No paid extra poll votes (Channel Points or Bits votes). Only the free vote; when it's used,
  Twitch answers `TOKENS_REQUIRED` and the card says the vote was already cast.
- No reading back of a vote or prediction made elsewhere (the web, another device) before the
  viewer taps. Twitch's answer (`MULTI_CHOICE_VOTE_FORBIDDEN`, `TOKENS_REQUIRED`,
  `MULTIPLE_OUTCOMES`) is shown instead. A read query would need a GQL shape that can't be
  checked here.
- No `predictions-user-v1` subscription, so no "You won N points" result.
- No creating, locking or resolving polls and predictions (moderator tools).
- No Predictions terms acceptance: `MUST_ACCEPT_TOS` says to accept them on twitch.tv.

## Current context

Verified against `184470746`:

- `HermesWebSocket` subscribes to `polls.<channelId>` and `predictions-channel-v1.<channelId>`
  when the Show polls and Show predictions settings are on. `PubSubUtils.onPollUpdate` and
  `onPredictionUpdate` parse them into `Poll` and `Prediction`. `ChatViewModel` feeds
  `ChatCardSlot`s, and `ChatFragment` renders the cards (`fragment_chat.xml`
  `pollLayout`/`predictionLayout`) as joined text.
- `Poll.PollChoice` has no id. The PubSub poll carries `choices[].choice_id` and
  `settings.multi_choice.is_enabled` (twitch4j `PollData`, snake_case). Prediction outcomes
  already have ids.
- The channel points rewards flow (`ChannelPointRewardsRepository`, `ChannelPointRewardsViewModel`,
  `ChannelPointsDialog`, `ChannelPointRewardsSessionProvider`) is the pattern for spending:
  - web token and client id only (or the integrity headers);
  - an isolated OkHttp client with no retries, no redirects and no body logging;
  - 400/401/403/429 refused before the mutation runs;
  - a fresh balance read just before spending;
  - an unconfirmed spend is never replayed.
- GQL inputs, from a 2023 introspection dump (NowaLone/TwitchGQL `generated_schema.graphql`):
  - `voteInPoll(input: VoteInPollInput!) { error { code } }` with `pollID`, `choiceID`,
    `userID`, `voteID`, and optional `tokens: {bits, channelPoints}`.
  - `makePrediction(input: MakePredictionInput!) { error { code maxPointsPerEvent userPointsSpent } prediction { points outcome { id } } }`
    with `eventID`, `outcomeID`, `points`, `transactionID`. Twitch-Channel-Points-Miner-v2
    still sends this input today (persisted query `MakePrediction`).
  - The error code enums are listed in the dump. Notable codes:
    - `DUPLICATE_TRANSACTION` and `VOTE_ID_CONFLICT`: a repeated id;
    - `NOT_ENOUGH_POINTS`;
    - `MAX_POINTS_PER_EVENT`;
    - `MULTIPLE_OUTCOMES`;
    - `MUST_ACCEPT_TOS`;
    - `REGION_LOCKED`;
    - `EVENT_MANAGER`.
- Upstream Xtra has no voting.

## Decisions

- **Free poll vote in one tap**, as approved. Tapping disables every choice at once. Each
  choice keeps one `voteID` per poll, so "Try again" after an unconfirmed vote reuses it, and
  Twitch answers `VOTE_ID_CONFLICT` instead of counting a second vote.
- **Predictions reuse the rewards safety rules:**
  - a fresh balance read (`ChannelPointsContext`) before spending;
  - an amount check against the fresh balance and the 10-point minimum;
  - the exact session must still be current.
- **Unconfirmed predictions:** each spend's `transactionID` is saved, keyed by event, outcome
  and amount, in `SavedStateHandle` before sending. "Try again" reuses it. Twitch then answers
  `DUPLICATE_TRANSACTION` if the first try went through, which the sheet reports as placed.
- **Raw GQL mutations,** like the rewards redemption, so no persisted hash can go stale.
- **One `ChatVotingViewModel`** scoped to the chat fragment holds both the poll vote and the
  prediction state, so the card and the sheet share it. Its state is keyed by poll and event
  id, and dropped when the card shows another id.

## Files likely involved

- `model/chat/Poll.kt`, `util/chat/PubSubUtils.kt`
- New `repository/ChatVotingRepository.kt`, plus a small shared one-shot mutation helper for it
  and `ChannelPointRewardsRepository`
- New `model/gql/chat/ChatVoteResponses.kt`
- New `ui/chat/ChatVotingViewModel.kt`, `ui/chat/PredictionSheet.kt`
  (`BottomSheetDialogFragment`), `res/layout/sheet_prediction.xml`
- `ui/chat/ChatFragment.kt` and `res/layout/fragment_chat.xml` (card buttons, result rows,
  "Sign in to vote")
- `res/values/strings.xml`
- Tests: `PubSubUtilsTest` (or a new poll parse test), `ChatVotingRepositoryTest`,
  `ChatVotingViewModelTest`, the response mapping, and a Robolectric card render test
- Docs: `MANUAL_QA.md`, `AGENT_MAP.md`, `ROADMAP.md` if #129 is listed

## Risks

- **Spending:** a prediction spends Channel Points. Mitigated by the rewards rules above, the
  explicit "Predict <amount>" confirmation and the transaction-id reuse.
- **Undocumented API:** `voteInPoll` is confirmed only by a 2023 schema dump. If Twitch
  changed it, the vote fails with an error and the card says so; nothing else breaks. A live
  check needs a channel running a poll or prediction (Human QA).
- **Integrity:** if Twitch requires an integrity token, the mutation is refused before it runs
  ("failed integrity check"), mapped to "Couldn't vote" (nothing spent), like the rewards.
- **UI:** the cards overlay video in the floating chat and PiP. The buttons must stay
  readable and compact; PiP already hides the cards (`PipChatLayoutTest`).

## Human approval

Design and scope approved by the maintainer on 2026-12-01 (AskUserQuestion "Inline in the
card"). Reviews: Grok 4.7 (xhigh) and GLM 5.4 (max) before merge.

## Implementation steps

1. Parse `choice_id` and `multi_choice` into `Poll` (tests).
2. Shared one-shot mutation helper; `ChatVotingRepository.vote` and `.predict` with request
   bodies and response mapping (tests).
3. `ChatVotingViewModel`: vote and prediction flows, session checks, saved transaction ids
   (tests).
4. Card UI in `ChatFragment`, plus `PredictionSheet` (Robolectric render test).
5. Strings, docs, Human QA; full and foss builds, tests, lint, the foss check.
6. Emulator check on a live channel (reading the cards; voting only with the maintainer's
   go-ahead, since it uses their account and points).
7. Reviews, fixes, PR, merge.

## Verification

- [ ] `./gradlew testFullDebugUnitTest`, then `./gradlew testFossDebugUnitTest`
- [ ] `./gradlew assembleFossDebug` (full is built by its tests and lint)
- [ ] `./gradlew lintFullDebug`
- [ ] `scripts/check-foss-build.sh` on the foss runtime classpath and debug APK

## Progress

- 2026-12-01: plan written; GQL inputs and the PubSub fields checked against public sources.
- 2026-12-01: implemented (`cb9d1d17e` and follow-ups).
  - Both mutations were sent signed out with dummy ids to Twitch GQL. Twitch's query
    validation accepted them: the resolver answered "unauthenticated". A misspelled control
    field failed validation ("Cannot query field"), so the shapes match today's API.
  - The same check showed that Twitch answers an expired or revoked token with an
    `unauthenticated` error before anything runs. It is now a definite refusal with a
    sign-in notice, so it can't leave a prediction unconfirmed.
  - `User.viewablePoll` and `Channel.activePredictionEvents` resolve too. No checked
    channel had an open poll or prediction at the time, so the live card check is still on
    the Human QA list.
  - The unused `poll_choice` and `poll_choice_winner` strings were removed from every
    locale: the result rows replace them.
