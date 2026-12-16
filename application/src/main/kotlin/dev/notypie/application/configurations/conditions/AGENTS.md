<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-28 | Updated: 2026-12-16 -->

# application/configurations/conditions

## Purpose
The custom Spring `Condition`s that pick a deployment mode at context-refresh time, plus the
`Environment.extractAppConfig()` helper they share. Each condition binds `slack.app` itself (via
`Binder`) because conditions are evaluated before any `@ConfigurationProperties` bean exists, then
reads one field of the bound `AppConfig`: a `Mode` enum (consumed by `../ConsumerConfig.kt` and
`../KafkaConsumerConfiguration.kt`) or an on/off Boolean (`OnStandupDigestEnabled` →
`../StandupDigestConfiguration.kt`; `OnCveEnabled` → `../CveConfiguration.kt`;
`OnGoogleCalendarEnabled`/`Disabled` → `../CalendarConfiguration.kt`, the calendar schedulers and
`GoogleOAuthCallbackController`).

## Key Files
| File | Description |
|------|-------------|
| `Conditions.kt` | `OnStandupDigestEnabled` (2026-12-16: the bound `standup.digest.enabled` Boolean, gating `StandupDigestConfiguration`); `OnCveEnabled` (2026-10-26: the bound `cve.enabled` Boolean, gating `CveConfiguration`; the former `@ConditionalOnProperty(havingValue = "true")` left every CVE bean out for `1`/`yes`/`on` while the services saw CVE as on); `OnGoogleCalendarEnabled` / `OnGoogleCalendarDisabled` (2026-10-07): the bound `calendar.google.enabled` Boolean and its negation, so `yes`/`on`/`1` and `true` agree with `AppConfig` and exactly one of `CalendarConfiguration` / `CalendarDisabledConfiguration` loads (a `@ConditionalOnProperty` string compare would have matched neither for `yes`); `Environment.extractAppConfig(): AppConfig` — `Binder.get(this).bind(APP_CONFIG_PROPERTIES_PREFIX, AppConfig::class.java).orElseGet { AppConfig() }`. Four `Condition`s whose `matches(context, metadata)` read `context.environment.extractAppConfig().mode`: `OnPollingConsumer` (`outboxReadingStrategy == OutboxReaderStrategy.POLLING`), `OnCdcConsumer` (`== CDC`), `OnKafkaEventPublisher` (`eventPublisher == EventPublisherType.KAFKA`), `OnApplicationEventPublisher` (`== APPLICATION_EVENT`) |

## For AI Agents

### Working In This Directory
- Consumers: `PoolingPublisherConfig` (`OnPollingConsumer`) and `CdcPublisherConfig` (`OnCdcConsumer`)
  choose the `MessageProcessor`; `KafkaEventPublisherConfig` (`OnKafkaEventPublisher`) and
  `ApplicationEventPublisherConfig` (`OnApplicationEventPublisher`) choose the `EventPublisher`. The two pairs are independent axes — CDC + application events is a valid combo.
- Gate an on/off flag of our own beans with a `Condition` here that reads the bound Boolean (as `OnCveEnabled`
  does), not with `@ConditionalOnProperty(havingValue = "true")` or `@ConditionalOnBooleanProperty`: both compare
  the raw string (`equalsIgnoreCase("true")` in Boot 4.2.0 `OnPropertyCondition`), so `yes` / `on` / `1`, which the
  `Binder` turns into `true` for `AppConfig`, leave the beans out while the services see the flag as on. A flag that
  must agree with a third-party condition of that kind keeps the string compare on our side and a startup check
  that both match (`McpSwitchesCheck` in `../McpServerConfiguration.kt` for `spring.ai.mcp.server.enabled`).
  This applies to flags under `slack.app` bound into `AppConfig`. Dropping `havingValue` is no fix: Boot then
  treats every value except `false` as on, so `no` / `off` / `0` load the beans.
- Keep the `orElseGet { AppConfig() }` fallback: a profile with no `slack.app.mode` block must evaluate
  to the defaults (`POLLING`, `APPLICATION_EVENT`), not throw during condition evaluation.
- Every `matches` call re-binds the whole `AppConfig` tree. That is fine at startup (a handful of
  calls) but these classes are not for runtime checks — services get `AppConfig` injected.
- The properties read here are `slack.app.mode.outbox-reading-strategy` (`OutboxReaderStrategy`) and
  `slack.app.mode.event-publisher` (`EventPublisherType`); there is no `PublisherType.POOLING` mode.
- A new mode is a new `Condition` here plus a `@Conditional(OnXxx::class)` configuration in
  `../ConsumerConfig.kt`; do not add `if (config.mode == ...)` branches inside services.

### Testing Requirements
```bash
./gradlew :application:test
```
`CveConfigurationTest` (`ApplicationContextRunner`) pins `OnCveEnabled` (`true`/`TRUE`/`yes`/`on`/`1` load the CVE beans; `false`/`no`/`off`/`0`/absent do not) and `CalendarConfigurationTest` pins the calendar pair; the mode conditions have no direct spec. When adding one, build a `MockEnvironment` with
`slack.app.mode.outbox-reading-strategy=cdc` (and the publisher property), wrap it in a MockK
`ConditionContext`, and assert both the matching and the non-matching branch of each condition, plus
the empty-environment default.

### Common Patterns
- Plain `class Xxx : Condition` with a single-expression `matches` override; no state, no logging.
- One condition per enum value rather than a parameterised condition, so `@Conditional` stays
  declarative and greppable.

## Dependencies

### Internal
- `application/configurations/AppConfig.kt` — `APP_CONFIG_PROPERTIES_PREFIX`, `AppConfig.Mode`,
  `OutboxReaderStrategy`, `EventPublisherType`
- `application/configurations/ConsumerConfig.kt` — the `@Conditional` consumers

### External
Spring Boot `Binder`, Spring `Condition` / `ConditionContext` / `AnnotatedTypeMetadata`.

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
