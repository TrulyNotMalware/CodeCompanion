<!-- Parent: ../AGENTS.md -->
<!-- Generated: 2026-08-25 | Updated: 2026-12-23 -->

# scripts

## Purpose
Shell scripts outside the Gradle build: a smoke probe against a live application, the launcher that runs the
`local` profile in containers for live testing, and the migration replay — the one script here that CI also
runs (`.github/workflows/migration_check.yaml`).

## Key Files
| File | Description |
|------|-------------|
| `mcp-smoke.sh` | Smoke-probes the MCP domain-tools endpoint: (1) unauthenticated `initialize` must return 401, (2) `initialize` with a minted token must return HTTP 200 with a `serverInfo` result, (3) `tools/list` on that session must expose `get_status`, `list_meetings`, `list_roles`, `list_standups`, `list_cve_subscriptions`, `cve_latest`, `get_ai_usage` (each matched as a `"name"` value). Each step exits 1 with a `FAIL:` line on a mismatch; the last line is `OK: all three steps passed` |
| `verify-migrations.sh` | Replays the hand-applied migrations on a scratch MariaDB database: `./scripts/verify-migrations.sh <client command…>` (password from `MYSQL_PWD`). Refuses a database that already holds tables, creates `migration_check` (`MIGRATION_CHECK_DATABASE`), applies `migration-baseline.sql` and every `application/src/main/resources/db/migration/V<n>__*.sql` in numeric order, then every script outside `NOT_RERUNNABLE` (`V6`, `V11`) a second time. One `FAIL:` line with the client's error on the first script that fails; the last line is `OK: <n> scripts applied …` |
| `migration-baseline.sql` | The replay's starting point: `outbox_message`, `meetings` and `meeting_participants`, the three tables no migration creates, as they stood before `V1`. A reconstruction from the 2026-04-08 mappings (116755b), never to be applied to a real environment |
| `local-container.sh` | Runs the `local` profile as two containers against the shared `~/infra` stack: `up [--no-build] [--no-sidecar]` builds the boot jar and image `codecompanion-app:local` (`PROFILES=local`, port 9000), creates network `codecompanion-local`, starts the agent sidecar `codecompanion-sidecar` and the app `codecompanion-app` (published on `127.0.0.1:9000` only) and waits up to 180 s for `/api/actuator/health`, printing the last health response when it gives up; `down` removes both containers and keeps the sidecar volume `codecompanion-sidecar-state`; `status`; `logs [app\|sidecar]`. When and why to use it: `docs/wiki/dev-environment.md` (E) |

## For AI Agents

### Working In This Directory

#### `mcp-smoke.sh`
- Usage:
  ```bash
  MCP_SIGNING_SECRET=... ./scripts/mcp-smoke.sh [base-url] [probe-user-id]
  # defaults: http://127.0.0.1:9000, U_SMOKE
  ```
  `MCP_SIGNING_SECRET` must equal the app's `slack.app.mcp.signing-secret`.
- **`mcp-smoke.sh` is a wire-compat check, not just a health probe.** It mints the token exactly the way
  `ScopedTurnTokenCodec` does — `v1.<b64url(payload)>.<b64url(hmac-sha256)>` over `v1.<encoded>`. If you
  change the token format in `application/security/mcp/`, change `mcp-smoke.sh` in the same commit or it starts
  reporting false failures.
- Passing a real Slack user id as `mcp-smoke.sh`'s second argument lets you exercise role-gated `tools/call` by
  hand afterwards — useful for verifying that `McpToolGate` denies below-threshold roles.
- `mcp-smoke.sh` asserts every step and exits non-zero on the first mismatch (`set -euo pipefail`). Keep that
  shape so it is usable as a deploy gate. Until 2026-10-02 steps 2 and 3 only printed the responses.
- `mcp-smoke.sh` keeps its optional session header as `${session_header[@]+"${session_header[@]}"}` (see the bash
  3.2 rule below) and keeps responses in a file or a variable before trimming or grepping them: `curl … | head -c N`
  under `pipefail` fails the script when the reader exits before the writer finishes.
