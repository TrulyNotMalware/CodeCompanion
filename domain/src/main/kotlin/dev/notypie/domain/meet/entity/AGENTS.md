<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-30 | Updated: 2026-12-23 -->

# domain/meet/entity

## Purpose
The `Meeting` aggregate root with its `Member` value, the `MeetingReminder` row contract for pre-meeting
reminder batches, and the `RejectReason` enum a participant declines with. Invariants are enforced
in `init { validate { ... } }` so the same rules apply whether an instance is built from a Slack modal
or rehydrated from JPA; the one time-dependent creation rule (start after now) lives in `Meeting.schedule`
instead, so a stored meeting whose start has passed still loads.

## Key Files
| File | Description |
|------|-------------|
| `Meeting.kt` | `Meeting(title, publisher, members: Set<String>, reason, startAt, endAt = startAt + 1h, isCanceled = false, meetingUid = random)`; limits `MAX_PARTICIPANTS = 20`, `MAX_TITLE_LENGTH = 20`, `MAX_REASON_LENGTH = 200`; `DEFAULT_DURATION = 1h`, the end of a meeting without one (constructor default, `MeetingFormInput.toMeeting`, `MeetingSchema.toDomainEntity` for a null `end_at`, the calendar sync view); `endAt` after `startAt`; `companion fun schedule(now, title, publisher, members, reason, startAt, endAt)` is the creation path: it first checks `startAt` after the caller's `now` (field `meeting start time`, thrown on its own, before the constructor's rules) and then calls the constructor; `companion fun validateTitle(title)` applies the constructor's title rules (not blank, at most `MAX_TITLE_LENGTH`) to a new title of a stored meeting; `host` built from `publisher`; `memberSnapshot()` / `memberIdSnapshot()`. `Member(userId, isGuest = false, isHost = false)` requires a non-blank `userId` |
| `MeetingReminder.kt` | `MeetingReminder(offsetMinutes, scheduledAt: Instant, sentAt?, status = PENDING, failureReason?)`; `offsetMinutes > 0`; `SENT` requires `sentAt`, `FAILED` requires a non-blank `failureReason`. `scheduledAt` is pre-computed as `startAt - offsetMinutes` in UTC |
| `RejectReason.kt` | `enum RejectReason(showMessage)`: `ATTENDING` (the "not absent" value) plus `SCHEDULE_CONFLICT`, `UNEXPECTED_EMERGENCY`, `HEALTH_ISSUE`, `PRIOR_COMMITMENT`, `REQUEST_DELAY`, `VACATION`, `PERSONAL_REASON` (shown as "Personal reason"), `OTHER`; `companion MAX_DETAIL_LENGTH = 255`, the longest stored `OTHER` note (`meeting_participants.absent_reason_detail` is `VARCHAR(255)` since V8, and the JPA mapping, the parser and the decline modal's `max_length` all read this constant) |

## Subdirectories
| Directory | Purpose |
|-----------|---------|
| `enums/` | `MeetingReminderStatus` — `PENDING → SENDING → SENT | FAILED` (see `enums/AGENTS.md`) |

## For AI Agents

### Working In This Directory
- `host` is **not** in `participants`: `memberSnapshot()` / `memberIdSnapshot()` return only the
  `members` passed in (each as a non-host `Member`), so the publisher appears there only if the caller
  also listed them. Callers that need "everyone" must add `host` themselves.
- `Meeting` is rehydrated in production via `MeetingSchema.toDomainEntity()`
  (`infrastructure/repository/meeting/MeetingRepositoryImpl.kt`): once, right after `createNewMeeting`
  saves the schema. The add-participant path does not rehydrate: it checks `startAt` (`MEETING_STARTED`) and
  `Meeting.MAX_PARTICIPANTS` (`OVER_CAPACITY`) directly on the schema. The constructor does not compare
  `startAt` with the clock, so rehydrating a meeting whose start has passed (the form accepted 12:01 at
  12:00:59.999 and `BEFORE_COMMIT` saved it a few milliseconds later) still works; a time-dependent rule added to
  `init` would break that rehydration again, so put it in `schedule` (decision #70).
- The domain reads no clock here: `now` comes from the application's `Clock` through `InteractionCommand` /
  `RequestMeetingCommand` → `RequestMeetingContext` → `MeetingFormInput.toMeeting(now)` → `schedule`.
- There is no `cancel()` / `reschedule()` mutator: `isCanceled` is a constructor flag and both operations
  are repository updates whose host-only check lives in the repository. Do not add a domain guard
  for it (see `../AGENTS.md`).
- `MeetingReminder` has no production constructor call and no domain spec: the scheduler works on
  `MeetingReminderDto`, and `JpaMeetingReminderRepository` drives the state machine with SQL. The `init`
  rules document the row contract those queries must satisfy; if you start constructing it, add a spec.
- `RejectReason` is persisted by name (`@Enumerated(EnumType.STRING)` in `MeetingSchema`) and rendered
  through `showMessage` by `infrastructure/templates/ModalTemplateBuilder.kt`; `absentReasonDetail` is
  captured only for `OTHER`. Renaming a constant is a data migration.
- Must not import `dev.notypie.domain.command` (guard-enforced one-way edge).

### Testing Requirements
```bash
./gradlew :domain:test --tests 'dev.notypie.domain.meet.entity.MeetingTest'
```
Spec: `domain/src/test/kotlin/dev/notypie/domain/meet/entity/MeetingTest.kt` — one off-spec field per
`when`, asserted with `shouldThrow<ValidationExceptionWithName>`, limits referenced as `Meeting.MAX_*`.
Fixture: `createMeeting` in `domain/src/testFixtures/kotlin/dev/notypie/domain/meet/MeetingTestFixtures.kt`
(calls the constructor, so any `startAt` is accepted; it defaults to `now() + 1 day`). The `schedule` boundary
(equal / one nanosecond before → rejected, one nanosecond after → created) is pinned against `TEST_NOW`.
`MeetingReminder` currently has no spec; a new one belongs next to `MeetingTest`.

### Common Patterns
- `validate(className = this.javaClass.simpleName) { notBlank { ... }; "field" of v shouldBe... }` in
  `init`; `shouldSatisfy("message") { ... }` for cross-field state-machine rules.
- Private `MutableSet` with `*Snapshot()` copies; never expose the mutable reference.
- `LocalDateTime` for meeting times, `Instant` for the reminder fire time, `UUID` business key generated
  in the constructor default.

## Dependencies

### Internal
- `domain/common/` — `validate { }` DSL
- `enums/` — `MeetingReminderStatus`

### External
`java.time`, `java.util.UUID` only.

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
