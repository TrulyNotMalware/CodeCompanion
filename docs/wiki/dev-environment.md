# 개발 환경과 배포 파이프라인

_type: guide · updated: 2026-12-23_

> JDK 25 · Gradle 9.9.4 툴체인, 프로파일 배선, 로컬 실행 레시피, 수동 마이그레이션·시크릿 관례, `main` 머지 → OKE 배포 경로.

## 툴체인과 Gradle 프리셋

- **JDK 25 (Adoptium)는 필수다.** 루트 `build.gradle.kts`의 `subprojects` 블록이 세 모듈에
  `toolchain { languageVersion = 25, vendor = ADOPTIUM }`을 고정하고(2026-12-09, 결정 #75 — 그 전에는 루트 프로젝트에만 걸려
  모듈은 데몬 JDK로 컴파일됐다), `settings.gradle.kts`의 foojay resolver가 없는 JDK를 받아 온다. Kotlin 2.4.21 ·
  Spring Boot 4.2.1 · ktlint-gradle 15.0.1의 원본은 루트 빌드의 `plugins` 블록이다.
- Gradle은 `gradle/wrapper/gradle-wrapper.properties`가 9.9.4로 고정한다. 항상 `./gradlew`를 쓴다.
- `gradle.properties`는 **생성물이며 git-ignored**다. `./gradle-config/apply.sh`가 `uname -s`로 OS를 판별해
  `gradle-config/gradle-{macos,linux}.properties` 중 하나를 루트로 복사하고, 프리셋이 없는 OS(Windows 등)와
  `apply.sh common`은 `gradle-common.properties`로 폴백한다. 공유 빌드 설정을 바꿀 때는 루트 파일이 아니라 프리셋을 고치고
  다시 적용한다. 재실행 시 남는 `gradle.properties.backup.*`도 git-ignored다. CI 테스트·배포 빌드는 같은 스크립트를
  `apply.sh ci`로 돌려 16GB 러너용 `gradle-ci.properties`(Gradle 3g · Kotlin 3g 데몬, `workers.max=4`, `testMaxHeap=2g`)를
  쓴다 — Linux 프리셋의 8g + 6g 데몬에 포크 테스트 JVM까지 얹으면 러너 메모리를 넘는다. 모듈 세 개의 테스트 JVM이 병렬로
  뜨므로 기본 `-Xmx4g`면 3g + 3g + 3 x 4g = 18GB라, CI는 `testMaxHeap=2g`로 12GB 이내에 둔다(2026-10-01, 로컬에서 2g로
  전체 스위트 통과 확인). `ci`는 OS 판별로는 절대 선택되지 않는다.
- 프리셋 안의 `kotlin.version` 키는 어떤 빌드 스크립트도 읽지 않는 메타데이터다. 플러그인 버전과 맞춰 두되 원본으로 믿지 않는다.
- ktlint 훅은 `./gradlew addKtlintCheckGitPreCommitHook`이 `.git/hooks/pre-commit`으로 설치한다. 스테이지된 `.kt`/`.kts`만
  검사하며, 검사 동안 **unstaged diff를 잠시 되돌렸다가 복원**한다(`git apply -R`). 포맷 규칙 원본은 `.editorconfig`(120 컬럼,
  wildcard import 허용)이고 자동 수정은 `./gradlew ktlintFormat`이다.

## 프로파일 매트릭스

`application.yaml`은 안전 기본값만 갖는다 — `spring.ai.mcp.server.enabled`와 `slack.app.mcp.enabled`를 끄고
`spring.task.scheduling.pool.size`를 5로 둔다. 환경별 배선은 각 `application-<profile>.yaml`이 소유한다.

| 프로파일 | DB / `spring.jpa.hibernate.ddl-auto` | `outbox-reading-strategy` / `event-publisher` | 인바운드 |
|---|---|---|---|
| `local` | MariaDB(orbstack) / `update` | `cdc` / `kafka` | Socket Mode |
| `slack-live` | MariaDB(orbstack) / `update` | `polling` / `application_event` | HTTP + 터널 |
| `dev` | MariaDB(`DATABASE_URL` 계열 env) / `update` | `cdc` / `kafka` | HTTP |
| `prod` | MariaDB(`SQL_DATABASE_URL` 계열 env) / **`none`** | `cdc` / `kafka` | HTTP, `server.port` 80 |

- 두 모드 키의 전체 이름은 `slack.app.mode.outbox-reading-strategy`와 `slack.app.mode.event-publisher`, CDC 토픽은
  `slack.app.mode.cdc.topic`이다. 코드 기본값(`AppConfig.Mode`)은 `POLLING` + `APPLICATION_EVENT`라서 키를 생략한 프로파일은
  CDC 토픽을 읽지 않고 아웃박스를 폴링한다. 모드별 빈 선택은 `configurations/conditions/Conditions.kt`의 Condition 네 개가
  맡는다 — 상세는 [events-and-outbox.md](events-and-outbox.md).
- `local`만 `slack.app.api.app-token`(Socket Mode app-level token)과 `slack.app.socket.meeting-command` /
  `standup-command` / `calendar-command` / `ask-command`를 가진다. 수신기 `SocketModeReceiver`는 `@Profile("local")`이라 다른 프로파일에서는 빈 자체가 없다.
- AI 사이드카 설정 키(`slack.app.agent.sidecar.base-url` / `bearer-secret` / `request-timeout-seconds`)는 `local`과
  `prod` YAML에만 있다. 빈 자체(`AgentGateway`, `AgentConverseService`)는 `AgentConfiguration`이 프로파일과 무관하게
  만들고 `AppConfig`의 루프백 기본 URL을 쓰므로, 키가 없는 프로파일은 "미연결"이 아니라 "기본값으로 연결 시도"다.
  `prod`는 bearer만 `SIDECAR_BEARER_SECRET`으로 주입한다.
- `prod`는 전부 env 주입이다. `MCP_ENABLED` 하나가 `spring.ai.mcp.server.enabled`와 `slack.app.mcp.enabled`를 함께 켠다.
  CVE 수집은 `slack.app.cve.*`(`GITHUB_TOKEN`, `NVD_API_KEY`, `collector.*`, `notification.*`)와 `slack.app.ai.provider`
  (`AI_PROVIDER`, 기본 `noop`)로 조정하지만, **`slack.app.cve.enabled`는 어떤 프로파일도 켜지 않는다**(코드 기본 false) —
  켜려면 env 또는 `--slack.app.cve.enabled=true` 인자가 필요하다. `spring.lifecycle.timeout-per-shutdown-phase` 10s,
  `spring.kafka.consumer.isolation-level: read_committed`도 `prod` 전용이다.
- `spring.threads.virtual.enabled`는 네 프로파일 모두 on. `slack.app.api.signing-secret`은 `dev`·`prod`·`slack-live`에서
  `${SLACK_SIGNING_SECRET}`(기본값 없음)이다. 2026-09-28에 `slack-live`의 빈 기본값을 제거했다 — 그 프로파일은 터널로 실제
  Slack 앱에 연결되는데 빈 시크릿이면 필터가 검증을 끈다. 기본값이 없다는 것만으로는 fail-fast가 아니다(Boot 바인더는 미해결
  플레이스홀더를 리터럴로 보존) — 기동 거부는 `local` 외 프로파일에서 빈 값·미해결 값을 거절하는 애플리케이션 검증이 맡는다.
  `local`만 빈 기본값을 유지한다(Socket Mode라 HTTP 수신이 없다).
