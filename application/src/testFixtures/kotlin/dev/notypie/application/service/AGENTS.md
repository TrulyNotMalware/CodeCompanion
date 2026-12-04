<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-30 | Updated: 2026-12-04 -->

# application/src/testFixtures/kotlin/dev/notypie/application/service

## Purpose
Mirror of `dev.notypie.application.service`. No files at this level; one subpackage per service lane that
has spec inputs worth sharing.

## Subdirectories
| Directory | Purpose |
|-----------|---------|
| `cve/` | `ai/` — `createSummaryRequest` (see `cve/AGENTS.md`) |
| `meeting/` | `createAgendaItem`, `createAgendaCandidateMeeting`, `createReminderCandidateMeeting` (see `meeting/AGENTS.md`) |
| `mention/` | `createAppMentionPayload` — raw Slack `app_mention` event map (see `mention/AGENTS.md`) |
| `relay/` | `createCdcEnvelope`, `createOutboxAfterImage` — Debezium `Envelope` for `DebeziumLogTailingProcessorTest` (see `relay/AGENTS.md`) |
| `standup/` | `createNudgeCandidateSession`, `createStandupOutboxJpaContext` — standup + outbox JPA context on H2 (see `standup/AGENTS.md`) |

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
