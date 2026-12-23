<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-28 | Updated: 2026-12-23 -->

# domain/meet/entity (test)

## Purpose
Invariants of the `Meeting` aggregate and its `Member` value: what a valid meeting looks like, every
limit the entity enforces in its `init` block.

## Key Files
| File | Description |
|------|-------------|
| `MeetingTest.kt` | `BehaviorSpec` over `Meeting` and `Member`. Valid construction: `host` is the publisher with `isHost = true`, `memberSnapshot()` / `memberIdSnapshot()` reflect `members`, `isCanceled` defaults to `false`, `meetingUid` is generated, distinct per instance, and honoured when supplied; `endAt` defaults to `startAt + 1h` (built directly, not through the fixture, to hit the entity default). Rejections, all `ValidationExceptionWithName`: blank `publisher`, blank `title`, `title` > `MAX_TITLE_LENGTH`, `reason` > `MAX_REASON_LENGTH`, members > `MAX_PARTICIPANTS`, `endAt` before `startAt`. `Meeting.validateTitle`: blank and limit + 1 rejected, the limit accepted. `Meeting.schedule` against `TEST_NOW`: a start one nanosecond after is created (with the given end), a start equal to or one nanosecond before `TEST_NOW` → rejected on `meeting start time` only. The constructor (the rehydration path) accepts a start a day before `TEST_NOW`. `Member`: blank `userId` rejected, `isGuest` / `isHost` flags. Uses `createMeeting` |
| `RejectReasonTest.kt` | `BehaviorSpec` pinning the display text of `PERSONAL_REASON` ("Personal reason"); the constant name is a stored value |

## For AI Agents

### Working In This Directory
- Limits are referenced as `Meeting.MAX_*` constants, never as literals — keep it that way so a limit
  change in the entity moves the test with it.
- `createMeeting()` calls the constructor, which has no future-start rule, so any `startAt` is accepted; the
  start-after-now cases go through `Meeting.schedule(now = TEST_NOW, ...)`. Pass explicit `startAt` / `endAt` for
  anything time-sensitive.
- `RequestMeetingContext` (see `../../command/context/`) renders the entity's own validation message
  to the user, so wording changes here surface in `MeetingContextTest` too.

### Testing Requirements
```bash
./gradlew :domain:test --tests 'dev.notypie.domain.meet.entity.MeetingTest'
```

### Common Patterns
- `shouldThrow<ValidationExceptionWithName> { createMeeting(...) }` with exactly one field off-spec per
  `when`, so the failing rule is unambiguous.
- Snapshot accessors (`memberSnapshot()`) are asserted instead of reaching into the backing collection.

## Dependencies

### Internal
- `dev.notypie.domain.meet.entity.Meeting`, `Member`; `dev.notypie.domain.common.error.ValidationExceptionWithName`.
- `testFixtures` — `meet/MeetingTestFixtures.kt` (`createMeeting`).

### External
- Kotest (`BehaviorSpec`, `shouldThrow`, `shouldBe`, `shouldNotBe`), `java.time`, `java.util.UUID`.

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
