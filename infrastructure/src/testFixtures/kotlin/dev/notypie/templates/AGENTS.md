<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-12-04 | Updated: 2026-12-04 -->

# infrastructure/src/testFixtures/kotlin/dev/notypie/templates

## Purpose
Builders for main `templates/`. Specs in `:infrastructure` and `:application` that need a real
`ModalTemplateBuilder` get it here instead of wiring its `SlackUserProfileResolver` themselves.

## Key Files
| File | Description |
|------|-------------|
| `ModalTemplateBuilderCreator.kt` | `createModalTemplateBuilder(restRequester = mockk(), clock = Clock.systemDefaultZone())` → `ModalTemplateBuilder(profileResolver = SlackUserProfileResolver(restRequester, TEST_BOT_TOKEN, clock))` with the default `ModalBlockBuilder` |

## For AI Agents

### Working In This Directory
- The default `restRequester` is a strict `mockk()`: only `approvalTemplate` calls it (through the resolver), so a
  spec that renders an approval stubs `safeGet` and passes its own requester, and any other spec that reaches Slack
  fails instead of calling the network.
- `ModalTemplateBuilder.profileResolver` and `SlackUserProfileResolver.clock` have no defaults (2026-12-04): production
  passes the context `Clock` through `SlackRequestBuilderConfiguration.slackTemplateBuilder`. Pass `clock` here when a
  spec moves time across the profile cache TTL.

### Testing Requirements
```bash
./gradlew :infrastructure:test --tests 'dev.notypie.templates.*'
```
Consumed by `ModalTemplateBuilderTest`, `BlockKitLimitsGuardTest`, `ViewSubmissionChannelRoutingRegressionTest` and,
in `:application`, `OutboxPayloadSizeGuardTest` and `StandupSummaryServiceTest`.

## Dependencies

### Internal
- `infrastructure/src/main/kotlin/dev/notypie/templates/` — `ModalTemplateBuilder`, `SlackUserProfileResolver`
- `infrastructure/src/main/kotlin/dev/notypie/impl/command/RestRequester.kt`
- `domain/src/testFixtures/kotlin/dev/notypie/domain/Constants.kt` — `TEST_BOT_TOKEN`

### External
MockK.

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
