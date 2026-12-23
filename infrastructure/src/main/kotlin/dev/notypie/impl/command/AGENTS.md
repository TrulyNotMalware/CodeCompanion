<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-28 | Updated: 2026-12-23 -->

# infrastructure/impl/command

## Purpose
The Slack transport adapter. Inbound: raw Slack interaction JSON → `InteractionPayload` → neutral
`InboundInteraction`, and domain `CommandIntent`s → `CommandEvent`s. Outbound: domain `OutboundMessage`s
are staged (modals rendered now, everything else enqueued) and rendered at deliver time into Slack Web API
form bodies that `ApplicationMessageDispatcher` sends. `EventPublisher` implementations live here too.

## Key Files
| File | Description |
|------|-------------|
| `SlackInteractionRequestParser.kt` | `InteractionPayloadParser` impl. Peeks the top-level `type`, then Gson snake_case into the SDK `ViewSubmissionPayload` or `BlockActionPayload`. `parseStates` maps `view.state.values` to `States` (with `blockId`); view_submission synthesizes an `APPLY_BUTTON` `currentAction`, reads routing tokens from `private_metadata`, injects an empty `STATIC_SELECT` for `MEETING_DECLINE_REASON`, and recovers the delivery channel from `routingExtras[1]` for reschedule/add-/remove-participant. block_actions reads tokens from the pressed button's `value`, on messages and ephemerals alike (a non-button action routes nothing: `NOTHING`, blank key); for a message, `routingTokens` also takes the extras (never the key or the type) from `message.text` when the button holds exactly `key, TYPE` and the text is a token of the same type that contains the button's key — the shape of notices posted before decision #80 was deployed; `buttonParser` maps style `primary`/`danger` to `APPLY_BUTTON`/`REJECT_BUTTON`; block_actions copies `container.message_ts` into `Container.messageTs` as is, so a payload without one parses with `null` (it used to throw on the `toDouble()` of an unused `messageTime`, 2026-12-04) |
| `InteractionPayloadParser.kt` | `interface InteractionPayloadParser { parseStringPayload(payload: String): InteractionPayload }` |
| `SlackInboundMapper.kt` | `InteractionPayload.toInbound()` / `toInboundCommand()`, `States.toInboundField()` / `toInboundAction()`, `ActionElementTypes → InboundFieldKind`; `buildSubmission` builds the typed `InboundSubmission` for the seven `*_SUBMIT` / `MEETING_DECLINE_REASON` detail types, sorting standup answers by `standup_q_<index>`; reschedule reads title, date, start and end time by block id (`InboundFieldKeys.RESCHEDULE_MEETING_*`), because the modal has two time pickers, and a modal opened before decision #82 has no title or end block → blank; reschedule, add- and remove-participant build `listHandle` (`ResponseReplaceHandle`, `null` when `routingExtras[2]` is absent or blank) and drop only `routingExtras[2]` from the extras passed to the `InboundInteraction`, so neither the submission nor the interaction prints the `/meetup list` URL (2026-10-20, `docs/wiki/decisions.md` #50). `toInboundCommand()` carries no request token |
| `SlackIntentResolver.kt` | `resolveAll(intents, basicInfo)`: exhaustive `when` over `CommandIntent` (28 variants; `Nothing` → dropped) producing the matching `CommandEvent` and its routing `CommandDetailType` (`RecordStandupAnswer` passes its `confirmation` through to the payload; `RecordStandupSkip` → `RecordStandupSkipEvent` with its `confirmation`, typed `STANDUP_ANSWER_SUBMIT` like the answer; `ListStandupRoutines` / `StopStandupRoutine` → `StandupOpsRequestEvent` with `StandupOpsAction.LIST` / `STOP`, typed `STANDUP_ROUTINE_LIST` / `STANDUP_ROUTINE_STOP`; `AgentUsageReport(days)` → `AgentUsageReportRequestEvent` typed `AGENT_USAGE_REPORT`); `CalendarConnect` / `CalendarDisconnect` / `CalendarStatus` → `CalendarConnectionRequestEvent` via the private `calendarConnectionEvent(action, userId, basicInfo)`; `CancelMeeting` / `RescheduleMeeting` / `AddParticipant` / `RemoveParticipant` copy their `listHandle` into the payload, `RescheduleMeeting` also `newEndAt` / `newTitle`; `RecordStandupAnswer` passes its `confirmation: StandupAnswerConfirmation` to the payload |
| `SlackOutboundStager.kt` | `OutboundMessageStager` impl (`SlackOutboundStager(slackEventBuilder, standupRepository, clock)`). `OpenModal` → `stageModal` (eight `ModalForm` variants; blank `trigger_id` → `null` + warn; `StandupFill` loads routine and session via `StandupRepository`; `Reschedule` / `AddParticipant` / `RemoveParticipant` pass `listHandle?.raw.orEmpty()` as `listResponseUrl`; `Reschedule` passes `form.currentStartAt` as `currentStartAt`, and only when it is `null` — a list button rendered before decision #53 — `LocalDateTime.now(clock)` (the injected `Clock`) with a WARN naming the meeting uid, plus `form.currentEndAt` / `form.currentTitle` as they are); every other family → `OutboundMessageEnqueued`, unrendered. `stageInOrder(messages, basicInfo)` → one `OutboundMessageEnqueued` carrying the first message and the rest as `continuation` (an empty list or an `OpenModal` is refused with `IllegalArgumentException`) |
| `OutboundRenderer.kt` | `OutboundRenderer` port + `SlackOutboundRenderer`: `OutboundMessage` → `SlackEventPayload` via the constructor (a `ChannelMessage` / `Ephemeral` `fallback` is never rendered with the primary; the relay stages it as its own row; an `Ephemeral` `Text` hands `content.headline` to `simpleEphemeralTextRequest`, as a channel `Text` hands it to `simpleTextRequest`); `OpenModal` / `DirectMessage` and not-yet-migrated `MessageContent`s hit `error(...)`. `Notice` escapes the sender's message with `templates/escapeMrkdwn()`; the `<@id>` mention prefix it builds stays markup. A `ChannelMessage` with `MessageContent.AgentQuestion` (`/ask`) renders an unthreaded root through `simpleTextRequest` (empty headline, detail type `AGENT_ASK_QUESTION`): `<@publisher> asked:` plus the prompt escaped with `escapeMrkdwn`, split on every Unicode line break with `domain/common/splitLineBreaks()` (not `lines()`, which misses U+2028/U+2029/NEL) and each line quoted with `> `, truncated to `SlackBlockLimits.MESSAGE_BODY_BUDGET`; both `when`s over `MessageContent` are exhaustive (unsupported subtypes `error()` explicitly); `AgentQuestion` lines are cut with `templates/hardWrap` (at most `SECTION_TEXT_BUDGET / 2`) before the `> ` prefix so a long single line stays quoted; `splitLineBreaks()` is the only split on that path, and a whitespace-only piece of a long line is kept (before 2026-10-22 the `splitSectionText` path dropped it), so a very long whitespace run spends the body budget and text after it can be cut from the displayed quote (the prompt the agent gets is unchanged) |
| `SlackApiEventConstructor.kt` | Builds `SendSlackMessageEvent` (message/ephemeral/action-response/`chat.update`) and `OpenViewEvent` (eight `open*ModalRequest`s; the reschedule, add- and remove-participant ones take `listResponseUrl` for the modal's `private_metadata`) from `SlackTemplateBuilder` layouts. SDK requests become form maps via `RequestFormBuilder.toForm`, which writes no `token` key, so the class takes no bot token (removed 2026-12-04; `ApplicationMessageDispatcher` authenticates with its own); the `text` of a `chat.postMessage` / `chat.postEphemeral` is `blocks.fallbackText()` (`templates/RoutingToken.kt`): what Slack shows in a notification, never the routing token (2026-12-09); `simpleApplyRejectRequest` hands its `routingExtras` to `approvalTemplate`, which puts them on the buttons. `simpleEphemeralTextRequest(headLineText, textMessage, commandBasicInfo, commandDetailType, targetUserId)`: a null headline renders `onlyTextTemplate`, a non-null one `simpleTextResponseTemplate` (header, divider, body; blank falls back to body only); the ephemeral `user` is `targetUserId ?: commandBasicInfo.publisherId` |
| `ApplicationMessageDispatcher.kt` | `MessageDispatcher` impl. Constructor defaults are the production clients: `slack = slackClient()` (`SlackConfig` with `statsEnabled = false` and `httpClientCallTimeoutMillis = SLACK_CALL_TIMEOUT` = 6 s) and `okHttpClient = responseUrlClient(slack)` (`slackOkHttpClient` with the same call timeout plus `followRedirects(false)`, `followSslRedirects(false)`); `slackClient(config = slackConfig())` hands the SDK the same `slackOkHttpClient` through `SlackHttpClient`; specs pass their own `slack`, `okHttpClient` and `sleeper`. `onOutcomeUnknown(slackMethod)` and `onAccessBlocked(slackError)` have no default: the first is called once for every outcome-unknown result with `chat.postMessage`, `chat.postEphemeral` or `response_url`, the second once for every access-blocked result with the Slack code, and the application counts both. `dispatch` routes `PostEventPayloadContents.messageType` to `chat.postEphemeral` / `chat.postMessage` / `chat.update` via `postFormWithTokenAndParseResponse`, and `ActionEventPayloadContents` to an OkHttp POST on `response_url`; `OpenViewPayloadContents` throws before any retry. An `Error` from an attempt is not retried and reaches the caller as itself, not as a `RetryException` (`RetryService` unwraps it, 2026-10-15). `dispatchImmediate` runs `views.open` on the caller's thread: a rejection, or any `Exception` the SDK call throws (it sits in `runCatchingExceptions`; an `Error` propagates with no event and no output), publishes `DeclineModalOpenFailedEvent` / `StandupModalOpenFailedEvent` when the detail type has one and returns `failOutput`. Those listeners are synchronous and `@Transactional` (REQUIRED). An `Exception` from one is logged at ERROR with the idempotency key and not rethrown, so the opens still queued in `ViewOpenDeferral.afterBoundary` run; an `Error` from one propagates and skips them. **Precondition: open modals outside any transaction.** Every current ingress does so through `afterBoundary` (slash controller, Socket Mode slash path, interaction handler), so each listener runs in its own transaction. Inside a caller's transaction the listener joins it, its failure marks it rollback-only, `dispatchImmediate` still returns `failOutput`, and the caller gets `UnexpectedRollbackException` at commit instead of the listener's exception. Also declares `RATE_LIMITED_REASON` / `isRateLimited()`, `TRANSIENT_EXHAUSTED_REASON` / `isTransientExhausted()`, `ACCESS_BLOCKED_REASON` (`"access_blocked"`, no suffix) / `isAccessBlocked()` — the outcome the relay holds instead of failing, for a Slack refusal that every call from this replica gets (token, workspace, or the replica's network) —, `isChannelRefused()` (the per-channel permanent refusals listed below, the trigger for a slash reply's DM fallback in the relay), `RateLimitedOutput(event, retryAfter)`, `retryAfter()` and `Duration?.retryAfterLabel()` (`<seconds>s`, or `none` when Slack sent no `Retry-After`; the dispatcher's and the relay's logs use it). Decision table below |
| `SlackViewOpenDispatcher.kt` | Also declares `ViewOpenDeferral`: a caller that owns a transaction boundary wraps it in `ViewOpenDeferral.afterBoundary { … }`, and every `views.open` staged inside runs after the block returns, i.e. after the transaction committed and released its pooled connection (a JPA transaction keeps the connection through `afterCommit`/`afterCompletion`, so an after-commit listener would not release it). A failed block opens nothing. Outside such a block the open runs immediately. Synchronous (non-`@Async`) `@EventListener` for `OpenViewEvent` → `dispatchImmediate` |
| `KafkaEventPublisher.kt` | `EventPublisher`: `isInternal` → Spring bus, else `kafkaTemplate.send(destination, idempotencyKey, payload)` awaited `sendTimeoutMillis` (default 5000). A timeout, a checked execution cause or an interrupt (flag restored) is thrown as the unchecked `KafkaPublishException`, an unchecked cause as it is: Spring's `@Transactional` commits on a checked exception, so the old rethrow of `TimeoutException` let the caller commit after a failed publish (2026-10-02). Dormant today (every event is internal); a broker send inside the command transaction can still go out for a transaction that later rolls back, so a future external event belongs in the outbox |
| `AppEventPublisher.kt` | `EventPublisher` that publishes every event on the Spring bus (default `APPLICATION_EVENT` mode) |
| `RestRequester.kt` / `RestClientRequester.kt` | Spring `RestClient` wrapper with one verb, `safeGet`, returning `Result<ResponseEntity<T>>` (the other `safe*` verbs, the throwing `get` / `post` / `put` / `patch` / `delete`, the `bodyOrThrow` family and the constructor's `authorization` default header had no caller outside the spec and were removed on 2026-12-09, `docs/wiki/decisions.md` #77; add a verb back with its first caller); per-call bearer header; `SLACK_API_BASE_URL`; built from the `RestClient.Builder` constructor param (the bean passes Boot's, which carries the observation customizer, so its calls are recorded as `http.client.requests`; the default static `RestClient.builder()` records nothing) with an explicit `JdkClientHttpRequestFactory`, `connectTimeout = 3s` / `readTimeout = SLACK_CALL_TIMEOUT` 6 s (constructor params; the read timeout is the whole-call bound, see the dispatch budget below), which replaces whatever factory the builder brought. `safeGet` runs in `runCatchingExceptions`, so an `Exception` becomes the failed `Result` and an `Error` propagates (2026-10-15). `safeGet` takes `uriVariables`, expanded and encoded by Spring's URI template (never interpolate caller values into `uri`). Consumers, both in `templates/SlackUserProfileResolver.kt` and both on the `restRequester` bean from `application/configurations/RestClientConfiguration` (default timeouts): `SlackUserProfileResolver` (`users.profile.get?user={user}`), fed through `ModalTemplateBuilder`, and `SlackUserEmailResolver` (`users.info?user={user}`), built by `CalendarConfiguration` for the `/calendar connect` identity check |

## Subdirectories
| Directory | Purpose |
|-----------|---------|
| `slack/` | Slack wire DTOs, `ActionElementTypes`, `InteractionTypes`, mention and slash-command mappers (see `slack/AGENTS.md`) |
| `event/` | `SlackEventPayload` family, `SendSlackMessageEvent` / `OpenViewEvent` / `OutboundMessageEnqueued`, `MessageDispatcher`, output helpers (see `event/AGENTS.md`) |
| `dto/` | `SlackUserProfileDto` for `users.profile.get` (see `dto/AGENTS.md`) |

## For AI Agents

### Working In This Directory
- **The routing-token format is a two-sided contract.** Writer: `templates/routingToken(idempotencyKey,
  commandDetailType, extras)` (extras URL-encoded, joined with `,`) as the `value` of every button that must
  route, and `private_metadata` for modals. Reader: `SlackInteractionRequestParser` splits on `,`, trims,
  `URLDecoder`s each extra, and `CommandDetailType.valueOf`s token 1 — an unknown name throws. A block_action
  routes by the pressed button's value only, so a button without the token routes nothing, and a new
  interactive element that is not a button needs its own carrier before it can route.
- **`message.text` is for people (decision #80).** It used to hold the token, which is what Slack showed in
  every notification (`<uuid>,STANDUP_PROMPT,<uuid>,<uuid>`, a meeting title as `%ED%9A%8C…`). It is now
  `fallbackText()` of the blocks. The parser's `routingTokens` keeps notices posted before the change
  working: their buttons hold `key, TYPE` and only the text has the extras. A standup prompt's text started
  with a random key, not the button's session uid, so the rule looks for the button's key anywhere in the text
  tokens. The button alone decides key and type, so text a user influenced cannot choose a route. Standup prompts
  stop mattering at their cutoff. Meeting requests never expire (`updateParticipantAttendance` has no time
  condition), but they lose only the decline modal's title without this path. A rollback past this change breaks the buttons of notices posted after it: the old
  parser reads their readable text as a token (`docs/wiki/decisions.md` #80).
- **`routingExtras` positions are per detail type** (`SlackInboundMapper.buildSubmission`): `[0]` =
  requester / participant / creator / user id, `[1]` = delivery channel (reschedule, add-/remove-participant) or
  notice channel (decline, standup answer) or command channel (standup setup), `[2]` = notice `ts` (decline,
  standup answer) or the `/meetup list` message's `response_url` (reschedule, add-/remove-participant; written only when the
  modal was opened from a list row, URL-encoded like every extra). The parser's `recoverDeliveryChannel` reads `[1]`
  only for the two meeting-host flows. That `[2]` lives on `InteractionPayload` (whose `toString` redacts
  `routingExtras`, `privateMetadata` and `responseUrl`) and leaves it only as `submission.listHandle`.
- **`chat.postEphemeral` needs `channel` = the channel and `user` = the viewer.** A user id in `channel`
  routes the ephemeral into that user's DM. For DMs, `chatPostMessageBuilder` sets `channel = targetUserId`
  and the dispatcher treats `DIRECT_MESSAGE` exactly like `CHANNEL_ALERT` (`chat.postMessage`).
- **Dispatch decision table** (`dispatch` returns one of these outcomes; the outbox relay relies on it). A
  Slack `error` code is classified once, by `raiseIfRetryable`, for both `chat.*` and `response_url` bodies:
  `ratelimited` → rate limited, `TRANSIENT_SLACK_ERRORS` → transient; then `SLACK_ACCESS_ERRORS` → access
  blocked (`chat.*` only), anything else → permanent.
  - Rate limited — `chat.*` HTTP 429, `chat.*` `ok=false error=ratelimited`, `response_url` HTTP 429 or JSON
    `{"ok":false,"error":"ratelimited"}` → `SlackRateLimitedException`, handled outside `RetryService`. If
    `Retry-After` (seconds or HTTP-date, read by the shared `parseRetryAfter` in `../http/BoundedHttp.kt` and
    clamped to `[0, MAX_RETRY_AFTER]` = 24 h when parsed, the outbox give-up bound, so a huge value cannot overflow the relay's `LocalDateTime` arithmetic) is ≤
    `MAX_INLINE_RETRY_AFTER` (3s) the thread waits once and calls again; a larger or missing `Retry-After`, a second rate limit, or an interrupt during the wait (flag
    restored) returns `RateLimitedOutput(retryAfter)` at once (`isRateLimited()`, `retryAfter()`). The relay
    defers the row past `Retry-After`. The CDC listener thread must never sleep long.
  - **Was the request written?** Every production OkHttp client is built by `slackOkHttpClient(config)`:
    `retryOnConnectionFailure(false)` (OkHttp would otherwise re-send a written form body after a reset on a
    pooled connection, before the dispatcher sees anything) and `RequestProgressListener`, which records on the
    calling thread whether the attempt finished writing its request headers (`requestHeadersEnd`, not
    `requestHeadersStart`: on HTTP/2 the header write opens the stream, and a pooled connection that already got
    `GOAWAY` fails there with `ConnectionShutdownException` before anything is sent). An `IOException` from an
    attempt that never got there is rethrown as `SlackRequestNotSentException`, whatever OkHttp wrapped it in (a connect or DNS
    failure that ends after the call timeout surfaces as `InterruptedIOException("timeout")` with the real error
    as its cause). A client without the listener counts as "may have been written". A stream the server resets with
    `REFUSED_STREAM` (OkHttp 4.12 `StreamResetException.errorCode`; a `GOAWAY` also fails every stream above its last
    good id this way) is rethrown as `SlackRequestNotSentException` too, even after the headers went out: HTTP/2
    guarantees the server did not process it. A 2xx body the SDK cannot read becomes `SlackResponseUnreadableException`, an `IOException`: Slack has answered,
    so a post ends as outcome unknown and the idempotent `chat.update` is retried. Two shapes reach it. Any
    `RuntimeException` out of the SDK call after `requestHeadersEnd`: Gson's `JsonParseException` for a non-JSON
    body, and the NPE the SDK's block deserializer throws for valid JSON whose block has no `type` (still so in
    1.61.0). Left uncaught, such an exception reaches the relay, which re-sends the post. And a
    `SlackApiException` whose response `isSuccessful`, which is how Slack SDK 1.54.0+ reports a body that
    deserializes to null (empty, whitespace or a JSON `null`; up to 1.53.0 that was an NPE inside the SDK).
    Without the 2xx check it falls through to the plain `http_200: ` rejection and `chat.update` is not retried.
    The catch wraps only the SDK call, so a failure in our own code (before sending, or while mapping the
    response) is not mislabelled. An `ok=false` without an `error` field is a plain rejection with `UNSPECIFIED_ERROR_REASON`. Classification after the
    retries walks the cause chain, as Spring's retry policy does.
  - Transient — retried by `RetryService` (3 attempts), then `failOutput(TRANSIENT_EXHAUSTED_REASON)`
    (`isTransientExhausted()`); the relay leaves the row `IN_PROGRESS` and the recovery sweep re-sends it, up to
    `outbox.polling.max-sends` sends. For `chat.postMessage`, `chat.postEphemeral` and `response_url`: a request
    that was never written or whose stream was refused, `ok=false service_unavailable`, and HTTP 503. For the idempotent `chat.update`: also
    every other `IOException` (the call timeout included), any HTTP 5xx, `internal_error` and `fatal_error`.
  - Outcome unknown — on the three non-idempotent calls, an `IOException` after the request was written (call
    timeout, reset, dropped connection), `ok=false internal_error` or `fatal_error` (Slack, for both: "possible
    some aspect of the operation succeeded"), HTTP 5xx other than 503, and a `response_url` 2xx body that is not an
    acknowledgement (`unexpected_body: http_<code>: <body prefix>`) → no retry, `failOutput("$OUTCOME_UNKNOWN_REASON: <type|code>")`, and
    the relay writes `FAILURE`. Slack may already have posted the message and has no idempotency key, so
    resending would duplicate it; the row and the warning log (which names the Slack method) are the
    reconciliation record, and `onOutcomeUnknown` feeds the per-method counter. `isOutcomeUnknown()` matches the
    prefix; the relay uses it to keep a chained reply going after such a part. Treating 503 as not
    processed is a judgement from its HTTP meaning, not something Slack documents.
  - Access blocked — `chat.*` `ok=false` with a code from `SLACK_ACCESS_ERRORS` (`invalid_auth`, `not_authed`,
    `account_inactive`, `token_revoked`, `token_expired`, `missing_scope`, `not_allowed_token_type`,
    `team_access_not_granted`, `accesslimited`, `org_login_required`, `team_added_to_org`), the refusals of the
    docs.slack.dev `chat.postMessage` error table that every call from this replica gets: token- or
    workspace-wide, or network-scoped (`accesslimited` is "limited on the current network", and `invalid_auth`
    also covers a request from a disallowed IP), so one replica can hold its rows while another sends
    → ERROR log, `onAccessBlocked(code)`, no retry,
    `failOutput(ACCESS_BLOCKED_REASON)` (`isAccessBlocked()`, no suffix). The relay holds the row (the hold
    time is the relay's) instead of failing it, so a token rotation does not lose the backlog. Codes the table
    scopes to one channel stay permanent: `ekm_access_denied` (documented both as "disabled sending messages to
    this channel" and as a suspension, so it is not taken as global), `no_permission` ("make sure your app is a
    member of the conversation"), `not_in_channel`, `is_archived`, `restricted_action*`, `access_denied`.
    `isChannelRefused()` owns that list in code (`CHANNEL_REFUSED_SLACK_ERRORS` plus the `restricted_action`
    prefix) and adds `channel_not_found`, which a private channel the bot cannot see may answer with (which code
    Slack returns per channel type is unverified), and `user_not_in_channel` (`chat.postEphemeral`: the requester
    left the channel between the slash command and the outbox delivery). The dispatcher's outcome for these codes
    does not change; the relay reads the predicate to stage a slash reply's DM fallback (B-2, 2026-10-14).
    `restricted_action*` and `access_denied` are not channel-scoped in Slack's docs (a workspace posting
    restriction may answer with them) but stay in the set on purpose: the DM attempt is the only way to reach the
    user, and at worst it ends in the same permanent refusal on the fallback row (logged, no retry, no further
    fallback), while the notice wording already hedges with "If I'm not a member".
  - Permanent — any other `ok=false` (including `request_timeout`, a truncated POST), `chat.*` non-429 HTTP 3xx/4xx (`http_<code>: <body prefix>`, no retry)
    and `response_url` 3xx / 4xx / JSON `ok=false` →
    `failOutput(<error>)`, once. The relay writes `FAILURE`.
  - Anything else (a non-transient exception inside the retry, or thrown outside it) propagates as-is; the
    relay treats it like a transient outcome.
- **`slackClient()` turns SDK stats off**: with stats on the SDK resolves the team id with an extra `auth.test`
  call, which is retried on every call while Slack is down. (Up to SDK 1.53.0 its stats path also ran
  `Long.valueOf(Retry-After)` and let an HTTP-date escape as `NumberFormatException`; 1.54.0 parses it safely.) Nothing here reads the SDK metrics, which only feed the async rate limiter.
- **A whole dispatch is time-bounded**, so it always ends before the Kafka per-record budget and long before
  `outbox.polling.stuck-in-progress-seconds` (300 s) lets the sweep reclaim the row mid-send. Worst case:
  each HTTP call ≤ `SLACK_CALL_TIMEOUT` 6 s (OkHttp `callTimeout` spans DNS, connect, write, server time and
  the whole body); one `RetryService` run is 3 calls + backoff ≤ 0.1 + 0.2 s + 10 + 20 ms jitter (Spring scales the jitter
  with the interval) = 18.33 s; with the single inline rate-limit wait (≤ 3 s) and the second run,
  `dispatch` ≤ 18.33 + 3 + 18.33 = 39.66 s.
  `SLACK_DISPATCH_TIME_BOUND` (end of `ApplicationMessageDispatcher.kt`, built from `retryTimeBound`) holds that
  value in code; the relay's `RELAY_RECORD_TIME_BOUND`, its shutdown wait and the pod's grace period follow it.
  Render adds at most one `users.profile.get` (`RestClientRequester` read timeout = `SLACK_CALL_TIMEOUT` 6 s; Spring's
  `JdkClientHttpRequest` starts that timer right after `sendAsync` and closes the body stream when it fires, so it
  bounds connect, headers and body together and the 3 s connect timeout sits inside it): ≤ 45.64 s of HTTP per
  record. The CDC consumer runs `max-poll-records: 5` under `max.poll.interval.ms: 300000`, i.e. 60 s per record;
  the SQL around the dispatch is budgeted in `application/.../service/relay/AGENTS.md` ("Per-record time budget"),
  and with the Hikari pool exhausted it can push a record past its 60 s (a rebalance and redelivery, not a double
  send). Raising `SLACK_CALL_TIMEOUT`, the retry attempts, the inline wait or `max-poll-records` means redoing both.
- **`response_url` is validated before any request**: `https`, port 443 and a host in `SLACK_RESPONSE_URL_HOSTS`
  (`hooks.slack.com`, GovSlack `hooks.slack-gov.com`), checked on the parsed `HttpUrl` that is then sent, so
  userinfo (`https://hooks.slack.com@evil.example/…`) and a trailing dot are rejected and upper case is
  canonicalised; anything else is `failOutput("response_url_rejected: …")`. The client never follows
  redirects, so the allowlist is final and a 3xx is a permanent failure. Only the first 4 KiB of the response
  are read (`peekBody`); success is plain-text `ok` or JSON `ok=true`, and any other 2xx body (an HTML page, an
  empty body) is outcome unknown (`outcome_unknown: unexpected_body: http_<code>: <body prefix>`, counted under
  `response_url`), once, never resent: the hook may already have applied it.
- The invalid `PostEventPayloadContents`/action-response pairing is unrepresentable — `MessageType` has no
  `ACTION_RESPONSE`.
- **`dispatchImmediate` fallbacks need `participantUserId`.** Every `open*ModalRequest` sets it (requester,
  creator, or publisher); blank means no failure event is published. Only `MEETING_DECLINE_REASON` and
  `STANDUP_PROMPT` have a fallback event — other modal failures are logged and returned as `failOutput`.
- **`SlackOutboundRenderer` has `else -> error("not yet migrated")` branches** for `ChannelMessage` and
  `Ephemeral` content kinds it does not render (`MeetingList` on a channel message, anything but
  `Text` / `MeetingList` on an ephemeral). A new `MessageContent` variant needs a branch here, a mix-in
  in `repository/outbox/OutboundMessageCodec`, and a template — or the outbox row sticks at deliver time.
- Every file here declares a file-level `private val log` (or `dispatcherLog`); never a public top-level
  `logger` and never a class member.
- `SlackIntentResolver` maps several intents (`GrantRole`, `RevokeRole`, `ListRoles`, CVE ops) to
  `CommandDetailType.SIMPLE_TEXT` — routing is by event class, the detail type there is informational.

### Testing Requirements
```bash
./gradlew :infrastructure:test --tests 'dev.notypie.impl.command.*'
```
Specs: `SlackInteractionRequestParserTest`, `SlackInboundMapperTest`, `SlackIntentResolverTest`,
`SlackOutboundStagerTest`, `SlackOutboundRendererTest`, `SlackApiEventConstructorTest`,
`ViewSubmissionChannelRoutingRegressionTest` (guards the `private_metadata` channel recovery — never
delete), `KafkaEventPublisherTest` (`@SpringBootTest` + `EmbeddedKafka`), `RestClientRequesterTest`,
`ApplicationMessageDispatcherTest` (a `com.sun.net.httpserver` fake Slack with `SlackConfig.methodsEndpointUrlPrefix`
and `statsEnabled = false` — with stats on the SDK calls `auth.test` first and eats the queued response — plus
`responseUrlClient(...)` with an OkHttp interceptor that redirects `https://hooks.slack.com` to the fake; covers
the whole decision table, the call timeout, the production client settings and the redirect / allowlist cases).
Fixtures: `testFixtures/.../impl/command/BlockActionPayloadCreator`, `slack/InteractionPayloadCreator`,
`slack/SlackEventCallBackRequestCreator`, `event/SlackEventTestFixtures`. There is no spec for
`AppEventPublisher`; `SlackViewOpenDispatcherTest` pins the deferral (opened after the H2 transaction, never for a failed block, immediately without a boundary).

### Common Patterns
- Exhaustive `when` over domain sealed types (`CommandIntent`, `OutboundMessage`, `ModalForm`) — no
  `else` except the explicit `error(...)` guards in the renderer.
- Slack SDK types stay inside this package: build with SDK request builders, flatten to `Map` /
  `String` bodies before the payload leaves.
- `runCatchingExceptions` + `fold` around SDK calls whose `Exception` must not escape (`dispatchImmediate`); named
  arguments.

## Dependencies

### Internal
- `domain/command/*` — `CommandIntent`, `OutboundMessage`, `ModalForm`, `MessageContent`, inbound model,
  `CommandEvent` / `EventPayload` / `EventPublisher`, `CommandBasicInfo`, `CommandDetailType`,
  `CommandOutput`, modal-open-failed events
- `impl/command/event`, `impl/command/slack`, `impl/command/dto`, `impl/retry/RetryService`
- `impl/http/BoundedHttp.kt` — `parseRetryAfter`, `MAX_RETRY_AFTER`
- `domain/common/SafeText.kt` — `splitLineBreaks` (the `AgentQuestion` quote)
- `repository/standup/StandupRepository` (stager), `templates/` (`SlackTemplateBuilder`, `ButtonType`,
  `dto/LayoutBlocks`)

### External
Slack Java SDK (`slack-api-client`: `Slack`, `RequestFormBuilder`, `GsonFactory`, chat responses;
`slack-app-backend`: `BlockActionPayload`, `ViewSubmissionPayload`, `ActionResponse`), OkHttp, Gson,
Spring Kafka `KafkaTemplate`, Spring `ApplicationEventPublisher` / `@EventListener`, Spring Web
`RestClient`, `kotlin-logging`.

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
