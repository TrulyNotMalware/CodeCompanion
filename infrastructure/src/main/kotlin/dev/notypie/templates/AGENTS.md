<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-25 | Updated: 2026-12-23 -->

# infrastructure/templates

## Purpose
Slack Block Kit construction. Turns domain-side content (`MessageContent`, `ModalForm`, approval
DTOs) into the JSON shapes the Slack Web API expects — messages, layout blocks, and `views.open`
modal payloads — behind small type-safe DSLs.

## Key Files
| File | Description |
|------|-------------|
| `SlackViewDsl.kt` | `modal { ... }` builder producing a `Map<String, Any>` view payload (a `LinkedHashMap`; the JSON written from it has its keys sorted, see below). `plainTextInput(actionId, multiline, initialValue, maxLength)` emits `max_length` only when given; an input block takes `label(text)` and an optional `hint(text)` |
| `LayoutBlocksDsl.kt` | DSL for Block Kit layout blocks |
| `ModalTemplateBuilder.kt` | `ModalTemplateBuilder(modalBlockBuilder = ModalBlockBuilder(), profileResolver)`; the resolver has no default (2026-12-04), so the bean factory builds it with the context `Clock`. Composes complete modals for each form (meeting request, edit meeting — `rescheduleMeetingModalViewJson`, title / date / start / end with title and end optional, title `max_length` = `Meeting.MAX_TITLE_LENGTH`, the end picker never pre-filled: a current end after the start is shown as the input's hint, `Now ends at HH:mm.` or, on another day, `Now ends at yyyy-MM-dd HH:mm.`, so moving only the start keeps the length (decision #82) —, add participant, remove participant, standup setup/fill, CVE subscription, decline reason); the reschedule, add- and remove-participant `private_metadata` is `<meetingUid>,<TYPE>,<requesterId>,<channel>` plus, when `listResponseUrl` is not blank (opened from a `/meetup list` row), that URL as a fifth URL-encoded token; the CVE topic picker (subscribe / unsubscribe) offers at most `MAX_OPTIONS` (100) topics with labels cut to 75 characters by `truncatePlainText` (keys unchanged) and logs a WARN when it drops topics, since `views.open` rejects the whole modal for every user past either limit; `approvalTemplate` names the publisher through `SlackUserProfileResolver` and escapes the profile name (the `<@id>` fallback stays a mention) and the subtitle, which is omitted when blank (no literal `**` section); `meetingListFormTemplate` escapes each meeting title and free-text decline detail (its own `*bold*`, `_italic_` and `<@id>` stay markup), and keeps the list one message: of the first `MAX_MEETINGS_PER_LIST` (16) meetings it shows those whose sections (each cut to 3,000) plus `ModalBlockBuilder.HOST_MEETING_ACTIONS_TEXT_LENGTH` per meeting fit `MESSAGE_TEXT_BUDGET` after the header and the notice, then "_Showing the first N of M meetings. K more omitted — narrow the range to see them._" (sixteen fully declined meetings reached about 47,000 characters); a row the viewer hosts and that is not canceled gets `hostMeetingActionsBlock` with the meeting's `startAt`. `standupSummaryTemplate` renders `standupSummaryHeader` plus one `standupSummaryMemberSection` per member (both companion functions): routine name, questions and answers escaped, the `<@id>` mention kept, a member without an answer shown as `_(skipped)_` when listed in `skippedUserIds` and `_(no response)_` otherwise (an answer always wins), each section cut to `SlackBlockLimits.SECTION_TEXT_BUDGET` with the truncation marker; at most `STANDUP_SUMMARY_MAX_MEMBER_SECTIONS` (48) members and an "…and N more members" section, so one message stays within 50 blocks (the split is upstream). `standupSummaryParts(routineName, sessionDate, members, answers, questions, skippedUserIds)` is the pure split: members packed in order while header + member sections stay within `SlackBlockLimits.MESSAGE_TEXT_BUDGET` and 48 members, one `MessageContent.StandupSummary` per part carrying only its members' answers and skips, `(n/total)` appended to the routine name when there is more than one part; it does no staging. The standup modal's answer inputs carry `max_length` = (section budget − member line reserve 32 − Σ(escaped question + 6)) / question count, at least `STANDUP_ANSWER_MIN_LENGTH` (50) and at most 3,000, so a member answering every question at the cap still fits one section (questions heavy in `&<>` can push past it; the section cut covers that). The decline modal's detail input carries `max_length = RejectReason.MAX_DETAIL_LENGTH` and the standup setup name input `max_length = Routine.MAX_NAME_LENGTH` (60; the limit applies to the raw text, before `Routine.normalizeName` collapses whitespace); the standup setup cutoff input is labelled with its accepted range (1–1440); the decline modal's meeting title and the standup modal's routine name are passed through `escapeMrkdwn` |
| `SlackUserProfileResolver.kt` | `resolve(userId): PublisherView(displayName, thumbnailUrl?)` — `users.profile.get?user={user}` via `RestRequester.safeGet` with `userId` as a URI template variable (never interpolated), cached per user (30 min TTL, measured on the required `clock`: it has no default since 2026-12-04 and `SlackRequestBuilderConfiguration.slackTemplateBuilder` passes the context `Clock`); any failure or `ok = false` degrades to `<@userId>` with no thumbnail (an `ok = false` body, which decodes without a `profile`, logs one WARN with Slack's `error` code and no stack) and is negative-cached for `failureTtl` (60 s), so a user whose lookup keeps failing costs one Tier 4 call per minute, not one per render. At `maxEntries` (5 000) a new user first drops expired entries, then the oldest tenth by insertion time — never the whole cache Concurrent misses for one user share the first caller's lookup through an in-flight `CompletableFuture` map (the cache is re-checked after winning the slot, the slot is released in `finally`, and an exception reaches every waiter). Eviction runs under `ReentrantLock.tryLock`, so one thread sorts at a time and the others insert without it (the map can briefly exceed the cap by the number of concurrent stores). The file also holds `SlackUserEmailResolver(restRequester, slackApiToken)`, which `application/configurations/CalendarConfiguration` builds for `CalendarConnectionService`: `resolve(userId): String?` calls `users.info?user={user}` (URI template variable, never interpolated; needs `users:read` + `users:read.email`) with **no cache**, so every `/calendar connect` compares against the current address, and returns `user.profile.email` with blank read as `null`; a missing `email` key → `null`, `ok = false` → `null` with one WARN naming the user id and Slack's `error` code, a failed call → `null` with one WARN naming the user id and the exception class (not its message; `RestClientRequester` has already logged the failure at ERROR). An exception thrown by `safeGet` itself is not caught. It never logs an address |
| `ModalBlockBuilder.kt` | Block-level assembly used by the template builder. `approvalBlock(approvalContents, routingExtras)` puts `routingToken(key, type, routingExtras)` on both buttons as their `value` and `require`s it to fit Slack's 2,000-character button value (today's extras are a 20-character meeting title or two UUIDs). `HOST_MEETING_ACTIONS_TEXT_LENGTH` = the four host button labels' length, which the meeting list counts per meeting. `hostMeetingActionsBlock(meeting, listIdempotencyKey)` builds a list row's Edit / Add participant / Remove participant / Cancel buttons with `routingToken` values `<listKey>,<TYPE>,<meetingUid>`; only Edit appends `<startAt>,<endAt>,<title>`, URL-encoded (`ISO_LOCAL_DATE_TIME`; a missing end is a blank token), which the edit modal opens on, the end as a hint only (decisions #53, #82). A stored title over `Meeting.MAX_TITLE_LENGTH` is sent blank: the modal could not pre-fill it, and a 255-character title could pass the 2,000-character button value. `simpleText` cuts text over 3,000 characters (`truncateSectionText`) instead of letting Slack reject the message. `textSections(text, isMarkDown)` first cuts the body to `MESSAGE_BODY_BUDGET` (marker, fences closed), then splits it into sections within the 2,900 budget; at that body size a message's header plus sections stays under `MESSAGE_TEXT_BUDGET`. `onlyTextTemplate` and `simpleTextResponseTemplate` (every `MessageContent.Text`) render through it, and a blank headline renders no header or divider (Slack rejects an empty header; the renderer passes a missing headline as `""`) |
| `RoutingToken.kt` | `internal fun routingToken(idempotencyKey, commandDetailType, extras = emptyList())`: `"<key>,<TYPE>[,<urlencoded extra>…]"`, the string `SlackInteractionRequestParser` splits on `,` — the one writer for button values (decision #80). `internal fun List<LayoutBlock>.fallbackText()`: the message's `text` for notifications and clients that cannot render blocks — header and section texts and section fields, one per line (plain text passed through `escapeMrkdwn`, mrkdwn kept as rendered; dividers, context and actions blocks contribute nothing), cut with `takeEntitySafe` so that the appended `…` still fits `FALLBACK_TEXT_MAX_LENGTH`, a half-cut Slack token (`<@`, `<#`, `<!`, a link) dropped, any other `<` kept |
| `SlackBlockLimits.kt` | `object SlackBlockLimits`: Block Kit caps this module renders against (section text 3,000 with a 2,900 working budget, section field 2,000, 50 blocks, header 150, option text 75, 100 options, `plain_text_input` 3,000, button `value` 2,000, and the 300-character `FALLBACK_TEXT_MAX_LENGTH` this module chose for a message's fallback `text`) and `MESSAGE_TEXT_BUDGET` (12,000): total block text per message, kept under the undocumented ~13,200-character point where `chat.postMessage` returns `msg_blocks_too_long`. `MESSAGE_BODY_BUDGET` (11,000) is what one message's body may hold. `splitMessageText(text, maxMessages)` (public, for callers that post a long text as several messages) splits on line boundaries into bodies of that size with code fences balanced. `splitSectionText(text, maxSections, balanceCodeFences)` packs lines into chunks within the budget, keeps at most `maxSections` and ends the last with `TRUNCATION_MARKER`, and closes/re-opens a code block cut by a boundary. `truncateSectionText` (public) / `truncatePlainText` cut one value. `String.hardWrap(maxLength)` (internal) cuts one line into pieces of at most `maxLength`: each window is `takeSafely(maxLength)`, and the piece ends right after the window's last space when that space's index is greater than `maxLength / 2`, else at the window's end; whitespace-only pieces are kept. `packLines` uses it, and so does `impl/command/OutboundRenderer` for the `/ask` quote. No cut splits a surrogate pair or an `&amp;`-style entity: the private `takeSafely` delegates to `domain/common/takeEntitySafe`, the one entity-safe cut shared with the domain |
| `escapeMrkdwn` / `neutralizeBroadcastMentions` (in `SlackBlockLimits.kt`) | `String.escapeMrkdwn()` delegates to `domain/common/escapeMarkup()`; apply it at the interpolation site of user- or externally-supplied text, not to whole template strings (`verbatim` does not stop explicit `<…>` markup). `String.neutralizeBroadcastMentions()` is for AI output, which keeps links, emphasis and `<@user>` mentions: it escapes the angle brackets of every `<!…>` sequence except `<!date^…>` |
| `ModalElementBuilder.kt` | Element-level widgets: text inputs, selects, date/time pickers, checkboxes |
| `SlackTemplateBuilder.kt` | Non-modal message templates |
| `InteractiveIds.kt` | Canonical `action_id` / `block_id` / `callback_id` constants |
| `dto/LayoutBlocks.kt` | Layout block DTOs and the `CheckBoxOptions` option model |

## Subdirectories
| Directory | Purpose |
|-----------|---------|
| `dto/` | `LayoutBlocks` / `InteractionLayoutBlock` / `InteractiveObject` wrappers, `CheckBoxOptions` (see `dto/AGENTS.md`) |

## For AI Agents

### Working In This Directory
- **The order of blocks and elements is behaviour; the order of keys is not.** Every view is written with
  `common/jsonMapper`, whose `ORDER_MAP_ENTRIES_BY_KEYS` sorts the keys of each map: `modal { callbackId(…);
  title(…) }` holds `type, callback_id, title` and serializes as `{"callback_id":…,"title":…,"type":"modal"}`
  (run 2026-12-09; this paragraph said insertion order until then). So the order of the calls that set keys does
  not reach Slack, and no spec depends on it. The order of list entries (blocks, elements, options) does: do not
  reorder those calls.
- **The DSL is scoped to this module's needs**, not a mirror of the whole Block Kit surface. Extend it
  with the helper a new template actually requires; resist speculative coverage.
- **Returning `Map<String, Any>` is intentional** — it keeps the bridge to the Slack SDK loose so callers
  can re-serialize or hand it straight to Jackson. Do not tighten it to SDK model types.
- **`action_id` / `block_id` / `callback_id` values are a wire contract** with the inbound side.
  `InteractiveIds` is the single source; `SlackInboundMapper` and the domain contexts route on these
  values, so renaming one without updating the parser silently breaks the interaction round trip.
- Interaction handling reads several form fields **positionally** (see `infrastructure/impl/AGENTS.md`),
  so the order in which a modal declares its inputs is part of the contract too.

### Testing Requirements
```bash
./gradlew :infrastructure:test --tests 'dev.notypie.templates.*'
```
Specs: `ModalTemplateBuilderTest`, `ModalBlockBuilderTest`, `ModalElementBuilderTest`,
`SlackUserProfileResolverTest` (cache, negative cache, eviction, URI variable). The builder specs assert the
serialized shape, which is what makes block order and id constants regression-safe — when you add a
template, add a spec that pins its JSON, not just its non-nullness. A modal change should usually be
paired with a check on the matching context spec in `:domain` and mapper spec in `:infrastructure`.

### Common Patterns
- `@DslMarker`-annotated builder classes (`@SlackViewDsl`) so nested scopes cannot leak receivers.
- Builder functions accumulate into a `mutableMapOf`/`buildList` and expose a single `build()`.
- Constants over string literals for every Slack id.
- Payload builders with one I/O exception: `ModalTemplateBuilder.approvalTemplate` calls
  `SlackUserProfileResolver.resolve` (`users.profile.get` over `RestRequester`, cached) at render time for the
  publisher's name and thumbnail. No other template method does network I/O (the time and date picker defaults
  in `ModalElementBuilder` read the system clock), and no Slack SDK client is used.

## Dependencies

### Internal
- `domain/command/outbound/` — `MessageContent`, `ModalForm`
- `domain/command/dto/modals/` — `ApprovalContents`, `MultiUserSelectContents`, `TextInputContents`
- `infrastructure/common/JsonMapper.kt` — shared `jsonMapper` for serialization
- `domain/common/` — `escapeMarkup` (`escapeMrkdwn` delegates to it), `takeEntitySafe` (`SlackBlockLimits.takeSafely` delegates to it)
- `domain/standup/entity/Routine` — `MAX_NAME_LENGTH` (setup name input); `domain/meet/entity/RejectReason` — decline reasons and `MAX_DETAIL_LENGTH`

### External
Jackson 3 (serialization only). No Slack SDK client dependency.

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
