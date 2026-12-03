<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-28 | Updated: 2026-12-03 -->

# test/kotlin/dev/notypie/application/security/mcp

## Purpose
Specs for `ScopedTurnTokenCodec`, the HMAC-signed `v1.<payload>.<signature>` token that `AgentConverseService`
mints per AI turn and the MCP server verifies to learn which Slack user, session, and turn a tool call belongs to,
and for `McpTurnTokenFilter`, which rejects MCP requests by address and by token before the protocol sees them.

## Key Files
| File | Description |
|------|-------------|
| `McpTurnTokenFilterTest.kt` | `McpTurnTokenFilter` with a real `ScopedTurnTokenCodec` on a fixed clock and `MockHttpServletRequest`s. Loopback-only: a loopback caller with a valid token passes; the same request carrying `X-Forwarded-For`, `Forwarded` or `X-Real-IP` is rejected (`401`, `loopback-only`, chain not invoked); a `10.0.0.5` caller is rejected. Token gate on a loopback request (2026-10-27): no `Authorization` header and a valid token under the `Basic` scheme → `401` with `"reason":"missing token"`; a token with its last signature character changed and one minted by a codec pinned 331 s earlier (expired beyond the 30 s skew) → `401` with `"reason":"invalid token"`; the `MockFilterChain` is never invoked. Deleting the token check fails all four, deleting only the `Bearer ` prefix check fails the `Basic` case (its reason turns into `invalid token`). With `allowRemote = true` a proxied request passes on the token alone. Real connector: the filter is served on an ephemeral loopback port by Boot's `JettyServletWebServerFactory` customised the way the app is on Kubernetes (`spring.main.cloud-platform=kubernetes`, the profile YAMLs bound into `ServerProperties`, then `ServletWebServerFactoryCustomizer` — since Boot 4.2 the one that sets the factory's `forwardedRequestHeaders` — and `JettyWebServerFactoryCustomizer`), behind a recording filter: with `application-prod.yaml` over `application.yaml` a loopback peer's `X-Forwarded-For: 10.244.1.7` leaves `remoteAddr` at `127.0.0.1` (and the header still gets a `401`); without a strategy (Boot's Kubernetes default) `forwardedRequestHeaders` is set and `remoteAddr` becomes `10.244.1.7` — the control that makes the first case non-vacuous. `application.yaml` alone and with `prod` / `dev` over it keep `forwardedRequestHeaders` null, and the bound `server.request.header.forwarded.strategy` is `ForwardedHeaderStrategy.NONE` in all three: a null `forwardedRequestHeaders` does not rule out `framework`, which leaves Jetty alone and has Boot register `ForwardedHeaderFilter` ahead of the MCP filter to rewrite `remoteAddr` from the header. Removing the key fails seven cases; changing it to `framework` fails exactly the three strategy cases (both re-run 2026-12-03 on Boot 4.2.0) |
| `ScopedTurnTokenCodecTest.kt` | `ScopedTurnTokenCodec(signingSecret, tokenTtl = 300 s, clockSkew = 30 s, clock)`. `mint` → `verify` round-trips `userId`, `sessionKey`, `turnId`, `expiresAt = mintedAt + 300 s`; verify at +329 s passes (inside skew), +331 s → null; payload segment spliced from another token → null; last signature char flipped → null; different secret → null; malformed (`"garbage"`, `v2.` prefix, two segments, non-base64 payload, empty) → null without throwing; blank secret → `mint` throws `IllegalStateException`, `verify` returns null (fails closed). |

## For AI Agents

### Working In This Directory
- Expiry is `mintedAt + ttl + skew` evaluated on the verifying codec's clock; the local `codecAt(instant,
  signingSecret)` helper exists so every `verify` runs on a fresh codec pinned at the target instant.
- The splice case relies on `token.split(".")` giving exactly three segments; a format change must update
  both the codec and that case.
- `verify` returns `null` for every rejection — never an exception. Keep that contract: the MCP gate treats
  null as "Unauthenticated" and does not catch.
- `createScopedTurnToken()` in `testFixtures/.../security/mcp/` builds the *decoded* object for the `mcp/`
  specs; this spec deliberately mints real tokens instead.

### Testing Requirements
```bash
./gradlew :application:test --tests 'dev.notypie.application.security.mcp.*'
```
No `testFixtures` builders are used.

### Common Patterns
- Tampering cases derive the bad token from a good one (`dropLast(1)`, segment swap) so the assertion is about
  the signature, not about token syntax.

## Dependencies

### Internal
- `application/security/mcp/ScopedTurnTokenCodec.kt`, `ScopedTurnToken`

### External
Kotest only.

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
