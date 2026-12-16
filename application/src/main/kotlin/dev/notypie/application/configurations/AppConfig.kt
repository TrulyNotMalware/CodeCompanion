package dev.notypie.application.configurations

import dev.notypie.application.service.relay.RELAY_RECORD_TIME_BOUND
import dev.notypie.domain.command.intent.CommandIntent.AgentUsageReport
import dev.notypie.repository.cve.schema.CveDeliveryMode
import dev.notypie.repository.cve.schema.CveSourceType
import dev.notypie.repository.cve.schema.CveTopicCategory
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Configuration
import java.util.concurrent.TimeUnit

const val APP_CONFIG_PROPERTIES_PREFIX = "slack.app"

private const val MASK = "****"

private fun String.masked(): String = if (isEmpty()) "" else MASK

enum class OutboxReaderStrategy {
    POLLING,
    CDC,
}

@ConfigurationProperties(prefix = "slack.app")
data class AppConfig(
    val api: Api = Api(),
    val mode: Mode = Mode(),
    val meeting: Meeting = Meeting(),
    val standup: Standup = Standup(),
    val outbox: Outbox = Outbox(),
    val socket: Socket = Socket(),
    val agent: Agent = Agent(),
    val authorization: Authorization = Authorization(),
    val mcp: Mcp = Mcp(),
    val cve: Cve = Cve(),
    val ai: Ai = Ai(),
    val calendar: Calendar = Calendar(),
) {
    init {
        require(TimeUnit.DAYS.toHours(agent.retention.askTurnDays) > outbox.polling.giveUpAfterHours) {
            "agent.retention.ask-turn-days must exceed outbox.polling.give-up-after-hours: the outbox may deliver a " +
                "question again until then, and without its ledger row that delivery starts a second turn"
        }
    }

    data class Authorization(
        val bootstrapAdmins: List<String> = emptyList(),
    )

    data class Mode(
        val outboxReadingStrategy: OutboxReaderStrategy = OutboxReaderStrategy.POLLING,
        val cdc: Cdc = Cdc(),
        val eventPublisher: EventPublisherType = EventPublisherType.APPLICATION_EVENT,
    )

    data class Api(
        val token: String = "",
        val appToken: String = "",
        val signingSecret: String = "",
        val requestTimestampToleranceSeconds: Long = 300,
    ) {
        override fun toString(): String =
            "Api(token=${token.masked()}, appToken=${appToken.masked()}, signingSecret=${signingSecret.masked()}, " +
                "requestTimestampToleranceSeconds=$requestTimestampToleranceSeconds)"
    }

    data class Cdc(
        val topic: String = "",
    )

    data class Calendar(
        val google: Google = Google(),
    ) {
        data class Google(
            val enabled: Boolean = false,
            val clientId: String = "",
            val clientSecret: String = "",
            val redirectUri: String = "",
            val tokenEncryptionKey: String = "",
            val stateTtlMinutes: Long = 10L,
            val requestTimeoutSeconds: Long = 10L,
            val syncBatchSize: Int = 20,
            val syncMaxAttempts: Int = 8,
            val syncStuckMinutes: Long = 10L,
            val syncTickBudgetSeconds: Long = 30L,
        ) {
            init {
                require(stateTtlMinutes > 0L) { "calendar.google.state-ttl-minutes must be positive" }
                require(requestTimeoutSeconds > 0L) { "calendar.google.request-timeout-seconds must be positive" }
                require(syncBatchSize > 0) { "calendar.google.sync-batch-size must be positive" }
                require(syncMaxAttempts > 0) { "calendar.google.sync-max-attempts must be positive" }
                require(syncStuckMinutes > 0L) { "calendar.google.sync-stuck-minutes must be positive" }
                require(syncTickBudgetSeconds > 0L) { "calendar.google.sync-tick-budget-seconds must be positive" }
                require(syncStuckMinutes * 60L > WORKER_WORST_PATH_TIMEOUTS * requestTimeoutSeconds + 60L) {
                    "calendar.google.sync-stuck-minutes must exceed the worker's worst path " +
                        "($WORKER_WORST_PATH_TIMEOUTS × calendar.google.request-timeout-seconds + 60 s)"
                }
            }

            override fun toString(): String =
                "Google(enabled=$enabled, clientId=$clientId, clientSecret=${clientSecret.masked()}, " +
                    "redirectUri=$redirectUri, tokenEncryptionKey=${tokenEncryptionKey.masked()}, " +
                    "stateTtlMinutes=$stateTtlMinutes, requestTimeoutSeconds=$requestTimeoutSeconds, " +
                    "syncBatchSize=$syncBatchSize, syncMaxAttempts=$syncMaxAttempts, " +
                    "syncStuckMinutes=$syncStuckMinutes, syncTickBudgetSeconds=$syncTickBudgetSeconds)"

            companion object {
                // The sync worker's longest row: patch, insert and patch again (404, then 409), all repeated once
                // after a 401, plus two token refreshes, each bounded by request-timeout-seconds.
                const val WORKER_WORST_PATH_TIMEOUTS: Long = 8L
            }
        }
    }

    data class Meeting(
        val reminder: Reminder = Reminder(),
        val agenda: Agenda = Agenda(),
    ) {
        data class Reminder(
            val offsetsMinutes: List<Int> = listOf(15, 5),
            val stuckSendingThresholdMinutes: Long = 5L,
            val dispatchBatchSize: Int = 50,
            val materializeLookbackMinutes: Long = 2L,
        ) {
            init {
                require(offsetsMinutes.all { it > 0 }) {
                    "meeting.reminder.offsets-minutes must be positive: $offsetsMinutes"
                }
            }
        }

        data class Agenda(
            val enabled: Boolean = true,
            val sendAt: String = "08:00",
            val timezone: String = "Asia/Seoul",
        )
    }

    data class Standup(
        val scheduler: Scheduler = Scheduler(),
        val nudge: Nudge = Nudge(),
        val digest: Digest = Digest(),
    ) {
        data class Scheduler(
            val stuckSendingThresholdMinutes: Long = 5L,
            val dispatchBatchSize: Int = 50,
        )

        data class Nudge(
            val offsetMinutes: Long = 30L,
        )

        data class Digest(
            val enabled: Boolean = false,
        )
    }

    data class Outbox(
        val health: Health = Health(),
        val polling: Polling = Polling(),
        val retention: Retention = Retention(),
    ) {
        data class Health(
            val stuckThresholdSeconds: Long = 300L,
            val retryingSendThreshold: Int = 3,
            val accessBlockedWindowSeconds: Long = 1_200L,
        ) {
            init {
                require(stuckThresholdSeconds > 0L) { "outbox.health.stuck-threshold-seconds must be positive" }
                require(retryingSendThreshold > 0) { "outbox.health.retrying-send-threshold must be positive" }
                require(accessBlockedWindowSeconds > 0L) {
                    "outbox.health.access-blocked-window-seconds must be positive"
                }
            }
        }

        data class Retention(
            val days: Long = 14L,
            val batchSize: Int = 1_000,
        ) {
            init {
                require(days in 1L..Agent.Retention.MAX_RETENTION_DAYS) {
                    "outbox.retention.days must be between 1 and ${Agent.Retention.MAX_RETENTION_DAYS}: $days"
                }
                require(batchSize in 1..Agent.Retention.MAX_BATCH_SIZE) {
                    "outbox.retention.batch-size must be between 1 and ${Agent.Retention.MAX_BATCH_SIZE}: $batchSize"
                }
            }
        }

        data class Polling(
            val batchSize: Int = 100,
            val stuckInProgressSeconds: Long = 300L,
            val giveUpAfterHours: Long = 24L,
            val maxSends: Int = 10,
        ) {
            init {
                require(batchSize > 0) { "outbox.polling.batch-size must be positive" }
                require(stuckInProgressSeconds >= MIN_STUCK_IN_PROGRESS_SECONDS) {
                    "outbox.polling.stuck-in-progress-seconds must be at least $MIN_STUCK_IN_PROGRESS_SECONDS " +
                        "(twice the relay's per-record time bound), or the recovery sweep reclaims rows mid-send: " +
                        "$stuckInProgressSeconds"
                }
                require(giveUpAfterHours > 0L) { "outbox.polling.give-up-after-hours must be positive" }
                require(maxSends > 0) { "outbox.polling.max-sends must be positive" }
            }

            companion object {
                val MIN_STUCK_IN_PROGRESS_SECONDS: Long =
                    Math.ceilDiv(RELAY_RECORD_TIME_BOUND.multipliedBy(2L).toMillis(), 1_000L)
            }
        }
    }

    data class Socket(
        val meetingCommand: String = "/meetup",
        val standupCommand: String = "/standup",
        val calendarCommand: String = "/calendar",
        val askCommand: String = "/ask",
        val subscribeCommand: String = "/subscribe",
        val unsubscribeCommand: String = "/unsubscribe",
        val subscriptionsCommand: String = "/subscriptions",
        val latestCommand: String = "/latest",
    )

    data class Mcp(
        val enabled: Boolean = false,
        val signingSecret: String = "",
        val tokenTtlSeconds: Long = 300L,
        val clockSkewSeconds: Long = 30L,
        val allowRemote: Boolean = false,
    ) {
        override fun toString(): String =
            "Mcp(enabled=$enabled, signingSecret=${signingSecret.masked()}, tokenTtlSeconds=$tokenTtlSeconds, " +
                "clockSkewSeconds=$clockSkewSeconds, allowRemote=$allowRemote)"
    }

    data class Cve(
        val enabled: Boolean = false,
        val topics: List<TopicDefinition> = emptyList(),
        val github: Github = Github(),
        val nvd: Nvd = Nvd(),
        val collector: Collector = Collector(),
        val notification: Notification = Notification(),
    ) {
        data class TopicDefinition(
            val key: String = "",
            val displayName: String = "",
            val category: CveTopicCategory = CveTopicCategory.ETC,
            val sourceType: CveSourceType,
            val sourceConfig: String? = null,
            val deliveryMode: CveDeliveryMode = CveDeliveryMode.DIGEST,
            val active: Boolean = true,
        )

        data class Github(
            val token: String = "",
            val perPage: Int = 10,
        ) {
            override fun toString(): String = "Github(token=${token.masked()}, perPage=$perPage)"
        }

        data class Nvd(
            val apiKey: String = "",
            val lookbackMinutes: Long = 120,
            val requestIntervalMillis: Long = 6_000L,
        ) {
            init {
                require(requestIntervalMillis >= 0L) { "cve.nvd.request-interval-millis must not be negative" }
            }

            override fun toString(): String =
                "Nvd(apiKey=${apiKey.masked()}, lookbackMinutes=$lookbackMinutes, " +
                    "requestIntervalMillis=$requestIntervalMillis)"
        }

        data class Collector(
            val requestTimeoutSeconds: Long = 30,
            val windowMinutes: Long = 5,
        )

        data class Notification(
            val batchSize: Int = 50,
            val digestSendAt: String = "09:00",
            val digestTimezone: String = "Asia/Seoul",
            val digestSummaryMaxLength: Int = 700,
            val deliveryHorizonDays: Long = 7,
        )
    }

    data class Ai(
        val provider: String = "noop",
        val batchSize: Int = 10,
        val maxRetries: Int = 5,
        val backoffMinutes: Long = 10,
        val stuckMinutes: Long = 15,
    )

    data class Agent(
        val sidecar: Sidecar = Sidecar(),
        val turns: Turns = Turns(),
        val retention: Retention = Retention(),
    ) {
        data class Retention(
            val askTurnDays: Long = 14L,
            val historyDays: Long = 180L,
            val batchSize: Int = 1_000,
        ) {
            init {
                require(askTurnDays in 1L..MAX_RETENTION_DAYS) {
                    "agent.retention.ask-turn-days must be between 1 and $MAX_RETENTION_DAYS: $askTurnDays"
                }
                require(historyDays in MIN_HISTORY_DAYS..MAX_RETENTION_DAYS) {
                    "agent.retention.history-days must be between $MIN_HISTORY_DAYS (a day more than the longest " +
                        "range a usage report reads, so a purge cannot cut into a report being read) and " +
                        "$MAX_RETENTION_DAYS: $historyDays"
                }
                require(batchSize in 1..MAX_BATCH_SIZE) {
                    "agent.retention.batch-size must be between 1 and $MAX_BATCH_SIZE: $batchSize"
                }
            }

            companion object {
                const val MIN_HISTORY_DAYS: Long = AgentUsageReport.MAX_DAYS + 1L
                const val MAX_RETENTION_DAYS: Long = 3_650L
                const val MAX_BATCH_SIZE: Int = 10_000
            }
        }

        data class Turns(
            val maxConcurrent: Int = 4,
            val queueCapacity: Int = 20,
            val shutdownAwaitSeconds: Long = 20L,
        ) {
            init {
                require(maxConcurrent > 0) { "agent.turns.max-concurrent must be positive" }
                require(queueCapacity > 0) { "agent.turns.queue-capacity must be positive" }
                require(shutdownAwaitSeconds > 0L) { "agent.turns.shutdown-await-seconds must be positive" }
            }
        }

        data class Sidecar(
            val baseUrl: String = "http://127.0.0.1:7300",
            val bearerSecret: String = "",
            // Keep above the sidecar's own TURN_TIMEOUT_SEC (90s) so the server-side timeout fires, not this.
            val requestTimeoutSeconds: Long = 120L,
        ) {
            override fun toString(): String =
                "Sidecar(baseUrl=$baseUrl, bearerSecret=${bearerSecret.masked()}, " +
                    "requestTimeoutSeconds=$requestTimeoutSeconds)"
        }
    }
}

