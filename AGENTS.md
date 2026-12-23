<!-- Generated: 2026-08-25 | Updated: 2026-12-23 -->

# CodeCompanion

## Purpose
CodeCompanion is a Kotlin + Spring Boot Slack bot for side-project teams. It turns Slack slash
commands, app mentions, and interactive components (buttons, dropdowns, modals) into event-driven
workflows — meeting orchestration (with an opt-in per-user Google Calendar mirror), standup automation,
CVE watch/notification, and an AI assistant lane — backed by a transactional outbox, Debezium CDC, and
Kafka so nothing is lost between Slack and the database.

The repository is a Gradle multi-module build with a DDD-inspired three-layer structure. Dependencies
flow **application → infrastructure → domain** (and **application → domain**) and never the other way.

## Key Files
| File | Description |
|------|-------------|
| `settings.gradle.kts` | Declares root project `CodeCompanion` and the three modules |
| `build.gradle.kts` | Root build: Kotlin 2.4.21, shared dependency versions as `extra["…"]` declarations, ktlint, and — inside `subprojects` — the Java 25 toolchain, compiler flags and test JVM args every module gets |
| `gradlew` / `gradlew.bat` | Gradle 9.9.4 wrapper entry points |
| `run` | Bash launcher for the built Spring Boot jar (`./run -e prod build/libs/app.jar`); pins `-Duser.timezone=Asia/Seoul` (as `application/Dockerfile` does); handles profile, heap, GC, JDWP (local/dev) and JMX (prod, RMI on the same port), both bound to 127.0.0.1, heap dump, GC log; leaves actuator exposure to the profile YAML. Defaults to `-e local` (only warns: that profile binds HTTP to 127.0.0.1 and may run without signature verification) |
| `.editorconfig` | Formatting contract enforced by ktlint (120 cols, LF, 4-space indent, wildcard imports allowed) |
| `.gitmessage` | Korean commit-message template — `<타입> : <제목>`, types: `feat`, `fix`, `docs`, `test`, `refact`, `style`, `chore` |
| `README.md` | Human-facing docs (English + Korean): features, tech stack, architecture, command/role table |
| `docs/wiki/` | Project wiki (Korean): design philosophy, layering rules, outbox/event model, coding style, decision log and history — read `docs/wiki/index.md` before making an architectural change |
| `.gitleaks.toml` | gitleaks config for the CI secret scan: default rules plus a path allowlist for the placeholder-valued sample Secret manifest (see `.github/AGENTS.md`) |
| `.gitleaksignore` | gitleaks fingerprints of confirmed false positives in history (one per line, `commit:path:rule:line`); only fixture values, never a real leak (see `.github/AGENTS.md`) |
| `LICENSE` | MIT license |

## Subdirectories
| Directory | Purpose |
|-----------|---------|
| `domain/` | Framework-free, transport-neutral Kotlin core (see `domain/AGENTS.md`) |
| `application/` | Spring Boot bootstrap, controllers, use-case services (see `application/AGENTS.md`) |
| `infrastructure/` | Concrete adapters: Slack, JPA, Kafka, AI sidecar (see `infrastructure/AGENTS.md`) |
| `gradle-config/` | OS-specific and CI (`apply.sh ci`) `gradle.properties` presets and `apply.sh` (see `gradle-config/AGENTS.md`) |
| `scripts/` | Shell scripts outside the Gradle build: the MCP smoke probe, the local container launcher and the migration replay CI runs (see `scripts/AGENTS.md`) |
| `.github/` | CI/CD and security workflows plus Dependabot config (see `.github/AGENTS.md`) |
| `docs/wiki/` | Design philosophy and decision records for humans; complements, does not duplicate, the `AGENTS.md` tree |
| `gradle/wrapper/` | Gradle wrapper jar and distribution descriptor — do not hand-edit |
| `docs/` | Human-facing project documentation that is not tied to a single directory (see `docs/AGENTS.md`) |
| `gradle/` | Container for the Gradle wrapper (see `gradle/AGENTS.md`) |

## For AI Agents

### Working In This Directory
- **Every directory carries an `AGENTS.md`** (246 files). Line 1 points at the nearest parent
  (`<!-- Parent: ../AGENTS.md -->`), line 2 carries `Generated | Updated` dates, and text below the
  `<!-- MANUAL:` marker survives regeneration. When you add a directory, add its `AGENTS.md` and a row in the
  parent's `## Subdirectories` table; when you change a directory's contents, update its file and bump `Updated`.
- **Never break the layering.** `domain` must not import Spring, Jakarta, JPA, Jackson, Gson, or the
  Slack SDK. `DomainLayeringGuardTest` scans the domain source set *and* the test runtime classpath
  and fails the build on violations — including fully-qualified inline references and Slack
  vocabulary identifiers (`responseUrl`, `triggerId`).
- **Do not add dependencies to the root `subprojects` block** unless every module — `domain`
  included — should get them. Jackson is deliberately declared per-module for this reason.
