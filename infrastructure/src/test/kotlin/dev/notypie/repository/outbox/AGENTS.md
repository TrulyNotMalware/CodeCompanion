<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-30 | Updated: 2026-12-23 -->

# infrastructure/src/test/kotlin/dev/notypie/repository/outbox

## Purpose
Specs for main `repository/outbox/`: the codec (plain Kotest), the repository's native SQL
(`@DataJpaTest` on H2), and in `schema/` the row builder.

## Key Files
| File | Description |
|------|-------------|
| `CodecOutboundMessagePortTargetMismatchTest.kt` | `CodecOutboundMessagePort.toRow` with a hook that records labels: each of `channel_message`, `ephemeral`, `approval`, `notice`, `replace_fallback_ephemeral` whose target differs from `basicInfo.channel` logs one WARN (naming target, channel and idempotency key, read through `captureLogs`), records its label and stores message and `basicInfo` unchanged; matching targets, a `DirectMessage`, an `UpdateMessage` and a `ReplaceMessage` without a fallback log and record nothing; a mismatching chain part is reported once, when it becomes the head (2026-12-04, turning any arm into a no-op or inverting the comparison fails it) |
| `MessageOutboxRepositoryHintsTest.kt` | Reflection on `MessageOutboxRepository`: the seven reads behind the health indicator and the Prometheus gauges each carry `@QueryHints` with `jakarta.persistence.query.timeout` = `HEALTH_QUERY_TIMEOUT_MILLIS` |
| `OutboundMessageCodecTest.kt` | `OutboundMessageCodec.encode` / `decode` through an `OutboundEnvelope(message, createCommandBasicInfo())`. The only `StringSpec` in the module. An envelope with a mixed-subtype `continuation` round-trips; one without writes no `continuation` field; `next()` walks a three-part chain to `null`. Round-trips every registered subtype: `ChannelMessage` with `Text` (with / without `detailType`, with `threadId`), `ErrorNotice`, `MeetingRequest` (approval and null), `StandupSummary` (`ZoneId` + `Instant` inside DTOs; `skippedUserIds` round-trips, and a fixed row without the field decodes to an empty set; the rollback direction: a row written with `skippedUserIds` equals the pre-field row plus exactly one trailing additive key, and a `StandupSummary` row with an unknown property decodes without it, which fails when the mapper starts rejecting unknown properties); `Ephemeral` with `Text` and `MeetingList`; `Approval` with `routingExtras`, and a frozen `Approval` row that still carries the removed `ApprovalContents.time` decodes equal to the new value and re-encodes as that row without the `time` entry (2026-12-04; fails when the field comes back); `Notice`; `UpdateMessage`; `ReplaceMessage`, and a `ReplaceMessage` whose `fallback` `Ephemeral` round-trips with its subtype while one without a fallback encodes no `fallback` key (the frozen pre-narrowing wire shape still matches). Fail-fast: an `OpenModal` round-trip, an unknown `@type`, a frozen row whose content is the retired `Schedule` (removed 2026-12-04; its message names the type id `'Schedule'`, so a row failing for another reason does not pass), and malformed JSON all throw `OutboundMessageCodecException`. A `ChannelMessage` with `AgentQuestion` (`createAgentQuestionMessage`) round-trips with its detail type. A `ChannelMessage` and an `Ephemeral` with a `DirectReply` fallback round-trip; the wire shape of a `ChannelMessage` and an `Ephemeral` without one is frozen (no `fallback` key, `detailType` / `threadId` nulls kept) and a fallback adds exactly one `fallback` key. The frozen `basicInfo` is `{appId, publisherId, channel, idempotencyKey}` (no `appToken` since V7, 2026-10-20); a frozen V6 row whose `basicInfo` still carries `"appToken"` decodes to the same envelope and re-encodes without it (fails when the codec's mapper starts failing on unknown properties) |

## Subdirectories
| Directory | Purpose |
|-----------|---------|
| `schema/` | `OutboxMessageTest` — `CodecOutboundMessagePort.toRow` and the CDC conversion (see `schema/AGENTS.md`) |

`MessageOutboxRepositoryTest.kt` (`@DataJpaTest`, H2) checks that `save()` of a fresh row returns the same instance (persist, not merge) and that a loaded row is not new (the probe row is deleted inside its container so it cannot leak into the table-wide assertions), and covers the native statements: `findPendingMessages` orders by `created_at`, not insertion (the older row is inserted second and aged with SQL, because `@CreationTimestamp` overwrites a constructor value); `claimPending` loses the second call, moves `attempt_count` to 1 and stores the caller's `now` — a claim stamped far in the future is not reclaimable against real time, which a `CURRENT_TIMESTAMP` write would be; `reclaimStuck` wins once, raises the attempt and loses on a stale attempt; a late worker on attempt 1 can neither `renewClaim` nor `completeClaim` over the attempt-2 owner's `SUCCESS`, and only the owner's renewal counts in `send_count`; `deferClaim` refunds the send, stores the caller's `updatedAt`, loses on a stale attempt and never takes `send_count` below 0; `abandonStuck` leaves a fresh claim alone and affects 0 rows with a token another sweep already moved past; a payload over 65,535 UTF-8 bytes is stored whole and the entity maps the column as `MEDIUMTEXT` (V23; H2 cannot reproduce MariaDB's TEXT limit); `abandonPending` fails a PENDING row with the supplied `updated_at` and no claim, and affects 0 rows once another reader claimed it; `countInProgressWithSendsAtLeast` counts sends, not claims; `deleteTerminalOlderThan` purges aged SUCCESS/FAILURE only. Rows are aged and read back with `JdbcTemplate`.

## For AI Agents

### Working In This Directory
- **Every new outbox-bound `OutboundMessage` or `MessageContent` subtype gets an `assertRoundTrips` case
  here** in the same change that registers it in the codec mix-ins; a subtype missing from the mix-in fails
  at encode, which this spec turns into a red test instead of a stuck row in production.
- **`OpenModal` failing is a feature.** The "not outbox-bound" case must stay; do not register `OpenModal`
  or `DirectMessage` to make it pass.
- Whole-envelope `shouldBe` equality is the default assertion; drop to field-wise only for types whose
  `equals` is unreliable (none today) and say why in the case name.
- `MessageOutboxRepositoryTest` rows persist across `given` blocks (no per-block rollback), and the H2 is shared with every other `@DataJpaTest`. Table-wide queries (`findPendingMessages`, `deleteTerminalOlderThan`) therefore age their own rows to 1990/2000 and query below that, so rows other cases leave behind (now-dated) cannot change the result (2026-10-01). Keep
  `findPendingMessages` first, and never stamp a terminal row old enough for the purge case to count it.

### Testing Requirements
```bash
./gradlew :infrastructure:test --tests 'dev.notypie.repository.outbox.*'
```
The codec and schema specs need no Spring context; `MessageOutboxRepositoryTest` shares the module's
`@DataJpaTest` H2 context.

### Common Patterns
- `StringSpec` with a `roundTrip(message)` helper and an `assertRoundTrips(message)` wrapper.
- Domain fixtures `createCommandBasicInfo`, `createApprovalContents`, `createMeetingDto`,
  `createRoutineMemberDto`, `createStandupAnswerDto` from `:domain` test fixtures.

## Dependencies

### Internal
- `infrastructure/src/main/kotlin/dev/notypie/repository/outbox/` — codec, envelope, port, `Transport`
- `domain/command/outbound`, `domain/command/dto/modals`, `domain/command/entity/CommandDetailType`
- `domain/src/testFixtures/kotlin/dev/notypie/domain/`

### External
Kotest, Jackson 3 (through the codec).

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
