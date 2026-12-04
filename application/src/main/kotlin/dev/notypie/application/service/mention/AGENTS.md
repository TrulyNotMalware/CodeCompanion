<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-30 | Updated: 2026-12-04 -->

# application/service/mention

## Purpose
Turns a Slack `app_mention` event callback into an `InteractionCommand` and runs it through
`CommandExecutor`. This is the only inbound entry point that resolves the actor's role, so every
`@bot ...` command (status, role grant/revoke, cve topic ops, agent turns) is gated here before the
domain context sees it.

## Key Files
| File | Description |
|------|-------------|
| `AppMentionEventHandler.kt` | Interface: `parseAppMentionEvent(headers, payload): InboundCommand`, `handleEvent(commandData): CommandOutput`, `handleEvent(headers, payload): CommandOutput`. Taken by `SlackEventController` and `SocketModeReceiver` |
| `SlackMentionEventHandlerImpl.kt` | `@Service` taking the context's `Clock`, whose `LocalDateTime.now(clock)` goes into the `InteractionCommand` (`now` is required there; no mention context reads it). Constants `SLACK_APPID_KEY_NAME = "api_app_id"` and `SLACK_APP_NAME = "CodeCompanion"` (the latter is reused by `SlackInteractionHandlerImpl`). Parse: `resolveAppId` (throws `AppIdNotFoundException` / `APP_ID_NOT_FOUND`), `jsonMapper.convertValue(payload, SlackEventCallBackRequest)` (a failed binding throws `InvalidEventPayloadException` / `INVALID_EVENT_PAYLOAD`), `resolveCommandType` validates `SlackEventType.valueOf(type.uppercase())` (throws `UnsupportedSlackCommandTypeException` / `UNSUPPORTED_SLACK_COMMAND_TYPE`), then `toMentionInboundCommand(appId, channelName, actorName)`. Takes the `PlatformTransactionManager`; neither `handleEvent` overload is `@Transactional`. `handleEvent(commandData)` builds the command first (`buildCommand` sets `actorRole = commandRoleResolver.resolve(userId = commandData.actorId)`, outside any transaction, so a failed role query degrades to `USER` without leaving the mention transaction rollback-only) and then runs only `commandExecutor.execute` in a `TransactionTemplate` (rolls back on any `Throwable`) |

## For AI Agents

### Working In This Directory
- **Role is resolved per call** through `CommandRoleResolver.resolve(userId = commandData.actorId)`
  (bootstrap-admins config → `user_command_role` row → `USER`). Never cache it on the bean; a
  mid-conversation revoke must apply to the next mention.
- **One transaction, around the execution only.** Parsing and the role lookup run before it; the
  `TransactionTemplate` in `handleEvent(commandData)` is the boundary. `BEFORE_COMMIT` listeners
  (`MeetingServiceImpl.createNewMeeting`, `SlackMessageRelayServiceImpl.saveOutboxMessage`) attach to it,
  and `CommandExecutor` re-throws so a publish failure rolls the whole mention back. Do not put the role
  lookup back inside it.
- **Our own messages and user-less mentions are dropped** (`isIgnoredMention`: no `event.user`, or `event.app_id`
  / `event.bot_profile.app_id` equals the envelope's `api_app_id`). `handleEvent(headers, payload)` returns
  `CommandOutput.empty()` — a 200 no-op, so Slack does not retry — before parsing, resolving a role or opening the
  transaction. Our own AI answer can echo `<@bot>`, and a reply must never start another turn (a self-reply
  loop); a workflow post has no human actor (and no `user`, which also failed `EventCallbackData`
  deserialization with a 500 that Slack retried three times), and workflow-triggered commands would need an
  explicit allow-list decision first. `bot_id` alone is **not** a reason: a person posting through another app
  (a user-token integration) carries that app's `bot_id` next to their own `user`. `SlackEventController` still
  logs the ignored output's `ok = false` at `WARN`.
- **Idempotency** comes from `IdempotencyCreator.create(data = commandData)`; a Slack retry of the same
  event yields the same key, which is what the outbox and the domain contexts dedupe on.
- `channel_name` / `user_name` do not exist on an `app_mention` callback (they are slash-command form
  fields), so the handler reads them as optional strings and passes `""` when absent — consumers such as
  `AgentConverseService.contextPrompt` fall back to `<@id>` / `<#id>` mentions on blank. Never use
  `.toString()` on a nullable payload lookup here; that once produced the literal `"null"`.
- `resolveCommandType` only rejects unknown transport types; the resulting `SlackEventType` is discarded
  and `toMentionInboundCommand` does the actual mapping. Do not grow this handler with new parsing.
- The non-`app_mention` filter lives upstream: `SlackEventController` ACKs other event types with an empty
  200, `SocketModeReceiver.handleEvent` forwards only `event.type == "app_mention"`.

### Testing Requirements
```bash
./gradlew :application:test --tests 'dev.notypie.application.service.mention.SlackMentionEventHandlerImplTest'
```
Spec under `application/src/test/kotlin/dev/notypie/application/service/mention/`. Fixture:
`createAppMentionPayload` (application testFixtures, same package). MockK `CommandExecutor` and
`CommandRoleResolver`; assert the `InteractionCommand` passed to `execute` (app name, role, idempotency
key) and the thrown `AppIdNotFoundException` / `UnsupportedSlackCommandTypeException` / `InvalidEventPayloadException` for bad payloads.

### Common Patterns
- Interface + `Impl` pair; controllers depend on the interface.
- `exceptionDetails { key value v because "..." }` DSL from `domain/common/error` for typed parse errors.
- `runCatching { enumValueOf }.getOrElse { throw Typed(...) }` for transport enum validation.
- `jsonMapper` (`infrastructure/common`) for `Map → DTO` conversion, never a fresh `ObjectMapper`.

## Dependencies

### Internal
- `application/service/command/` — `CommandExecutor`, `CommandRoleResolver`
- `application/common/IdempotencyCreator`
- `application/exception/` — `AppIdNotFoundException`, `UnsupportedSlackCommandTypeException`, `InvalidEventPayloadException`,
  `PayloadParseErrorCode`
- `infrastructure/impl/command/slack/` — `SlackEventCallBackRequest`, `SlackEventType`,
  `SlackMentionMapper.toMentionInboundCommand`
- `infrastructure/common/jsonMapper`
- `domain/command/entity/InteractionCommand`, `domain/command/inbound/InboundCommand`,
  `domain/command/dto/response/CommandOutput`, `domain/common/error/exceptionDetails`

### External
Spring `@Service`, `PlatformTransactionManager` / `TransactionTemplate`, `MultiValueMap`.

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