- **No secret on a command line.** `mcp-smoke.sh` computes the HMAC with `perl -C0 -MDigest::SHA=hmac_sha256`,
  which reads the key from `$ENV{MCP_SIGNING_SECRET}`; `openssl dgst -hmac <key>` put it in the process list. Both
  give the same base64url signature for the same key and message. `-C0` stops a caller's `PERL_UNICODE` from
  UTF-8-encoding the binary digest: with `PERL_UNICODE=SO` and no `-C0` the signature is wrong. The minted token (valid
  300 s, possibly for a real admin id) reaches `curl` as `-H @"$auth_file"`, a `mktemp` file created under
  `umask 077` and removed by the `EXIT` trap, never as `-H "Authorization: …"` (curl 7.55+). `openssl` stays for
  base64url, and `curl` runs with an explicit expected HTTP code or content check per step (`grep -q` / `grep -Eq`
  on the saved body); its comment header states the exact invocation and what each numbered step expects.

#### `local-container.sh`
- **It never starts or stops `~/infra`.** Before building it checks that MariaDB (3306) and Kafka (19092, 29092,
  39092) answer on `BIND_IP` (`nc -z -G 3`, the macOS netcat form) and that Debezium Connect's `/connectors`
  (`DEBEZIUM_CONNECT_URL`, default `http://127.0.0.1:8083`) lists an `outbox` connector: the `local` profile relays
  the outbox through CDC, so without it the app starts and no Slack message goes out. Each check fails with a
  `FAIL:` line.
