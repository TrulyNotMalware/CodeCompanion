<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-30 | Updated: 2026-12-09 -->

# domain/src/testFixtures/kotlin/dev/notypie/domain/dto

## Purpose
The one assertion helper over `CommandOutput`, the value every `Command.handleEvent()` returns: what an empty
output looks like.

## Key Files
| File | Description |
|------|-------------|
| `Utils.kt` | `CommandOutput.isEmpty()`. `isSame`, `shouldMatchExpected` and `TestValidationData`, which no spec used, were removed on 2026-12-09 (`docs/wiki/decisions.md` #77) |

## For AI Agents

### Working In This Directory
- `isEmpty()` encodes what `CommandOutput.empty()` looks like (blank ids, `NOTHING`,
  `DO_NOTHING`, `ok = false`). Consumers: `AbstractCommandContextTest`, `EmptyContextTest`. Update it when
  `CommandOutput.empty()` gains a field, or the check silently weakens.
- Specs compare the other outputs with Kotest matchers on individual properties; do not add a second
  whole-output comparison here.
- It returns `Boolean`; wrap in `shouldBe true` at the call site.

### Testing Requirements
None of their own; they are assertion glue.

### Common Patterns
- An extension function on the production type, so a spec reads `output.isEmpty() shouldBe true`.

## Dependencies

### Internal
- `domain/command/dto/response/` (`CommandOutput`, `Status`), `domain/command/entity/CommandDetailType`

### External
None.

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
