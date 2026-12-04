<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-30 | Updated: 2026-12-04 -->

# domain/standup/entity/enums

## Purpose
The two forward-only state machines of the standup aggregate: one per session, one per member DM. Both enums live in `StandupStatuses.kt` (merged 2026-12-04; same package, so the JPQL fully-qualified names are unchanged).

## Key Files
| File | Description |
|------|-------------|
| `StandupStatuses.kt` — `SessionStatus` | `COLLECTING` (awaiting answers) `→ SUMMARIZED` (cutoff reached, summary posted, `summaryMessageTs` set) or `→ SKIPPED` (host cancelled / routine deactivated before cutoff — never summarized). Both end states are terminal |
| `StandupStatuses.kt` — `DispatchStatus` | `PENDING → SENDING → SENT | FAILED` for one `SessionDispatch`; `SENT` means the outbox row exists, not that Slack acknowledged; `FAILED` is terminal and a retry is a new dispatch row. A dispatch that was never sent because it could no longer help (session closed or past cutoff, routine inactive) is also stored as `FAILED`, with a `failure_reason` starting `SKIPPED_REASON_PREFIX` (`"skipped: "`) — there is deliberately no `SKIPPED` dispatch status, because a release that does not know a new constant fails on it in `Enum.valueOf` (a rollback would stop every standup). Introducing one takes two releases: first one that reads it, then one that writes it |

## For AI Agents

### Working In This Directory
- Transitions are compare-and-set SQL, not entity methods: `JpaSessionDispatchRepository.claimDispatch`
  (`PENDING → SENDING` with `claim_token`), `markSent`, `markSkipped` (`PENDING → FAILED` with a `skipped:` reason), `resetStuckSending`
  (`SENDING` past a threshold `→ PENDING`); `JpaStandupSessionRepository.markSummarized`
  (`COLLECTING → SUMMARIZED`, writes `summary_message_ts`). Add a state by adding a query there.
- Constants are referenced by fully-qualified name in JPQL (`WHERE d.dmStatus =
  dev.notypie.domain.standup.entity.enums.DispatchStatus.PENDING`, `SessionStatus.COLLECTING`) and as
  string literals in native SQL (`'SENDING'`, `'SUMMARIZED'`). Renaming or moving anything here is a
  query change plus a data migration of the stored strings.
- `SKIPPED` and `SUMMARIZED` are distinct so the summary listener can refuse to re-post a skipped session.
  No code writes `SKIPPED` yet; the enum reserves it.
- Entity `init` blocks bind states to payload: `SessionDispatch` needs `dmSentAt` for `SENT` and a
  `failureReason` for `FAILED`; `StandupSession` needs `summaryMessageTs` for `SUMMARIZED`. A new state
  that carries data needs the matching `shouldSatisfy` guard in `../`.

### Testing Requirements
```bash
./gradlew :domain:test --tests 'dev.notypie.domain.standup.entity.StandupSessionTest'
```
That spec exercises `SUMMARIZED`, `SENT`, and `FAILED` through the entity invariants. Scheduler-level
transitions are specified in `:application:test --tests '*StandupSchedulingServiceTest'`.

### Common Patterns
- Plain `enum class`. `DispatchStatus` mirrors
  `meet/entity/enums/MeetingReminderStatus` exactly — keep the two in step if one changes.

## Dependencies

### Internal
None.

### External
None beyond the Kotlin stdlib.

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
