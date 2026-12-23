<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-30 | Updated: 2026-12-23 -->

# infrastructure/repository/outbox

## Purpose
The transactional outbox. A domain write and its outbound side effect commit together because the caller
inserts an `OutboxMessage` row in the same transaction as the domain change; a poller later claims PENDING
rows with an atomic CAS and the relay decodes the row's transport-neutral payload back into an
`OutboundEnvelope` to render it for the wire. This package holds the row builder, the codec, the transport
tag and the Spring Data repository carrying the claim / recovery / health queries.

## Key Files
| File | Description |
|------|-------------|
| `MessageOutboxRepository.kt` | `JpaRepository<OutboxMessage, String>` (PK is `event_id`), all native SQL; every write binds `now` from the caller. `findPendingMessages(limit)` (PENDING, oldest `created_at` first); `claimPending(eventId, attemptCount, now): Int` — `PENDING` → `IN_PROGRESS`, `attempt_count + 1`, `updated_at = :now`, guarded by `status = 'PENDING' AND attempt_count = :attemptCount`; `findStuckInProgress(olderThan, limit)`; `findStalePending(olderThan, limit)`; `reclaimStuck(eventId, attemptCount, olderThan, now): Int` — `attempt_count + 1`, `updated_at = :now` while the row is still `IN_PROGRESS` on the observed attempt and older than the cutoff; `abandonStuck(eventId, attemptCount, olderThan, now): Int` — `IN_PROGRESS` → `FAILURE` under the same observed-state guard; `abandonPending(eventId, attemptCount, now): Int` — `PENDING` → `FAILURE` without a claim (the sweep's give-up for a row past the 24 h window), guarded by `status = 'PENDING' AND attempt_count = :attemptCount` so a concurrent claim wins; `renewClaim(eventId, attemptCount, now): Int` — the owner's lease refresh right before sending, which also adds 1 to `send_count`; `deferClaim(eventId, attemptCount, updatedAt): Int` — the owner's rate-limit deferral: takes that send back (`GREATEST(send_count - 1, 0)`) and sets `updated_at` to the caller's value so the stuck guard waits for `Retry-After`; `completeClaim(eventId, attemptCount, status, now): Int` — the owner's terminal write, `IN_PROGRESS` → `status` only on its own attempt; `deleteTerminalOlderThan(olderThan, limit): Int` — retention purge of SUCCESS/FAILURE rows (`DELETE ... LIMIT`, MariaDB and H2); health scalars `findOldestPendingCreatedAt()`, `countPending()`, `countPendingOlderThan(threshold)`, `countInProgress()`, `countInProgressOlderThan(threshold)`, `findOldestInProgressUpdatedAt()`, `countInProgressWithSendsAtLeast(sends)` |
| `OutboundEnvelope.kt` | `const val CHAIN_TEXT_BUDGET = 40_000` — the most text a producer puts in one chain (AI answer cap, CVE digest cut); `OutboxPayloadSizeGuardTest` in `:application` holds the worst cases within the CDC record limit. `data class OutboundEnvelope(message: OutboundMessage, basicInfo: CommandBasicInfo, continuation: List<OutboundMessage> = emptyList())` — the unit that is codec-encoded into the row. `continuation` is the rest of a chained reply, written only when non-empty (`@JsonInclude(NON_EMPTY)`), so a plain row's payload is byte-identical to before and an old payload decodes with an empty list; `next()` = the envelope the following row carries (`continuation[0]` with the rest, same `basicInfo`), `null` at the end. `OutboxMessage.chainedParts()` decodes a row's continuation size for failure logs whatever its schema stamp (0 for an undecodable payload) |
| `OutboundMessageCodec.kt` | `object OutboundMessageCodec { encode(envelope): String; decode(json): OutboundEnvelope }` over a private Jackson 3 `JsonMapper`; every `JacksonException` is wrapped in `OutboundMessageCodecException`. Four private mix-ins: `OutboundMessageMixin` / `MessageContentMixin` (`@JsonTypeInfo(NAME, property = "@type")` + `@JsonSubTypes`, which registers every `MessageContent` subtype by simple class name, `AgentQuestion` included; a stored row whose content `@type` is no longer registered, such as `Schedule` (removed 2026-12-04), fails decode), `ReplaceMessageMixin` (`@JsonInclude(NON_NULL)`, so a `ReplaceMessage` without a `fallback` encodes byte-identically to before; the fallback `Ephemeral` keeps its `@type`) and `DirectReplyFallbackMixin` on `ChannelMessage` and `Ephemeral` (a property-level `@get:JsonInclude(NON_NULL)` on `fallback` only, so a row without a direct reply keeps its exact wire shape, `detailType: null` / `threadId: null` included; class-level `NON_NULL` would drop those; `DirectReply` is plain data, its `Text` content keeps `@type`). `OutboundMessageCodecTest` freezes both shapes |
| `OutboundMessagePort.kt` | `interface OutboundMessagePort { toRow(message, basicInfo, transport = Transport.SLACK, continuation = emptyList()): OutboxMessage }`, `toChainHead(messages, basicInfo)` (first message, the rest as continuation) and `CodecOutboundMessagePort(onTargetMismatch = {})`, which first compares each target-carrying head message's `target.id` with `basicInfo.channel` (`channel_message`, `ephemeral`, `approval`, `notice` and a `ReplaceMessage`'s `fallback` as `replace_fallback_ephemeral`; a mismatch logs one WARN with the idempotency key and calls the hook with that label, delivery unchanged — the renderer ignores `target` and posts to `basicInfo.channel`, or to the recipient's DM for an `Approval` with a recipient, decision #42; chain parts are checked when they become the head), then mints a random `eventId`, copies `idempotencyKey` / `publisherId` from `basicInfo`, encodes the envelope, stamps `createdAt = now()` and `schemaVersion = V7` on every row (2026-10-20, `docs/wiki/decisions.md` #50: `basicInfo` lost `appToken`, which every pre-V7 binary requires, so no row this binary writes is readable below V7; the per-part selection — V6 for a `fallback`, V5 for `AgentQuestion`, V4 for a `ReplaceMessage` `fallback`, V3 for a continuation, else V2 — collapsed into the constant). A future shape that needs V8 brings the per-part selection back with V7 as its floor |
| `Transport` (in `OutboundEnvelope.kt`) | `enum Transport { SLACK }` — persisted by `name` on the row so the relay can pick a renderer |

## Subdirectories
| Directory | Purpose |
|-----------|---------|
| `schema/` | `OutboxMessage` entity, `MessageStatus`, `OutboxSchemaVersion` (see `schema/AGENTS.md`) |
| `dto/` | `OutboxUpdateEvent` hierarchy, `CommandOutput.toOutboxUpdateEvent` and `MessageDeliveredEvent` (see `dto/AGENTS.md`) |

## For AI Agents

### Working In This Directory
- **`attempt_count` is the ownership token.** `claimPending` and `reclaimStuck` are the only statements
  that raise it, each guarded by the value the caller read, so the winner knows its attempt is
  `observed + 1` (the `claim` / `reclaim` helpers in `application/service/relay/MessageRelayService.kt`).
  `renewClaim`, `deferClaim`, `completeClaim` and `abandonStuck` all require that exact attempt: a worker whose
  row was reclaimed can neither send, defer nor overwrite the new owner's result, and the sweep cannot abandon
  a row a fresh owner just renewed. `abandonStuck` bumps `attempt_count` as a reclaim does (2026-10-19), so the
  relay's lost-acknowledgement re-read (`status` + `attempt_count`) can never mistake an abandoned row for its own write.
  Claims are single-id; a bulk claim could not say which rows were won.
- **`send_count` is the retry budget, `attempt_count` is not.** Only `renewClaim` (the step right before a
  send) raises it and only `deferClaim` (a rate limit) lowers it, so claims that were taken over in the
  relay queue and sends Slack rate-limited never count. The recovery sweep abandons on `send_count`, and
  the health probe's retrying count reads it (V22).
- **`updated_at` is written from the caller's `now`, never `CURRENT_TIMESTAMP`.** The cutoffs the sweep,
  the purge and the health probe compare against are computed from the application `Clock` (JVM zone), and
  `@CreationTimestamp`/`@UpdateTimestamp` use the JVM clock too; `CURRENT_TIMESTAMP` is evaluated in the DB
  session zone, which is UTC in the shipped MariaDB manifests while the app runs in Asia/Seoul. Mixing the
  two made every fresh claim look nine hours stuck. The stamp still matters: stuck detection and the
  health ages read it, and native UPDATEs bypass `@UpdateTimestamp`.
- **`completeClaim` replaced the JPA read-modify-write status update.** Nothing saves an existing
  `OutboxMessage` through JPA any more; `@Version` stays on the entity but no current writer relies on it.
- **The subtype registries in `OutboundMessageCodec` are deliberately incomplete.** `OpenModal` and
  `DirectMessage` are not outbox-bound; leaving them unregistered makes a mis-staged message fail at
  `encode` with an unresolved type id instead of reaching the relay. Register a new outbox-bound
  `OutboundMessage` / `MessageContent` subtype here and add a round-trip case to
  `OutboundMessageCodecTest`; the domain types stay annotation-free.
- **The codec's mapper is private and configured once**: `findAndAddModules()`, Kotlin module with
  `UseJavaDurationConversion` + `KotlinPropertyNameAsImplicitName`, `ORDER_MAP_ENTRIES_BY_KEYS`, ISO dates
  (`WRITE_DATES_AS_TIMESTAMPS` disabled). Do not swap in `dev.notypie.common.jsonMapper` — the mix-ins must
  not leak into the general-purpose mapper, and the payload format must not drift with it.
- **A reply longer than one Slack message is one row, not several (chained sending, 2026-10-02).** The producer
  stages only the head (`toChainHead`, or `OutboundMessageStager.stageInOrder` on the event path); the relay
  stages the next part in the transaction that records the head's outcome. The head row therefore carries every
  part, which is what bounds its size (CDC update records carry the payload twice). The next row keeps the
  head's `transport`, `basicInfo` and `idempotencyKey` (the key only correlates rows of one command; it is not
  unique) and gets its own `eventId`.
