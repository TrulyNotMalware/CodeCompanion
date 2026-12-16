package dev.notypie.repository.standup

import dev.notypie.domain.standup.createStandupAnswer
import dev.notypie.domain.standup.createStandupSession
import dev.notypie.domain.standup.entity.enums.SessionStatus
import dev.notypie.repository.standup.schema.toSchema
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase
import java.time.Duration
import java.time.Instant

private const val MARIADB_MODE_H2_URL =
    "jdbc:h2:mem:standup_digest_mariadb;MODE=MariaDB;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=false"

@DataJpaTest(properties = ["spring.datasource.url=$MARIADB_MODE_H2_URL"])
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ApplyExtension(extensions = [SpringExtension::class])
class StandupDigestRepositoryTest
    @Autowired
    constructor(
        private val digestRepository: StandupDigestRepository,
        private val jpaStandupSessionRepository: JpaStandupSessionRepository,
    ) : BehaviorSpec({
            val now = Instant.parse("2026-05-04T03:10:00Z")
            val lease = Duration.ofMinutes(3L)

            fun storeSession(
                status: SessionStatus = SessionStatus.SUMMARIZED,
                summaryMessageTs: String? = "1777863600.000100",
                cutoffAt: Instant = now.minus(Duration.ofMinutes(10L)),
                answeredBy: List<String> = listOf("U1", "U2"),
            ): Long =
                jpaStandupSessionRepository
                    .saveAndFlush(
                        createStandupSession(
                            status = status,
                            summaryMessageTs = summaryMessageTs,
                            cutoffAt = cutoffAt,
                            answers = answeredBy.map { createStandupAnswer(userId = it) },
                        ).toSchema(),
                    ).id

            fun nextDue(at: Instant = now): StandupDigestCandidate? =
                digestRepository.findNextDue(
                    now = at,
                    closedAfter = at.minus(Duration.ofHours(24L)),
                    minAnswers = 2,
                    maxAttempts = 3,
                )

            fun claim(candidate: StandupDigestCandidate, at: Instant = now): Boolean =
                digestRepository.claim(candidate = candidate, now = at, leaseUntil = at.plus(lease))

            fun claimNext(at: Instant = now): StandupDigestCandidate =
                nextDue(at = at).shouldNotBeNull().also { candidate ->
                    claim(candidate = candidate, at = at) shouldBe
                        true
                }

            beforeEach {
                digestRepository.deleteAllInBatch()
                jpaStandupSessionRepository.deleteAll()
                jpaStandupSessionRepository.flush()
            }

            given("sessions that must not get a digest") {
                mapOf(
                    "is still collecting" to
                        { storeSession(status = SessionStatus.COLLECTING, summaryMessageTs = null) },
                    "has a summary Slack has not delivered yet" to
                        { storeSession(summaryMessageTs = "${UNDELIVERED_SUMMARY_PREFIX}6f1c") },
                    "closed before the window" to { storeSession(cutoffAt = now.minus(Duration.ofHours(24L))) },
                    "has fewer answers than the minimum" to { storeSession(answeredBy = listOf("U1")) },
                ).forEach { (reason, store) ->
                    `when`("the only session $reason") {
                        then("nothing is due") {
                            store()

                            nextDue().shouldBeNull()
                        }
                    }
                }
            }

            given("two sessions whose summaries were delivered") {
                then("the one that closed first is due, with its thread ts and no attempt spent") {
                    storeSession(cutoffAt = now.minus(Duration.ofMinutes(5L)), summaryMessageTs = "2.0")
                    val earlier = storeSession(cutoffAt = now.minus(Duration.ofMinutes(50L)), summaryMessageTs = "1.0")

                    val due = nextDue().shouldNotBeNull()

                    due.sessionId shouldBe earlier
                    due.summaryMessageTs shouldBe "1.0"
                    due.attemptCount shouldBe 0
                }
            }

            given("a claimed session") {
                then("no other run can claim it until the lease ends, and then the attempt is counted") {
                    storeSession()
                    val leaseEnd = now.plus(lease)
                    val first = claimNext()

                    claim(candidate = first) shouldBe false
                    nextDue().shouldBeNull()

                    claimNext(at = leaseEnd).attemptCount shouldBe 1
                    claim(candidate = first, at = leaseEnd.plus(lease)) shouldBe false
                }

                then("it is never due again once its attempts are spent") {
                    storeSession()

                    (0L..2L).map { claimNext(at = now.plus(lease.multipliedBy(it))).attempt } shouldBe listOf(1, 2, 3)

                    nextDue(at = now.plus(Duration.ofHours(1L))).shouldBeNull()
                }

                then("giving the attempt back restores the budget and moves the next attempt") {
                    storeSession()
                    val retryAt = now.plus(Duration.ofMinutes(2L))
                    val claimed = claimNext()

                    digestRepository.giveAttemptBack(
                        sessionId = claimed.sessionId,
                        attempt = claimed.attempt,
                        nextAttemptAt = retryAt,
                    ) shouldBe 1

                    nextDue(at = retryAt.minusSeconds(1L)).shouldBeNull()
                    nextDue(at = retryAt).shouldNotBeNull().attemptCount shouldBe 0
                }

                then("a run that lost its lease cannot give back the attempt of the run that took over") {
                    storeSession()
                    val leaseEnd = now.plus(lease)
                    val stale = claimNext()
                    claimNext(at = leaseEnd)

                    digestRepository.giveAttemptBack(
                        sessionId = stale.sessionId,
                        attempt = stale.attempt,
                        nextAttemptAt = leaseEnd,
                    ) shouldBe 0
                }

                then("it completes once and is never due, claimed or given back again") {
                    storeSession()
                    val claimed = claimNext()
                    val leaseEnd = now.plus(lease)

                    digestRepository.complete(sessionId = claimed.sessionId, now = now) shouldBe 1
                    digestRepository.complete(sessionId = claimed.sessionId, now = now) shouldBe 0

                    nextDue(at = leaseEnd).shouldBeNull()
                    claim(candidate = claimed.copy(attemptCount = claimed.attempt), at = leaseEnd) shouldBe false
                    digestRepository.giveAttemptBack(
                        sessionId = claimed.sessionId,
                        attempt = claimed.attempt,
                        nextAttemptAt = now,
                    ) shouldBe 0
                }
            }
        })
