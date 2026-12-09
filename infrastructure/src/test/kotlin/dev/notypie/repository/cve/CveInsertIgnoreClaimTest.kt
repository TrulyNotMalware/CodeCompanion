package dev.notypie.repository.cve

import dev.notypie.repository.cve.schema.CveDeliveryStatus
import dev.notypie.repository.cve.schema.CveSummaryStatus
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase
import org.springframework.jdbc.core.JdbcTemplate
import java.time.LocalDateTime

private const val MARIADB_MODE_H2_URL =
    "jdbc:h2:mem:cve_insert_ignore_mariadb;MODE=MariaDB;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=false"

@DataJpaTest(properties = ["spring.datasource.url=$MARIADB_MODE_H2_URL"])
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ApplyExtension(extensions = [SpringExtension::class])
class CveInsertIgnoreClaimTest
    @Autowired
    constructor(
        private val eventRepository: JpaCveEventRepository,
        private val subscriptionRepository: JpaCveSubscriptionRepository,
        private val deliveryRepository: JpaCveDeliveryRepository,
        private val ledgerRepository: JpaCveCollectLedgerRepository,
        private val jdbcTemplate: JdbcTemplate,
    ) : BehaviorSpec({
            // V14 declares cve_event.updated_at NULL and the insert leaves it unset; Hibernate's generated
            // DDL makes every @UpdateTimestamp column NOT NULL.
            jdbcTemplate.execute("ALTER TABLE cve_event ALTER COLUMN updated_at DROP NOT NULL")

            afterSpec {
                deliveryRepository.deleteAll()
                subscriptionRepository.deleteAll()
                eventRepository.deleteAll()
                ledgerRepository.deleteAll()
            }

            given("cve_event insertIgnore, keyed by (topic_id, external_id)") {
                `when`("one topic inserts the same external id twice and another topic inserts it once") {
                    val first =
                        eventRepository.insertIgnore(
                            topicId = 1L,
                            externalId = "CVE-2026-0001",
                            title = "first",
                            rawContent = "raw",
                            publishedAt = LocalDateTime.of(2026, 7, 13, 12, 0),
                        )
                    val second =
                        eventRepository.insertIgnore(
                            topicId = 1L,
                            externalId = "CVE-2026-0001",
                            title = "second",
                            rawContent = "other",
                            publishedAt = null,
                        )
                    val otherTopic =
                        eventRepository.insertIgnore(
                            topicId = 2L,
                            externalId = "CVE-2026-0001",
                            title = "other topic",
                            rawContent = "raw",
                            publishedAt = null,
                        )

                    then("the first call per key owns the row and the duplicate leaves it untouched") {
                        first shouldBe 1
                        second shouldBe 0
                        otherTopic shouldBe 1
                        val rows = eventRepository.findAll()
                        rows.map { it.topicId to it.title } shouldContainExactlyInAnyOrder
                            listOf(1L to "first", 2L to "other topic")
                        rows.map { it.summaryStatus }.distinct() shouldContainExactly listOf(CveSummaryStatus.PENDING)
                        rows.map { it.retryCount }.distinct() shouldContainExactly listOf(0)
                        rows.map { it.updatedAt }.distinct() shouldContainExactly listOf(null)
                    }
                }
            }

            given("cve_subscription insertIgnore, keyed by (user_id, topic_id)") {
                `when`("a user subscribes to one topic twice and to another once") {
                    val first = subscriptionRepository.insertIgnore(userId = "U_IGNORE", topicId = 1L)
                    val second = subscriptionRepository.insertIgnore(userId = "U_IGNORE", topicId = 1L)
                    val otherTopic = subscriptionRepository.insertIgnore(userId = "U_IGNORE", topicId = 2L)

                    then("the repeated subscription inserts nothing") {
                        first shouldBe 1
                        second shouldBe 0
                        otherTopic shouldBe 1
                        subscriptionRepository
                            .findByUserId(
                                userId = "U_IGNORE",
                            ).map { it.topicId } shouldContainExactlyInAnyOrder
                            listOf(1L, 2L)
                    }
                }
            }

            given("cve_delivery claim, keyed by (event_id, user_id)") {
                `when`("two dispatchers claim the same pair and one claims the event for another user") {
                    val first = deliveryRepository.claim(eventId = 7L, userId = "U_CLAIM_A")
                    val second = deliveryRepository.claim(eventId = 7L, userId = "U_CLAIM_A")
                    val otherUser = deliveryRepository.claim(eventId = 7L, userId = "U_CLAIM_B")

                    then("exactly one claim per pair wins, and the ledger row is SENT") {
                        first shouldBe 1
                        second shouldBe 0
                        otherUser shouldBe 1
                        val rows = deliveryRepository.findAll()
                        rows.map { it.eventId to it.userId } shouldContainExactlyInAnyOrder
                            listOf(7L to "U_CLAIM_A", 7L to "U_CLAIM_B")
                        rows.map { it.status }.distinct() shouldContainExactly listOf(CveDeliveryStatus.SENT)
                    }
                }
            }

            given("cve_collect_ledger claimWindow, keyed by (topic_id, window_start)") {
                val window = LocalDateTime.of(2026, 7, 14, 12, 0)

                `when`("two collectors claim the same window and one claims the next") {
                    val first = ledgerRepository.claimWindow(topicId = 1L, windowStart = window)
                    val second = ledgerRepository.claimWindow(topicId = 1L, windowStart = window)
                    val nextWindow = ledgerRepository.claimWindow(topicId = 1L, windowStart = window.plusMinutes(5))

                    then("exactly one claim per window wins") {
                        first shouldBe 1
                        second shouldBe 0
                        nextWindow shouldBe 1
                        ledgerRepository.findAll().map { it.windowStart } shouldContainExactlyInAnyOrder
                            listOf(window, window.plusMinutes(5))
                    }
                }
            }
        })
