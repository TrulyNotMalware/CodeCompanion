<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-30 | Updated: 2026-12-04 -->

# application/src/testFixtures/kotlin/dev/notypie/application/service/standup

## Purpose
Builder for `NudgeCandidateSession`, the repository projection `StandupSchedulingService` reads to decide
which members still owe an answer before cutoff, and a small JPA context in which the standup repository and the
outbox share one real transaction.

## Key Files
| File | Description |
|------|-------------|
| `NudgeCandidateSessionCreator.kt` | `createNudgeCandidateSession(sessionId = 1L, sessionUid = random, routineUid = random, cutoffAt = 2026-05-01T02:00:00Z, sentMemberIds = {}, answeredUserIds = {}, skippedUserIds = {})` |
| `StandupOutboxJpaTestContext.kt` | `StandupOutboxJpaTestConfiguration` (not `@Configuration`, for the reason in `outbox/AGENTS.md`: a `@SpringBootTest` scan under `dev.notypie` would register its repositories twice): `@EnableTransactionManagement`, `@EnableJpaRepositories` over the `repository.outbox` and `repository.standup` packages, a uniquely named embedded H2, an EntityManagerFactory over `repository.outbox.schema` and `repository.standup.schema` with DDL generation, `JpaTransactionManager`, `JdbcTemplate`, and a `StandupRepository` bean built from `StandupRepositoryImpl`, so its `@Transactional` methods run behind the Spring proxy. `OutboxWritingEventPublisher` is an `EventPublisher` that writes each staged message as an outbox row in the caller's transaction (the body of the relay's BEFORE_COMMIT `saveOutboxMessage`). `createStandupOutboxJpaContext()` returns the `AnnotationConfigApplicationContext`; the caller closes it. Kept apart from `outbox/createOutboxJpaContext()` so the shared context's scan does not grow (2026-12-04) |

## For AI Agents

### Working In This Directory
- Consumers: `createNudgeCandidateSession` → `StandupSchedulingServiceTest` (nudge branch);
  `createStandupOutboxJpaContext` → `StandupSkipOutboxAtomicityTest`. The default `cutoffAt` matches domain's
  `createStandupSession` / `createStandupSessionDto`, so a spec can mix this projection with a session DTO
  for the same day without re-aligning times.
- `sentMemberIds` minus `answeredUserIds` is the nudge target set — set both explicitly when asserting who
  receives a DM.
- Routine, session and answer entities/DTOs come from domain fixtures
  (`domain/src/testFixtures/.../domain/standup/StandupTestFixtures.kt`); only projections owned by
  infrastructure's `repository.standup` and the JPA context belong here.
- Read the repository through `context.getBean(StandupRepository::class.java)`: the bean is a JDK proxy of the interface,
  and a `StandupRepositoryImpl` built by hand would skip the `@Transactional` propagation a rollback case pins.

### Testing Requirements
No spec for the fixtures themselves; `StandupSchedulingServiceTest` and `StandupSkipOutboxAtomicityTest` are the coverage.

### Common Patterns
- Random `UUID`s for identity fields, fixed `Instant` literals for time fields.

## Dependencies

### Internal
None.

### External
- `dev.notypie.repository.standup.NudgeCandidateSession`, `StandupRepository`, `StandupRepositoryImpl`, the `Jpa*`
  standup repositories and `repository.outbox.MessageOutboxRepository` from `:infrastructure`
- Spring Data JPA, Hibernate, `spring-jdbc` embedded H2

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
