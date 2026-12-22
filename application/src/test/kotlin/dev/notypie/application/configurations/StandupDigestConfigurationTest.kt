package dev.notypie.application.configurations

import dev.notypie.application.service.standup.StandupDigestWorker
import dev.notypie.impl.agent.AgentGateway
import dev.notypie.repository.outbox.MessageOutboxRepository
import dev.notypie.repository.outbox.OutboundMessagePort
import dev.notypie.repository.standup.StandupDigestRepository
import dev.notypie.repository.standup.StandupRepository
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.transaction.PlatformTransactionManager
import java.time.Clock

class StandupDigestConfigurationTest :
    BehaviorSpec({
        val contextRunner =
            ApplicationContextRunner()
                .withUserConfiguration(AppConfigBinding::class.java, StandupDigestConfiguration::class.java)
                .withBean(Clock::class.java, { Clock.systemUTC() })
                .withBean(PlatformTransactionManager::class.java, { mockk(relaxed = true) })
                .withBean(AgentGateway::class.java, { mockk() })
                .withBean(StandupDigestRepository::class.java, { mockk() })
                .withBean(StandupRepository::class.java, { mockk() })
                .withBean(MessageOutboxRepository::class.java, { mockk() })
                .withBean(OutboundMessagePort::class.java, { mockk() })

        fun workersWith(vararg properties: String): Int {
            var workers = -1
            contextRunner.withPropertyValues(*properties).run { context ->
                context.startupFailure shouldBe null
                workers = context.getBeansOfType(StandupDigestWorker::class.java).size
            }
            return workers
        }

        given("the standup digest flag") {
            then("no worker runs unless it is turned on") {
                workersWith() shouldBe 0
                workersWith("slack.app.standup.digest.enabled=no") shouldBe 0
            }

            then("every spelling the binder reads as true starts the worker") {
                workersWith("slack.app.standup.digest.enabled=true") shouldBe 1
                workersWith("slack.app.standup.digest.enabled=on") shouldBe 1
            }
        }
    })
