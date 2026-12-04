<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-30 | Updated: 2026-12-04 -->

# infrastructure/repository/outbox/schema

## Purpose
The `outbox_message` entity plus the two value types that govern its lifecycle: the status enum whose names
are the literals in the native CAS statements, and the payload schema-version gate the relay checks before
decoding.

## Key Files
| File | Description |
|------|-------------|
| `OutboxMessage.kt` | `@Entity @Table(name = "outbox_message", indexes = [idx_outbox_idempotency_key])`. PK `event_id: String`; `idempotency_key`, `publisher_id`, `transport` (`String`, default `SLACK`), `payload` (`MEDIUMTEXT` since V23, codec-encoded envelope), `created_at` (`@CreationTimestamp`, not updatable), `updated_at?` (`@UpdateTimestamp`), `schema_version` (`INT NOT NULL DEFAULT 2` in SQL only; the constructor has no Kotlin default since 2026-10-20, so every producer passes a version — `CodecOutboundMessagePort` stamps V7), `attempt_count` (`INT NOT NULL DEFAULT 0`, `updatable = false`, default `0`; raised only by the native claim statements, V20), `send_count` (`INT NOT NULL DEFAULT 0`, `updatable = false`, default `0`; raised by `renewClaim`, lowered by `deferClaim`, V22). Body: `@Version var version: Long` and `var status: String = PENDING.name`, both `protected set` (no public mutator: a status change is a native CAS statement). Also `MutableMap<String, Any>.toOutboxMessage()` for Debezium rows, converting epoch-micro `Long` timestamps to `LocalDateTime` before `jsonMapper.convertValue`; an `Exception` during the conversion is logged and rethrown wrapped in a `RuntimeException` (a typed `catch (Exception)`), an `Error` propagates unwrapped (2026-10-15); that ERROR is the only INFO+ line an unparseable after-image leaves under the CDC error handler once its dead-letter publish succeeds (decision #69), so keep it. Implements `Persistable<String>`: a `@Transient` flag is true for a freshly built row and cleared by `@PostPersist`/`@PostLoad`, so `save()` of a new row is a plain `persist` (an application-assigned id with a primitive `@Version` would otherwise make Spring Data `merge`, issuing a SELECT before every INSERT on the busiest write path). Only new rows are ever saved; status changes go through the native CAS statements |
| `MessageStatus` (in `OutboxMessage.kt`) | `enum MessageStatus { FAILURE, SUCCESS, PENDING, IN_PROGRESS }` (`INIT`, never written, went on 2026-12-04) |
| `OutboxSchemaVersion` (in `OutboxMessage.kt`) | `object OutboxSchemaVersion { const V2 = 2; const V3 = 3; const V4 = 4; const V5 = 5; const V6 = 6; const V7 = 7; val SUPPORTED: Set<Int> = setOf(V2, V3, V4, V5, V6, V7) }`. V3 = an envelope with a non-empty `continuation` (2026-10-02); V4 = a `ReplaceMessage` carrying a `fallback` (2026-10-08); V5 (2026-10-12) marks rows whose `ChannelMessage` content is `MessageContent.AgentQuestion` (`/ask` root message); V6 (2026-10-14, B-2) marks rows where any part carries a `ChannelMessage` / `Ephemeral` `fallback: DirectReply` — nearly every slash reply. During a two-replica rollout an old replica holds V6 rows `IN_PROGRESS` until the new one's sweep reclaims them, and a rollback to a pre-V6 binary holds them until the 24 h give-up. V7 (2026-10-20, `docs/wiki/decisions.md` #50) is stamped on **every** row: the envelope's `basicInfo` no longer carries `appToken`, a non-null creator parameter in every pre-V7 binary, so none of them could decode any new row. A pre-V7 binary (rollback, or an old replica in a mixed rollout) therefore holds every row written after the deploy `IN_PROGRESS` until a V7 binary sends it or the 24 h give-up fails it; do not roll back across V7 while rows are pending, or drain first. Pre-V7 rows still decode here (the extra `appToken` key is ignored) |

## For AI Agents

### Working In This Directory
- **`status` and `transport` are `String` columns, not `@Enumerated`.** The `transport` comment records why:
  Debezium CDC delivered enum-typed columns as `null`. The native statements in `MessageOutboxRepository`
  compare against the literal names, so renaming a `MessageStatus` constant is a data migration (and
  `NativeQueryStatusLiteralTest` fails until the SQL is updated too). `status` is
  mapped `nullable = false` like the property; an existing database column keeps its own nullability.
- **The `@JsonProperty("event_id")`-style annotations exist for the Debezium path**: `toOutboxMessage()`
  maps a CDC row (snake_case keys, epoch `Long` dates) with `dev.notypie.common.jsonMapper`. Debezium writes a
  `DATETIME` as epoch time read as UTC, in millis for `DATETIME(0-3)` and micros for `DATETIME(4-6)`;
  `debeziumDateTime()` decodes it in UTC (not the JVM zone, which shifted it by nine hours in `Asia/Seoul`) and tells the
  units apart by magnitude (2026-10-02). Keep the
  JSON property names aligned with the column names or log tailing breaks while the JPA path keeps working.
- **`version` is a JPA optimistic lock**, unrelated to `schemaVersion`. The native CAS statements bypass it,
  and since status writes moved to `completeClaim` no code saves an existing row through JPA.
- **`attemptCount` and `sendCount` are read-only to JPA** (`updatable = false`): only `claimPending` /
  `reclaimStuck` change the first, only `renewClaim` / `deferClaim` the second. A Debezium after-image without
  either column (written before V20 / V22) maps to the default `0`.
- **A row is stamped with the oldest version that reads it.** Until 2026-10-20 `CodecOutboundMessagePort` wrote V2
  unless the envelope carried a continuation, then V3: Jackson 3 ignores unknown properties, so a binary without V3
  would decode a chain head, send its first part and silently drop the rest. Likewise V4 for a `ReplaceMessage` with
  a `fallback`: a binary without V4 would send the replace and, when Slack refuses it, never send the fallback. The
  stamp was the highest version any part of the envelope needed (head and continuation), never the first match.
  Since V7 every row needs V7 (a removed required field breaks old readers on every row, not only on one shape), so
  the port stamps the constant; a shape that needs V8 brings the per-part selection back with V7 as its floor. A new
  payload shape gets the next version only on the rows that use it, and joins `SUPPORTED` in the same change; remove a version from
  `SUPPORTED` only after the outbox is guaranteed drained of it. The relay checks the
  version before `renewClaim`: a row outside `SUPPORTED` is left `IN_PROGRESS` unsent (no send budget spent,
  ERROR log), and the sweep reclaims it until a binary that reads it sends it or the 24 h bound ends it. V1 (pre-rendered Slack body across payload / metadata / type
  columns) is unsupported; see `V11__outbox_transport_neutral_envelope.sql`.
- Migrations: `V1__outbox_pk_event_id.sql`, `V11__outbox_transport_neutral_envelope.sql`,
  `V19__add_outbox_status_indexes.sql`, `V20__add_outbox_attempt_count.sql`, `V22__add_outbox_send_count.sql`.

### Testing Requirements
```bash
./gradlew :infrastructure:test --tests 'dev.notypie.repository.outbox.schema.OutboxMessageTest'
```
`OutboxMessageTest` (BehaviorSpec, no Spring) checks `CodecOutboundMessagePort.toRow` output (identity
columns, `schemaVersion == V7` for every shape — plain, chain head, replace with and without a fallback, `/ask`
question, a fallback on the head, in a continuation or nested —, no `appToken` in the payload, `status == PENDING`,
fresh `eventId` per call, payload round-trip) and `toOutboxMessage()` with a micros `created_at` and a millis `updated_at` while the JVM default
zone is set to `Asia/Seoul` (both decode to the stored wall-clock value), plus a map whose reads throw (an `Exception`
wrapped with its cause and logged as exactly one ERROR, an `Error` unwrapped). The H2 mapping is exercised by
`../MessageOutboxRepositoryTest`; `:application`'s `DebeziumLogTailingProcessorTest` runs the converter on full envelopes.

### Common Patterns
- `@field:` targeted annotations on constructor `val`s; mutable state in the class body with `protected set`.
- Explicit snake_case `@Column(name = ...)` on every column, mirrored by `@JsonProperty`.

## Dependencies

### Internal
- `repository/outbox/Transport`, `common/JsonMapper.kt` (`jsonMapper`)
- `application/src/main/resources/db/migration/V1__*`, `V11__*`, `V19__*`, `V20__*`

### External
Jakarta Persistence, Hibernate `@CreationTimestamp` / `@UpdateTimestamp`, Jackson annotations, `kotlin-logging`.

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
