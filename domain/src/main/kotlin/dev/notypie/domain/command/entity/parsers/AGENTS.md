<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-30 | Updated: 2026-12-09 -->

# domain/command/entity/parsers

## Purpose
Turn an inbound payload into the one `CommandContext` that should run. `AppMentionContextParser` is
the mention grammar (keyword, permission gate, argument shapes, usage text); `InteractionContextParser`
is a thin lookup from `CommandDetailType` to context.

## Key Files
| File | Description |
|------|-------------|
| `AppMentionContextParser.kt` | `internal class (commandData, mention, idempotencyKey, intents, actorRole)`. Constants `HELP_MESSAGE`, `GRANT_USAGE`, `REVOKE_USAGE`, `ROLES_USAGE`, `CVE_USAGE`, `USAGE_USAGE`, all built with `escapeMarkup()` so `<…>` placeholders reach Slack as `&lt;…&gt;`; `cve` subcommands match case-insensitively. Flow: no command structure → "Command Not supported."; first token → `CommandSet`; permission gate → denial text; then per-keyword dispatch: `notice`, `help`, `status`, `usage [days]` (`IntentContext` with `AgentUsageReport`, default `AgentUsageReport.DEFAULT_DAYS` (7); a window outside `AgentUsageReport.DAYS_RANGE` (`1..90`), a non-number or extra tokens → `USAGE_USAGE`, whose text and the `HELP_MESSAGE` usage line are built from the same constants), `ask`, `grant @user <role>`, `revoke @user`, `roles`, `cve topics` / `cve topic activate|deactivate <key>` / `cve retry all|<event-id>` (each an `IntentContext`), and the free-text fallback to `AgentChatContext`. `HELP_MESSAGE` also lists the slash commands `/standup answer [routine-name]` and `/ask <question>`; `noticeBody()` builds the `notice` body from the restored text: command word dropped, every `<@recipient>` markup removed (a hand-typed literal `<@recipient>` inside the body goes with it), line breaks kept, runs of spaces collapsed; the command-word strip in `agentPrompt()` treats NBSP, U+3000, NEL and U+001C–U+001F as separators (the tokenizer's `isWhitespace` set) and consumes every separator after the keyword, NEL included |
| `InteractionContextParser.kt` | `internal interface ContextParser { parseContext(idempotencyKey): CommandContext<out SubCommandDefinition> }` and its interaction implementation, `internal class (commandData, interaction, idempotencyKey, intents, now[, observer])`; tries `SubmissionRouter.route(interaction)` first (submission variants win, SUBMIT-without-submission → `IgnoredSubmissionContext`), then falls back to `interaction.detailType.createContext(...)` with `SubCommand.empty()` and `now` |

## For AI Agents

### Working In This Directory
- Parsers return a context and never run it; `entity/InteractionCommand` builds them lazily so a
  parse failure surfaces as an `ERROR_RESPONSE` output instead of a construction exception.
- `HELP_MESSAGE` is the only in-chat documentation of the mention and slash grammar; add a line whenever
  you add a keyword or slash command. No spec pins its wording: `AppMentionContextParserTest` checks that
  `help` yields a `TextResponseContext` whose reply is an `Ephemeral` to the requester carrying the
  constant itself (compared by reference), so editing the text needs no spec change.
- The permission check runs before the `when`, so a denied `grant` never reaches the argument checks.
  Usage errors after the gate, the denial itself, `help` and "Command Not supported." are `TextResponseContext`
  ephemerals to the actor (`recipient = publisherId`).
- The agent prompt is `mention.text` (the restored message: links, code blocks and other people's mentions
  included) when the transport supplied it, the joined `commandTokens` otherwise. `ask` drops the first
  whole-word occurrence of the keyword (the text may lead with `<@alice> ask …`, so a prefix check is not
  enough); the `UNKNOWN` fallback keeps everything ("what does status mean" must not lose "what"). `threadId` is `(thread ?: message)?.raw` — a top-level mention anchors a
  new thread at itself.
- Argument shapes are strict: `grant` needs exactly one mentioned user and exactly two tokens; `revoke`
  one user and one token; `roles` one token; `cve retry <id>` needs a `Long`. Topic keys are lowercased
  before they reach `CveSetTopicActive`.
- `mention.commandTokens` and `mentionedUserIds` are already bot-filtered and split by
  `infrastructure/impl/command/SlackInboundMapper.kt`; `hasCommandStructure == false` means Slack sent
  no `rich_text_section`, and an empty token list with structure throws `IllegalArgumentException`
  (caught upstream).
- `InteractionContextParser` passes an empty `SubCommand`; `createContext` substitutes
  `MeetingSubCommandDefinition.NONE` for `MEETING_CREATE_REQUEST` itself. `createContext` names every
  `CommandDetailType` explicitly (no `else`), so a new value does not compile until it is placed. The
  values placed in the `EmptyContext` group resolve an interaction of that type to `EmptyContext`, which
  `Command.executeInteraction()` turns into an `ERROR_RESPONSE` (it is not a `ReactionContext`);
  submission routes never reach it — `SubmissionRouter` intercepts them first.

### Testing Requirements
```bash
./gradlew :domain:test --tests 'dev.notypie.domain.command.parsers.*'
```
`AppMentionContextParserTest` (keyword routing, permission denial, usage strings, help text, CVE
sub-dispatch), `InteractionContextParserTest` (detail type → context class, submission precedence)
and `SubmissionRouterTest` (variant routing, ignore reasons, variant-wins policy). Mention inputs come
from `InboundCommandCreator` in `testFixtures`; specs live under
`domain/src/test/kotlin/dev/notypie/domain/command/parsers/`.

### Common Patterns
- One private `xxxContext()` builder per keyword returning the concrete context type, with early
  `return usageContext(...)` guards for malformed arguments.
- `commandData.extractBasicInfo(idempotencyKey = idempotencyKey)` recomputed per context rather than
  cached, so every context gets the same key.

## Dependencies

### Internal
- `command/authorization`, `command/entity/CommandSet`, `command/entity/CommandDetailType.createContext`,
  `command/entity/context/*`, `command/inbound`, `command/intent`

### External
`java.util` (`LinkedList`, `UUID`) only.

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
