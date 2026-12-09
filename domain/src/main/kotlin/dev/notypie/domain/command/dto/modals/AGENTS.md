<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-30 | Updated: 2026-12-04 -->

# domain/command/dto/modals

## Purpose
Transport-neutral descriptions of interactive message content — approval prompts, user pickers and text
inputs. Contexts put them inside `MessageContent` / `OutboundMessage.Approval`; the
infrastructure template builders turn them into Block Kit.

## Key Files
| File | Description |
|------|-------------|
| `ApprovalContents.kt` | `ApprovalContents(headLineText = "Approval Requests", type = SIMPLE_REQUEST_FORM, reason, subTitle = "", publisherId, approvalButtonName = "Approval", rejectButtonName = "Deny", idempotencyKey, commandDetailType)`; `ApprovalContentType` (`SIMPLE_REQUEST_FORM`, `FINAL_CONFIRM_FORM` — the latter unused) |
| `InputContents.kt` | `MultiUserSelectContents(title, placeholderText)` — used only by infrastructure templates; `TextInputContents(title, placeholderText)` |

## For AI Agents

### Working In This Directory
- `ApprovalContents.idempotencyKey` + `commandDetailType` become the button value that routes the
  click back to a context. `RequestMeetingContext.sendNotice` sets `MEETING_APPROVAL_REQUEST` here — this
  value, not the `runCommand` detail type, is what `SlackInteractionRequestParser` reads.
- `ApprovalContents` has no `time` field (removed 2026-12-04: nothing read it, and its `now()` default made
  equal approvals unequal). Outbox rows written before still carry a `time` key, which the codec ignores.
- These DTOs travel inside `MessageContent.MeetingRequest` and `OutboundMessage.Approval`,
  which the outbox codec persists as JSON; renaming any field here changes stored outbox rows.
- Renderers: `infrastructure/templates/SlackTemplateBuilder.kt` and `ModalTemplateBuilder.kt`. Add a
  DTO here only when a new Block Kit element needs domain-side data; otherwise extend `MessageContent`.

### Testing Requirements
No domain spec targets these DTOs; they are built by the contexts that emit them:
```bash
./gradlew :domain:test --tests 'dev.notypie.domain.command.context.ApprovalCallbackContextTest'
```
Rendering is pinned by `:infrastructure:test --tests '*ModalTemplateBuilderTest'`.

### Common Patterns
- `data class` with defaulted display strings so contexts only pass what varies.

## Dependencies

### Internal
- `command/entity/CommandDetailType`

### External
`java.util.UUID` only.

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
