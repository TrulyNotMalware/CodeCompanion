<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-28 | Updated: 2026-12-23 -->

# domain/command/parsers (test)

## Purpose
Routing specs for the two `ContextParser` implementations in main `command/entity/parsers/`: which
`CommandContext` a mention or an interaction resolves to, and — for mentions — whether the actor's
`UserRole` is allowed to reach it. The rich-text flattening that produces the mention tokens lives in
infrastructure (`SlackMentionMapperTest`); here a `MentionInvocation` is fed in directly.

## Key Files
Both specs are Kotest `BehaviorSpec`s.

| File | Description |
|------|-------------|
| `AppMentionContextParserTest.kt` | `AppMentionContextParser(commandData, mention, idempotencyKey, intents, actorRole)`. **Routing** (as `ADMIN`): `notice` → `NoticeContext`, `help` → `TextResponseContext`, `status` → `StatusContext`, `ask …` → `AgentChatContext` with the keyword stripped (the prompt is exactly `what is X` after NBSP, U+2028, NEL, U+001F and `\n` + NEL separators), `message` as thread anchor, and an enclosing `thread` winning over `message`; unknown free text → `AgentChatContext` with the full text as prompt; no command structure → `TextResponseContext`; command structure but zero tokens → `IllegalArgumentException`. **Authorization**: `USER` is denied `status`, `usage`, `notice`, and free text with the exact denial strings, but `help` routes; `AI_USER` may `ask` but not `status`; `DEVELOPER` may `notice` and `ask` but not `grant` or `cve`. **Role management**: `grant @user <role>` → `GrantRole`, `revoke @user` → `RevokeRole`, `roles` → `ListRoles`; missing mention, extra tokens, or unknown role → `GRANT_USAGE` / `REVOKE_USAGE` / `ROLES_USAGE` text instead of an intent; a well-formed `grant`, `revoke` and `roles` each route to `IntentContext` (exact class). **CVE ops**: `cve topics` → `CveListTopics`, `cve topic activate\|deactivate <key>` → `CveSetTopicActive` (key lower-cased), `cve retry all` → `CveRetryDeadLetters`, `cve retry <id>` → `CveRetryDeadLetter`; no sub-command, unknown sub-command, or non-numeric id → `CVE_USAGE`. **Usage** (as `DEVELOPER`): `usage` → `IntentContext` queuing `AgentUsageReport(days = 7)`, `usage 30` → 30, `1` and `90` accepted; `abc`, `0`, `91` or `usage 7 extra` → `USAGE_USAGE`. Uses `createIntentQueue`, `createMentionInboundCommand`, `TEST_MESSAGE_TS`, `TEST_THREAD_TS`, `TEST_USER_ID`, `TEST_USER_NAME` With a restored `text`, `ask` prompts with that text minus the keyword (link, `<@id>` and code block kept); with the text leading `<@U_ALICE> ask why is the task red?\n> ask later` only the first whole-word `ask` goes (`task` and the quoted `ask` stay); free text prompts with the whole trimmed text. Every `TextResponseContext` reply (help, usage hints, denials) is asserted as an `Ephemeral`; `help` and the denial helper also pin `recipient = UserRef(TEST_USER_ID)`, and `help` carries `HELP_MESSAGE` with no headline; `help`, `grant` and `cve` usage pin the escaped `&lt;…&gt;` placeholders, `cve Topics` / `cve Topic Activate` resolve ignoring case, and a multi-line `notice` body keeps its line break with the mention markup dropped. |
| `InteractionContextParserTest.kt` | `InteractionContextParser.parseContext` (built with `now = TEST_NOW`) by `CommandDetailType`: `APPROVAL_REQUEST` (retired approval form) → `EmptyContext`, `APPROVAL_CALLBACK` → `ApprovalCallbackContext`, `MEETING_CREATE_REQUEST` → `RequestMeetingContext`, `MEETING_APPROVAL_REQUEST` → `MeetingApprovalResponseContext`, `CANCEL_MEETING` → `CancelMeetingContext`, `MEETING_RESCHEDULE_REQUEST` → `RescheduleMeetingContext`, `MEETING_ADD_PARTICIPANT_REQUEST` → `AddParticipantContext`, `MEETING_REMOVE_PARTICIPANT_REQUEST` → `RemoveParticipantContext`, `STANDUP_PROMPT` → `StandupFillContext`, `STANDUP_SETUP_REQUEST` → `StandupSlashContext` (one `Map<CommandDetailType, KClass<*>>` compared by exact class), anything else (`SIMPLE_TEXT`) → `EmptyContext`; a submission-bearing interaction → its leaf (submission routing wins); a SUBMIT detail type without a submission → `IgnoredSubmissionContext`. Uses `createInboundInteraction`, `createInteractionResponseInboundCommand`, `createIntentQueue` |
| `MentionPermissionMatrixTest.kt` | Every `CommandSet` × every `UserRole`, compared with a lowest-role table written from the README role table (Bot Commands & Roles) and the `HELP_MESSAGE` text (`help` USER; `ask` and free text AI_USER; `notice`, `status`, `usage` DEVELOPER; `grant`, `revoke`, `roles`, `cve` ADMIN) instead of from `requiredPermission`. A denial is a `TextResponseContext` whose ephemeral starts with "You don't have permission to use"; a command that merely answers with usage text is not a denial. A new `CommandSet` entry without a table row fails the first case |
| `SubmissionRouterTest.kt` | `SubmissionRouter.route` (Phase 11): every variant reaches its own leaf regardless of the envelope detail type (variant wins; the detail types derived from one sample per `InboundSubmission` variant equal the `isSubmissionRoute` set), parser rejection → `IgnoredSubmissionContext` + `PARSE_REJECTED` observed, missing submission on a SUBMIT route → `MISSING_SUBMISSION` observed, non-submission interactions → `null` (detail-type routing continues) |

