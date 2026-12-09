package dev.notypie.repository.cve

import dev.notypie.repository.cve.schema.CveDeliveryMode
import dev.notypie.repository.cve.schema.CveSummaryStatus
import dev.notypie.schema.createCveDeliverySchema
import dev.notypie.schema.createCveEventSchema
import dev.notypie.schema.createCveSubscriptionSchema
import dev.notypie.schema.createCveTopicSchema
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.Timestamp
import java.time.Duration
import java.time.LocalDateTime
import javax.sql.DataSource

@DataJpaTest
@ApplyExtension(extensions = [SpringExtension::class])
class JpaCveDeliveryRepositoryTest
    @Autowired
    constructor(
        private val deliveryRepository: JpaCveDeliveryRepository,
        private val topicRepository: JpaCveTopicRepository,
        private val eventRepository: JpaCveEventRepository,
        private val subscriptionRepository: JpaCveSubscriptionRepository,
        dataSource: DataSource,
    ) : BehaviorSpec({
            val page = PageRequest.of(0, 50)
            val jdbcTemplate = JdbcTemplate(dataSource)
            val since = LocalDateTime.now().minusDays(7)
            val doneBefore = LocalDateTime.now().plusDays(1)

            afterSpec {
                deliveryRepository.deleteAll()
                subscriptionRepository.deleteAll()
                eventRepository.deleteAll()
                topicRepository.deleteAll()
            }

            fun saveTopic(
                topicKey: String,
                deliveryMode: CveDeliveryMode = CveDeliveryMode.IMMEDIATE,
                active: Boolean = true,
            ): Long =
                topicRepository
                    .saveAndFlush(
                        createCveTopicSchema(topicKey = topicKey, deliveryMode = deliveryMode, active = active),
                    ).id

            fun saveEvent(
                topicId: Long,
                externalId: String,
                summaryStatus: CveSummaryStatus = CveSummaryStatus.DONE,
            ): Long =
                eventRepository
                    .saveAndFlush(
                        createCveEventSchema(
                            topicId = topicId,
                            externalId = externalId,
                            summaryStatus = summaryStatus,
                            aiSummary = "summary",
                        ),
                    ).id

            fun subscribe(userId: String, topicId: Long, subscribedAt: LocalDateTime? = null) {
                val id =
                    subscriptionRepository
                        .saveAndFlush(createCveSubscriptionSchema(userId = userId, topicId = topicId))
                        .id
                if (subscribedAt != null) {
                    jdbcTemplate.update(
                        "UPDATE cve_subscription SET created_at = ? WHERE id = ?",
                        Timestamp.valueOf(subscribedAt),
                        id,
                    )
                }
            }

            fun undelivered(
                mode: CveDeliveryMode,
                scanSince: LocalDateTime = since,
                cutoff: LocalDateTime = doneBefore,
                pageable: Pageable = page,
            ): List<UndeliveredCveEvent> =
                deliveryRepository.findUndelivered(
                    deliveryMode = mode,
                    since = scanSince,
                    doneBefore = cutoff,
                    pageable = pageable,
                )

            given("one immediate topic carrying an event in every summary status") {
                val topicId = saveTopic(topicKey = "done-filter")
                subscribe(userId = "U_DONE_FILTER", topicId = topicId)
                val doneId = saveEvent(topicId = topicId, externalId = "done-filter-done")
                saveEvent(
                    topicId = topicId,
                    externalId = "done-filter-pending",
                    summaryStatus = CveSummaryStatus.PENDING,
                )
                saveEvent(
                    topicId = topicId,
                    externalId = "done-filter-summarizing",
                    summaryStatus = CveSummaryStatus.SUMMARIZING,
                )
                saveEvent(topicId = topicId, externalId = "done-filter-failed", summaryStatus = CveSummaryStatus.FAILED)

                `when`("findUndelivered runs for IMMEDIATE") {
                    val result = undelivered(mode = CveDeliveryMode.IMMEDIATE).filter { it.userId == "U_DONE_FILTER" }

                    then("only the DONE event surfaces") {
                        result.map { it.eventId } shouldContainExactly listOf(doneId)
                    }
                }
            }

            given("a DIGEST topic with a DONE event and a subscriber") {
                val topicId = saveTopic(topicKey = "mode-filter", deliveryMode = CveDeliveryMode.DIGEST)
                subscribe(userId = "U_MODE_FILTER", topicId = topicId)
                val eventId = saveEvent(topicId = topicId, externalId = "mode-filter-done")

                `when`("findUndelivered runs for each mode") {
                    val immediate =
                        undelivered(
                            mode = CveDeliveryMode.IMMEDIATE,
                        ).filter { it.userId == "U_MODE_FILTER" }
                    val digest = undelivered(mode = CveDeliveryMode.DIGEST).filter { it.userId == "U_MODE_FILTER" }

                    then("the pair surfaces only under its topic's delivery mode") {
                        immediate.shouldBeEmpty()
                        digest.map { it.eventId } shouldContainExactly listOf(eventId)
                    }
                }
            }

            given("an inactive topic with a DONE event and a subscriber") {
                val topicId = saveTopic(topicKey = "inactive-topic", active = false)
                subscribe(userId = "U_INACTIVE", topicId = topicId)
                saveEvent(topicId = topicId, externalId = "inactive-topic-done")

                `when`("findUndelivered runs for IMMEDIATE") {
                    val result = undelivered(mode = CveDeliveryMode.IMMEDIATE).filter { it.userId == "U_INACTIVE" }

                    then("the inactive topic contributes nothing") {
                        result.shouldBeEmpty()
                    }
                }
            }

            given("a DONE event already recorded in the delivery ledger") {
                val topicId = saveTopic(topicKey = "already-delivered")
                subscribe(userId = "U_DELIVERED", topicId = topicId)
                val eventId = saveEvent(topicId = topicId, externalId = "already-delivered-done")
                deliveryRepository.saveAndFlush(createCveDeliverySchema(eventId = eventId, userId = "U_DELIVERED"))

                `when`("findUndelivered runs for IMMEDIATE") {
                    val result = undelivered(mode = CveDeliveryMode.IMMEDIATE).filter { it.userId == "U_DELIVERED" }

                    then("the already-delivered pair is excluded") {
                        result.shouldBeEmpty()
                    }
                }
            }

            given("one DONE event on a topic with two subscribers") {
                val topicId = saveTopic(topicKey = "fan-out")
                subscribe(userId = "U_FANOUT_A", topicId = topicId)
                subscribe(userId = "U_FANOUT_B", topicId = topicId)
                val eventId = saveEvent(topicId = topicId, externalId = "fan-out-done")

                `when`("findUndelivered runs for IMMEDIATE") {
                    val result =
                        undelivered(
                            mode = CveDeliveryMode.IMMEDIATE,
                        ).filter { it.userId.startsWith("U_FANOUT_") }

                    then("the event fans out to one pair per subscriber, ordered by user id") {
                        result.map { it.userId } shouldContainExactly listOf("U_FANOUT_A", "U_FANOUT_B")
                        result.map { it.eventId } shouldContainExactly listOf(eventId, eventId)
                    }
                }
            }

            given("a DONE event created before the delivery horizon") {
                val topicId = saveTopic(topicKey = "horizon")
                subscribe(userId = "U_HORIZON", topicId = topicId, subscribedAt = LocalDateTime.now().minusDays(60))
                val oldId = saveEvent(topicId = topicId, externalId = "horizon-old")
                jdbcTemplate.update(
                    "UPDATE cve_event SET created_at = ? WHERE id = ?",
                    Timestamp.valueOf(LocalDateTime.now().minusDays(30)),
                    oldId,
                )

                `when`("findUndelivered runs with the default 7-day horizon") {
                    val result = undelivered(mode = CveDeliveryMode.IMMEDIATE).filter { it.userId == "U_HORIZON" }

                    then("the event older than the horizon is excluded") {
                        result.shouldBeEmpty()
                    }
                }
            }

            given("a DIGEST event collected between two users' subscriptions") {
                val topicId = saveTopic(topicKey = "subscribed-after", deliveryMode = CveDeliveryMode.DIGEST)
                subscribe(userId = "U_SUB_EARLY", topicId = topicId)
                val eventId = saveEvent(topicId = topicId, externalId = "subscribed-after-done")
                subscribe(userId = "U_SUB_LATE", topicId = topicId, subscribedAt = LocalDateTime.now().plusMinutes(1))

                `when`("the event-major, user-major and single-user reads run") {
                    fun List<UndeliveredCveEvent>.scoped() =
                        filter { it.userId.startsWith("U_SUB_") }.map { it.userId to it.eventId }
                    val eventMajor = undelivered(mode = CveDeliveryMode.DIGEST).scoped()
                    val userMajor =
                        deliveryRepository
                            .findUndeliveredByUser(
                                deliveryMode = CveDeliveryMode.DIGEST,
                                since = since,
                                doneBefore = doneBefore,
                                pageable = page,
                            ).scoped()
                    val lateUser =
                        deliveryRepository.findUndeliveredForUser(
                            deliveryMode = CveDeliveryMode.DIGEST,
                            userId = "U_SUB_LATE",
                            since = since,
                            doneBefore = doneBefore,
                            pageable = page,
                        )

                    then("only the user who was subscribed when the event was collected gets the pair") {
                        eventMajor shouldContainExactly listOf("U_SUB_EARLY" to eventId)
                        userMajor shouldContainExactly listOf("U_SUB_EARLY" to eventId)
                        lateUser.shouldBeEmpty()
                    }
                }
            }

            given("an event collected at the very instant the user subscribed") {
                val topicId = saveTopic(topicKey = "subscribed-same-instant")
                val instant = LocalDateTime.now().minusHours(1).withNano(0)
                subscribe(userId = "U_SUB_SAME", topicId = topicId, subscribedAt = instant)
                val eventId = saveEvent(topicId = topicId, externalId = "subscribed-same-instant-done")
                jdbcTemplate.update(
                    "UPDATE cve_event SET created_at = ? WHERE id = ?",
                    Timestamp.valueOf(instant),
                    eventId,
                )

                `when`("findUndelivered runs for IMMEDIATE") {
                    val result = undelivered(mode = CveDeliveryMode.IMMEDIATE).filter { it.userId == "U_SUB_SAME" }

                    then("the pair is delivered — the comparison is inclusive") {
                        result.map { it.eventId } shouldContainExactly listOf(eventId)
                    }
                }
            }

            given("a DONE event summarized at or after the visibility cutoff") {
                val topicId = saveTopic(topicKey = "cutoff")
                subscribe(userId = "U_CUTOFF", topicId = topicId)
                saveEvent(topicId = topicId, externalId = "cutoff-late")

                `when`("findUndelivered runs with a cutoff before the event was summarized") {
                    val result =
                        undelivered(mode = CveDeliveryMode.IMMEDIATE, cutoff = LocalDateTime.now().minusDays(1))
                            .filter { it.userId == "U_CUTOFF" }

                    then("the event summarized after the cutoff is excluded") {
                        result.shouldBeEmpty()
                    }
                }
            }

            given("two DIGEST events on a topic with two subscribers") {
                val topicId = saveTopic(topicKey = "by-user", deliveryMode = CveDeliveryMode.DIGEST)
                subscribe(userId = "U_BYUSER_A", topicId = topicId)
                subscribe(userId = "U_BYUSER_B", topicId = topicId)
                val first = saveEvent(topicId = topicId, externalId = "by-user-1")
                val second = saveEvent(topicId = topicId, externalId = "by-user-2")

                `when`("the event-major, user-major and single-user reads run for DIGEST") {
                    fun List<UndeliveredCveEvent>.scoped() =
                        filter { it.userId.startsWith("U_BYUSER_") }.map { it.userId to it.eventId }
                    val eventMajor = undelivered(mode = CveDeliveryMode.DIGEST).scoped()
                    val userMajor =
                        deliveryRepository
                            .findUndeliveredByUser(
                                deliveryMode = CveDeliveryMode.DIGEST,
                                since = since,
                                doneBefore = doneBefore,
                                pageable = page,
                            ).scoped()
                    val singleUser =
                        deliveryRepository
                            .findUndeliveredForUser(
                                deliveryMode = CveDeliveryMode.DIGEST,
                                userId = "U_BYUSER_B",
                                since = since,
                                doneBefore = doneBefore,
                                pageable = page,
                            ).map { it.userId to it.eventId }

                    then("the event-major order interleaves users, so a page cut can split every user's digest") {
                        eventMajor shouldContainExactly
                            listOf(
                                "U_BYUSER_A" to first,
                                "U_BYUSER_B" to first,
                                "U_BYUSER_A" to second,
                                "U_BYUSER_B" to second,
                            )
                    }

                    then("the user-major order keeps each user's pairs contiguous, events in id order") {
                        userMajor shouldContainExactly
                            listOf(
                                "U_BYUSER_A" to first,
                                "U_BYUSER_A" to second,
                                "U_BYUSER_B" to first,
                                "U_BYUSER_B" to second,
                            )
                    }

                    then("the single-user read returns only that user's pairs in event order") {
                        singleUser shouldContainExactly listOf("U_BYUSER_B" to first, "U_BYUSER_B" to second)
                    }
                }
            }

            given("more undelivered pairs than the requested limit") {
                val topicId = saveTopic(topicKey = "limit")
                subscribe(userId = "U_LIMIT", topicId = topicId)
                saveEvent(topicId = topicId, externalId = "limit-1")
                saveEvent(topicId = topicId, externalId = "limit-2")
                saveEvent(topicId = topicId, externalId = "limit-3")

                `when`("findUndelivered runs with a limit of two") {
                    val result = undelivered(mode = CveDeliveryMode.IMMEDIATE, pageable = PageRequest.of(0, 2))

                    then("no more than the limit is returned") {
                        result.size shouldBe 2
                    }
                }
            }

            given("the database clock read that anchors the delivery horizon") {
                `when`("dbNow runs") {
                    val dbNow = deliveryRepository.dbNow()

                    then("the native scalar maps to a LocalDateTime near the JVM clock (in-process H2)") {
                        Duration.between(dbNow, LocalDateTime.now()).abs().seconds shouldBeLessThan 60L
                    }
                }
            }
        })
