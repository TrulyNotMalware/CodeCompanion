<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-28 | Updated: 2026-12-23 -->

# domain/command/context (test)

## Purpose
One spec per `CommandContext` — the unit that turns a parsed command or interaction into
`CommandIntent`s and `OutboundMessage`s on an `IntentQueue`. Covers both main packages
`command/entity/context/` (plain contexts) and `command/entity/context/form/` (modal-backed contexts,
shown as `form.` below). Every spec constructs the context directly, feeds it a fixture-built input,
and asserts on the queue; no transport, no Slack payloads.

## Key Files
All specs are Kotest `BehaviorSpec`s.

| File | Description |
|------|-------------|
| `AbstractCommandContextTest.kt` | Two spec classes (`AbstractCommandContextTest`, `AbstractReactionCommandContextTest`) that pin the base contracts via anonymous subclasses: default `runCommand()` returns `CommandOutput.empty()`, `runCommand` stays `open` (guards against dropping the keyword), `ReactionContext.interactionSuccessResponse` enqueues a `ReplaceMessage` on the reply handle and returns either the default success or the supplied `results`. It is a contract test, not a base class — nothing extends it |
| `MeetingFormSubmissionTest.kt` | `form.RequestMeetingContext.handleInteraction` on form fields built with `usersField`, `toggleField`, `timePickerField`: notice checkbox selected → one `Approval` (MEETING_APPROVAL_REQUEST, meeting title and reason) per participant, unselected → none; the built `RequestMeetingContextResult.meeting` carries `endAt` from the second TIME field or `startAt + 1h`, default title and reason for blank text, and no host in `memberIdSnapshot()`; a past start → the "*future*" ephemeral; a host-only user list → "Select participants". The minute-precision boundary, with `now` passed to the context: the next minute picked at `12:00:59.999` is created at that minute; the current minute picked at `12:00:00` or at `12:00:00.001` → the "*future*" ephemeral (without the context check it would be `meeting start time: must be after …`). `MeetingFormInput.toMeeting(now = TEST_NOW)` with a start equal to `TEST_NOW`, with and without an end time, throws `ValidationExceptionWithName` on `meeting start time` only, so both branches must build through `Meeting.schedule`. Dates come from `TEST_NOW` |
| `AddParticipantContextTest.kt` | `form.AddParticipantContext`: "Add participant" click → `OpenModal(ModalForm.AddParticipant)` with trigger, `meetingUid` from `routingExtras[0]`, requester, channel and `listHandle` = the click's reply handle; malformed uid → success with no effects |
| `RemoveParticipantContextTest.kt` | The same cases for `form.RemoveParticipantContext` → `OpenModal(ModalForm.RemoveParticipant)` |
| `CancelMeetingContextTest.kt` | `form.CancelMeetingContext`: a list-row Cancel click with a reply handle → exactly one `CancelMeeting(meetingUid, actor, listHandle = that handle)`; a blank reply handle → `listHandle = null`; a malformed uid → no intent; each case answers Slack with success |
| `AgentChatContextTest.kt` | `AgentChatContext`: `PIPELINE` / `AGENT_CONVERSE`; `CommandIntent.AgentConverse` carries prompt, `threadId` (nullable), requester and channel names; a blank prompt, of spaces, of only a NEL (U+0085) or of only zero-width characters (U+200B, U+FEFF), → failed output plus an `Ephemeral` with `EMPTY_PROMPT_MESSAGE` |
| `ApprovalCallbackContextTest.kt` | `form.ApprovalCallbackContext`: one `OutboundMessage.Approval` per participant, empty set is a vacuous success, custom `ApprovalContents` (via `createApprovalContents`) vs the default |
| `EmptyContextTest.kt` | `EmptyContext`: `SIMPLE` / `NOTHING`, `CommandOutput.empty()` (checked with `dto.isEmpty()`), no effects |
| `MeetingApprovalResponseContextTest.kt` | `form.MeetingApprovalResponseContext`: APPROVE → `MeetingAttendanceUpdate(true, ATTENDING)` + `ReplaceMessage` "You accepted the meeting invitation."; DECLINE → `OpenModal(ModalForm.DeclineReason)` first (title from `routingExtras[0]`, origin notice from `message`), a provisional `MeetingAttendanceUpdate(OTHER)`, and **no** `ReplaceMessage`; regression case proving a button-only payload never triggers "Select participants". Uses `applyButtonField`, `rejectButtonField` |
| `MeetingContextTest.kt` | `form.RequestMeetingContext` built with `now = TEST_NOW`, the largest spec. `NONE` → `ChannelMessage(MeetingRequest)` with the `channelRefusedNotice` fallback; `LIST` with no / blank / each valid / unknown / too-many options → `MeetingListRequest` window per `MeetingListRange` (exactly `dateRange(now = TEST_NOW)`) or an `Ephemeral` usage hint (`recipient` must stay `null`; the unknown-range hint carries its `directFallbackOf` copy); form submission: happy path, explicit end time, same start/end ("End time must be after start time."), no end time (entity default), reject button ("Meeting request canceled."), no participants ("Select participants"), over-long title (message rendered from the `Meeting` entity's own validation). Uses `plainTextField`, `datePickerField`, `timePickerField`, `multiUsersField`, `MeetingFormInput.DATE_PATTERN` / `SIMPLE_TIME_PATTERN` |
| `ParsedSubmissionsTest.kt` | The per-variant `*Parsed.from` factories (Phase 11): add- and remove-participant and reschedule pass the submission's `listHandle` through unchanged (`null` stays `null`); uid/date/start/end time rejection, a past reschedule start and an end not after the start still parse (the application service answers them), a blank or invisible-only title and a blank end → `null`, actor fallback for blank routing tokens, `RejectReason` coercion, blank-OTHER detail surviving as `""`, an OTHER note of exactly `MAX_DETAIL_LENGTH` kept and one longer dropped with `detailTooLong` and the "not saved" notice (measured in code points: 255 emoji kept, 256 dropped; a long non-OTHER detail is ignored, not flagged), a note with `< > &` kept raw in `reasonDetail` but escaped in `noticeSummaryMarkdown()`, `NoticeTarget.of` partial routing → `None`, standup-setup defaults (an unparsable or out-of-range cutoff → `null`, blank → 120, 1 and 1440 accepted), CVE parsers never rejecting; the standup answer parse maps a channel without ts to `StandupAnswerConfirmation.Ephemeral(channel)` and a blank channel to `None` |
| `NoticeContextTest.kt` | `NoticeContext`: `OutboundMessage.Notice` with `UserRef` mentions and space-joined command text; empty inputs still succeed |
| `ReplaceMessageContextTest.kt` | `ReplaceMessageContext`: `SIMPLE` / `REPLACE_TEXT`; both `runCommand` and `handleInteraction` enqueue a `ReplaceMessage` on the reply handle |
| `RescheduleMeetingContextTest.kt` | `form.RescheduleMeetingContext`: click → `OpenModal(ModalForm.Reschedule)` with `listHandle` = the click's reply handle; a blank reply handle → the modal still opens with `listHandle = null`; `routingExtras` `[uid, "2026-11-03T10:00"]` → `currentStartAt` 2026-11-03T10:00, `[uid]` (a button from an earlier release) and `[uid, "garbage"]` → the modal still opens with `currentStartAt = null`; `[uid, start, end, title]` → all three current values, and a missing or blank end or title → `currentEndAt = null` / `currentTitle = ""`; malformed uid → no effects |
| `StandupSlashContextTest.kt` | `form.StandupSlashContext` (every requester ephemeral is asserted to carry its `directFallbackOf` copy for `TEST_USER_ID`): metadata stays `PIPELINE` / `STANDUP_SETUP_REQUEST` for every sub-command; `SETUP` → `OpenModal(ModalForm.StandupSetup)` on the trigger with requester and command channel; `LIST` → only `ListStandupRoutines`; `STOP` with options `["Daily", "", "Sync"]` → `StopStandupRoutine("Daily Sync")`; options `["  Daily ", "Sync\t"]` → `StopStandupRoutine("Daily Sync")` (`Routine.normalizeName`); `STOP` with blank options → `ok = false` and one `Ephemeral` "Usage: `/standup stop <routine-name>`" to `recipient = UserRef(TEST_USER_ID)`; `ANSWER`: no candidates → requester-only "No standup is collecting your answer in this channel right now." and success; one candidate → `OpenModal(StandupFill)` on the slash trigger with a blank-ts origin notice; several without a name → failed with the escaped open names and usage; a name (`"  retro", "", "&", "PLANNING "`) matches case-insensitively after normalization; an unknown name → failed with the escaped echo, no modal |
| `StandupFillContextTest.kt` | `form.StandupFillContext`: Fill click with `routingExtras = [sessionUid, routineUid]` → `OpenModal(ModalForm.StandupFill)` carrying the origin notice ref and no skip; Skip click (`REJECT`) → exactly one `RecordStandupSkip` for the actor with `UpdateNotice` on the DM prompt and no `OpenModal`; malformed extras → no intents, for either button |
| `SubmissionContextsTest.kt` | All eight `Submission` leaves plus `IgnoredSubmissionContext`: each holds an already-parsed model and `accept` translates it into effects (persistence before UI for decline, a standup answer with responses yielding `RecordStandupAnswer(notice = the Update target)` and no `UpdateMessage`, a dropped over-long note recorded as `OTHER` without detail and announced in the notice, standup empty-answer notice update, empty CVE key lists); Ignored returns success with an empty queue; a standup answer with an `Ephemeral` confirmation carries it on the intent (and records nothing for empty answers) |
| `TextResponseContextTest.kt` | `TextResponseContext`: `Ephemeral(Text)` in the command channel to `UserRef(publisherId)`, no headline, `detailType` null |

## For AI Agents

### Working In This Directory
- Every new `CommandContext` in main gets a spec here, named `<Context>Test.kt`, in this package
  regardless of whether main puts it in `context/` or `context/form/`.
- Honour the graceful-degradation contract the modal flows share: malformed routing data or uuid
  → `result.ok == true` **and** an empty queue. Slack must still get a 200 so the modal closes; the
  absence of intents is the signal. Since Phase 11 rejection happens in the `*Parsed.from` factories
  (`ParsedSubmissionsTest`) and routing to `IgnoredSubmissionContext` in `../parsers/SubmissionRouterTest`;
  leaves no longer see malformed input.
- When persistence and UI effects are both emitted, assert their order with `indexOfFirst` as
  `SubmissionContextsTest` (decline) and `MeetingApprovalResponseContextTest` do — the resolver
  processes the queue in order and the tests are the only place that order is written down.
- Constructor signatures differ between contexts (`commandBasicInfo` vs `basicInfo`, extra ctor args
  such as `prompt`, `replyHandle`, `participants`); check the class before copying a sibling spec.
- The user-facing strings asserted here are the contract; change them in main and here together.

### Testing Requirements
```bash
./gradlew :domain:test --tests 'dev.notypie.domain.command.context.*'
./gradlew :domain:test --tests 'dev.notypie.domain.command.context.MeetingContextTest'
```

### Common Patterns
- Setup: `createIntentQueue()` per `given`, `createCommandBasicInfo()`, then either `runCommand()` or
  `handleInteraction(interaction = createInboundInteraction(detailType = ..., action = approveAction(),
  submission = InboundSubmission.X(...)))`. Build `AddParticipant` / `RescheduleMeeting` submissions with
  `createAddParticipantSubmission(...)` / `createRescheduleMeetingSubmission(...)`, overriding only the fields the
  case exercises.
- Assertion: `intentQueue.snapshot()` (non-destructive) or `drainSnapshot()` (clears), then
  `filterIsInstance<CommandIntent.X>().single()` or `shouldBeInstanceOf<OutboundMessage.X>()`.
- Metadata checks (`context.commandDetailType`) sit in their own `when`.
- Fixtures used: `createCommandBasicInfo`, `createIntentQueue`, `createInboundInteraction`,
  `approveAction`, `rejectAction`, `applyButtonField`, `rejectButtonField`, `plainTextField`,
  `datePickerField`, `timePickerField`, `multiUsersField`, `createApprovalContents`,
  `createMentionInboundCommand`, `createAddParticipantSubmission`, `createRescheduleMeetingSubmission`,
  `dto.isEmpty`, and the `TEST_*` constants (`TEST_LIST_HANDLE` for a list message's reply handle).

## Dependencies

### Internal
- `dev.notypie.domain.command.entity.context.*` and `.form.*` (classes under test);
  `command.intent.CommandIntent`; `command.outbound.{OutboundMessage, MessageContent, ModalForm, UserRef}`;
  `command.inbound.{InboundSubmission, InboundActor, TriggerHandle, MessageHandle}`;
  `command.entity.slash.{MeetingListRange, MeetingSubCommandDefinition}`; `meet.entity.{Meeting, RejectReason}`.
- `testFixtures` — `command/*Creator.kt`, `dto/Utils.kt`, `Constants.kt`.

### External
- Kotest (`BehaviorSpec`, core + collections + types matchers), `java.time`, `java.util.UUID`.

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
