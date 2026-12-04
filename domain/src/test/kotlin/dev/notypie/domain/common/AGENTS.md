<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-28 | Updated: 2026-12-04 -->

# domain/common (test)

## Purpose
Specs for the validation DSL in `domain/common/` — the `validate { }`
builder and the infix matchers every entity (`Meeting`, `Routine`, `StandupSession`, ...) uses in
its `init` block.

## Key Files
| File | Description |
|------|-------------|
| `SafeTextTest.kt` | `escapeMarkup`: `<!channel>` and `<url\|label>` become literal, `&` is escaped first so an existing entity is not decoded back into markup, plain emphasis passes through unchanged. `takeSurrogateSafe`: a limit between the two halves of a surrogate pair drops the pair, a limit right after it keeps it, a text within the limit comes back unchanged even when it already ends in a lone high surrogate, and a zero limit gives `""`. `takeEntitySafe`: a text that fits comes back unchanged (even ending in `&am`), a cut inside `&amp;` drops the partial entity, a whole entity ending exactly at the limit is kept, a shorter `&lt;` ending at the limit is kept by its `;` alone (its `&` is inside the window), an `&` with no `;` exactly 5 characters back (`ab&cdef`) is kept by the strict window boundary alone, a lone `&` at the cut is dropped, an `&` further back than one entity with no `;` (`R&D not`) is kept, and a lone high surrogate at the cut is dropped. `splitLineBreaks`: LF, CR, CRLF, U+2028, U+2029, U+0085, U+000B and U+000C each split `a<break>b` into `[a, b]`; two CRLFs in a row give `[a, "", b]` (CRLF is one break); `"a\n"` keeps its trailing empty element (`[a, ""]`, unlike Java's `String.split`); a text without breaks stays one element; `""` gives `[""]`. `isVisiblyBlank`: a NEL (U+0085) alone is blank, NELs mixed with spaces, tabs and U+2028 are blank, a text of only CRLF, CR, VT, FF, U+2028 and U+2029 is blank, NELs around real text are not, and `""` / spaces stay blank as with `isBlank`; format characters alone (U+200B, U+200C, U+200D, U+2060, U+FEFF, U+00AD), mixed with spaces and line breaks, or a supplementary one (U+E0001, a surrogate pair) are blank, format characters around real text are not, and the non-whitespace controls U+0001, U+007F and U+009B are blank alone and not around real text |
| `ValidationBuilderTest.kt` | `BehaviorSpec` over the matchers production code uses, driven through a private `validateAndReturn { }` helper in the spec (`ValidationBuilder().apply(block).getErrors()`). Coverage per operator: `notBlank { }` and `shouldBeShorterThan` ("Strings": blank vs. ok, boundary length, `fieldName` / `value` / `reason`), `shouldBeLessThanOrEqualTo` and `shouldBeGreaterThan` ("Integers": equality passes the first and fails the second), `shouldBeAfter` ("LocalDateTime": a strictly later time passes, equal and earlier fail), `shouldHaveMinSize` / `shouldHaveMaxSize` / `shouldNotBeEmpty` with the default and a custom message ("Collections"), `shouldSatisfy` with the default reason and with a custom message ("Custom validations"), `validate` throwing `ValidationException` without a class name and passing when every rule holds ("validate"), and an error added after `validate()` threw does not appear in the thrown `details`, for both `ValidationException` and `ValidationExceptionWithName`. No fixtures |

## For AI Agents

### Working In This Directory
- Add a case here whenever a matcher is added to the DSL; entity specs only cover the matchers they
  happen to use.
- The `LocalDateTime` case uses a fixed `LocalDateTime`, so it does not depend on the wall clock.
- Error `value` is the `toString()` of the checked object (`"99"`, `"CC-123"`), which is what the
  `shouldSatisfy` cases pin.

### Testing Requirements
```bash
./gradlew :domain:test --tests 'dev.notypie.domain.common.ValidationBuilderTest'
```

### Common Patterns
- `assertSoftly { }` around multi-field error lists so every mismatch is reported in one run.
- `shouldThrowExactly<ValidationException>` for the throwing entry point; the private `validateAndReturn { }`
  helper with `map { it.fieldName } shouldBe listOf(...)` for the collecting one.

## Dependencies

### Internal
- `dev.notypie.domain.common.*` (DSL), `dev.notypie.domain.common.error.ValidationException`.

### External
- Kotest (`BehaviorSpec`, `assertSoftly`, `shouldThrowExactly`, `shouldBe`).

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
