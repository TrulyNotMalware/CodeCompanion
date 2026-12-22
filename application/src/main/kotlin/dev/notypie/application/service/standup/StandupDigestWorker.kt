package dev.notypie.application.service.standup

import dev.notypie.application.common.runInTx
import dev.notypie.common.containFailure
import dev.notypie.domain.command.dto.CommandBasicInfo
import dev.notypie.domain.command.outbound.ConversationTarget
import dev.notypie.domain.command.outbound.MessageContent
import dev.notypie.domain.command.outbound.OutboundMessage
import dev.notypie.domain.common.isVisiblyBlank
import dev.notypie.impl.agent.AgentGateway
import dev.notypie.impl.agent.AgentTurnRequest
import dev.notypie.impl.agent.AgentTurnResult
import dev.notypie.repository.outbox.MessageOutboxRepository
import dev.notypie.repository.outbox.OutboundMessagePort
import dev.notypie.repository.standup.StandupDigestCandidate
import dev.notypie.repository.standup.StandupDigestRepository
import dev.notypie.repository.standup.StandupRepository
import dev.notypie.repository.standup.claim
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration

private val log = KotlinLogging.logger {}

class StandupDigestWorker(
    private val digestRepository: StandupDigestRepository,
    private val standupRepository: StandupRepository,
    private val agentGateway: AgentGateway,
    private val outboxRepository: MessageOutboxRepository,
    private val outboundMessagePort: OutboundMessagePort,
    transactionManager: PlatformTransactionManager,
    private val lease: Duration,
    private val clock: Clock,
) {
    private val transactionTemplate = TransactionTemplate(transactionManager)

    @Scheduled(fixedDelay = 60_000)
    fun tick() {
        containFailure(
            onFailure = { ex -> log.error(ex) { "Standup digest tick failed" } },
        ) {
            digestNextSession()
        }
    }

    private fun digestNextSession() {
        val now = clock.instant()
        val candidate =
            digestRepository.findNextDue(
                now = now,
                closedAfter = now.minus(DIGEST_WINDOW),
                minAnswers = MIN_ANSWERS,
                maxAttempts = MAX_ATTEMPTS,
            ) ?: return
        if (digestRepository.claim(candidate = candidate, now = now, leaseUntil = now.plus(lease))) {
            digest(candidate = candidate)
        }
    }

    private fun digest(candidate: StandupDigestCandidate) {
        val session =
            checkNotNull(standupRepository.findSession(sessionUid = candidate.sessionUid)) {
                "Standup session ${candidate.sessionUid} no longer exists"
            }
        val routine = standupRepository.getRoutine(routineUid = session.routineUid)
        val result =
            agentGateway.converse(
                request =
                    AgentTurnRequest(
                        sessionKey = "standup:digest:${candidate.sessionId}",
                        prompt =
                            standupDigestPrompt(
                                routineName = routine.name,
                                questions = routine.questions,
                                answers = session.answers.boundedForSummary(),
                            ),
                    ),
            )
        when (result) {
            is AgentTurnResult.Completed ->
                if (result.finalText.isVisiblyBlank()) {
                    reportFailure(candidate = candidate, reason = "the sidecar returned an empty digest")
                } else {
                    post(
                        candidate = candidate,
                        summaryChannel = routine.summaryChannel,
                        publisherId = routine.creatorId,
                        markdown =
                            standupDigestMarkdown(
                                digest = result.finalText,
                                memberIds = session.answers.map { it.userId }.toSet(),
                            ),
                    )
                }

            is AgentTurnResult.Failed ->
                reportFailure(candidate = candidate, reason = "code=${result.code}: ${result.message}")

            AgentTurnResult.Busy -> {
                val postponed =
                    digestRepository.giveAttemptBack(
                        sessionId = candidate.sessionId,
                        attempt = candidate.attempt,
                        nextAttemptAt = clock.instant().plus(BUSY_RETRY_DELAY),
                    ) == 1
                log.info { "Sidecar busy: sessionUid=${candidate.sessionUid} postponed=$postponed" }
            }
        }
    }

    private fun post(
        candidate: StandupDigestCandidate,
        summaryChannel: String,
        publisherId: String,
        markdown: String,
    ) {
        val basicInfo = CommandBasicInfo.forOutbound(publisherId = publisherId, channel = summaryChannel)
        val message =
            OutboundMessage.ChannelMessage(
                target = ConversationTarget(id = summaryChannel),
                content = MessageContent.Text(headline = DIGEST_HEADLINE, markdown = markdown),
                threadId = candidate.summaryMessageTs,
            )
        transactionTemplate
            .runInTx {
                val completed = digestRepository.complete(sessionId = candidate.sessionId, now = clock.instant()) == 1
                if (completed) {
                    outboxRepository.save(
                        outboundMessagePort.toRow(message = message, basicInfo = basicInfo),
                    )
                }
                completed
            }.onSuccess { completed ->
                if (completed) {
                    log.info { "Standup digest enqueued: sessionUid=${candidate.sessionUid}" }
                } else {
                    log.warn { "Standup digest dropped, another run completed it: sessionUid=${candidate.sessionUid}" }
                }
            }.onFailure { ex ->
                log.error(ex) { "Standup digest enqueue rolled back: sessionUid=${candidate.sessionUid}" }
            }
    }

    private fun reportFailure(candidate: StandupDigestCandidate, reason: String) {
        val attempt = candidate.attempt
        if (attempt < MAX_ATTEMPTS) {
            log.warn {
                "Standup digest attempt $attempt/$MAX_ATTEMPTS failed, retrying after the lease: " +
                    "sessionUid=${candidate.sessionUid} $reason"
            }
        } else {
            log.error {
                "Standup digest given up after $attempt attempts: sessionUid=${candidate.sessionUid} $reason"
            }
        }
    }

    companion object {
        internal const val DIGEST_HEADLINE = "AI digest"
        internal const val MIN_ANSWERS = 2
        internal const val MAX_ATTEMPTS = 3
        internal val DIGEST_WINDOW: Duration = Duration.ofHours(24L)
        internal val BUSY_RETRY_DELAY: Duration = Duration.ofMinutes(2L)
    }
}
