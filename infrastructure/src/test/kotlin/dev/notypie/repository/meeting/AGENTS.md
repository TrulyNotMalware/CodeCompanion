<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-30 | Updated: 2026-12-23 -->

# infrastructure/src/test/kotlin/dev/notypie/repository/meeting

## Purpose
Specs for the meeting persistence lane in main `repository/meeting/`. Two `@DataJpaTest` specs on the shared
H2 (one for the JPA queries, one driving the `MeetingRepositoryImpl` writes end to end, including
optimistic-lock races), a third on its own H2 for the `*Impl` reads that map participants outside a
transaction, the reminder `@DataJpaTest`, one MockK mapping spec, and the plain unit spec of the write-conflict
classifier.

## Key Files
| File | Description |
|------|-------------|
| `MeetingReminderRepositoryImplTest.kt` | `@DataJpaTest(properties = hibernate.query.fail_on_pagination_over_collection_fetch=true)` on `MeetingReminderRepositoryImpl`: a reminder read that paged a collection fetch in memory throws instead of passing. Realign and discard, with rows committed outside the test transaction (`arm` calls `ensureReminder` directly, other writes go through `inTx`): a `PENDING` row armed at a stale time moves to the current one (`true`, then `false` for the same time); a claimed (`SENDING`) row is neither realigned nor discarded; a claimed row released with another token → `false`, with its own token → `true` and back to `PENDING` with no `claim_token`, a second release → `false`, and the next claim takes it; a stale row is deleted when discarded at the time read; a discard after another replica realigned the row misses and the row stays; a pass with an old `startAt` cannot move a row armed for the current start back, and `realignPending` with a wrong `observedAt` updates 0 rows. `ensureReminder` inside `inTx` → `IllegalStateException` ("outside a transaction") and no row. Canceled meetings: a reminder whose meeting is canceled before the claim cannot be claimed and stays `PENDING`; of two claimed reminders, the one whose meeting is canceled before `markSent` fails that CAS (stays `SENDING`) while the active one turns `SENT`. `findDueBefore`: six meetings armed out of order (two and three attendees plus one decliner, one attendee, a canceled one, one without participant rows, one not yet due), after clearing `meeting_reminder`: limit 2 → `first`, `second` with their full attending lists (the decliner left out); limit 10 → `first`, `second`, `third`, `solo` (canceled and not-yet-due left out, `solo` with an empty list); nothing before the first → empty. The participant-less case pins the `LEFT` fetch; with an inner fetch that reminder was missing. Production never materializes a reminder for a meeting nobody attends (`MeetingReminderSchedulingService.materializeMeeting` returns early), so this pins the defensive `LEFT` fetch, not a reminder anyone receives. A reminder claimed with `now = 2020-01-01T00:00Z` is not reset by a cutoff a minute before the claim and is reset by one a minute after (`updated_at` comes from the bound clock). Snapshot isolation (MockK repositories, the impl behind a real `TransactionInterceptor` proxy over `SnapshotIsolationTransactionManager`): a realign of a row another replica claimed after the read returns `false` (a CAS miss), and an insert after the host changed the meeting (the insert's foreign-key check locks the changed `meetings` row) arms the reminder; both fail with the translated 1020 when `ensureReminder` reads and writes in one transaction. A duplicate on the secondary unique key is not modelled: MariaDB 12.3.3 still answers 1062 there after a read |
| `JpaMeetingRepositoryTest.kt` | `@DataJpaTest` on `JpaMeetingRepository`. Save with participants and fetch-join read; `findMeetingWithParticipants` present / missing; explicit `meetingUid` round-trip; `findIdByIdempotencyKey` returns the saved id for its key and `null` for an unknown one; `findMeetingsByUserIdAndDateRange` (window + publisher-or-participant filter, `startAt` ascending, empty window); `updateParticipantAttendance` writes `isAttending` / `absentReason` / `absentReasonDetail` and returns `0` for an unknown key; `absent_reason_detail` is exactly `RejectReason.MAX_DETAIL_LENGTH` wide and stores a note of that length intact, and H2 (UTF-16 units) cuts a note of 255 emoji to 255 units instead of rejecting it — MariaDB utf8mb4 counts code points, so prod stores it whole; a zero-participant meeting found by all four reads (`LEFT JOIN FETCH`); `findActiveByStartAtBetween` excludes a canceled meeting and returns each active meeting once with its full participant list |
| `MeetingRepositoryWriteTest.kt` | `@DataJpaTest` injecting `JpaMeetingRepository` + `PlatformTransactionManager`, constructing `MeetingRepositoryImpl` by hand and wrapping each call in a `TransactionTemplate` (the proxy-less instance has no `@Transactional`). `addParticipants`: new user only / host never inserted / version bumped to 1; first participant on a zero-participant meeting; non-host → `NOT_AUTHORIZED`, nothing persisted, version 0; started → `MEETING_STARTED`; 20 + 1 → `OVER_CAPACITY`. `removeParticipants`: guests, a stranger and the host picked together → only the guests' rows go, the host's row and another meeting's stay, version 1; everyone removed, then the resubmit → `NOT_PARTICIPANTS` at version 1, then one added back; one case per `Refused` entry with version 0; a race with an edit → `ObjectOptimisticLockingFailureException`, a retryable conflict, and the deleted row is back. `rescheduleMeeting`: `Updated`, duration preserved and version 1; title only, end only, start with an explicit end, all values equal (`Unchanged`, version 0) and a non-host title; inverted stored end → `endAt` null; resubmitted with the time it already has → `Unchanged`, times and version 1 unchanged; non-host / canceled / unknown → `NotAuthorized` with version 0. Resubmitted add of the same user → `NO_NEW_PARTICIPANTS`, version stays 1. `markMeetingCanceled`: flag + version 1 and the canceled `MeetingDto` returned, resubmitted call `null` with version still 1; non-host → `null`, unchanged, version 0; unknown → `null`. Races via `raceAfterBothRead` (both workers load the row, latch, then the first writes and commits before the second writes): add vs add at 19/20, reschedule vs reschedule, cancel vs add — the second always fails with `ObjectOptimisticLockingFailureException` and the first's state wins; add vs add of the **same** user — the second fails on the participant unique key with `DataIntegrityViolationException`, which `isMeetingWriteConflict()` classifies as retryable |
| `MeetingWriteConflictTest.kt` | Plain `BehaviorSpec`. `isMeetingWriteConflict`: `ObjectOptimisticLockingFailureException`, `PessimisticLockingFailureException`, `CannotAcquireLockException` → `true`; `DataIntegrityViolationException` naming `uk_meeting_participants_meeting_user` in a cause (MariaDB wording) or in its own message (H2 wording) → `true`, a not-null violation → `false`; a non-integrity exception whose message names the key, and `IllegalStateException` → `false` A MariaDB 1020 as the repository proxy hands it over (`createSnapshotIsolationFailure`, translated by the production translator) is a conflict. |
| `MeetingRepositoryImplTest.kt` | MockK `JpaMeetingRepository`. `createNewMeeting` whose saved row comes back with a start in the past (2026-01-05) returns a `Meeting` with that start and the row's `meetingUid` — `toDomainEntity` skips the future-start rule (decision #70); `findMeetingId` passes the id or `null` through; `participantExists` true / false pass through; `rescheduleMeeting` mutates the loaded schema (90-minute duration kept, null end kept null) and `saveAndFlush`es it, non-host and missing → `NotAuthorized` without a flush, already at the requested time → `Unchanged` without a flush; `markMeetingCanceled` flags, flushes and returns `toMeetingDto()` of the row, already canceled → `null` |
| `JpaAgendaDispatchRepositoryTest.kt` | `@DataJpaTest` on its own H2 URL (`agenda_dispatch_mariadb;MODE=MariaDB`, `@AutoConfigureTestDatabase(replace = NONE)`). `claimAgenda` twice for one date and once for the next day: `1`, `0`, `1`, two rows. Sequential calls on the entity-declared primary key — not the production DDL and not a two-transaction race |
| `MeetingReadQueriesTest.kt` | `@DataJpaTest` on its own H2 URL (`meeting_reads`, `@AutoConfigureTestDatabase(replace = NONE)`), the `StandupReadQueriesTest` pattern: `MeetingRepositoryImpl` and `MeetingReminderRepositoryImpl` built by hand and called outside any transaction, so a read that stops fetching participants fails with `LazyInitializationException`. Six meetings around the window 2032-04-05T00:00 to 2032-04-06T00:00 (`crowded` exactly at its start with attendees `U_A`, `U_B` and the decliner `U_D`, `solo` with none, a canceled one, `foreign` of another host, `early` a minute before the start and `later` exactly at the exclusive end, both with `U_A`; so `>=` / `<` flips fail): `findActiveMeetingsInWindow` over that day → `crowded`, `solo`, `foreign` by start, `crowded` listing `U_A` / `U_B` only and `solo` nobody; `getMeetingsByUserIdInRange(U_A)` over the same day → `crowded` then the canceled one, `crowded` with all three participants and their `isAttending` |

## For AI Agents

### Working In This Directory
- **Rows commit and persist across blocks** (Kotest scopes run outside the test transaction). The specs cope
  by minting a fresh `meetingUid` / `idempotencyKey` per meeting and by using distinct `publisherId`s
  (`startIterator` in `createMeetingSchema(member =, startIterator =)`) so the publisher-or-participant
  assertions stay exact; reuse that pattern rather than adding `deleteAll`.
- **The guard cases (host / non-host / already canceled / unknown) and the "version untouched on
  rejection" assertions must all stay** for the four writes; they pin that rejections happen before any
  version-affecting mutation.
- **Race cases read the row in the test, not in the impl.** Each worker loads the meeting inside its own
  transaction, meets the other on a latch, and only then calls the impl, which returns the already-managed
  (stale) instance. Calling the impl first would make the second flush block on the first's row lock and
  deadlock the latch. Latch waits are `check`ed and futures use `get(10, SECONDS)`.
- `MeetingRepositoryWriteTest` runs the `MeetingRepositoryImpl` writes against the real database because they
  mix a load, a guard, a cascade and a version check that a mock cannot pin; `MeetingReadQueriesTest` and
  `MeetingReminderRepositoryImplTest` do the same for the reads, calling the Impl outside any transaction (a
  call inside `inTx` would hide a missing fetch join).
  `OVER_CAPACITY` depends on `Meeting.MAX_PARTICIPANTS` in `:domain` (the fixture fills 20 rows first); a
  limit change breaks this spec by design.
- **Not covered here**: the reminder claim race / foreign-token cases, and two instances racing on
  `claimAgenda` (`JpaAgendaDispatchRepositoryTest` runs the `INSERT IGNORE` sequentially).
- `updateParticipantAttendance` returning `0` for a no-op happens only on a MariaDB URL with
  `useAffectedRows=true` (Connector/J 3.5.10 defaults to found rows); H2 does not reproduce it, so do not add
  an assertion that depends on it.

### Testing Requirements
```bash
./gradlew :infrastructure:test --tests 'dev.notypie.repository.meeting.*'
```
`@DataJpaTest` specs boot `TestApplication` and share the cached H2 context with `repository/cve`.

### Common Patterns
- Builders from `testFixtures/.../schema/MeetingSchemaCreator.kt`: `createMeetingSchema(...)`,
  `createMeetingSchema(member =, startIterator =)`, `createParticipants(meeting =, userId =)`,
  `createMeetingSchemaWithParticipant(publisherId =, participantUserId =, name =, startAt =)`.
- `repository.save(schema)` then a re-read through the fetch-join query to assert persisted state.
- `BehaviorSpec` everywhere.

## Dependencies

### Internal
- `infrastructure/src/main/kotlin/dev/notypie/repository/meeting/` (+ `schema/`)
- `infrastructure/src/testFixtures/kotlin/dev/notypie/schema/MeetingSchemaCreator.kt`
- `domain/meet/entity/RejectReason`; `domain/src/testFixtures/.../Constants.kt` (`TEST_USER_ID`)

### External
Kotest + `kotest-extensions-spring`, MockK, `spring-boot-starter-data-jpa-test`, H2.

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
