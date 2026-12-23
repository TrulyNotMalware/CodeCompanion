<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-30 | Updated: 2026-12-23 -->

# domain/command/intent

## Purpose
What a context is allowed to *want*. `CommandIntent` variants describe state changes without naming a
repository or a transport; `IntentQueue` accumulates them (together with `OutboundMessage`s) in
emission order until the application layer drains the command.

## Key Files
| File | Description |
|------|-------------|
| `CommandIntent.kt` | `sealed class`: `MeetingListRequest`, `MeetingAttendanceUpdate`, `CancelMeeting`, `RescheduleMeeting`, `AddParticipant`, `RemoveParticipant` (the last four carry `listHandle: ResponseReplaceHandle?`, the `/meetup list` message to close once the write succeeds; `null` when the action did not come from a list row or its modal predates the field; `RescheduleMeeting` also has `newStartAt`, `newEndAt?` and `newTitle?`, where `null` = unchanged), `StatusReport`, `AgentUsageReport(days)` (companion `DEFAULT_DAYS = 7`, `MAX_DAYS = 90`, `DAYS_RANGE = 1..MAX_DAYS` — the one place the window bounds live, read by `AppMentionContextParser` and the MCP tool `get_ai_usage`), `GrantRole`, `RevokeRole`, `ListRoles`, `AgentConverse`, `RecordStandupAnswer` (with `confirmation: StandupAnswerConfirmation` — the sealed type at the bottom of the file: `UpdateNotice(ref)` the DM prompt to collapse once the outcome is known, `Ephemeral(channel)` an ephemeral confirmation when there is no prompt, `None`), `RecordStandupSkip(sessionUid, userId, confirmation)` (the prompt's Skip button; the same confirmation type), `CreateStandupRoutine`, `ListStandupRoutines`, `StopStandupRoutine(routineName)`, `CveSubscribe`, `CveUnsubscribe`, `CveListSubscriptions`, `CveLatest`, `CveListTopics`, `CveSetTopicActive`, `CveRetryDeadLetters`, `CveRetryDeadLetter`, `Nothing`; `CalendarConnect(userId)`, `CalendarDisconnect(userId)`, `CalendarStatus(userId)` (from `/calendar …`, resolved to one `CalendarConnectionRequestEvent` each) |
| `IntentQueue.kt` | Marker interface `CommandEffect`, implemented by `CommandIntent` and `outbound/OutboundMessage` (not `sealed` because the two implementors live in different packages); `IntentQueue` (`offer`, `snapshot`, `drainSnapshot`, `clear` — drops pending effects without reading them, used by `Command`'s slash-failure path —, `isEmpty`, `size`) and `internal DefaultIntentQueue` over an `ArrayDeque`; thread-unsafe by design |

## For AI Agents

### Working In This Directory
- The consumer is `infrastructure/impl/command/SlackIntentResolver.kt`: it maps every variant to a
  `CommandEvent` from `entity/event/Event.kt` and attaches `responseBasicInfo`. Adding a variant means:
  a sealed subclass here, a payload/event pair in `entity/event/`, a resolver branch (the exhaustive
  `when` fails to compile until you add it), and an application listener.
- Intents carry business data only. Channel, app id and idempotency key ride on the command's
  `CommandBasicInfo` and are added by the resolver — do not duplicate them into intent fields.
- Enforcement points, documented here rather than on the variant: host-only checks for `CancelMeeting` /
  `RescheduleMeeting` live in the repository `WHERE` clause, `AddParticipant`'s cap in the application
  service, `MeetingAttendanceUpdate` in a `BEFORE_COMMIT` listener, and `StopStandupRoutine`'s
  creator-or-`ADMINISTRATION` check in `application/service/standup/StandupRoutineOpsService`.
- Order in the queue is the order effects are staged. `MeetingApprovalResponseContext.handleDecline`
  emits `OpenModal` before the provisional intent so `views.open` fires inside the trigger window; do not
  sort or re-group effects when draining.
- `MeetingListRequest` has no default bounds; `RequestMeetingContext` passes them from `MeetingListRange`.
- `CreateStandupRoutine` is the v1 shape: every member gets the single `timezone`, and `cutoffMinutes`
  is a `Long?` (`null` = not a whole number within the `Routine` bounds) that the application converts to the
  entity's `Duration` or rejects.
- `DefaultIntentQueue.drainSnapshot()` copies then clears — that is what `Command.drainIntents()` exposes
  and why a retry after a publish failure does not re-deliver stale effects. `Nothing` is the explicit
  no-op variant for paths that must emit something.

### Testing Requirements
No spec targets the queue in isolation. Context specs assert on the drained effects through the shared
base (`AbstractCommandContextTest` uses the `createIntentQueue()` fixture and `drainSnapshot()`):
```bash
./gradlew :domain:test --tests 'dev.notypie.domain.command.context.*'
```
`CommandTest` covers `drainIntents()`. Intent → event mapping is pinned by
`:infrastructure:test --tests '*SlackIntentResolverTest'`.

### Common Patterns
- `data class` per variant, `data object` for payload-free ones (`StatusReport`, `ListRoles`,
  `ListStandupRoutines`, `CveListTopics`, `CveRetryDeadLetters`, `Nothing`).
- `UUID` business keys (`meetingUid`, `sessionUid`) and `LocalDateTime` for user-facing times.

## Dependencies

### Internal
- `command/authorization/UserRole`, `meet/entity/RejectReason`

### External
`java.time`, `java.util.UUID` only.

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