- Dependency versions live in the root `extra["…"] = "…"` declarations (`kotestVersion`,
  `slackSdkVersion`, `mockkVersion`, `springMockkVersion`, `springBootVersion`, `jacksonVersion`,
  `kotlinLoggingVersion`, `springAiVersion`, `lz4JavaVersion`, `snappyJavaVersion`). Bump them there, not in module
  build files.
  Build scripts read them as `val x = extra["x"] as String` (root) / `val x = rootProject.extra["x"] as String` (modules) — the
  `by extra` delegate is deprecated (Gradle 9.7+ warns; removal scheduled for Gradle 10) — and reference them
  as plain `$x` string templates — keep both forms: Dependabot's Gradle parser resolves `$x` against
  `extra["x"] = "…"` / `extra.set("x", "…")` declarations only; an `ext { set(…) }` block,
  `by extra("…")` initialisers and `${rootProject.extra.get("x")}` references are invisible to it.
- `gradle.properties` is **git-ignored** and generated by `./gradle-config/apply.sh`. If a Gradle
  daemon/memory setting must change for everyone, edit `gradle-config/gradle-*.properties`.
- The `io.spring.dependency-management` plugin is intentionally absent — see the comment above
  `subprojects` in `build.gradle.kts` before reintroducing it.

### Testing Requirements
```bash
./gradle-config/apply.sh        # first-time setup: writes gradle.properties for this OS
./gradlew build                 # full pipeline: compile + ktlintCheck + tests
./gradlew :domain:test          # module-scoped while iterating
./gradlew :application:test
./gradlew :infrastructure:test
./gradlew ktlintCheck           # lint only (CI runs this on feature/* pushes)
./gradlew ktlintFormat          # autofix
```
Integration tests are self-contained: `EmbeddedKafka` + H2, no external infrastructure needed.
The one exception is `MigratedSchemaValidationTest`, which is skipped unless `MIGRATED_SCHEMA_JDBC_URL` names a
MariaDB database built by `./scripts/verify-migrations.sh`; the `Migration check` workflow runs that pair
(`application/src/main/resources/db/migration/AGENTS.md`).
Tests run on JUnit Platform with `-Xmx` from the `testMaxHeap` Gradle property (default `4g`; the CI preset sets `2g`) and `--add-opens` for `java.base/java.lang` and
`java.base/java.util` (MockK requirement) — configured once in the root build.

### Common Patterns
- **Kotest `BehaviorSpec`** (`given` / `when` / `then`) is the default test style; `StringSpec` is used
  for guard-style tests. MockK for mocking.
- Each module publishes `src/testFixtures/kotlin/` factories via Gradle `java-test-fixtures`, consumed
  cross-module as `testImplementation(testFixtures(project(":domain")))`.
- Logging is kotlin-logging: `private val log = KotlinLogging.logger {}`.
- The Adoptium 25 toolchain and the Kotlin compiler arg `-Xjsr305=strict` are declared inside `subprojects` in the
  root `build.gradle.kts`, so all three modules compile with them (decision #75; before that the blocks sat on the
  root project only). `-java-parameters` is not declared: the Spring Boot plugin sets it on every module. A build therefore needs a Temurin 25
  JDK — installed, or downloaded by the foojay resolver in `settings.gradle.kts`; the Gradle daemon's own JDK is no
  longer used to compile. Two more flags the old root block carried were dropped rather than moved: the Kotlin 2.4.21
  compiler reports `-Xjvm-default=all` as deprecated since 2.2 and `-Xannotation-default-target=param-property` as
  redundant for language version 2.4. The explicit `@field:` targets in the code stay as they are.
- Commit subjects follow `.gitmessage`: `feat : ...`, `fix : ...`, `refact : ...` (space before the colon).

## Dependencies

### External
- Kotlin 2.4.21 / Java 25 (Adoptium toolchain) — language and runtime
- Spring Boot 4.2.1 — Web on **Jetty** (Tomcat excluded; Undertow unsupported on Boot 4), Actuator,
  AOP/AspectJ, Data JPA
- Apache Kafka (`spring-boot-starter-kafka`) + Debezium CDC — outbox relay
- MariaDB (runtime, every profile) / H2 (tests only) — persistence
- Slack Java SDK 1.61.0 — `slack-api-client`, `slack-api-model`, `slack-app-backend`
- Jackson 3 (`tools.jackson`, BOM 3.3.1) — serialization, application/infrastructure only
- Spring AI 2.1.1 (BOM) — MCP server as four modules, not the webmvc starter (streamable HTTP on `/mcp`)
- Kotest 6.2.7 + MockK 1.14.13 — testing
- ktlint-gradle 15.0.1 — formatting/lint gate

### External Services
- Slack Events API / Socket Mode (`local` profile only) — inbound transport
- [agent-sidecar](https://github.com/TrulyNotMalware/agent-sidecar) — claude/codex backend over HTTP+SSE
- NVD and GitHub Releases — CVE collection sources
- Google OAuth 2.0 and Calendar API v3 — per-user calendar mirror, off unless `slack.app.calendar.google.enabled=true`

<!-- MANUAL: Any manually added notes below this line are preserved on regeneration -->
