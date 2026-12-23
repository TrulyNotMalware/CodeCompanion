<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-30 | Updated: 2026-12-09 -->

# domain/command/dto/response

## Purpose
The value `Command.handleEvent()` returns: metadata about how the run went (`ok`, `status`, routing
type, error reason). It is deliberately not the list of effects — those come from `drainIntents()`.

## Key Files
| File | Description |
|------|-------------|
| `CommandOutput.kt` | `open class CommandOutput(ok, apiAppId, status, commandDetailType, idempotencyKey, publisherId, channel, errorReason = "", messageTs = "")`; factories `empty()` (`ok = false`, `DO_NOTHING`, random key), `fail(basicInfo, commandDetailType, reason)`, `success(basicInfo, commandDetailType)`. The `commandType` property and the `CommandType` enum behind it (`SIMPLE` / `PIPELINE` / `RESPONSE` / `EXTERNAL_API`: every context and the dispatcher wrote one, nothing read it) were removed on 2026-12-09 (`docs/wiki/decisions.md` #77) |
| `Status.kt` | `SUCCESS`, `FAILED`, `DO_NOTHING`. `IN_PROGRESSED` (produced by nothing) and `Status.isOk` (called by nothing) were removed on 2026-12-09 (`docs/wiki/decisions.md` #77) |

## For AI Agents

### Working In This Directory
- A `fail(...)` output does not cancel queued effects. `CommandContext.createErrorResponse` queues an
  error ephemeral *and* returns `fail`; `application/service/command/CommandExecutor.kt` drains and
  delivers regardless of `ok`. Never gate `drainIntents()` on `ok`.
- `open` exists for exactly one subclass, `entity/slash/RequestMeetingContextResult` (adds `meeting`),
  which `application/service/meeting/MeetingServiceImpl.createNewMeeting` consumes. Note that
  `RequestMeetingContext.interactionResults` hard-codes `ok = true` even for `status = FAILED`, so
  consumers of that subclass must read `status`.
- `empty()` is what `EmptyContext` and every no-op path return: `ok = false` with `DO_NOTHING`. Treat
  "not ok" as "nothing to do" unless `status == FAILED`.
- `messageTs` is set only by the dispatcher's `successOutput` (`impl/command/event/SlackCommandOutputs.kt`, the
  `chat.postMessage` ts); contexts leave it blank. The `token` field (Slack's verification token, never read) was
  removed on 2026-10-20 (`docs/wiki/decisions.md` #50).
- `Command.handleEvent()`'s `Exception` catch uses `fail(..., ERROR_RESPONSE, ...)`.

### Testing Requirements
```bash
./gradlew :domain:test --tests 'dev.notypie.domain.command.entity.CommandTest'
```
Every context spec asserts `output.ok` / `output.status` / `output.commandDetailType`.

### Common Patterns
- Contexts return `CommandOutput.success(basicInfo = commandBasicInfo, commandDetailType = commandDetailType)`
  — copy the factory form rather than the constructor.

## Dependencies

### Internal
- `command/dto/CommandBasicInfo`, `command/entity/CommandDetailType`

### External
`java.util.UUID` only.

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