enum class EventPublisherType {
    KAFKA,
    APPLICATION_EVENT,
}

private val UNRESOLVED_PLACEHOLDER = Regex("""\$\{[^}]*}""")

fun AppConfig.requireUsableSecrets() {
    val unresolved =
        mapOf(
            "slack.app.api.token" to api.token,
            "slack.app.api.app-token" to api.appToken,
            "slack.app.agent.sidecar.bearer-secret" to agent.sidecar.bearerSecret,
            "slack.app.mcp.signing-secret" to mcp.signingSecret,
            "slack.app.cve.github.token" to cve.github.token,
            "slack.app.cve.nvd.api-key" to cve.nvd.apiKey,
            "slack.app.calendar.google.client-secret" to calendar.google.clientSecret,
            "slack.app.calendar.google.token-encryption-key" to calendar.google.tokenEncryptionKey,
        ).filterValues { UNRESOLVED_PLACEHOLDER.containsMatchIn(it) }.keys
    check(unresolved.isEmpty()) { "Unresolved placeholders, set their environment variables: $unresolved" }
    check(api.token.isNotBlank()) { "slack.app.api.token is blank; set SLACK_API_TOKEN" }
}

@Configuration
class AppConfigSecretsCheck(
    appConfig: AppConfig,
) {
    init {
        appConfig.requireUsableSecrets()
    }
}
