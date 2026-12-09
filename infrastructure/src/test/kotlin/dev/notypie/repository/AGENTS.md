<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-28 | Updated: 2026-12-09 -->

# infrastructure/src/test/kotlin/dev/notypie/repository

## Purpose
Specs for the persistence lanes in main `repository/`. Each covered lane follows the
pairing convention: `Jpa*RepositoryTest` is a `@DataJpaTest` on the shared H2 that exercises real JPQL and
native CAS statements, and `*RepositoryImplTest` is a plain Kotest spec with a MockK'd JPA repository that
pins the mapping/delegation layer. Coverage gaps as of this writing: `agent/` and `mcp/` have
only the H2 specs listed below (`standup/` has `StandupRepositoryImplTest` and `StandupReadQueriesTest`, `authorization/` has `UserCommandRoleRepositoryImplTest`), and `JpaCveSubscriptionRepository` has no H2 spec. `outbox/` covers the codec,
the row builder and, in `MessageOutboxRepositoryTest`, every native claim / renew / defer / complete /
abandon / purge statement of `MessageOutboxRepository` on H2.

## Key Files
| File | Description |
|------|-------------|
| `NativeQueryStatusLiteralTest.kt` | Plain `StringSpec` guard: every `'QUOTED_CONSTANT'` in a native `@Query` of the eight status-CAS repositories must be a constant of that table's status enum (`MessageStatus`, `CveSummaryStatus`, `CveDeliveryStatus`, `MeetingReminderStatus`, `DispatchStatus`, `SessionStatus`, `CalendarSyncStatus`, `AgentAskTurnStatus`), and a classpath scan of `dev.notypie.repository` fails if another repository starts quoting constants without a mapping. Renaming a constant still needs a data migration; this only stops the SQL from silently matching nothing |
| `MigratedSchemaValidationTest.kt` | `@DataJpaTest` `StringSpec` that runs only when `MIGRATED_SCHEMA_JDBC_URL` is set (`@EnabledIf(MigratedSchemaConfigured::class)`; with `MIGRATED_SCHEMA_USERNAME` / `MIGRATED_SCHEMA_PASSWORD`), i.e. in the `Migration check` workflow or by hand after `scripts/verify-migrations.sh`; the ordinary test run skips it without starting a context. It connects with `ddl-auto=none` to the MariaDB database the migration scripts built, reads `INFORMATION_SCHEMA` and writes nothing. Three cases: every mapped column exists there (the mapped set comes from Hibernate's mapping model: identifier plus every non-formula selectable of each entity); every `NOT NULL` column without a default or `auto_increment` is a mapped column; every `@Table` index and unique constraint and every `@Column(unique = true)` has an index there on the same ordered columns, unique where declared, with the mapping's name where it gives one. It does not compare types, lengths or nullability, and it does not use `ddl-auto=validate`, which rejects the scripts' `CHAR(36)` for a UUID property. `infrastructure/build.gradle.kts` makes a test run that sets the variable never up to date and never cached. Mutation-checked 2026-12-09 on MariaDB 10.11.14: dropping a mapped column, adding an unmapped `NOT NULL` column, turning a unique key into a plain index and renaming an index each fail exactly one case |
| `SchemaNullabilityTest.kt` | `@DataJpaTest` `StringSpec` reading H2's `INFORMATION_SCHEMA.COLUMNS`: `outbox_message.status` and `meeting_participants.absent_reason`, both non-null Kotlin properties, are `NOT NULL` in the schema Hibernate generates. It sees only the generated schema; an existing MariaDB column keeps whatever nullability it was created with |

## Subdirectories
| Directory | Purpose |
|-----------|---------|
| `agent/` | `AgentSessionRepositoryImplTest` — the provider-session upsert on H2 MariaDB mode and its no-read-before-write shape; `AgentTurnHistoryRepositoryImplTest` — the windowed usage aggregates; `AgentAskTurnRepositoryTest` — the `/ask` turn ledger's CAS statements, counters, `recordDelivered` and `findResumable` (see `agent/AGENTS.md`) |
| `authorization/` | `UserCommandRoleRepositoryImplTest` — changing a user's grant in place (see `authorization/AGENTS.md`) |
| `cve/` | Four `Jpa*` H2 specs + five `*Impl` delegation specs for topics, events, subscriptions, deliveries, collect ledger (see `cve/AGENTS.md`) |
| `mcp/` | `McpToolCallHistoryRepositoryImplTest` — tool-call counts per tool and outcome since a window start (see `mcp/AGENTS.md`) |
| `meeting/` | `JpaMeetingRepositoryTest`, `MeetingRepositoryImplTest`, and the Spring-booting `MeetingRepositoryWriteTest` (see `meeting/AGENTS.md`) |
| `outbox/` | `MessageOutboxRepositoryTest` (H2 native statements), `OutboundMessageCodecTest`; `schema/` holds `OutboxMessageTest` (see `outbox/AGENTS.md`) |
| `standup/` | `JpaStandupSessionRepositoryTest` (both collections map each answer once), `StandupDispatchSweepTest` (clock-bound stuck sweep), `StandupRepositoryImplTest` (adapter writes, CAS, skip/answer and lock-order handshakes on a committed H2) and `StandupReadQueriesTest` (the six read queries at their boundaries, fetch pinned by calling the unproxied Impl outside a transaction) (see `standup/AGENTS.md`) |
| `calendar/` | `JpaGoogleOAuthStateRepositoryTest` (single-use consume CAS, per-user delete, purge), `GoogleCalendarConnectionRepositoryImplTest` (upsert in place, delete, active-connection check, `markRevoked`, the `@Version` races of reconnect and disconnect) and `JpaMeetingCalendarEventRepositoryTest` (mirror queue on its own `MODE=MariaDB` H2 database: enqueue upsert/touch, claim snapshot, generation CAS on success and failure, delete/release, retry/fail, stuck sweep, per-user fail and the id-bounded revive (`touchForUser`), worker transaction guard, sync view) (see `calendar/AGENTS.md`) |

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