- **`CodecOutboundMessagePort` persists nothing.** Callers save the returned row through their own
  repository inside their own `@Transactional` so the outbox insert shares the domain transaction.
- `status` and `transport` on the row are plain `String` columns; after the insert only the native statements
  write `status`; the literals in the SQL must equal `MessageStatus.name`;
  `NativeQueryStatusLiteralTest` (test `repository/`) fails when a quoted name is not a constant of the column's enum.
- Consumers in `:application`: `PollingMessageProcessor`, `SlackMessageRelayServiceImpl`,
  `OutboxPayloadRenderer` (codec + `OutboxSchemaVersion`), `DebeziumLogTailingProcessor`,
  `OutboxRecoveryScheduler`, `OutboxRetentionScheduler`, `OutboxHealthIndicator`, `OpsStatusService`, and every scheduler / dispatcher that enqueues through
  `OutboundMessagePort` (`StandupSchedulingService`, `StandupSummaryService`, `MeetingReminderSchedulingService`,
  `DailyAgendaSchedulingService`, `CveNotificationDispatcher`).

### Testing Requirements
```bash
./gradlew :infrastructure:test --tests 'dev.notypie.repository.outbox.*'
```
`OutboundMessageCodecTest` (StringSpec) covers every registered subtype round-trip and the fail-fast cases (a frozen row with
the retired `Schedule` content included); `schema/OutboxMessageTest`
covers `toRow` and the CDC conversion; `MessageOutboxRepositoryTest` (`@DataJpaTest`, H2) covers the
native statements, including that `updated_at` is the caller's `now` and not the database clock. H2 runs in
the test JVM, so it cannot reproduce a DB session zone that differs from the JVM; the caller-`now` design is
what removes that dependency.

### Common Patterns
- Native queries with string status literals (`'PENDING'`, `'IN_PROGRESS'`).
- `@Modifying @Transactional` on the CAS, returning `Int`.
- Row identity: `eventId` (random UUID string) is the PK; `idempotencyKey` is indexed but not unique, so
  one command can legitimately produce several rows.

## Dependencies

### Internal
- `domain/command/outbound` — `OutboundMessage`, `MessageContent`; `domain/command/dto` — `CommandBasicInfo`
- `repository/outbox/schema`, `repository/outbox/dto`

### External
Spring Data JPA, Jackson 3 (`tools.jackson.*`) plus `com.fasterxml.jackson.annotation` for the mix-in
annotations.

- Indexes on `outbox_message`: `idx_outbox_idempotency_key`, `idx_outbox_status_created_at`, `idx_outbox_status_updated_at` (V19) — every hot query filters on `status`. `attempt_count` (V20) and `send_count` (V22) are unindexed; the retrying health count filters on `status` first.

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
