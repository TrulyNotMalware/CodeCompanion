<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-30 | Updated: 2026-12-23 -->

# domain/command/entity/context/form

## Purpose
The button- and modal-driven contexts. Each user flow is two contexts: a `*Context` that reacts to a
button (it has a live trigger handle and opens a modal) and a `*SubmissionContext` that executes the
modal's `view_submission`. Since Phase 11 a submission leaf never sees the raw `InboundSubmission`:
`entity/SubmissionRouting.kt` parses the variant through its `*Parsed.from` factory here first and
constructs the leaf with the non-null model, so leaves contain no casts, no nulls, and no fallback
paths. Button contexts extend `ReactionContext`; submission leaves extend `SubmissionContext<M>`.

## Key Files
| File | Description |
|------|-------------|
| `RequestMeetingContext.kt` | `/meetup` and the meeting modal (`MEETING_CREATE_REQUEST`); takes `now: LocalDateTime` (no default, from the command). `runCommand`: `LIST` → `MeetingListRange` parse (`dateRange(now)`) → `CommandIntent.MeetingListRequest` (a bad range → a requester ephemeral with `fallback = directFallbackOf(...)`, `Unknown range '…'. Usage: …` with the token echoed through `Command.kt`'s `asEchoedToken()`), `NONE` → a `ChannelMessage(MessageContent.MeetingRequest)` with `fallback = channelRefusedNotice(...)` (the form belongs in the channel, so a refused channel gets the notice only). `handleInteraction`: Deny → "Meeting request canceled."; else `MeetingFormInput.from(...)`, three form checks (participants; a start that is missing or not after `now` → "Make sure to choose a time in the *future* rather than now."; end after start; the optional end time may stay unselected and defaults to start + 1h), `toMeeting(now)` (domain validation rendered as `field: reason` lines), optional notice fan-out via `ApprovalCallbackContext`, returns `RequestMeetingContextResult` |
| `AskSlashContext.kt` | `/ask <question>` (`AGENT_ASK_QUESTION`, `PIPELINE`), built by `slash/AskCommand`; lives here with the other slash contexts. `runCommand`: an `actorRole` without `CommandPermission.AI` → requester-only `Ephemeral` `PERMISSION_DENIED_MESSAGE` and success; a prompt blank on every line (`common/isVisiblyBlank`, so a NEL-only prompt counts, 2026-10-20, and so does one of only zero-width, other `Cf` or non-whitespace control characters, 2026-10-22) → an `Ephemeral` `USAGE_MESSAGE` to the requester and a failed output; else a `ChannelMessage` carrying `MessageContent.AgentQuestion(prompt, requesterName, channelName)` with `fallback = askRefusedNotice(channel, requester, prompt)` (the requester learns the question went unanswered and gets it back quoted). The denial and usage ephemerals go through one `replyToRequester(markdown)` (recipient = the requester, `fallback = directFallbackOf(...)`) |
| `CalendarSlashContext.kt` | `/calendar` (`CALENDAR_CONNECTION`, built by `slash/CalendarCommand` with the raw `subCommands` as `arguments`). `runCommand`: blank tokens dropped, then exactly one token matched case-insensitively (`lowercase()`, locale-invariant) against `connect` / `disconnect` / `status` → `CommandIntent.CalendarConnect` / `CalendarDisconnect` / `CalendarStatus` for `publisherId`; no token, an extra token or an unknown action → a requester-only ephemeral with `fallback = directFallbackOf(...)` (`Usage: /calendar connect \| disconnect \| status` or `Unknown action '…'. Usage: …`, the token echoed through `Command.kt`'s `asEchoedToken()`: clipped to 40 characters plus `…`, backticks turned into `'`, then `escapeMarkup`) and `CommandOutput.fail` |
| `MeetingFormInput.kt` | `internal data class` decoded from the meeting modal: participants = `USERS` field minus publisher; `startAt` = `DATE` + first `TIME`, parsed only (no clock read; the future check is the context's and `Meeting.schedule`'s, both against the same `now`); `endAt` = second `TIME`; title / reason = first two `TEXT` fields with defaults "New Meeting" / "request meeting"; `noticeRequired` = `TOGGLE`; `toMeeting(now)` → `Meeting.schedule` |
| `ParsedSubmissions.kt` | The Phase 11 parse seam: `toUuidOrNull()`, `sealed NoticeTarget` (`None`/`Update`), and one `*Parsed` model per submission variant with a `from(raw, actorId)` factory — the only place a submission may be rejected (`null`). `RescheduleMeetingParsed` / `AddParticipantParsed` / `RemoveParticipantParsed` pass the variant's `listHandle` (already a `ResponseReplaceHandle?`, built by the infrastructure mapper with the blank → `null` rule) through, never a rejection (2026-10-20, `docs/wiki/decisions.md` #50). Standup-setup and the CVE parsers never reject; blank routing tokens fall back to the actor; the blank-OTHER decline detail survives as `""` on purpose. `RescheduleMeetingParsed.from(raw, actorId)` rejects only an unusable uid/date/start time or a non-blank end time that does not parse; a blank title (`isVisiblyBlank`, so invisible characters count as blank) or end time becomes `newTitle` / `newEndAt` = `null` (unchanged, decision #82), and the end takes the start's date. A past start, an end not after the start and an over-long title parse on purpose, because a parse rejection closes the modal with no reply. `MeetingRescheduleService` (application) rejects each of them with an ephemeral |
| `ApprovalCallbackContext.kt` | Fans out one `OutboundMessage.Approval` per participant (`APPROVAL_CALLBACK`); answers one `success` `CommandOutput` (even for an empty participant set) |
| `MeetingApprovalResponseContext.kt` | Accept / Deny buttons on the notice (`MEETING_APPROVAL_REQUEST`). `APPROVE` → `MeetingAttendanceUpdate(isAttending = true)` + "You accepted" reply; `REJECT` → `OpenModal(DeclineReason)` first, then a provisional `MeetingAttendanceUpdate(OTHER)`, no reply |
| `DeclineReasonSubmissionContext.kt` | Decline modal submit (`MEETING_DECLINE_REASON`): parses `RejectReason` (unknown / `ATTENDING` → `OTHER`), detail kept only for `OTHER`; a note longer than `RejectReason.MAX_DETAIL_LENGTH` code points is dropped (`DeclineReasonParsed.detailTooLong`) so the decline still records as `OTHER` instead of failing the column, and the notice appends "_Your note was longer than 255 characters and was not saved._"; the note goes into the notice mrkdwn through `escapeMarkup()` (the stored detail stays raw); queues the final `MeetingAttendanceUpdate` and an `UpdateMessage` on the original notice; an `Ephemeral` notice is treated like `None` (no message to update) |
| `CancelMeetingContext.kt` | Cancel button on `/meetup list` (`CANCEL_MEETING`): `routingExtras[0]` → `CommandIntent.CancelMeeting`, with `listHandle = replaceHandleOrNull(interaction.reply.raw)` (the list message's reply handle, so the application can close the list once the cancel succeeds) |
| `RescheduleMeetingContext.kt` / `RescheduleMeetingSubmissionContext.kt` | Edit button (type `MEETING_RESCHEDULE_REQUEST`) → `OpenModal(Reschedule)` carrying the list's reply handle as `listHandle` (the modal's `private_metadata` ferries it to the submission) and `currentStartAt` = `routingExtras[1]` read with `LocalDateTime.parse` (the meeting's start the button carries; missing on a button rendered by an earlier release, or unparsable → `null`, never `now()` — decision #53), `currentEndAt` = `[2]` read the same way and `currentTitle` = `[3]` (`""` when missing); submit parses `date time` and `date endTime` with `yyyy-MM-dd HH:mm` → `CommandIntent.RescheduleMeeting` with `newStartAt`, `newEndAt?`, `newTitle?` and the parsed `listHandle` |
| `AddParticipantContext.kt` / `AddParticipantSubmissionContext.kt` | Add-participant button → `OpenModal(AddParticipant)` carrying `listHandle` the same way; submit splits the comma-joined user ids → `CommandIntent.AddParticipant` with the parsed `listHandle` |
| `RemoveParticipantContext.kt` / `RemoveParticipantSubmissionContext.kt` | The same pair for the Remove-participant button → `OpenModal(RemoveParticipant)`; submit → `CommandIntent.RemoveParticipant` |
| `StandupSlashContext.kt` / `StandupSetupSubmissionContext.kt` | `/standup` and `/standup setup` → `OpenModal(StandupSetup)`; `/standup list` → `CommandIntent.ListStandupRoutines`; `/standup stop <routine-name>` → `CommandIntent.StopStandupRoutine` with the options space-joined and passed through `Routine.normalizeName`, or, when that name is blank, an `Ephemeral` `STOP_USAGE_MESSAGE` ("Usage: `/standup stop <routine-name>`", the usage in a code span as `HELP_MESSAGE` has it) to `recipient = UserRef(publisherId)` (every `/standup` reply here goes through `replyToRequester`, which adds `fallback = directFallbackOf(...)`), as `TextResponseContext` does, and a failed output. Every branch reports `STANDUP_SETUP_REQUEST`. Submit parses name, `\n`-separated questions, comma-separated members and weekdays, `LocalTime`, cutoff minutes (blank → 120; not a whole number in `Routine.MIN_CUTOFF_MINUTES..MAX_CUTOFF_MINUTES` → `null`, which the setup service answers with a validation error), `ZoneId` (default `Asia/Seoul`) → `CommandIntent.CreateStandupRoutine`. `/standup answer [routine-name]` (`StandupSubCommandDefinition.ANSWER`) works from the preloaded `answerCandidates`: none → `Ephemeral` `NO_COLLECTING_STANDUP_MESSAGE` and success; one candidate (or the one matching the normalized name, case-insensitive) → `OpenModal(StandupFill)` on the slash trigger with a channel-only origin notice (`messageId = ""`); several without a name, or an unknown name → `Ephemeral` usage reply and a failed output; a routine name that matches several candidates (or a no-name call whose candidates all share one name) fails with "Several standups named `X` are open here; use the *Fill in standup* button in your DM." instead of opening the first match; listed names go through `asRoutineNameToken()` (backtick → ', then `escapeMarkup`) |
| `StandupFillContext.kt` / `StandupAnswerSubmissionContext.kt` | "Fill in standup" button (`routingExtras = [sessionUid, routineUid]`) → `OpenModal(StandupFill)` with the origin notice; the prompt's "Skip" button carries the same routing and arrives as a `REJECT` action (`isCanceled()`) → `CommandIntent.RecordStandupSkip(sessionUid, userId = actor, confirmation = UpdateNotice(the DM prompt))` and no modal (the application records the skip and folds the prompt, `docs/wiki/decisions.md` #52); malformed extras stay a silent success for both buttons; submit with answers → `CommandIntent.RecordStandupAnswer(notice = the origin DM prompt)` and no update (only the application knows whether the session still accepted the answer, so it collapses the prompt itself); submit without answers → `UpdateMessage("Standup submitted.")` only; `StandupAnswerParsed.from` maps the routing extras once into `StandupAnswerConfirmation` (`UpdateNotice` with a message ts, `Ephemeral(channel)` for a `/standup answer` modal that has a channel but no ts, `None` without a channel) and the intent carries that value |
| `CveSubscriptionRequestContexts.kt` | `RequestCveSubscribeContext` / `RequestCveUnsubscribeContext` open the topic modals; `RequestCveSubscriptionsContext` queues `CveListSubscriptions` |
| `CveSubscriptionSubmissionContexts.kt` | `CveSubscribeSubmissionContext` / `CveUnsubscribeSubmissionContext` → intents keyed on `interaction.actor.id` |
| `RequestCveLatestContext.kt` | `/latest [topic-key]` → `CommandIntent.CveLatest` (`CVE_LATEST`) |

## For AI Agents

### Working In This Directory
- **Every slash reply built in these contexts sets `fallback`** (B-2, 2026-10-14; application-side producers and the one exception, the `/calendar connect` pointer, are listed in `command/outbound/AGENTS.md`): a slash command may run in a channel the bot has not
  joined, where Slack refuses the post (`not_in_channel`, `no_permission`, …) and the relay then stages the
  `fallback` as a DM. Replies with text use `directFallbackOf(channel, requester, content)`; replies whose
  content belongs in the channel use `channelRefusedNotice` (the bare `/meetup` form) or, for the `/ask` question,
  `askRefusedNotice(channel, requester, prompt)`.
  Mention and interaction replies (`createErrorResponse`, `interactionSuccessResponse`) set none. A new slash
  reply here needs a fallback and a spec that asserts it.
- A `view_submission` carries no channel and no reply handle. Submission contexts therefore never call
  `interactionSuccessResponse`; the modal closing on `200 OK` is the acknowledgement, and the only way
  to touch the originating message is `OutboundMessage.UpdateMessage` with a `MessageRef` that the
  request context ferried through the modal (`ModalForm.*.originNotice` / `channel`).
- Malformed routing is a silent no-op by design: a bad UUID in `routingExtras`, a `submission` of the
  wrong type, a blank date/time, an empty selection — all return `CommandOutput.success` with nothing
  queued. Repositories defend the real invariants (host-only `WHERE`, capacity). Do not turn these into
  errors without changing the modal UX to match.
- Effect order is load-bearing: `MeetingApprovalResponseContext.handleDecline` queues `OpenModal`
  before the provisional intent so `views.open` fires within the trigger's ~3 s window while the
  attendance write happens at `BEFORE_COMMIT`. Keep `OpenModal` first in any button handler.
- `requesterId` / `userId` / `creatorId` fall back to `interaction.actor.id` when the ferried value is
  blank; the actor is always the authority for "who clicked".
- `StandupSetupSubmissionContext` does not validate. `Routine`'s `init` block is the single source of
  truth and runs when `application/service/standup/StandupRoutineSetupService` builds the entity;
  invalid weekday tokens are dropped and unparsable time / timezone fall back to defaults; an unusable cutoff
  is carried as `null` rather than silently replaced by the default.
- `RequestMeetingContext` renders `CodeCompanionRuntimeException.details` from `Meeting` as
  `fieldName: reason` lines in an ephemeral — wording changes to `Meeting` invariants show up in
  `MeetingContextTest`. The start-after-now check runs twice on purpose: the context answers with the future-time
  hint, and `Meeting.schedule` enforces the rule. Both read the one `now` the command carries, so they cannot
  disagree at a minute boundary; without the context check the user would get
  "meeting start time: must be after <now>" (`MeetingFormSubmissionTest` pins the hint).
- `MeetingFormInput` reads the meeting modal positionally by field kind (first / second `TIME`, first
  two `TEXT`), unlike the other flows which use `InboundFieldKeys`. Reordering blocks in that modal
  template breaks parsing silently.
- `ApprovalCallbackContext` only stages the per-participant outbox messages and always answers `success`;
  `RequestMeetingContext` therefore has no "Failed to send notice" branch (deleted 2026-12-04). Delivery failures
  happen later in the relay. If notice delivery ever becomes synchronous, decide retry and idempotency then.
- Routing token layout (`<idempotencyKey>,<DETAIL_TYPE>,<extra...>`) is documented in
  `command/inbound/AGENTS.md`.

### Testing Requirements
```bash
./gradlew :domain:test --tests 'dev.notypie.domain.command.context.*'
```
Specs (all under `domain/src/test/kotlin/dev/notypie/domain/command/context/`): `MeetingContextTest` and
`MeetingFormSubmissionTest` (for `RequestMeetingContext` + `MeetingFormInput`, against `TEST_NOW`), `ApprovalCallbackContextTest`,
`MeetingApprovalResponseContextTest`, `RescheduleMeetingContextTest`, `AddParticipantContextTest`, `RemoveParticipantContextTest`,
`StandupFillContextTest`, `StandupSlashContextTest`, `CancelMeetingContextTest`; the submission side is `ParsedSubmissionsTest` (parse factories) plus
`SubmissionContextsTest` (all eight leaves + `IgnoredSubmissionContext`), with the full path in
`../SubmissionPipelineCharacterizationTest` and routing in `../parsers/SubmissionRouterTest`. Not covered:
`RequestCveLatestContext` and the three `RequestCve*Context`s — add a spec when touching them. Build interactions with
`InboundInteractionInputCreator` (`testFixtures`), extend `AbstractReactionCommandContextTest`.

### Common Patterns
```kotlin
internal data class XxxParsed(...) {
    companion object {
        fun from(raw: InboundSubmission.Xxx, actorId: String): XxxParsed? { ... } // the ONLY null seam
    }
}

internal class XxxSubmissionContext(
    commandBasicInfo: CommandBasicInfo,
    intents: IntentQueue,
    model: XxxParsed,
) : SubmissionContext<XxxParsed>(commandBasicInfo = commandBasicInfo, intents = intents, model = model) {
    override fun parseCommandDetailType(): CommandDetailType = CommandDetailType.XXX_SUBMIT

    override fun accept(model: XxxParsed) {
        addIntent(CommandIntent.Xxx(...))
    }
}
```
- New submission flow: `InboundSubmission` variant + mapper branch, a `*Parsed` model here, the leaf
  above, and a `SubmissionRouter` branch — the exhaustive `when`s and `EnvelopeCastGuardTest` enforce
  the domain wiring (the mapper branch and end-to-end coverage remain manual). Legitimately-absent
  data the leaf must branch on is a sealed variant (`NoticeTarget`); a value that merely passes into
  an existing nullable intent field (decline's `reasonDetail`) is precomputed at the parse seam and
  forwarded without any leaf branching.
- Modal-open contexts read `interaction.trigger.raw` into `ModalOpenHandle` and `interaction.channelId`
  into `ConversationTarget` for the form's private metadata.

## Dependencies

### Internal
- `command/entity/context` (`ReactionContext`), `command/entity/slash` (definitions, `MeetingListRange`,
  `RequestMeetingContextResult`), `command/dto`, `command/dto/modals`, `command/dto/response`,
  `command/inbound`, `command/intent`, `command/outbound`, `common/error`, `meet/entity` (`Meeting`,
  `RejectReason`)

### External
`java.time`, `java.util.UUID` only.

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
