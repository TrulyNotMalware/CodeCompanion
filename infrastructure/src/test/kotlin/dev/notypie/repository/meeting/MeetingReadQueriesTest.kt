package dev.notypie.repository.meeting

import dev.notypie.repository.meeting.schema.MeetingSchema
import dev.notypie.schema.createMeetingSchema
import dev.notypie.schema.createParticipants
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase
import org.springframework.transaction.PlatformTransactionManager
import java.time.Clock
import java.time.LocalDateTime

private const val MEETING_READS_H2_URL = "jdbc:h2:mem:meeting_reads;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=false"

@DataJpaTest(properties = ["spring.datasource.url=$MEETING_READS_H2_URL"])
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ApplyExtension(extensions = [SpringExtension::class])
class MeetingReadQueriesTest
    @Autowired
    constructor(
        private val jpaMeetingRepository: JpaMeetingRepository,
        private val jpaMeetingReminderRepository: JpaMeetingReminderRepository,
        transactionManager: PlatformTransactionManager,
    ) : BehaviorSpec({
            val meetingRepository =
                MeetingRepositoryImpl(jpaMeetingRepository = jpaMeetingRepository, clock = Clock.systemUTC())
            val reminderRepository =
                MeetingReminderRepositoryImpl(
                    jpaMeetingRepository = jpaMeetingRepository,
                    jpaMeetingReminderRepository = jpaMeetingReminderRepository,
                    transactionManager = transactionManager,
                )
            val windowStart = LocalDateTime.of(2032, 4, 5, 0, 0)

            fun persistMeeting(
                name: String,
                startAt: LocalDateTime,
                publisherId: String = "U_HOST",
                attending: List<String> = emptyList(),
                declined: List<String> = emptyList(),
                isCanceled: Boolean = false,
            ): MeetingSchema {
                val meeting =
                    createMeetingSchema(
                        name = name,
                        startAt = startAt,
                        publisherId = publisherId,
                        isCanceled = isCanceled,
                    )
                attending.forEach { meeting.participants.add(createParticipants(meeting = meeting, userId = it)) }
                declined.forEach {
                    meeting.participants.add(createParticipants(meeting = meeting, userId = it, isAttending = false))
                }
                return jpaMeetingRepository.save(meeting)
            }

            given("meetings around a one-day window, with attending and declining participants") {
                val crowded =
                    persistMeeting(
                        name = "crowded",
                        startAt = windowStart.plusHours(9L),
                        attending = listOf("U_A", "U_B"),
                        declined = listOf("U_D"),
                    )
                val solo = persistMeeting(name = "solo", startAt = windowStart.plusHours(10L))
                val canceled =
                    persistMeeting(
                        name = "canceled",
                        startAt = windowStart.plusHours(11L),
                        attending = listOf("U_A"),
                        isCanceled = true,
                    )
                val foreign =
                    persistMeeting(
                        name = "foreign",
                        startAt = windowStart.plusHours(12L),
                        publisherId = "U_OTHER",
                        attending = listOf("U_X"),
                    )
                persistMeeting(name = "early", startAt = windowStart.minusMinutes(1L), attending = listOf("U_A"))
                persistMeeting(name = "later", startAt = windowStart.plusDays(2L), attending = listOf("U_A"))

                `when`("the reminder scheduler reads the active meetings of the window outside a transaction") {
                    val candidates =
                        reminderRepository.findActiveMeetingsInWindow(from = windowStart, to = windowStart.plusDays(1L))

                    then("canceled, early and later meetings are left out and only attending participants are listed") {
                        candidates.map { it.meetingId } shouldContainExactly listOf(crowded.id, solo.id, foreign.id)
                        candidates.single { it.meetingId == crowded.id }.attendingUserIds shouldContainExactlyInAnyOrder
                            listOf("U_A", "U_B")
                        candidates.single { it.meetingId == solo.id }.attendingUserIds.shouldBeEmpty()
                        candidates.single { it.meetingId == foreign.id }.attendingUserIds shouldBe listOf("U_X")
                    }
                }

                `when`("a participant reads their meetings of the window outside a transaction") {
                    val meetings =
                        meetingRepository.getMeetingsByUserIdInRange(
                            userId = "U_A",
                            startAt = windowStart,
                            endAt = windowStart.plusDays(1L),
                        )

                    then("their in-window meetings come back by start, canceled included, with every participant") {
                        meetings.map { it.meetingId } shouldContainExactly listOf(crowded.id, canceled.id)
                        meetings.first().participants.map { it.userId to it.isAttending } shouldContainExactlyInAnyOrder
                            listOf("U_A" to true, "U_B" to true, "U_D" to false)
                        meetings.last().isCanceled shouldBe true
                    }
                }
            }
        })
