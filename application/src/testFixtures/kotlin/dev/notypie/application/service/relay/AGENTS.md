<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-09-22 | Updated: 2026-12-04 -->

# application/src/testFixtures/kotlin/dev/notypie/application/service/relay

## Purpose
Builds the Debezium `Envelope` that `DebeziumLogTailingProcessor.consume()` receives, and the Kafka
`ConsumerRecord` the dead-letter recoverer sees, so the CDC lane can be specced without Kafka. The after-image
is the raw column map (`event_id`, `idempotency_key`, `status`, `created_at` as Debezium microseconds,
`attempt_count`, ...) that `MutableMap.toOutboxMessage()` converts.

## Key Files
| File | Description |
|------|-------------|
| `CdcEnvelopeCreator.kt` | `createOutboxAfterImage(eventId, idempotencyKey, status = PENDING, publisherId, payload = "{}", attemptCount = 0): Map<String, Any>`; `createCdcEnvelope(after = createOutboxAfterImage(), op = "c"): Envelope` (`Envelope(Payload(op, after))`, the only fields the model keeps); `createCdcConsumerRecord(value = createCdcEnvelope(), undeserializableValue = null, topic = "cdc.code_companion.outbox_message", partition = 3, offset = 42)` — with `undeserializableValue` it adds the value-deserialization-exception header exactly as `ErrorHandlingDeserializer` does (`SerializationUtils.deserializationException`) |

## For AI Agents

### Working In This Directory
- `after = null` models a delete event, `op` is informational only — the processor keys off `after` and
  `status`, not `op`.
- `createOutboxAfterImage(...) - "attempt_count"` models an after-image written before V20.
- Keep the map keys aligned with `OutboxMessage`'s `@JsonProperty` names; an unknown shape is exactly what
  the "records that can never be processed" spec relies on to raise `CdcRecordParseException`.

### Testing Requirements
Sole consumer: `application/src/test/kotlin/dev/notypie/application/service/relay/DebeziumLogTailingProcessorTest.kt`.

## Dependencies

### Internal
- `dev.notypie.application.service.relay.Envelope` and `CdcPayload` (`DebeziumLogTailingProcessor.kt`)
- `MessageStatus` from `:infrastructure`; Spring Kafka `SerializationUtils`, Kafka clients `ConsumerRecord`

### External
- `dev.notypie.domain.TEST_USER_ID` from `testFixtures(project(":domain"))`
