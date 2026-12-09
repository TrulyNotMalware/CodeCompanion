<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-28 | Updated: 2026-12-04 -->

# infrastructure/exception/meeting

## Purpose
The persistence-side not-found error family: `DatabaseException`, its `JpaErrorCode`, and the
`throwIfSchemaNotFound` extension that turns a `null` lookup into a structured exception. Despite the package
name both callers are in the standup lane; the meeting lane's `getMeeting` was deleted on 2026-12-04.

## Key Files
| File | Description |
|------|-------------|
| `DatabaseException.kt` | `class DatabaseException(val tableName: String, errorCode: ErrorCode, details: List<ExceptionArgument>) : CodeCompanionRuntimeException`; `enum JpaErrorCode { TABLE_NOT_FOUND("Table not found.") }`; `inline fun <reified T : Any> T?.throwIfSchemaNotFound(fieldName: String, fieldValue: Any, reason: String? = null): T` |

## For AI Agents

### Working In This Directory
- **Two call sites, both in `StandupRepositoryImpl`:** `getRoutine` (`fieldName = "routineUid"`, after
  `toRoutineDto()`, so it reports `RoutineDto`) and `findLockedNudgeRecipients` (`fieldName = "sessionUid"`, on the
  locked `StandupSessionSchema`, so it reports `StandupSessionSchema`; reached from `StandupSchedulingService`, not
  HTTP). `tableName` is `T::class.simpleName`, the receiver's static type; call the extension on the schema object
  if the entity name matters.
- **The default `reason`** is `"<T> with <fieldName>=<fieldValue> not found."`; pass `reason` only to
  override it. `fieldValue` is stored via `toString()`, so UUIDs and Longs are fine.
- Add new not-found helpers as top-level extensions in this file (the `schemaNotFound { }` builder DSL, which
  had no callers, was deleted on 2026-12-04).
- `JpaErrorCode` has no HTTP status; `ControllerAdvice` answers a `DatabaseException` with 500
  `{"error": "internal_error"}` (see `../AGENTS.md`).

### Testing Requirements
```bash
./gradlew :infrastructure:test --tests 'dev.notypie.repository.standup.StandupReadQueriesTest' \
  --tests 'dev.notypie.exception.DatabaseExceptionTest'
```
`DatabaseExceptionTest` covers `throwIfSchemaNotFound`; `StandupReadQueriesTest` has the
`shouldThrow<DatabaseException>` for an unknown routine.

### Common Patterns
- `inline reified` extension on `T?` returning `T` so call sites stay non-null.
- Named arguments at every Kotlin call site (`throwIfSchemaNotFound(fieldName = ..., fieldValue = ...)`).

## Dependencies

### Internal
- `domain/common/error/Errors.kt` — `CodeCompanionRuntimeException`, `ErrorCode`, `ExceptionArgument`
- Consumers: `repository/standup/StandupRepositoryImpl`, `:application` `ControllerAdvice`

### External
None.

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
