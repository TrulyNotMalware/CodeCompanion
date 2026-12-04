<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-04-28 | Updated: 2026-12-04 -->

# infrastructure/exception

## Purpose
Infrastructure-side error types: the persistence-facing `DatabaseException` family under `meeting/` — the
exception, its `JpaErrorCode`, and the `throwIfSchemaNotFound` extension that repositories use to turn a `null`
lookup into a structured not-found error. `DatabaseException` extends the domain's `CodeCompanionRuntimeException`
but lives here because it is a JPA concern; `:application`'s `ControllerAdvice` imports it from
`dev.notypie.exception.meeting`. No source file sits directly in this package.

## Subdirectories
| Directory | Purpose |
|-----------|---------|
| `meeting/` | `DatabaseException`, `JpaErrorCode` and the `throwIfSchemaNotFound` extension (despite the name, both callers are in the standup lane) (see `meeting/AGENTS.md`) |

## For AI Agents

### Working In This Directory
- **`throwIfSchemaNotFound` names the receiver's static type, not the table.** `tableName` is
  `T::class.simpleName`. Both callers are in `StandupRepositoryImpl`: `getRoutine` calls it after `toRoutineDto()`
  and reports `RoutineDto`; `findLockedNudgeRecipients` calls it on the locked `StandupSessionSchema` and reports
  that name (reached from `StandupSchedulingService`, not HTTP). Call it on the schema object if you want the
  entity name in the error.
- **`JpaErrorCode` carries no HTTP status.** `ErrorCode` has only `message`, and `CodeCompanionRuntimeException`
  exposes `errorCode` and `details`. A `DatabaseException` reaching the application `ControllerAdvice` is
  logged at ERROR and answered 500 `{"error": "internal_error"}` (`handleDatabaseException`), never a 404 or an empty 200.
- The `schemaNotFound { }` builder DSL and the `ErrorBroadcaster` port with its `StdoutErrorBroadcaster` had no
  callers and were deleted on 2026-12-04 (the broadcaster was registered by `:application`'s
  `ErrorBroadcasterConfig` and injected nowhere). An error channel that comes back needs a real consumer, and it
  runs on error paths, so it must never throw.
- Domain-level errors (`ValidationException`, `CommonErrorCode`) stay in `domain/common/error`; this package
  is for infrastructure and persistence errors only.

### Testing Requirements
```bash
./gradlew :infrastructure:test --tests 'dev.notypie.exception.*' --tests 'dev.notypie.repository.standup.StandupReadQueriesTest'
```
`exception/DatabaseExceptionTest` covers `throwIfSchemaNotFound` (the thrown `DatabaseException`'s `tableName`,
`errorCode` and `details`); `repository/standup/StandupReadQueriesTest` does `shouldThrow<DatabaseException>`
for an unknown routine.

### Common Patterns
- Kotlin call sites use named parameters (`throwIfSchemaNotFound(fieldName = ..., fieldValue = ...)`).
- Not-found helpers are `inline reified` extensions on `T?` returning `T`, so callers stay non-null after
  the call. Add new ones as top-level extensions in `meeting/`, not as methods on entity classes.

## Dependencies

### Internal
- `domain/common/error/Errors.kt` — `CodeCompanionRuntimeException`, `ErrorCode`, `ExceptionArgument`

### External
None.

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
