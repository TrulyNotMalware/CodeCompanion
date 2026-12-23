package dev.notypie.repository.meeting

import dev.notypie.domain.TEST_CHANNEL_ID
import dev.notypie.domain.TEST_USER_ID
import dev.notypie.domain.meet.createMeeting
import dev.notypie.repository.meeting.schema.MeetingSchema
import dev.notypie.repository.meeting.schema.toMeetingDto
import dev.notypie.schema.createMeetingSchema
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.time.Clock
import java.time.LocalDateTime
import java.util.UUID

class MeetingRepositoryImplTest :
    BehaviorSpec({
        val jpaMeetingRepository = mockk<JpaMeetingRepository>()
        val repository =
            MeetingRepositoryImpl(jpaMeetingRepository = jpaMeetingRepository, clock = Clock.systemDefaultZone())

        given("createNewMeeting") {
            `when`("the saved row's start has passed by the time it is read back") {
                val passedStart = LocalDateTime.of(2026, 1, 5, 9, 0)
                val savedRow = createMeetingSchema(startAt = passedStart)
                every { jpaMeetingRepository.save(any<MeetingSchema>()) } returns savedRow

                val persisted =
                    repository.createNewMeeting(
                        meeting = createMeeting(),
                        idempotencyKey = UUID.randomUUID(),
                        channel = TEST_CHANNEL_ID,
                    )

                then("it is rebuilt into a meeting without the future-start check") {
                    persisted.startAt shouldBe passedStart
                    persisted.meetingUid shouldBe savedRow.meetingUid
                }
            }
        }

        given("findMeetingId") {
            val knownKey = UUID.fromString("0b6f1c2a-5d3e-4f7a-9b8c-1d2e3f4a5b6c")
            val unknownKey = UUID.fromString("9e8d7c6b-5a4f-4e3d-8c2b-1a0f9e8d7c6b")
            every { jpaMeetingRepository.findIdByIdempotencyKey(idempotencyKey = knownKey) } returns 7L
            every { jpaMeetingRepository.findIdByIdempotencyKey(idempotencyKey = unknownKey) } returns null

            `when`("a meeting carries the key") {
                then("its id is returned") {
                    repository.findMeetingId(idempotencyKey = knownKey) shouldBe 7L
                }
            }

            `when`("no meeting carries the key") {
                then("null is returned") {
                    repository.findMeetingId(idempotencyKey = unknownKey) shouldBe null
                }
            }
        }

        given("participantExists") {
            val meetingKey = UUID.randomUUID()

            `when`("the participant row is present") {
                every {
                    jpaMeetingRepository.existsParticipant(
                        meetingIdempotencyKey = meetingKey,
                        userId = "U_PRESENT",
                    )
                } returns true

                then("returns true so callers can treat a zero-row UPDATE as a no-op instead of failing") {
                    repository.participantExists(meetingKey, "U_PRESENT") shouldBe true
                }
            }

            `when`("the participant row is missing") {
                every {
                    jpaMeetingRepository.existsParticipant(
                        meetingIdempotencyKey = meetingKey,
                        userId = "U_MISSING",
                    )
                } returns false

                then("returns false so callers can distinguish a truly-missing row from a no-op UPDATE") {
                    repository.participantExists(meetingKey, "U_MISSING") shouldBe false
                }
            }
        }

        given("rescheduleMeeting") {
            val meetingUid = UUID.randomUUID()
            val originalStart = LocalDateTime.of(2026, 8, 1, 10, 0)
            every { jpaMeetingRepository.saveAndFlush(any<MeetingSchema>()) } answers { firstArg() }

            `when`("the meeting lasts 90 minutes and is moved two hours later") {
                val schema =
                    createMeetingSchema(
                        meetingUid = meetingUid,
                        startAt = originalStart,
                        endAt = originalStart.plusMinutes(90L),
                    )
                every { jpaMeetingRepository.findMeetingByUidWithParticipants(meetingUid = meetingUid) } returns schema

                val result =
                    repository.rescheduleMeeting(
                        meetingUid = meetingUid,
                        requesterId = TEST_USER_ID,
                        newStartAt = originalStart.plusHours(2L),
                        newEndAt = null,
                        newTitle = null,
                    )

                then("the managed row is moved with its duration preserved and flushed") {
                    (result as RescheduleResult.Updated).meeting.startAt shouldBe originalStart.plusHours(2L)
                    schema.startAt shouldBe originalStart.plusHours(2L)
                    schema.endAt shouldBe originalStart.plusHours(2L).plusMinutes(90L)
                    verify(exactly = 1) { jpaMeetingRepository.saveAndFlush(schema) }
                }
            }

            `when`("the meeting has no explicit end") {
                val schema = createMeetingSchema(meetingUid = meetingUid, startAt = originalStart, endAt = null)
                every { jpaMeetingRepository.findMeetingByUidWithParticipants(meetingUid = meetingUid) } returns schema

                repository.rescheduleMeeting(
                    meetingUid = meetingUid,
                    requesterId = TEST_USER_ID,
                    newStartAt = originalStart.plusHours(2L),
                    newEndAt = null,
                    newTitle = null,
                )

                then("endAt stays null") {
                    schema.startAt shouldBe originalStart.plusHours(2L)
                    schema.endAt shouldBe null
                }
            }

            `when`("the requester is not the host") {
                val schema = createMeetingSchema(meetingUid = meetingUid, startAt = originalStart)
                every { jpaMeetingRepository.findMeetingByUidWithParticipants(meetingUid = meetingUid) } returns schema
                clearMocks(jpaMeetingRepository, answers = false)

                val result =
                    repository.rescheduleMeeting(
                        meetingUid = meetingUid,
                        requesterId = "U_NOT_THE_HOST",
                        newStartAt = originalStart.plusHours(2L),
                        newEndAt = null,
                        newTitle = null,
                    )

                then("the row is left untouched and nothing is flushed") {
                    result shouldBe RescheduleResult.NotAuthorized
                    schema.startAt shouldBe originalStart
                    verify(exactly = 0) { jpaMeetingRepository.saveAndFlush(any<MeetingSchema>()) }
                }
            }

            `when`("the meeting already starts at the requested time") {
                val schema =
                    createMeetingSchema(
                        meetingUid = meetingUid,
                        startAt = originalStart,
                        endAt = originalStart.plusMinutes(90L),
                    )
                every { jpaMeetingRepository.findMeetingByUidWithParticipants(meetingUid = meetingUid) } returns schema
                clearMocks(jpaMeetingRepository, answers = false)

                val result =
                    repository.rescheduleMeeting(
                        meetingUid = meetingUid,
                        requesterId = TEST_USER_ID,
                        newStartAt = originalStart,
                        newEndAt = null,
                        newTitle = null,
                    )

                then("it reports the no-op and flushes nothing") {
                    result shouldBe RescheduleResult.Unchanged
                    schema.endAt shouldBe originalStart.plusMinutes(90L)
                    verify(exactly = 0) { jpaMeetingRepository.saveAndFlush(any<MeetingSchema>()) }
                }
            }

            `when`("the meeting does not exist") {
                every { jpaMeetingRepository.findMeetingByUidWithParticipants(meetingUid = meetingUid) } returns null

                then("nothing is updated and the caller sees NotAuthorized") {
                    repository.rescheduleMeeting(
                        meetingUid = meetingUid,
                        requesterId = TEST_USER_ID,
                        newStartAt = originalStart.plusHours(2L),
                        newEndAt = null,
                        newTitle = null,
                    ) shouldBe RescheduleResult.NotAuthorized
                }
            }
        }

        given("markMeetingCanceled") {
            val meetingUid = UUID.randomUUID()
            every { jpaMeetingRepository.saveAndFlush(any<MeetingSchema>()) } answers { firstArg() }

            `when`("the host cancels an active meeting") {
                val schema = createMeetingSchema(meetingUid = meetingUid)
                every { jpaMeetingRepository.findMeetingByUidWithParticipants(meetingUid = meetingUid) } returns schema

                val result = repository.markMeetingCanceled(meetingUid = meetingUid, requesterId = TEST_USER_ID)

                then("the managed row is flagged and flushed, and returned as the canceled meeting") {
                    result shouldBe schema.toMeetingDto()
                    result?.isCanceled shouldBe true
                    schema.isCanceled shouldBe true
                    verify(exactly = 1) { jpaMeetingRepository.saveAndFlush(schema) }
                }
            }

            `when`("the meeting is already canceled") {
                every { jpaMeetingRepository.findMeetingByUidWithParticipants(meetingUid = meetingUid) } returns
                    createMeetingSchema(meetingUid = meetingUid, isCanceled = true)

                then("the caller gets no meeting") {
                    repository.markMeetingCanceled(meetingUid = meetingUid, requesterId = TEST_USER_ID) shouldBe null
                }
            }
        }
    })
