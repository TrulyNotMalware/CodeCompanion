package dev.notypie.application.service.standup

import dev.notypie.application.outbox.MutableClock
import dev.notypie.domain.command.outbound.MessageContent
import dev.notypie.domain.command.outbound.OutboundMessage
import dev.notypie.domain.standup.createRoutine
import dev.notypie.domain.standup.createStandupAnswer
import dev.notypie.domain.standup.createStandupSession
import dev.notypie.domain.standup.entity.enums.SessionStatus
import dev.notypie.impl.agent.AgentGateway
import dev.notypie.impl.agent.AgentTurnRequest
import dev.notypie.impl.agent.AgentTurnResult
import dev.notypie.repository.outbox.CodecOutboundMessagePort
import dev.notypie.repository.outbox.MessageOutboxRepository
import dev.notypie.repository.outbox.OutboundMessageCodec
import dev.notypie.repository.outbox.OutboundMessagePort
import dev.notypie.repository.standup.StandupDigestRepository
import dev.notypie.repository.standup.StandupRepository
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.every
import io.mockk.mockk
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import java.time.Duration
import java.time.Instant

private val CUTOFF: Instant = Instant.parse("2026-05-04T03:00:00Z")
private val LEASE: Duration = Duration.ofMinutes(3L)
private const val SUMMARY_TS = "1777863600.000100"

private fun completed(text: String) = AgentTurnResult.Completed(sessionId = "s1", finalText = text)

private class DigestFixture(
    context: AnnotationConfigApplicationContext,
    outboundMessagePort: OutboundMessagePort = CodecOutboundMessagePort(),
) {
    val clock = MutableClock(current = CUTOFF.plusSeconds(60L))
    val requests = mutableListOf<AgentTurnRequest>()
    private val standupRepository = context.getBean(StandupRepository::class.java)
    private val outboxRepository = context.getBean(MessageOutboxRepository::class.java)
    private val digestRepository = context.getBean(StandupDigestRepository::class.java)
    private val gateway = mockk<AgentGateway>()
    private val worker =
        StandupDigestWorker(
            digestRepository = digestRepository,
            standupRepository = standupRepository,
            agentGateway = gateway,
            outboxRepository = outboxRepository,
            outboundMessagePort = outboundMessagePort,
            transactionManager = context.getBean(PlatformTransactionManager::class.java),
            lease = LEASE,
            clock = clock,
        )

    init {
        context.getBean(JdbcTemplate::class.java).execute("SET MODE MariaDB")
        val routine =
            standupRepository.createRoutine(
                routine = createRoutine(name = "Daily", summaryChannel = "C_SUMMARY", questions = listOf("Blockers?")),
            )
        standupRepository.createSession(
            session =
                createStandupSession(
                    routineUid = routine.routineUid,
                    cutoffAt = CUTOFF,
                    status = SessionStatus.SUMMARIZED,
                    summaryMessageTs = SUMMARY_TS,
                    answers =
                        listOf(
                            createStandupAnswer(userId = "U1", responses = listOf("Waiting for the API")),
                            createStandupAnswer(userId = "U2", responses = listOf("None")),
                        ),
                ),
        )
    }

    fun tickWith(vararg results: AgentTurnResult) {
        every { gateway.converse(request = capture(requests)) } returnsMany results.toList()
        worker.tick()
    }

    fun tickOvertakenBy(newer: AgentTurnResult, late: AgentTurnResult) {
        every { gateway.converse(request = capture(requests)) } answers {
            clock.advance(by = LEASE)
            worker.tick()
            late
        } andThen newer
        worker.tick()
    }

    fun posted(): List<OutboundMessage.ChannelMessage> =
        outboxRepository.findAll().map { row ->
            OutboundMessageCodec
                .decode(json = row.payload)
                .message
                .shouldBeInstanceOf<OutboundMessage.ChannelMessage>()
        }

    fun ledger() = digestRepository.findAll().single()
}