- Inputs, none of them in the repository:

  | Input | Holds |
  |-------|-------|
  | `~/.config/codecompanion/local.env` | `SLACK_API_TOKEN`, `SLACK_APP_TOKEN` (required); optional `GOOGLE_OAUTH_CLIENT_ID` + `GOOGLE_OAUTH_CLIENT_SECRET`, `SLACK_MEETING_COMMAND` / `SLACK_STANDUP_COMMAND` / `SLACK_CALENDAR_COMMAND` / `SLACK_ASK_COMMAND`, and `CLAUDE_CODE_OAUTH_TOKEN` or `ANTHROPIC_API_KEY` for `SIDECAR_PROVIDER=claude` |
  | `~/.config/codecompanion/local-secrets.env` | `SIDECAR_BEARER_SECRET`, `MCP_SIGNING_SECRET` (hex, 32 bytes), `GOOGLE_TOKEN_ENCRYPTION_KEY` (base64, 32 bytes); created 0600 inside a `umask 077` subshell, and a key missing from an existing file is appended alone; every `up` first runs `chmod 600` on an existing file, **before** appending, because appending never changes the mode of a file created looser by hand and the new secret must not land in it while it is still readable |
  | `INFRA_MARIADB_ENV` (default `~/infra/mariadb/.env`) | `BIND_IP`, `MARIADB_ROOT_PASSWORD` (the app connects as `root` to `code_companion`) |

  Overridable from the calling shell: `SIDECAR_IMAGE` (default a local agent-sidecar build tag; build one from
  https://github.com/TrulyNotMalware/agent-sidecar), `SIDECAR_PROVIDER` (`codex`), `INFRA_MARIADB_ENV`,
  `DEBEZIUM_CONNECT_URL`. Do not add a secret value, a token or a machine-specific path to the script; a new input
  goes into one of these files or variables.
- **Order inside `up`:** input files checked → only `BIND_IP` read (not exported) for the infra checks → Gradle
  build → secrets sourced with `set -a`. Keep the build before the sourcing so no token enters the Gradle daemon's
  environment.
- Secrets reach the containers as `docker run -e NAME`, the value taken from the script's environment, so they
  never appear on a command line (`docker inspect` still shows the container's env); keep that form instead of
  `-e NAME="$VALUE"`. A `-e NAME` whose variable is unset is not set in the container, which is how the optional
  `SLACK_*_COMMAND` (meeting, standup, calendar) and `GOOGLE_OAUTH_*` variables stay optional.
- The sidecar gets `-e CLAUDE_CODE_OAUTH_TOKEN -e ANTHROPIC_API_KEY` only when `SIDECAR_PROVIDER=claude`; with
  `codex` (the default) neither reaches its container, even when `local.env` sets them. The flags live in a
  `credentials` array expanded as `${credentials[@]+"${credentials[@]}"}`, which bash 3.2 accepts when the array is
  empty (see below).
- The app container sets `SERVER_ADDRESS=0.0.0.0` because a published port cannot reach the profile's `127.0.0.1`
  bind; host-side exposure stays on loopback through `-p 127.0.0.1:9000:9000`, which must stay (the `local`
  actuator is unauthenticated). It also sets `SLACK_APP_MCP_ALLOWREMOTE=true`, because the sidecar calls `/mcp`
  from another container on `codecompanion-local`; the per-turn token is still checked. Neither override belongs
  in a profile YAML.
- `GOOGLE_CALENDAR_ENABLED` is `true` only when both `GOOGLE_OAUTH_CLIENT_ID` and `GOOGLE_OAUTH_CLIENT_SECRET` are
  set, else `false`. The redirect URI it passes, `http://localhost:9000/oauth/google/callback`, must be registered
  on the Google OAuth client.
- `--no-sidecar` also removes an existing sidecar container, so a stale one never answers the new app.
- The env names it passes follow `application-local.yaml`'s placeholders and Spring's relaxed binding
  (`SLACK_APP_MCP_*`, `SPRING_AI_MCP_SERVER_*`, `SPRING_KAFKA_BOOTSTRAPSERVERS`); renaming a key there needs this
  script changed in the same commit, or the container starts with the default silently.

#### `verify-migrations.sh`
- Usage (the arguments are the client command, so the same script drives a local client and one inside a
  container):
  ```bash
  MYSQL_PWD=... ./scripts/verify-migrations.sh mariadb -h127.0.0.1 -uroot
  MYSQL_PWD=... ./scripts/verify-migrations.sh docker exec -i -e MYSQL_PWD <container> mariadb -uroot
  ```
  The password is read from `MYSQL_PWD` by the client; do not add a `-p<password>` form to the examples.
- **It drops nothing.** A database that already holds tables is refused with a `FAIL:` line, so pointing it at a
  real schema by mistake changes nothing; drop the scratch database yourself before a second run.
- `NOT_RERUNNABLE` is the contract with `db/migration/`: every other script must survive a second application.
  Add a version there only together with a header note in that script saying why it cannot be guarded.
- Two scripts with one number fail the run (`FAIL: 2 scripts are numbered V<n>`). Numeric order is the replay
  order; it is not the order a release applies them in (`db/migration/AGENTS.md`, the V18–V23 checklist).
- The schema it leaves is the input of `MigratedSchemaValidationTest`; the header comment carries that Gradle
  command. What the pair checks and what it cannot: `application/src/main/resources/db/migration/AGENTS.md`.
- `migration-baseline.sql` changes only when a script cannot run on it for a reason a real pre-`V1` schema
  would share. Editing it to make a new script pass hides the problem the replay exists to find.
- Measured 2026-12-09 with the `mariadb` 10.11.14 client and server: a fresh run ends `OK: 29 scripts applied to
  migration_check on top of the baseline, 27 of them twice`; a broken statement, a plain `ADD COLUMN` in a new
  script (second run) and a duplicated number each end in one `FAIL:` line. The `docker exec` form ran on a
  `mariadb:12.0.2` container on 2026-12-23.
  Re-run 2026-12-22 after main's `V30` was merged in: `OK: 30 scripts applied to … on top of the baseline, 28 of
  them twice`.

#### All scripts
- **They must run on macOS's bash 3.2** (`/bin/bash -n` checks the syntax). There an empty `"${arr[@]}"` under
  `set -u` is an unbound-variable error.
- `set -euo pipefail`, defaults via `${1:-...}` / `${VAR:-...}`, required env asserted with `${VAR:?message}`, and
  every failure the script detects itself is one `FAIL:` line followed by a non-zero exit.

## Dependencies

### Internal
- `application/src/main/kotlin/dev/notypie/application/security/mcp/` — the token format `mcp-smoke.sh` reproduces
- `application/src/main/kotlin/dev/notypie/application/mcp/` — the tools `mcp-smoke.sh` lists
- `application/Dockerfile`, `application/src/main/resources/application-local.yaml` — the image and the profile
  `local-container.sh` runs
- `application/src/main/resources/db/migration/` — the scripts `verify-migrations.sh` replays;
  `infrastructure/src/test/kotlin/dev/notypie/repository/MigratedSchemaValidationTest.kt` — the spec that reads
  the result; `.github/workflows/migration_check.yaml` — the CI job that runs both

### External
`bash`, `curl`, `openssl`, `uuidgen`; `mcp-smoke.sh` also needs `perl` with the core `Digest::SHA` module;
`local-container.sh` also needs `docker`, `nc` and `git`, and the Alpine package repository (the image build runs
`apk upgrade`); `verify-migrations.sh` needs only `bash` and a `mariadb` client (or `docker` to reach one inside a
container).

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
