package dev.notypie.application.configurations

import dev.notypie.application.configurations.conditions.OnStandupDigestEnabled
import dev.notypie.application.service.standup.StandupDigestWorker
import dev.notypie.impl.agent.AgentGateway
import dev.notypie.repository.outbox.MessageOutboxRepository
import dev.notypie.repository.outbox.OutboundMessagePort
import dev.notypie.repository.standup.StandupDigestRepository
import dev.notypie.repository.standup.StandupRepository
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Conditional
import org.springframework.context.annotation.Configuration
import org.springframework.transaction.PlatformTransactionManager
import java.time.Clock
import java.time.Duration

private val DIGEST_LEASE_MARGIN: Duration = Duration.ofSeconds(60L)

@Configuration
@Conditional(OnStandupDigestEnabled::class)
class StandupDigestConfiguration {
    @Bean
    fun standupDigestWorker(
        appConfig: AppConfig,
        standupDigestRepository: StandupDigestRepository,
        standupRepository: StandupRepository,
        agentGateway: AgentGateway,
        outboxRepository: MessageOutboxRepository,
        outboundMessagePort: OutboundMessagePort,
        transactionManager: PlatformTransactionManager,
        clock: Clock,
    ): StandupDigestWorker =
        StandupDigestWorker(
            digestRepository = standupDigestRepository,
            standupRepository = standupRepository,
            agentGateway = agentGateway,
            outboxRepository = outboxRepository,
            outboundMessagePort = outboundMessagePort,
            transactionManager = transactionManager,
            lease = Duration.ofSeconds(appConfig.agent.sidecar.requestTimeoutSeconds).plus(DIGEST_LEASE_MARGIN),
            clock = clock,
        )
}