private fun withDigestFixture(
    outboundMessagePort: OutboundMessagePort = CodecOutboundMessagePort(),
    block: DigestFixture.() -> Unit,
) = createStandupOutboxJpaContext().use { context ->
    DigestFixture(context = context, outboundMessagePort = outboundMessagePort).block()
}

class StandupDigestWorkerTest :
    BehaviorSpec({
        given("a session whose summary was delivered and whose turn completes") {
            then("the digest is posted once, in the summary's thread") {
                withDigestFixture {
                    tickWith(completed(text = "*Blockers*\n- @U1 waits for the API"))
                    clock.advance(by = LEASE)
                    tickWith(completed(text = "a second digest"))

                    val message = posted().single()
                    message.target.id shouldBe "C_SUMMARY"
                    message.threadId shouldBe SUMMARY_TS
                    message.content shouldBe
                        MessageContent.Text(
                            headline = StandupDigestWorker.DIGEST_HEADLINE,
                            markdown = "*Blockers*\n- <@U1> waits for the API",
                        )
                    ledger().completedAt.shouldNotBeNull()
                }
            }

            then("the turn is one-shot, carries the answers and no token for the domain tools") {
                withDigestFixture {
                    tickWith(completed(text = "digest"))

                    val request = requests.single()
                    request.prompt shouldContain """{"member":"U1","responses":["Waiting for the API"]}"""
                    request.sessionId.shouldBeNull()
                    request.scopedToken.shouldBeNull()
                }
            }
        }

        given("a turn that fails or comes back empty") {
            listOf(
                AgentTurnResult.Failed(code = "http_500", message = "boom"),
                completed(text = " \n\u200B"),
            ).forEach { failure ->
                `when`("the sidecar answers $failure") {
                    then("nothing is posted, and the session is retried after its lease, three times in all") {
                        withDigestFixture {
                            tickWith(failure)
                            tickWith(failure)
                            requests.size shouldBe 1

                            repeat(times = 3) {
                                clock.advance(by = LEASE)
                                tickWith(failure)
                            }

                            requests.size shouldBe StandupDigestWorker.MAX_ATTEMPTS
                            posted().shouldBeEmpty()
                        }
                    }
                }
            }
        }

        given("a sidecar that is busy more often than the attempt budget") {
            then("the session keeps its attempts and is digested once the sidecar is free") {
                withDigestFixture {
                    repeat(times = StandupDigestWorker.MAX_ATTEMPTS + 1) {
                        tickWith(AgentTurnResult.Busy)
                        clock.advance(by = StandupDigestWorker.BUSY_RETRY_DELAY)
                    }
                    ledger().attemptCount shouldBe 0

                    tickWith(completed(text = "digest"))

                    posted().size shouldBe 1
                }
            }
        }

        given("a turn that outlives its lease while the next run posts the digest") {
            then("only the next run's digest is posted") {
                withDigestFixture {
                    tickOvertakenBy(newer = completed(text = "newer digest"), late = completed(text = "late digest"))

                    requests.size shouldBe 2
                    posted().single().content shouldBe
                        MessageContent.Text(
                            headline = StandupDigestWorker.DIGEST_HEADLINE,
                            markdown = "newer digest",
                        )
                }
            }
        }

        given("an outbox write that fails after the turn completed") {
            then("the completion rolls back with it, so the session stays due after its lease") {
                val brokenPort = mockk<OutboundMessagePort>()
                every { brokenPort.toRow(message = any(), basicInfo = any(), continuation = any()) } throws
                    IllegalStateException("codec down")
                withDigestFixture(outboundMessagePort = brokenPort) {
                    tickWith(completed(text = "digest"))

                    ledger().completedAt.shouldBeNull()
                    posted().shouldBeEmpty()

                    clock.advance(by = LEASE)
                    tickWith(completed(text = "digest"))
                    requests.size shouldBe 2
                }
            }
        }
    })
