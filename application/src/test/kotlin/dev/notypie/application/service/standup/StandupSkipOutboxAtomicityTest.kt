package dev.notypie.application.service.standup

import dev.notypie.domain.command.EventQueue
import dev.notypie.domain.command.createRecordStandupSkipEvent
import dev.notypie.domain.command.entity.event.CommandEvent
import dev.notypie.domain.command.entity.event.EventPayload
import dev.notypie.domain.command.entity.event.EventPublisher
import dev.notypie.domain.command.intent.StandupAnswerConfirmation
import dev.notypie.domain.command.outbound.ConversationTarget
import dev.notypie.domain.command.outbound.MessageRef
import dev.notypie.domain.standup.createSessionDispatch
import dev.notypie.domain.standup.createStandupSession
import dev.notypie.impl.command.createSlackOutboundStager
import dev.notypie.repository.outbox.MessageOutboxRepository
import dev.notypie.repository.standup.StandupRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.orm.jpa.JpaTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class StandupSkipOutboxAtomicityTest :
    BehaviorSpec({
        val context = createStandupOutboxJpaContext()
        afterSpec { context.close() }
        val transactionManager = context.getBean(JpaTransactionManager::class.java)
        val standupRepository = context.getBean(StandupRepository::class.java)
        val outboxRepository = context.getBean(MessageOutboxRepository::class.java)
        val jdbc = context.getBean(JdbcTemplate::class.java)
        val cutoffAt = Instant.parse("2026-05-04T03:00:00Z")
        val clock = Clock.fixed(cutoffAt.minusSeconds(3_600L), ZoneOffset.UTC)
        val dmNotice =
            StandupAnswerConfirmation.UpdateNotice(
                ref = MessageRef(conversation = ConversationTarget(id = "D_SKIP"), messageId = "1700000000.000700"),
            )

        val outboxWritingPublisher = OutboxWritingEventPublisher(outboxRepository = outboxRepository)

        fun skipService(eventPublisher: EventPublisher): StandupAnswerService =
            StandupAnswerService(
                standupRepository = standupRepository,
                outboundStager = createSlackOutboundStager(clock = clock),
                eventPublisher = eventPublisher,
                clock = clock,
            )

        fun openSessionFor(userId: String): UUID =
            standupRepository
                .createSession(
                    session =
                        createStandupSession(
                            cutoffAt = cutoffAt,
                            dispatches = listOf(createSessionDispatch(userId = userId)),
                        ),
                ).sessionUid

        fun skippedAt(sessionUid: UUID): Instant? =
            standupRepository
                .findSession(sessionUid = sessionUid)
                .shouldNotBeNull()
                .dispatches
                .single()
                .skippedAt

        fun confirmationPayloads(idempotencyKey: UUID): List<String> =
            jdbc
                .queryForList(
                    "SELECT payload FROM outbox_message WHERE idempotency_key = ?",
                    String::class.java,
                    idempotencyKey.toString(),
                ).requireNoNulls()

        given("a member skips a collecting standup from its DM") {
            val sessionUid = openSessionFor(userId = "U_SKIP_COMMIT")
            val event =
                createRecordStandupSkipEvent(sessionUid = sessionUid, userId = "U_SKIP_COMMIT", confirmation = dmNotice)

            `when`("the interaction transaction commits with the confirmation written to the outbox") {
                TransactionTemplate(transactionManager).executeWithoutResult {
                    skipService(eventPublisher = outboxWritingPublisher).recordSkip(event = event)
                }

                then("the skip and its confirmation row are committed together") {
                    skippedAt(sessionUid = sessionUid) shouldBe clock.instant()
                    confirmationPayloads(idempotencyKey = event.idempotencyKey).single() shouldContain SKIPPED_NOTICE
                }
            }
        }

        given("a member skips but the confirmation write fails in the same transaction") {
            val sessionUid = openSessionFor(userId = "U_SKIP_ROLLBACK")
            val event =
                createRecordStandupSkipEvent(
                    sessionUid = sessionUid,
                    userId = "U_SKIP_ROLLBACK",
                    confirmation = dmNotice,
                )
            val failingPublisher =
                object : EventPublisher {
                    override fun publishEvent(events: EventQueue<CommandEvent<EventPayload>>) {
                        outboxWritingPublisher.publishEvent(events = events)
                        error("outbox write failed")
                    }
                }

            `when`("the interaction transaction rolls back") {
                val failure =
                    shouldThrow<IllegalStateException> {
                        TransactionTemplate(transactionManager).executeWithoutResult {
                            skipService(eventPublisher = failingPublisher).recordSkip(event = event)
                        }
                    }

                then("neither the skip nor its confirmation row survives") {
                    failure.message shouldBe "outbox write failed"
                    skippedAt(sessionUid = sessionUid).shouldBeNull()
                    confirmationPayloads(idempotencyKey = event.idempotencyKey).shouldBeEmpty()
                }
            }
        }
    })