## For AI Agents

### Working In This Directory
- A new mention keyword needs three things here: a routing case (as `ADMIN`), an authorization case
  for the first role that must be denied, and — if it carries arguments — the usage-text fallbacks.
- Denial strings are asserted verbatim. Change them in `AppMentionContextParser` and here together.
- The routing cases share one top-level `intents` queue but never drain it; cases that call
  `runCommand()` create their own queue (`askIntents`, `fallbackIntents`, ...). Follow that split so
  effect assertions stay isolated.
- When a new `CommandDetailType` gets a branch in `InteractionContextParser`, add its `when` to
  `InteractionContextParserTest` — the parser spec is the cheapest place to catch a mis-wired enum.

### Testing Requirements
```bash
./gradlew :domain:test --tests 'dev.notypie.domain.command.parsers.*'
```

### Common Patterns
- Local helpers inside the spec body (`createParser(...)`, `mentionOf(...)`, `deniedMarkdown(...)`,
  `firstEffectOf(...)`, `usageOf(...)`) keep each `when` to one line of intent; reuse them rather
  than re-inlining parser construction.
- Routing asserted with `shouldBeInstanceOf<XContext>()`; effects asserted by calling `runCommand()`
  on the returned context and reading `queue.snapshot().first()`.

## Dependencies

### Internal
- `dev.notypie.domain.command.entity.parsers.{AppMentionContextParser, InteractionContextParser}` and
  their `*_USAGE` constants; `entity.context.*` / `entity.context.form.*` (routing targets);
  `command.authorization.UserRole`; `command.intent.{CommandIntent, IntentQueue}`;
  `command.inbound.{MentionInvocation, MessageHandle}`; `command.outbound.{OutboundMessage, MessageContent}`.
- `testFixtures` — `command/InboundCommandCreator.kt`, `command/InboundInteractionInputCreator.kt` (including
  `createAddParticipantSubmission` / `createRemoveParticipantSubmission` / `createRescheduleMeetingSubmission` in `SubmissionRouterTest`),
  `command/MockEventBuilderCreator.kt`, `Constants.kt`.

### External
- Kotest (`BehaviorSpec`, `shouldThrow`, `shouldBe`, `shouldBeInstanceOf`), `java.util.UUID`.

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