- actuator: `prod`와 `dev`는 `health,info,metrics,prometheus` + `show-details: when_authorized`(Spring Security가 없어 상세는 항상
  가려지므로 outbox 상태는 `/actuator/prometheus`의 게이지로 본다).
  `local`은 개발자 편의를 위해 `loggers`·`threaddump`·`mappings`·`conditions`까지 열고 `show-details: always`다 — 인증이 없으므로
  `local`은 `server.address: 127.0.0.1`로 루프백에만 바인드한다(`run`의 기본 환경이 `local`이라 서버에서 `-e` 없이 띄워도 외부에 열리지
  않게). `run`은 기본값을 바꾸지 않고 `local`로 띄울 때 그 사실과 서버에서는 `-e dev`/`-e prod`를 쓰라는 경고 두 줄을 찍는다. `heapdump`는 어느 프로파일에도 없다(덤프에 토큰이 실림).
  `run` 스크립트는 더 이상 `-Dmanagement.endpoints.web.exposure.include`로 YAML을 덮지 않는다.
- Kafka 컨슈머(`local`·`dev`·`prod`): `max-poll-records: 5`, `max.poll.interval.ms: 300000`. 한 번에 받은 5건을 300초 안에
  끝내야 하므로 레코드당 평균 예산은 60초다. PENDING 행 레코드 1건은 Slack 디스패치 1회이고(나머지 CDC 이벤트는 즉시 반환),
  레코드 1건의 최악 시간은 Slack HTTP 상한(산식과 합계는 `infrastructure/.../impl/command/AGENTS.md`에만 있다)과 SQL 대기
  (풀 고갈 시 6 × Hikari `connection-timeout` + 약 0.3초, `application/.../service/relay/AGENTS.md`의 "Per-record
  time budget"; `/ask` 질문 행은 전달 리스너가 얹혀 16 × + 약 1초, 2026-10-13)의 합이다. 풀이 고갈되면 60초를 넘을 수 있고, 그때는 리밸런스·재전달이 일어나지만 PENDING만 claim하므로
  중복 발송은 없다. Slack 타임아웃·재시도 정책·`connection-timeout`·위 두 값을 바꾸거나 리스너 안에 대기를 넣을 때는
  두 문서의 계산부터 다시 한다. 배치가 초과되면 컨슈머가
  그룹에서 빠졌다가 재전달받는데, 이미 claim된 행은 PENDING이 아니므로 CDC 프로세서가 건너뛴다.
- Hikari 풀: 모든 프로파일 `maximum-pool-size: 20`. 회의 cancel/reschedule/참가자 추가는 커넥션을 한 번에 하나만 쓴다: 핸들러가
  `isolatedWriteTemplate`의 `REQUIRES_NEW` 쓰기를 interaction 트랜잭션이 커밋해 커넥션을 돌려준 뒤로 미룬다(핸들러 밖 인라인
  호출만 둘을 잡는다). `agentTurnExecutor`가 가득 차 거절된 `@bot` 멘션은 둘을 잡는다: 과부하 안내는 `afterCompletion` 안의
  `REQUIRES_NEW` 쓰기인데, 그때 커밋된 멘션 트랜잭션이 아직 커넥션을 쥐고 있다. 거절된 `/ask` 턴은 그렇지 않다: 전달 리스너·레저
  쓰기·과부하 안내가 감싸는 트랜잭션 없이 릴레이의 디스패치 스레드에서 한 번에 하나씩 커넥션을 쓰고, ask 스윕은 스케줄러 스레드에서
  같은 식으로 돈다(2026-10-13, 코드를 읽어 판단했고 측정하지는 않았다. 산정식은 그대로).
  릴레이 executor·스케줄러·CDC 리스너가 같은 풀을 쓴다.
  산정식: 동시 회의 interaction 수 + 같은 순간 거절된 멘션 수 × 2 + 릴레이 워커(`relayTaskExecutor` 4) + 스케줄러
  스레드(4) + CDC 리스너(1) + DB를 쓰는 AI 턴(`agentTurnExecutor`, `slack.app.agent.turns.max-concurrent` 4). 요청 스레드는 가상 스레드라 동시 interaction을
  막는 것은 스레드 수가 아니라 풀이며, 커넥션을 못 얻은 요청은 `connection-timeout` 뒤 실패한다. MariaDB `max_connections`는
  풀 × 파드 수를 담아야 한다: 레플리카 2 × 20 = 40(`Recreate` 블록이 있는 동안의 상한), 블록을 지운 뒤 롤링 업데이트 surge 중 60,
  여기에 Debezium과 운영자 세션을 더한다.

## 로컬 실행 레시피

`~/infra` 공용 스택으로 실제 워크스페이스를 확인하는 라이브 실행은 **E(`scripts/local-container.sh`)를 권장한다** — A의 `local`
프로파일과 D의 사이드카·MCP 배선을 컨테이너 둘로 한 번에 띄운다. A·B·D의 `bootRun` 레시피는 IDE 디버깅, `~/infra`가 아닌 인프라,
스크립트가 덮지 않는 조합에 쓴다.

### A. Socket Mode (`local`) — 터널 없음

1. orbstack MariaDB(`code_companion`)와 3-broker Kafka + Debezium이 떠 있어야 한다. `local`은 CDC 모드라 Kafka 없이는 뜨지 않는다.
2. **별도의 개발용 Slack 앱**에서 Socket Mode를 켜고 `connections:write` 스코프의 app-level token을 발급한다. Socket Mode는
   앱 전체 설정이라 운영 앱에 켜면 Request URL이 비활성화된다.
3. `SLACK_API_TOKEN`, `SLACK_APP_TOKEN`, `DATABASE_USER_PWD`(기본값 없음 — 2026-10-13 공개 저장소에 커밋돼 있던 기본값 제거,
   `ProfileYamlTest`가 고정)를 env로 주고 `./gradlew :application:bootRun --args='--spring.profiles.active=local'`
   을 실행한다. 명령 이름이 `/meetup`·`/standup`·`/calendar`·`/ask`가 아니면 `SLACK_MEETING_COMMAND` / `SLACK_STANDUP_COMMAND` /
   `SLACK_CALENDAR_COMMAND` / `SLACK_ASK_COMMAND`로 매핑한다.
4. 로그의 `Slack Socket Mode receiver connected`가 성공 신호다.

### B. HTTP + 터널 (`slack-live`) — 실제 워크스페이스 e2e (구 `real`, 2026-09-21 개명)

- Kafka·Debezium 없이 orbstack MariaDB만 있으면 된다. `ngrok`/`cloudflared`로 9000 포트를 노출하고 Slack 앱의 Request URL
  세 종류 — slash(`/api/slash/{meet,standup,subscribe,unsubscribe,subscriptions,latest}`), Interactivity(`/api/slack/interaction`),
  Events(`/api/slack/events`) — 를 터널 주소로 잡는다. [`docs/slack-app-manifest.yaml`](../slack-app-manifest.yaml)의
  `<your-host>`를 터널 주소로 바꿔 앱을 만들면 한 번에 잡힌다. Events URL 검증(`url_verification`)은 앱이 먼저 떠 있어야 통과한다.
- `SLACK_API_TOKEN`, `SLACK_SIGNING_SECRET`, `DATABASE_USER_PWD`(모두 필수, 기본값 없음)로
  `bootRun --args='--spring.profiles.active=slack-live'`. 터널로 공개되는 포트라 actuator는 `/api/actuator/health`만 연다
  (2026-10-01: DB 비밀번호 기본값 제거, `metrics`·`info` 노출 제거). devtools의 restart classloader가 기동을 깨면 `--spring.devtools.restart.enabled=false`를 붙인다.
- 기능별 시나리오, 시간 단축용 `--slack.app.meeting.reminder.offsets-minutes` 류 오버라이드, DB 조회 스니펫은 git-ignored
  `RealTestSetup.md`(로컬 전용)에 있다.

### C. CDC 스택 — 언제 필요한가

- `outbox-reading-strategy: cdc`인 프로파일(`local`, `dev`, `prod`)을 실제로 돌릴 때만 필요하다. 아웃박스 → Debezium → Kafka →
  consumer 경로 자체를 검증하는 게 아니면 `slack-live`로 충분하다.
- `application/src/main/resources/cdc/docker-compose/`: MariaDB(binlog ROW/FULL, `mariadb/my.cnf`) + KRaft 3-broker Kafka
  + Debezium Connect + Kafka UI/Debezium UI. `docker-compose.yml` · `debezium/connect_mariadb.sh` · `my.cnf`의 `EXTERNAL_IP`,
  `ROOT_PASSWORD`, `SERVER_ID` 같은 SCREAMING_SNAKE 플레이스홀더를 채워야 뜬다. 앱은 호스트에 노출된 `EXTERNAL` 리스너 포트로
  붙는다(컨테이너 간 `PLAINTEXT` 포트·KRaft 컨트롤러 포트가 아님). 커넥터는 `table.include.list`로 `outbox_message`만 캡처하며
  `topic.prefix`가 붙은 결과 토픽 이름은 `slack.app.mode.cdc.topic`과 일치해야 한다.
- `application-local.yaml`의 `spring.kafka.bootstrap-servers`는 이 compose가 아니라 별도 `~/infra` Kafka를 가리킨다. compose를
  쓰려면 포트를 바꾼다(cdc README "Connecting the Application").
- `cdc/k8s/yamls/mariadb/`는 클러스터용 MariaDB master/slave StatefulSet(1+2, `database` 네임스페이스, Pod ordinal 기반
  server-id, 복제 설정 Job)이다. 스토리지 클래스와 비밀번호가 플레이스홀더이고 `mariadb-headless` 이름이 세 파일에 걸쳐 맞물린다.
- **시간대:** `cdc/`의 MariaDB(compose·k8s 모두)는 `TZ`·`default_time_zone`을 지정하지 않아 UTC로 돈다. 앱 파드는
  `-Duser.timezone=Asia/Seoul` + `/etc/localtime` 마운트로 서울 시간이다. 아웃박스 시각(`updated_at` 등)은 이제 애플리케이션
  시계(`Clock`)로 기록되므로 DB 세션 시간대(`NOW()`, `CURRENT_TIMESTAMP`)에 기대는 쿼리·운영 비교를 하지 않는다. 운영 DB의
  실제 값은 `SELECT @@session.time_zone, NOW()`로 확인한다(미확인).

### D. AI 사이드카 컨테이너 (2026-10-07 확인)

`local` 프로파일 앱(A)에 [agent-sidecar](https://github.com/TrulyNotMalware/agent-sidecar)를 컨테이너로 붙여 `@bot ask`와
MCP 도구 호출까지 확인하는 레시피다. codex 공급자로 끝까지 돌려 봤고, claude 공급자는 같은 방식에
`CLAUDE_CODE_OAUTH_TOKEN` 또는 `ANTHROPIC_API_KEY`가 더 필요하다.

1. 이미지는 agent-sidecar `main` 체크아웃에서 빌드한다. 이미지는 uid 10001로 돌고 상태를 전부 `/var/lib/claude-sidecar`
   아래에 둔다(`CODEX_HOME=/var/lib/claude-sidecar/codex`).
2. 그 경로에 붙일 named volume을 uid 10001 소유로 만들고, codex 공급자면 호스트의 `~/.codex/auth.json`을 볼륨의
   `codex/auth.json`으로 복사해 둔다.
3. 이미지의 `CLAUDE_MD_PATH` 기본값은 `/workspace/CLAUDE.md`다. 사이드카는 그 파일이 있을 때만 읽어 시스템 프롬프트에 합치므로
   (`_merge_system_prompt`의 `base_path.exists()` 검사) 마운트는 선택이다 — 에이전트에 기본 프롬프트를 줄 때만 붙인다.
   2026-10-08 사이드카 이미지 `claude-sidecar:main-dca99f3`에서 파일 없이 `@bot ask` 턴이 끝까지 완료됐다(이전 기록의
   "파일이 없으면 모든 턴이 실패"는 이 이미지에 맞지 않는다).
4. 실행:

   ```bash
   docker run -d --name agent-sidecar \
     -e PROVIDER=codex \
     -e BEARER_SECRET="$SIDECAR_BEARER_SECRET" \
     -e MCP_SERVER_URL=http://host.docker.internal:9000/mcp \
     -e MCP_SERVER_NAME=domain-tools \
     -e TURN_TIMEOUT_SEC=90 \
     -v <volume>:/var/lib/claude-sidecar \
     -v <path>/CLAUDE.md:/workspace/CLAUDE.md:ro \
     -p 127.0.0.1:7300:7300 \
     <image>
   ```

   - `BEARER_SECRET`은 앱의 `slack.app.agent.sidecar.bearer-secret`과 같은 값이다. `local` yaml은 그 키를
     `${SIDECAR_BEARER_SECRET:}`(기본값 빈 문자열)로 읽으므로 앱과 컨테이너에 같은 env를 준다.
   - `TURN_TIMEOUT_SEC`(사이드카 기본 90)는 앱의 `slack.app.agent.sidecar.request-timeout-seconds`(`local` yaml 120) 이하로
     둔다. 사이드카 쪽 타임아웃이 먼저 터져야 앱이 끊긴 스트림 대신 타임아웃 응답을 받는다.
5. 앱은 A의 env에 더해 MCP 서명 시크릿을 env `SLACK_APP_MCP_SIGNINGSECRET`(`slack.app.mcp.signing-secret`의 relaxed binding)로
   주고, 다음 플래그로 띄운다. `local` yaml은 MCP를 켜지 않으므로 플래그가 필요하다. 시크릿은 32자 이상이어야 한다
   (`McpServerConfiguration`이 더 짧으면 기동을 거부한다, 2026-10-13); `openssl rand -hex 32`가 64자를 만든다.

   ```bash
   --slack.app.mcp.enabled=true --spring.ai.mcp.server.enabled=true --spring.ai.mcp.server.protocol=STREAMABLE
   --spring.kafka.bootstrap-servers=<tailscale-ip>:19092,<tailscale-ip>:29092,<tailscale-ip>:39092
   ```

라이브로 확인한 사실(2026-10-07):

- OrbStack의 `host.docker.internal`은 앱이 `127.0.0.1`에만 바인딩해도 닿는다. `/mcp`는 `slack.app.mcp.allow-remote=false`(기본)일
  때 loopback이 아닌 주소나 forwarding 헤더가 있는 요청을 401로 거부하므로(`McpTurnTokenFilter`), 다른 컨테이너 런타임에서
  MCP 호출이 401이면 이 검사를 먼저 의심한다(OrbStack 외 런타임은 미확인).
- `local` yaml의 Kafka bootstrap(`localhost:19092`·`29092`·`39092`)은 그대로 쓸 수 없다. `~/infra` Kafka가 그 포트를
  Tailscale IP에만 바인딩하므로 `--spring.kafka.bootstrap-servers`로 덮어쓴다.
- 성공 판정은 `agent_turn_history`·`mcp_tool_call_history` 행과 Slack 스레드로 한다. 사이드카 로그의 `force_cancelled`는
  앱이 `done` 프레임을 받고 연결을 닫을 때도 찍히므로 실패 신호가 아니다.
- `scripts/mcp-smoke.sh`로 `/mcp`만 따로 찔러 볼 때는 `MCP_SIGNING_SECRET`(앱의 `slack.app.mcp.signing-secret`과 같은 값)이
  필요하다.

### E. 컨테이너로 `local` 실행 — `scripts/local-container.sh` (2026-10-08)

`~/infra` 공용 스택을 쓸 때의 권장 라이브 실행 경로다. A의 `local` 프로파일과 D의 사이드카·MCP 배선을 한 Docker 네트워크의
컨테이너 둘(`codecompanion-app`, `codecompanion-sidecar`)로 띄우므로, D의 수동 `docker run`·MCP 플래그·Kafka 주소 덮어쓰기를
손으로 맞출 필요가 없다.

```bash
./scripts/local-container.sh up [--no-build] [--no-sidecar]
./scripts/local-container.sh status | logs [app|sidecar] | down
```

- 전제: `~/infra`의 MariaDB(3306)·Kafka(19092·29092·39092)가 Tailscale IP에 떠 있고, Debezium Connect에 outbox 커넥터가 등록돼
  있어야 한다 — `local`은 CDC 릴레이라 커넥터가 없으면 앱은 떠도 슬랙 메시지가 하나도 나가지 않는다. 스크립트는 셋을 확인만 하고
  `~/infra` 서비스를 띄우거나 내리지 않는다. Socket Mode라 슬랙 쪽 터널은 필요 없다.
- `up`은 jar·이미지 빌드 → 사이드카 → 앱 → 헬스 대기 순서다. `--no-build`는 이미 있는 이미지를 쓰고, `--no-sidecar`는 기존 사이드카
  컨테이너까지 지우고 앱만 띄운다(`@bot ask`는 실패). `down`은 두 컨테이너를 지우고 사이드카 상태 볼륨은 남긴다.
- 사이드카 공급자는 `SIDECAR_PROVIDER`(기본 `codex`)로 고른다. codex는 D의 1~2단계처럼 상태 볼륨에 `auth.json`을 두고, claude일
  때만 `local.env`의 `CLAUDE_CODE_OAUTH_TOKEN`·`ANTHROPIC_API_KEY`가 사이드카로 넘어간다(codex면 `local.env`에 있어도 넘기지 않는다).
  사이드카 이미지는 `SIDECAR_IMAGE`로 바꾼다.
- 입력 파일, 덮어쓸 수 있는 env, 앱 컨테이너에 주는 값과 그 이유(`SERVER_ADDRESS`, `SLACK_APP_MCP_ALLOWREMOTE`, 비밀값 전달 방식)는
  [`scripts/AGENTS.md`](../../scripts/AGENTS.md)가 원본이다.
- 2026-10-08 확인(사이드카 이미지 `claude-sidecar:main-dca99f3`, `PROVIDER=codex`): `CLAUDE.md` 마운트 없이 `@bot ask` 턴이
  끝까지 돌았고, 사이드카가 다른 컨테이너에서 MCP 도구 `get_ai_usage`·`list_meetings`를 호출했다.
- 2026-10-20 확인(같은 사이드카 이미지, 앱은 main `27f0e035`): 개발 앱(TermiBot)에 `/ask`가 등록돼 있지 않았다 — Socket Mode 앱이라 Request URL 없이
  Slash Commands에 이름만 만들면 된다(`should_escape` 끔, 재설치 없음). 개발 봇 토큰의 스코프는 `docs/slack-app-manifest.yaml`과 다르다: `chat:write.public`이
  있어 **봇이 없는 공개 채널에도 게시가 성공**하므로 결정 #42의 `not_in_channel` 경로는 개발 앱으로 재현되지 않고(비공개 채널·DM은 `channel_not_found`),
  `im:write`는 없다. 사이드카 볼륨의 codex `auth.json`은 만료된다(`sdk_error "workspace routing discovery unauthorized (401)"`): 호스트 `~/.codex/auth.json`을
  `docker cp`로 `/var/lib/claude-sidecar/codex/auth.json`에 넣고 `sidecar:sidecar` 600으로 맞추면 재기동 없이 다음 턴부터 된다. 슬래시 명령은 Web API로 보낼 수
  없어 브라우저에서 입력해야 한다. 실측 전체는 git-ignored `.omc/handoffs/2026-10-20-live-slack.md`.

### F. Google Calendar 연동 — 로컬 OAuth 클라이언트 준비

`/calendar connect`를 로컬에서 끝까지 돌리려면 Google Cloud OAuth 클라이언트가 필요하다. 리디렉션 URI가 `localhost`라
터널은 필요 없다 — 동의 링크를 앱이 도는 머신의 브라우저에서 열면 된다. 명령은 2026-10-08부터 `/meetup`의 서브커맨드가 아니라
자체 슬래시 명령이다: Socket Mode 개발 앱(A)의 *Slash Commands*에 `/calendar`(설명 예: "Link your Google Calendar", usage hint
`connect | disconnect | status`)를 추가한다. Socket Mode라 Request URL은 필요 없다. 다른 이름을 쓰면 `SLACK_CALENDAR_COMMAND`로 맞춘다.
같은 앱에 봇 scope `users:read`와 `users:read.email`을 함께 추가하고 다시 설치한다 — 연결은 동의한 Google 계정의 검증된 이메일이
`users.info`로 읽은 슬랙 이메일과 같을 때만 되고([decisions.md](decisions.md) #41), 슬랙 이메일을 읽지 못하면 "Your Slack e-mail
could not be checked" 페이지로 끝난다(코드에서 추론, 미측정). 2의 테스트 사용자도 슬랙과 같은 이메일의 Google 계정이어야 한다.

1. Google Cloud 프로젝트에서 **Google Calendar API**를 사용 설정한다. 꺼져 있으면 Calendar 호출이 403
   `accessNotConfigured`/`SERVICE_DISABLED`로 끝나고, 워커는 행을 실패시키지 않은 채 틱마다 ERROR 한 줄을 남기고 멈춘다(DM 없음).
   2026-10-08 라이브 관찰: 콘솔에서 API를 끄자 ERROR `Calendar sync tick stopped … (accessNotConfigured)`, 행은 `PENDING`으로
   돌아가고 `attempts`는 그대로, `last_error`에 사유가 남았으며 DM은 없었다. 다시 켜자 다음 틱에 `SYNCED`가 되고 `last_error`가 지워졌다.
2. **OAuth 동의 화면**: 사용자 유형 External, 게시 상태 Testing, 연결할 Google 계정을 **테스트 사용자**에 추가한다(Testing에서는
   테스트 사용자만 동의할 수 있다). 앱이 요청하는 범위는 `https://www.googleapis.com/auth/calendar.events`, `openid`, `email`이다.
   동의 화면에서 캘린더 권한을 빼면 아무것도 저장하지 않고 "Calendar access was not allowed" 페이지를 보여 준다(`SCOPE_DENIED`).
3. **OAuth 클라이언트 ID**: 애플리케이션 유형 *웹 애플리케이션*, 승인된 리디렉션 URI `http://localhost:9000/oauth/google/callback`.
   Google은 평문 `http`를 `localhost`에만 허용한다. `slack-live`(B)처럼 터널 주소로 받거나 운영에서는
   `https://<공개 호스트>/oauth/google/callback`을 등록한다(운영 절차는 `k8s/README.md`).
4. env: `GOOGLE_OAUTH_CLIENT_ID`, `GOOGLE_OAUTH_CLIENT_SECRET`, `GOOGLE_OAUTH_REDIRECT_URI`(등록한 URI와 글자 그대로 같아야 한다 —
   다르면 Google이 `redirect_uri_mismatch`로 거부), `GOOGLE_TOKEN_ENCRYPTION_KEY`(base64 32바이트, `openssl rand -base64 32`),
   `GOOGLE_CALENDAR_ENABLED`. 네 프로파일 모두 `slack.app.calendar.google.*`를 이 이름으로 읽고 기본은 꺼짐이다. E의 스크립트는
   `local.env`에 클라이언트 id·secret만 넣으면 나머지 셋을 채운다.
   - `GOOGLE_CALENDAR_ENABLED`는 `true`/`false`만 쓴다. 빈 문자열은 Boolean 바인딩에 실패해 기동이 멈춘다.
   - 켜면 client id·secret·암호화 키가 비었거나 리디렉션 URI가 `http(s)://`로 시작하지 않을 때 기동을 거부한다(`CalendarConfiguration`).
   - 암호화 키를 바꾸면 저장된 refresh token을 읽지 못한다. 그 사용자의 다음 동기화 때 연결이 `REVOKED`가 되고 재연결 DM이 한 번
     간다 — 키 회전 뒤의 유일한 복구 경로가 재연결이다.
5. 스키마: `local`은 `ddl-auto: update`라 새 테이블과 인덱스가 자동으로 생긴다. `V24`·`V25`·`V27`·`V28`을 손으로 적용하는 것은 `ddl-auto: none`(prod)뿐이다.
6. **Testing 상태의 refresh token은 7일 뒤 만료된다**(Google 문서 기준, 이 저장소에서는 아직 관찰하지 않음). 그 뒤 첫 동기화의
   refresh가 `invalid_grant`로 거부되면 연결이 `REVOKED`가 되고 "…(it was revoked or expired)… Run `/calendar connect` to
   reconnect." DM이 간다. 정상 동작이며 다시 연결하면 된다.

## 데이터베이스와 마이그레이션

- 런타임 DB는 MariaDB(`org.mariadb.jdbc.Driver`, 네 프로파일 모두). H2는 `infrastructure`와 `application`의
  `testRuntimeOnly`이고 실행 jar에는 들어가지 않는다(2026-12-09, 결정 #74) — `infrastructure/src/test/resources/application.yaml`에
  datasource가 없어 테스트에서는 Boot가 임베디드 H2를 자동 구성한다.
- **Flyway는 설치되어 있지 않다.** 어떤 빌드 스크립트에도 flyway 의존성이 없고, 프로파일 YAML에도 `spring.flyway.*` 키가 없다
  (무효 키였던 `enabled: false`는 2026-09-21에 제거). `db/migration/V*.sql`은 **사람이 수동으로 적용**한다.
- 스키마 기동 방식: `local`/`slack-live`/`dev`는 `ddl-auto: update`로 Hibernate가 베이스 테이블을 만들고 `V*` 스크립트는 그 위에 얹는
  증분 패치다. `prod`는 `ddl-auto: none` + `spring.jpa.generate-ddl: false` — 배포 전에 새 마이그레이션을 운영 DB에 직접 적용한다.
- 번호 규칙 `V<n>__<snake_case>.sql`. 현재 최고 번호는 **V29**(`standup_session_dispatch.skipped_at` 스탠드업 Skip 기록 컬럼, 2026-10-26), 다음은 **V30**. 번호를 정하기 전에 `git ls-tree -r --name-only origin/main | grep db/migration`으로 origin 선점을 확인한다. 적용된 스크립트는 수정·재번호 금지.
- **번호는 적용 순서가 아니다 — V18~V23 릴리스 체크리스트.** `main`은 V17에서 멈춰 있었고 #26(`f9971700`, 2026-10-06)이
  V18~V23을 한꺼번에 실었다. 아직 V17인 환경의 적용 순서는 **V18(헤더의 `meeting_participants` 중복 점검 → 중복 행 삭제, 가장 작은 `id` 유지) → V19·V23 → V20 → V22 →
  구 파드 종료 → 배포 → V21**이다. V21을 뺀 나머지는 기본값 있는 컬럼, 인덱스, 더 넓은 타입만 바꾸고 구 바이너리는 그것에 의존하지
  않으므로 이전 릴리스가 떠 있는 동안 적용한다. V23은 헤더대로 크기를 재고 온라인 형식을 먼저 시도하며, 거부되고 테이블이 크면
  배포와 보존 정리 뒤로 미룬다. "구 파드 종료 → 배포"는 `deployment.yaml`의 `Recreate` 롤아웃 한 번이 순서대로 수행한다. V21(뒤집힌
  `end_at` 정리)은 모든 파드가 새 바이너리가 된 뒤에만 돌린다 — 구 바이너리의 일정 변경은 `version` 검사 없이 `start_at`만 옮겨
  뒤집힌 행을 다시 만든다. readiness는 스키마를 검사하지 않으므로 V18이 빠지면 모든 `meetings` 조회가, V20·V22가 빠지면 모든
  아웃박스 claim이 실패하는데도 배포 게이트는 통과한다. 머지 전에 `SHOW COLUMNS`로 `meetings.version`,
  `outbox_message.attempt_count`·`send_count`를 확인한다. 절차 원본은 `k8s/README.md`와 `db/migration/AGENTS.md`다.
- **Google Calendar 릴리스 — V24 → V25 → V27 → V28.** V24·V25는 새 테이블만 만들고(`CREATE TABLE IF NOT EXISTS`) 기존 테이블을
  건드리지 않으며, V27은 V24의 `google_oauth_state`에 `slack_user_id` 인덱스만 더하고(`/calendar disconnect`의 사용자별 `DELETE`가
  기본 키 전체를 훑지 않게), V28은 `google_calendar_connection`에 기본값 0인 `version` 컬럼만 더한다(결정 #47의 `@Version`; 두
  스크립트 모두 5초 락 대기의 온라인 형식을 직접 실행). 넷 다 이전 릴리스가 서비스하는 동안, 배포 전에 이 순서로 적용한다 — V28은
  새 바이너리가 매핑하므로 배포 뒤로 미룰 수 없다. 같은 릴리스부터 refresh token은 사용자에 묶인 `v2` 암호문으로 저장되고(결정 #46),
  그 이전 바이너리로 롤백하면 그 뒤 저장·재연결된 토큰을 읽지 못해 해당 사용자들이 다음 동기화에서 재연결 DM을 받는다. `GOOGLE_CALENDAR_ENABLED=true`는 두 테이블이 생긴 뒤에만 켠다 — 미러
  훅이 미팅 쓰기 트랜잭션 안에서 이 테이블을 읽고 쓰므로, 테이블 없이 켜면 미팅 생성·수락·취소·일정 변경이 SQL 오류로 롤백된다
  (훅 구조에서 추론, 미측정). 꺼져 있으면 훅은 no-op이다.
- **`/ask` 턴 레저 릴리스 — V26.** 새 테이블 `agent_ask_turn` 하나와 인덱스만 만들고(`CREATE TABLE IF NOT EXISTS`) 기존 테이블을
  건드리지 않으며 외래 키도 없으므로, 이전 릴리스가 서비스하는 동안 배포 전에 적용한다. 기능 플래그는 없다 — 새 바이너리는 `/ask`
  질문이 전달될 때마다 이 테이블에 쓴다. 테이블 없이 배포하면 `/ask`는 여전히 답하지만(레저 기록 실패 → lease 없는 턴) 재시작·크래시에
  대한 내구성이 없고 질문마다 ERROR 한 줄, ask 스윕도 60초마다 ERROR 한 줄을 남긴다(코드에서 추론, 미측정). 스크립트는 로컬 MariaDB
  12.3.3의 빈 DB에 두 번 적용해 보았고(2026-10-13, 두 번째는 변화 없음) 그 테이블에서 레저의 SQL 문을 손으로 실행했다. 다만
  애플리케이션이 그 테이블 위에서 돈 적은 없다(미확인) — 스펙은 Hibernate가 H2에 만든 테이블을 쓰고, 거기서 `status`는 enum
  컬럼인데 스크립트는 `VARCHAR(16)`이라 테스트가 본 DDL과 이 스크립트는 같은 것이 아니다. 결정 #40.
- 새 엔티티는 JPA 스키마 클래스(`infrastructure/repository/*/schema/`)와 마이그레이션을 **둘 다** 추가한다. H2/`ddl-auto` 테스트는
  MariaDB 전용 문법 오류를 잡지 못하므로 `slack-live` DB에 한 번 적용해 본다.
- **스크립트는 CI에서 재생된다 (2026-12-09, 결정 #76).** `Migration check` 워크플로가 MariaDB 서비스 컨테이너에
  `scripts/migration-baseline.sql`(스크립트가 만들지 않는 `outbox_message`·`meetings`·`meeting_participants`의 V1 이전 모습을
  재구성한 것)과 `V1`…`Vn`을 번호순으로 적용하고, 재실행 가능한 스크립트는 한 번 더 적용한 뒤, `MigratedSchemaValidationTest`가 그
  스키마를 JPA 매핑과 대조한다 — 매핑된 컬럼이 빠졌는지, 기본값 없는 `NOT NULL` 컬럼이 매핑에 없는지, 매핑이 선언한 인덱스·유니크
  키가 같은 컬럼·같은 이름으로 있는지. 타입·길이·nullable은 보지 않는다. 스크립트는 UUID를 `CHAR(36)`/`VARCHAR(36)`, enum을
  `VARCHAR`로 두는데 Hibernate는 `uuid`/`enum`을 기대해서, `ddl-auto: validate`는 스크립트로 만든 스키마에서 `meetings.meeting_uid`에
  걸려 실패한다(2026-12-09 실측, MariaDB 10.11.14·Hibernate 7.4.15). 로컬에서 돌리는 법:
  ```bash
  MYSQL_PWD=... ./scripts/verify-migrations.sh mariadb -h127.0.0.1 -uroot    # 빈 DB migration_check를 만든다. 지우는 것은 없다
  MIGRATED_SCHEMA_JDBC_URL=jdbc:mariadb://127.0.0.1:3306/migration_check MIGRATED_SCHEMA_USERNAME=root \
  MIGRATED_SCHEMA_PASSWORD=... ./gradlew :infrastructure:test --tests '*MigratedSchemaValidationTest'
  ```
  재실행할 수 없는 스크립트를 새로 쓰면 헤더에 이유를 적고 `verify-migrations.sh`의 `NOT_RERUNNABLE`에 번호를 넣는다(지금은 V6, V11).

## 시크릿 취급

- 커밋된 프로파일 YAML은 전부 `${ENV_VAR}` 플레이스홀더다. `application-local.yaml`은 **git-tracked**이므로 로컬 테스트용 실제
  토큰을 채워 두었다면 그 hunk를 절대 스테이징하지 않는다(`git add -p`). 명시적 요청이 없으면 작업 트리 값을 되돌리지도 않는다.
- git-ignored 로컬 파일: `gradle.properties`(+`.backup.*`), `logs/`, `*.hprof`, `.omc/`, `.claude/`, 그리고 로컬 작업 문서
  `RealTestSetup.md` · `Handoff.md` · `Refactor.md` · `STYLE_GUIDE.local.md` · `CveBotPlan.md`.
- k8s: `k8s/secret.yaml`(`stringData:` — DB URL/계정, `SLACK_API_TOKEN`, `SLACK_SIGNING_SECRET`, `GOOGLE_OAUTH_CLIENT_SECRET`,
  `GOOGLE_TOKEN_ENCRYPTION_KEY`)과 `k8s/configmap.yaml`(격리 수준, 타임아웃, 배치 크기, `KAFKA_BOOTSTRAP_SERVERS`, `SLACK_CDC_TOPIC`,
  `GOOGLE_CALENDAR_ENABLED`(`'false'`), `GOOGLE_OAUTH_CLIENT_ID`, `GOOGLE_OAUTH_REDIRECT_URI`)은 플레이스홀더 템플릿이다. 실제 값은 클러스터에만 있고, 새 env는 `application-prod.yaml`의 `${VAR}`와 매니페스트
  키 등록이 한 쌍이다.
- gitleaks: `.gitleaks.toml`은 기본 룰을 확장하고 `cdc/k8s/yamls/mariadb/mariadb-config.yaml`만 경로 allowlist한다(샘플 Secret의
  플레이스홀더가 kubernetes-secret 룰에 걸리기 때문). 실제 유출은 allowlist가 아니라 회전 + 히스토리 재작성으로 처리한다. 테스트
  픽스처 토큰은 `xoxb-test…`처럼 룰에 안 걸리는 가짜를 유지한다.
- `scripts/local-container.sh`의 입력 파일은 모두 저장소 밖에 있고 저장소에는 키 이름만 남긴다(목록은
  [`scripts/AGENTS.md`](../../scripts/AGENTS.md)).
- `scripts/mcp-smoke.sh`는 `MCP_SIGNING_SECRET` env를 요구하며 `slack.app.mcp.signing-secret`과 같아야 한다(32자 이상). 토큰 포맷
  (`ScopedTurnTokenCodec`)이 바뀌면 스크립트도 같은 커밋에서 바꾼다. HMAC은 perl `Digest::SHA`가 env에서 키를 읽어 계산하므로
  키가 프로세스 인자 목록에 드러나지 않는다(2026-10-13).

## CI/CD 요약

| 워크플로 | 트리거 | 하는 일 |
|---|---|---|
| `lint.yaml` | `feature/*` · `feat/*` · `features/*` · `dependabot/**` push, `main` 대상 모든 PR | `./gradlew ktlintCheck` |
| `simple_test_action.yaml` | 같은 트리거 | `apply.sh ci` 후 **변경 모듈과 그 의존 모듈** 테스트, gradle·`gradle-config`·`domain` 변경 시 전체 `test`; 실패 시 `build-reports.zip` |
| `security_check.yaml` | `main` push/PR, 매주 월 09:00 KST, 수동 | CodeQL(`java-kotlin`, 실제 컴파일), dependency-submission + PR review(`high` 이상 실패), gitleaks |
| `deploy_action.yaml` | `main`으로 **머지된** PR | 전체 `build` → 멀티 아키 이미지 → Harbor push → `envsubst '${IMAGE_NAME}'`로 `k8s/deployment.yaml` 적용(OKE) → rollout + 클러스터 내부 readiness 확인(service proxy, 실패 시 `kubectl exec … wget`) → 배포 단계 실패 시 `rollout undo` |

- 배포 빌드는 테스트·`ktlintCheck`를 포함한 전체 `./gradlew build -PjarName=…`(잡 타임아웃 40분), 이미지는 QEMU/Buildx로
  `linux/amd64,linux/arm64`. 워크플로는 `deploy-production` concurrency 그룹으로 직렬화된다(취소 없음, 대기 중인 실행은 더 새 머지로 대체될 수 있음).
  머지되지 않고 닫힌 PR은 실행마다 별도 그룹(`deploy-skip-<run_id>`)을 받아 대기 중인 배포를 밀어내지 않는다. 배포 빌드는
  `apply.sh ci`가 검증용 `./gradlew help`로 띄운 데몬을 그대로 재사용한다.
- 롤백: 배포 전에 Deployment의 `deployment.kubernetes.io/revision`과 `.spec.template`의 sha256(`jq -cS`)을 기록하고, 실패 시
  **파드 템플릿 해시 또는 리비전이 백업과 달라졌을 때만** `kubectl rollout undo --to-revision=<기록값>`으로 파드 템플릿 전체(이미지·
  프로브·리소스)를 되돌린다. 템플릿을 비교하는 이유는 apply 직후 실패하면 리비전 주석(컨트롤러가 나중에 씀)이 아직 옛 값일 수 있어서다.
  같은 SHA 재배포처럼 둘 다 그대로면 되돌리지 않고 그렇게 로그를 남기며, Deployment 조회가 3번 실패하면 비교 없이 undo한다(예전
  `kubectl set image`는 매니페스트 변경을 못 되돌리고 거짓 성공 로그를 냈다).
- Dependabot: gradle(`/`) · github-actions(`/`) · docker(`/application`) · docker-compose(CDC compose 디렉터리) 네 생태계, 매주 월 09:00 KST, 커밋 프리픽스 `chore :`. gradle의 PR 한도는 10이고, 열린 PR이 한도만큼 쌓이면 새 버전 PR이
  열리지 않는다(2026-11-23·30에는 `version` 잡 자체가 돌지 않았다 — 결정 #60).
  Kotlin 플러그인 3종 · Spring · 테스트 라이브러리는 그룹으로 묶여 한 PR로 온다. 루트 빌드의 버전은 `extra["x"] = "…"` 형태여야
  Dependabot이 읽는다. `dependabot/**` 브랜치 패턴이 lint·test 워크플로에 있어야 그 PR이 검증된다.
- 워크플로별 편집 체크리스트(actionlint, gitleaks 로컬 재현, `envsubst` 렌더 확인)는
  [`.github/AGENTS.md`](../../.github/AGENTS.md)가 상세하다.

## 운영 토폴로지와 `run` 스크립트

- 이미지: `application/Dockerfile` — `eclipse-temurin` 25 JRE alpine, 빌드 인자 `PROFILES` 기본 `prod`, `-Duser.timezone=Asia/Seoul`.
  빌드할 때 `apk upgrade`로 Alpine 패키지 수정판을 받는다(베이스 이미지가 Alpine 수정보다 늦게 재빌드된다, [decisions.md](decisions.md) #73).
  `./build/libs/$JAR_FILE_NAME.jar`를 복사하므로 CI의 `-PjarName`과 `JAR_FILE_NAME`이 일치해야 한다(`application/build.gradle.kts`가
  `jarName` 프로퍼티로 bootJar 파일명을 바꾼다).
- k8s(`application/src/main/resources/k8s/`): Deployment 2 replicas, 컨테이너 포트 80, `envFrom`으로 ConfigMap + Secret 주입,
  `imagePullSecrets: dockercred`, `/etc/localtime`을 `hostPath`로 마운트(노드에 zoneinfo가 없으면 기동 실패), PDB `minAvailable: 1`,
  ClusterIP Service, 라우팅은 HTTPRoute 또는 NGINX Ingress 중 택일. 클러스터가 ARM 인스턴스라 멀티 아키 이미지가 필수다.
- AI 사이드카는 매니페스트에 없다. 켜려면 `restartPolicy: Always`인 native sidecar(`initContainers`)로 추가하고 `BEARER_SECRET`을
  `slack.app.agent.sidecar.bearer-secret`과 맞춘다(`k8s/README.md`).
- 헬스: 배포 워크플로는 공개 URL을 쓰지 않는다. 2026-09-28 `https://api.notypie.dev` 실측에서 존재하지 않는 경로까지 포함해
  조사한 모든 경로가 GET/POST 모두 `401`(`WWW-Authenticate: Bearer`, `server: istio-envoy`)을 돌려줬고, `GET /actuator/health`만
  이 앱의 형식이 아닌 JSON `404`를 돌려줬다. 즉 공개 호스트 앞에 이 저장소 밖의 bearer 인증 계층이 있고, 그 계층이 어떤 경로를
  앱으로 넘기는지는 밖에서 알 수 없다(게이트웨이 운영자가 확인할 일). 401은 이 앱의 Slack 서명 필터가 응답했다는 증거가 아니다.
  그래서 배포 잡은 클러스터 안에서 `/actuator/health/readiness`를 약 2분간 폴링해 `jq -e '.status == "UP"'`을 요구한다. 매 시도마다
  API 서버 service proxy(`kubectl get --raw /api/v1/namespaces/api-service/services/code-companion-svc:80/proxy/...`, `services/proxy`
  `get` 권한, `resourceNames`를 쓰면 이름은 `code-companion-svc:80`)를 먼저, 실패하면 현재 리비전 ReplicaSet의
  `pod-template-hash`로 고른 파드 중 `deletionTimestamp`가 없는 **모든** 파드에 `kubectl exec <pod> -c code-companion-deploy --
  wget -qO- http://localhost:80/...`(`pods/exec` `create`, `replicasets`·`pods` `list` 권한)를 시도하고 어느 쪽이 응답했는지 로그에
  남긴다. 예전의 `kubectl exec deploy/<name>`은 종료 중인 파드를 거르지 않아, `rollout status` 직후 `preStop` 5초 동안 UP을
  답하는 이전 파드로 게이트가 통과할 수 있었다. 집계 `/actuator/health`는 로그용으로 한 번만 읽는다 — 아웃박스 헬스 인디케이터가 릴리스와 무관하게 DOWN일 수 있어서다.
  롤백은 apply·rollout·verify·health 단계가 실패했을 때만 돌고, 배포 전 백업과 비교해 파드 템플릿 해시나 리비전이 달라졌으면
  `rollout undo`한다(리비전 주석은 컨트롤러가 나중에 쓰므로 템플릿을 비교한다. 조회가 3번 실패하면 비교 없이 undo). 샘플 라우트(`k8s/route/`)는 `/api/slack`·`/api/slash` 접두만 넘긴다 —
  `/actuator`·`/api/actuator`(dev·local·slack-live)·`/mcp`는 무인증이라 외부로 라우팅하면 안 된다. prod의 actuator base path는 `application-prod.yaml`에 `/actuator`로 고정이다.
- 파드 종료 예산: `preStop` 5초 sleep → Spring graceful shutdown(Kafka 리스너 단계는 처리 중인 레코드 하나를
  `RECORD_SHUTDOWN_WAIT`만큼 기다림 — 프로필 조회·Slack 재시도·상태 기록 백오프 상수에서 코드로 계산한 디스패치 하나, 지금
  46초; 웹 서버 드레인과 실행 중인 잡이 있는 스케줄러는 단계당 10초. 릴레이는 스케줄러와 Kafka 리스너 단계 바로 뒤에 동기로
  멈춰 큐에 남은 claim을 보내지 않고 `IN_PROGRESS`로 둔다 — 대기 없음) → Kafka
  producer 종료 세 번(앱 JSON producer와 DLT JSON·bytes producer, 각 5초, 단계 타임아웃 밖에서 동기로 닫힘) → executor 대기
  (릴레이 `RECORD_SHUTDOWN_WAIT`, AI 턴 20초, 큐에 남은 턴의 안내 예산 3초 + 예산 안에 시작해 넘긴 안내 하나의 `connection-timeout`
  5초) = 160초 ⊂ `terminationGracePeriodSeconds` 180초, 여유 20초
  (`ShutdownBudgetTest`가 코드·매니페스트·prod 프로파일로 다시 더하고 여유가 10초 아래면 실패). 그래서 SIGTERM 때 진행 중이던 디스패치는 풀과 DB가
  정상이면 끝까지 보내고 상태를 기록한다(예산은 상태 기록의 SQL 시간을 0으로 센다). AI 턴은 닫기가 시작되면 새로 받지 않고(과부하 안내), 20초 대기가 끝날 때까지 시작하지
  못한 큐의 턴은 버리면서 같은 안내를 outbox에 남긴다(`AgentTurnExecutor`). 안내는 3초 예산(`AGENT_TURN_DISCARD_BUDGET`) 안에서만
  쓰고, 예산이 끝나면 남은 턴은 안내 없이 버린다(ERROR 한 줄, `agent.turns{outcome=dropped}`). 대기 뒤에도 돌고 있던 턴의 답은 여전히 잃는다.
  여기까지는 멘션 턴이다. `/ask` 턴(레저 lease, 2026-10-13)은 닫기 중 거절되거나 큐에서 버려져도 안내 없이 레저 행이 `PENDING`으로
  남고(`AgentTurnShutdownContextTest`), 대기 뒤에도 돌던 턴은 `IN_PROGRESS`로 남아 `sidecar.requestTimeoutSeconds` + 60초 뒤부터 ask
  스윕이 다시 돌린다(스윕 쪽은 `AgentAskThreadStarterTest`가 행을 직접 심어 확인했고, 닫히는 컨텍스트가 실행 중인 `/ask` 턴을 끊는
  장면 자체는 실행해 보지 않았다). 결정 #40.
  풀이 고갈되면 문장마다 `connection-timeout`이 더해지고 상태 UPDATE가 잠금을 오래 기다려도 예산을 넘을 수 있으며, 크래시·SIGKILL은
  여전히 디스패치를 끊어 스윕이 두 번 게시할 수 있다. 메모리는
  힙 1Gi(limit 2Gi의 50%) + 비힙을 덮도록 request 1536Mi. 전략은 V20 릴리스 동안 `Recreate`라(이전 파드와 겹치면 안 됨) 롤아웃마다 이전 파드
  종료(최대 유예 180초) + 새 파드 기동(최대 startup 180초) + 첫 readiness(10초)만큼 중단되고, 워크플로 롤아웃 타임아웃 450초·
  deploy job 25분이 그 합에서 나온다(`ShutdownBudgetTest`가 확인). 요청은 2 × 1536Mi. 블록을 지운 뒤 기본 롤링 업데이트(surge 1)에서는
  롤아웃 중 요청 기준 3 × 1536Mi = 4.5Gi가 동시에 스케줄돼야 한다(`kubectl describe nodes`의 Allocated resources로 확인; 부족하면
  surge 파드가 Pending → 타임아웃 → 롤백). 컨테이너는 80 포트 때문에 아직 root로 돈다(`allowPrivilegeEscalation: false`만 적용).
- `run`은 **빌드된 jar를 손으로 띄우는** 스크립트다(`./run [-e local|dev|prod] <jar>`). 환경별 힙·GC(local/dev G1, prod ZGC) ·
  JDWP 디버그 포트(기본 5005, 인증 없음, `127.0.0.1`에만 바인드) · devtools · prod 확인 프롬프트 · JMX(기본 9010, 인증 없음,
  `127.0.0.1`에만 바인드, RMI 포트를 레지스트리 포트와 같게 고정해 포트 하나짜리 SSH 터널로 접근)를 붙이고 `-Dspring.profiles.active`를
  세팅한다. `-Duser.timezone=Asia/Seoul`도 항상 붙여(컨테이너 `ENTRYPOINT`와 같은 값) UTC 호스트에서도 회의 알림이 어긋나지 않게 한다. `slack-live`는 받지 않으므로 `bootRun --args`로 띄운다. 컨테이너 배포는 이 스크립트를 쓰지 않는다.

## 함정

- **docs-only 머지는 배포되지 않는다.** deploy 트리거와 lint/test의 **push** 트리거는 `paths`에 `!**/*.md`가 있다(`pull_request`
  트리거는 아래 이유로 필터가 없다). 반대로 새 최상위 소스 디렉터리는 모든 필터(+ `security_check.yaml`의 `source`)에 추가하기 전까지
  CI가 조용히 건너뛴다.
- lint·test는 `feature/*` 계열 push **와 `main`으로 가는 모든 PR**에서 돈다(2026-09-22부터). 배포 빌드도 `-x test` 없이
  전체 `build`를 돌린다. 단 GitHub 브랜치 보호의 required check 등록은 레포 밖 설정이라, 체크가 pending인 채로 머지되면
  배포 빌드가 마지막 게이트가 된다. `pull_request` 트리거에는 일부러 `paths` 필터가 없다 — required check가 트리거조차
  안 되면(docs-only PR) 영원히 pending이라 머지가 막히기 때문. docs-only PR은 test 잡이 모듈 0개로 수 초 만에 끝나지만 lint 잡은
  전체 `ktlintCheck`를 돈다. lint·test는 같은 ref의 이전 실행을 취소한다(`concurrency`).
- test 워크플로는 변경 모듈에 **의존하는** 모듈까지 돌린다: `domain`·gradle·`gradle-config` 변경 → 전체, `infrastructure` → infrastructure + application,
  `application` → application만.
- `src/main/resources` 아래는 **전부 jar에 들어간다.** `processResources`에 exclude가 없어 `AGENTS.md`, `k8s/`·`cdc/` README와
  매니페스트, `application-local.yaml`까지 `BOOT-INF/classes/`에 포함된다(기존 빌드 산출물로 확인). 거기에 실제 값을 두지 않는 이유다.
- `deploy_action.yaml`의 `dorny/paths-filter@v4` 블록에는 `!` 패턴을 넣지 않는다(무효). 마크다운 제외는 워크플로 레벨 `paths`에만.

## 근거

- `build.gradle.kts`, `settings.gradle.kts`, `gradle/wrapper/gradle-wrapper.properties`, `.editorconfig`, `.gitignore`, `run`
- `gradle-config/apply.sh`, `gradle-config/gradle-{macos,linux,common,ci}.properties`, `gradle-config/README.md`
- `application/build.gradle.kts`, `infrastructure/build.gradle.kts`, `application/Dockerfile`
- `application/src/main/resources/application.yaml`, `application-{local,slack-live,dev,prod}.yaml`, `db/migration/V1__…`~`V22__…`,
  `k8s/**`, `cdc/**`; `infrastructure/src/test/resources/application.yaml`;
  `application/src/test/kotlin/dev/notypie/application/configurations/ProfileYamlTest.kt`
- `application/src/main/kotlin/dev/notypie/application/configurations/AppConfig.kt`, `CveConfiguration.kt`,
  `conditions/Conditions.kt`, `socket/SocketModeReceiver.kt`, `security/SlackRequestVerificationFilter.kt`
- `.github/workflows/{lint,simple_test_action,security_check,deploy_action}.yaml`, `.github/dependabot.yml`, `.gitleaks.toml`
- `scripts/mcp-smoke.sh`, `scripts/local-container.sh`, `README.md`, git-ignored `RealTestSetup.md`, `docs/slack-app-manifest.yaml`
- Google Calendar: `application/src/main/kotlin/dev/notypie/application/configurations/{AppConfig,CalendarConfiguration}.kt`,
  `controllers/GoogleOAuthCallbackController.kt`, `service/calendar/AGENTS.md`(`GoogleAccessTokenProvider`·`CalendarSyncService`),
  `db/migration/V24__…`·`V25__…`, `application-*.yaml`의 `slack.app.calendar.google.*`, git-ignored `.omc/plans/google-calendar-user-oauth.md`
- `application/src/main/kotlin/dev/notypie/application/security/mcp/McpTurnTokenFilter.kt`, `application-local.yaml`
  (`slack.app.agent.sidecar.*`, `spring.kafka.bootstrap-servers`)
- agent-sidecar `main`(외부 저장소): `Dockerfile`(uid 10001, `/var/lib/claude-sidecar`, `CLAUDE_MD_PATH`), `sidecar/config.py`
  (`turn_timeout_sec` 90, `mcp_server_name` 기본 `domain-tools`), `_merge_system_prompt`(`dca99f3` 기준 `CLAUDE_MD_PATH`는 파일이
  있을 때만 읽는다 — 2026-10-07 기록의 "못 읽으면 턴 거부"를 대체). 2026-10-07·10-08·10-20 로컬 라이브 실행

## 관련 페이지

- [architecture-overview.md](architecture-overview.md) — 모듈 책임과 요청 흐름
- [events-and-outbox.md](events-and-outbox.md) — POLLING/CDC 릴레이와 퍼블리셔 모드의 동작
- [testing-guide.md](testing-guide.md) — EmbeddedKafka + H2 통합 테스트 실행
- [decisions.md](decisions.md)
- [`.github/AGENTS.md`](../../.github/AGENTS.md), [`gradle-config/AGENTS.md`](../../gradle-config/AGENTS.md),
  [`scripts/AGENTS.md`](../../scripts/AGENTS.md),
  [`application/src/main/resources/AGENTS.md`](../../application/src/main/resources/AGENTS.md)
