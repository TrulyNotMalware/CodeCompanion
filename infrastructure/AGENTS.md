<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-25 | Updated: 2026-12-09 -->

# infrastructure

## Purpose
Every concrete adapter. **All Slack coupling in the project lives here** — wire DTOs, inbound mappers,
intent resolution, outbound rendering, and modal/message templates — alongside the JPA repositories,
the Kafka publisher, the AI-sidecar client, and the CVE source adapters.

It depends on `:domain` only. It implements domain ports (`EventPublisher`, `OutboundMessageStager`,
repository contracts) and is consumed by `:application`. Produces a plain `jar` (`bootJar` disabled).

## Key Files
| File | Description |
|------|-------------|
| `build.gradle.kts` | Slack SDK (model/client/app-backend), Spring Data JPA + Kafka (as `api`, so they propagate), Jackson 3, the MariaDB runtime driver, H2 as `testRuntimeOnly` (it was `runtimeOnly` until 2026-12-09, which put the H2 jar in the application's boot jar), and an `api` constraint that floors `at.yawk.lz4:lz4-java` at the root `lz4JavaVersion` (kafka-clients 4.4.0, the version Boot 4.2.0 manages, brings 1.11.2, which is under GHSA-mcr4-qmvw-px4g; a floor, not a pin — Gradle keeps a higher version Kafka asks for; decision #57 in `docs/wiki/decisions.md`) and a second one that floors `org.xerial.snappy:snappy-java` at the root `snappyJavaVersion` (kafka-clients 4.4.0 brings 1.1.10.7, which is under GHSA-gwq9-9ffj-mvrv and GHSA-q233-g92q-qxp6 and has no musl build for x86_64, so the amd64 variant of the Alpine runtime image could not load it, while the arm64 variant could; decision #59); a `tasks.test` block that makes a run with `MIGRATED_SCHEMA_JDBC_URL` set never up to date and never cacheable (`MigratedSchemaValidationTest` reads a database Gradle cannot see) |

## Subdirectories
| Directory | Purpose |
|-----------|---------|
| `src/main/kotlin/dev/notypie/impl/` | Transport and external-service adapters (see `src/main/kotlin/dev/notypie/impl/AGENTS.md`) |
| `src/main/kotlin/dev/notypie/repository/` | JPA repositories and schemas (see `src/main/kotlin/dev/notypie/repository/AGENTS.md`) |
| `src/main/kotlin/dev/notypie/templates/` | Slack message/modal builders and DSLs (see `src/main/kotlin/dev/notypie/templates/AGENTS.md`) |
| `src/main/kotlin/dev/notypie/configurations/` | `JpaConfiguration`, `RetryConfiguration` (see `src/main/kotlin/dev/notypie/configurations/AGENTS.md`) |
| `src/main/kotlin/dev/notypie/exception/` | `meeting/DatabaseException`, `JpaErrorCode` and `throwIfSchemaNotFound` (see `src/main/kotlin/dev/notypie/exception/AGENTS.md`) |
| `src/main/kotlin/dev/notypie/common/` | `JsonMapper` (Jackson 3 `jsonMapper`), the failure-boundary helpers `containFailure` / `runCatchingExceptions` (see `src/main/kotlin/dev/notypie/common/AGENTS.md`) |
| `src/test/` | H2 + `EmbeddedKafka` integration specs; `TestApplication.kt` boots the slice |
| `src/testFixtures/` | Slack payload builders and schema creators reused by `:application` |
| `src/` | Module sources: main, test, testFixtures (see `src/AGENTS.md`) |

## For AI Agents

### Working In This Directory
- **This is the containment boundary.** If a Slack type would otherwise have to appear in `domain` or
  `application`, the mapping belongs here instead. `application` may reference infra ports and mappers,
  but Slack wire DTOs (`InteractionPayload`, `SlackEventCallBackRequest`, `Block`, `Element`, ...) should
  stay inside `impl/command/slack/`.
- **Rendering happens exactly once, at deliver time.** Outbound effects are persisted to the outbox
  transport-neutral and only rendered to a Slack wire payload by `SlackOutboundRenderer` when the relay
  dispatches them. The single exception is a modal: `views.open` needs the request thread's `trigger_id`,
  which expires ~3 seconds after issuance, so `SlackOutboundStager` renders and stages modals
  synchronously. Do not add a second rendering site.
- **The outbox status transition is the concurrency contract.** `claimPending`'s `WHERE status = 'PENDING'`
  is the source of truth; only rows that actually transitioned may be dispatched. `updated_at` is touched
  on claim so health indicators age `IN_PROGRESS` rows from claim time, not creation time.
- **Host-only meeting authorization is enforced here**, in `MeetingRepositoryImpl` — not in the domain and
  not in the UI. Writes load the managed row, check host and state, then mutate and flush; the `@Version` check
  on flush rejects a concurrent writer that read the same version. Keep that shape for new host-scoped writes and
  do not add a bulk `UPDATE meetings`, which skips `@Version` (see `repository/meeting/AGENTS.md`).
- Jackson is declared per-module on purpose so `:domain`'s classpath stays Jackson-free. Do not move it
  to the root `subprojects` block.
- Spring Data JPA and Kafka are exposed as `api` here so `testFixtures` and `:application` inherit them.

### Testing Requirements
```bash
./gradlew :infrastructure:test
```
Integration specs run against **H2** and **`EmbeddedKafka`** — no external infrastructure. `TestApplication.kt`
plus `src/test/resources/application.yaml` define the slice. Repository specs come in pairs: a
`Jpa*RepositoryTest` for the query/CAS semantics and a `*RepositoryImplTest` for the mapping layer.
Parser/mapper specs use the fixtures in `src/testFixtures/kotlin/dev/notypie/impl/command/`
(`InteractionPayloadCreator`, `SlackEventCallBackRequestCreator`, `BlockActionPayloadCreator`,
`SlackEventTestFixtures`). `ViewSubmissionChannelRoutingRegressionTest` guards a previously-fixed
routing bug — never delete it as "redundant".

### Common Patterns
- Port (in `domain` or as a local interface) + `*Impl` adapter; the application layer depends on the port.
- Repository split: a Spring Data `Jpa*Repository` interface holding the queries, plus a `*RepositoryImpl`
  that maps between JPA schema classes and domain entities/DTOs.
- Schema classes live in a `schema/` subpackage next to their repository and are opened for JPA by the
  `allOpen` plugin config (`@Entity`, `@MappedSuperclass`, `@Embeddable`).
- Native queries for anything needing atomic CAS or `INSERT ... IGNORE`; JPQL/derived queries otherwise.
- Jackson access goes through the shared `jsonMapper` in `common/JsonMapper.kt`, not a new `ObjectMapper`.

## Dependencies

### Internal
- `:domain` — the only module dependency; implements its ports and maps to its entities

### External
Slack Java SDK (`slack-api-model`, `slack-api-client`, `slack-app-backend`), Spring Data JPA / Hibernate,
Spring Kafka, Spring Web (`RestClient`), Jackson 3, the MariaDB driver (H2 in tests only).

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
