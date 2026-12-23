package dev.notypie.domain.meet.entity

import dev.notypie.domain.TEST_NOW
import dev.notypie.domain.common.error.ValidationExceptionWithName
import dev.notypie.domain.meet.createMeeting
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.time.LocalDateTime
import java.util.UUID

class MeetingTest :
    BehaviorSpec({
        val futureStart = TEST_NOW.plusDays(1)
        val futureEnd = futureStart.plusHours(1)

        given("Meeting creation with valid data") {
            `when`("all fields are valid") {
                val meeting =
                    createMeeting(
                        title = "Standup",
                        publisher = "U001",
                        members = setOf("U002", "U003"),
                        reason = "Daily sync",
                        startAt = futureStart,
                        endAt = futureEnd,
                    )

                then("host should be the publisher") {
                    meeting.host.userId shouldBe "U001"
                    meeting.host.isHost shouldBe true
                }

                then("memberSnapshot should contain all members") {
                    meeting.memberSnapshot().size shouldBe 2
                }

                then("memberIdSnapshot should contain member ids") {
                    meeting.memberIdSnapshot() shouldBe setOf("U002", "U003")
                }

                then("isCanceled should be false by default") {
                    meeting.isCanceled shouldBe false
                }

                then("meetingUid should be a non-null UUID generated at construction") {
                    meeting.meetingUid shouldNotBe null
                }
            }

            `when`("two meetings are created without explicit meetingUid") {
                val first = createMeeting(startAt = futureStart, endAt = futureEnd)
                val second = createMeeting(startAt = futureStart, endAt = futureEnd)

                then("each meeting gets a distinct meetingUid") {
                    first.meetingUid shouldNotBe second.meetingUid
                }
            }

            `when`("meetingUid is supplied explicitly") {
                val explicitUid = UUID.fromString("11111111-1111-1111-1111-111111111111")
                val meeting =
                    createMeeting(
                        startAt = futureStart,
                        endAt = futureEnd,
                        meetingUid = explicitUid,
                    )

                then("meetingUid reflects the supplied value") {
                    meeting.meetingUid shouldBe explicitUid
                }
            }

            `when`("endAt defaults to startAt + 1 hour") {
                val meeting =
                    Meeting(
                        title = "Quick sync",
                        publisher = "U001",
                        members = setOf("U002"),
                        reason = "Brief",
                        startAt = futureStart,
                    )

                then("endAt should be startAt + 1 hour") {
                    meeting.endAt shouldBe futureStart.plusHours(1)
                }
            }
        }

        given("Meeting creation with invalid data") {
            `when`("publisher is blank") {
                then("should throw ValidationExceptionWithName") {
                    shouldThrow<ValidationExceptionWithName> {
                        createMeeting(publisher = "")
                    }
                }
            }

            `when`("title is blank") {
                then("should throw ValidationExceptionWithName") {
                    shouldThrow<ValidationExceptionWithName> {
                        createMeeting(title = "")
                    }
                }
            }

            `when`("title exceeds MAX_TITLE_LENGTH") {
                then("should throw ValidationExceptionWithName") {
                    shouldThrow<ValidationExceptionWithName> {
                        createMeeting(title = "A".repeat(Meeting.MAX_TITLE_LENGTH + 1))
                    }
                }
            }

            `when`("a new title for an existing meeting is validated on its own") {
                then("it follows the creation rule: blank and over the limit are rejected, the limit itself passes") {
                    listOf("", "A".repeat(Meeting.MAX_TITLE_LENGTH + 1)).forEach { title ->
                        shouldThrow<ValidationExceptionWithName> { Meeting.validateTitle(title = title) }
                    }
                    shouldNotThrowAny { Meeting.validateTitle(title = "A".repeat(Meeting.MAX_TITLE_LENGTH)) }
                }
            }

            `when`("reason exceeds MAX_REASON_LENGTH") {
                then("should throw ValidationExceptionWithName") {
                    shouldThrow<ValidationExceptionWithName> {
                        createMeeting(reason = "R".repeat(Meeting.MAX_REASON_LENGTH + 1))
                    }
                }
            }

            `when`("participants exceed MAX_PARTICIPANTS") {
                then("should throw ValidationExceptionWithName") {
                    val tooManyMembers = (1..Meeting.MAX_PARTICIPANTS + 1).map { "U$it" }.toSet()
                    shouldThrow<ValidationExceptionWithName> {
                        createMeeting(members = tooManyMembers)
                    }
                }
            }

            `when`("endAt is before startAt") {
                then("should throw ValidationExceptionWithName") {
                    shouldThrow<ValidationExceptionWithName> {
                        createMeeting(
                            startAt = futureStart,
                            endAt = futureStart.minusHours(1),
                        )
                    }
                }
            }
        }

        given("Meeting.schedule at a fixed now") {
            fun schedule(startAt: LocalDateTime): Meeting =
                Meeting.schedule(
                    now = TEST_NOW,
                    title = "Standup",
                    publisher = "U001",
                    members = setOf("U002"),
                    reason = "Daily sync",
                    startAt = startAt,
                    endAt = TEST_NOW.plusHours(2L),
                )

            `when`("the start is one nanosecond after now") {
                val meeting = schedule(startAt = TEST_NOW.plusNanos(1L))

                then("the meeting is created with that start and the given end") {
                    meeting.startAt shouldBe TEST_NOW.plusNanos(1L)
                    meeting.endAt shouldBe TEST_NOW.plusHours(2L)
                }
            }

            listOf(
                "equals now" to TEST_NOW,
                "is one nanosecond before now" to TEST_NOW.minusNanos(1L),
            ).forEach { (label, startAt) ->
                `when`("the start $label") {
                    then("it is rejected on the meeting start time") {
                        shouldThrow<ValidationExceptionWithName> { schedule(startAt = startAt) }
                            .details
                            .map { it.fieldName } shouldBe listOf("meeting start time")
                    }
                }
            }
        }

        given("a meeting rebuilt from storage whose start has passed") {
            `when`("it is constructed directly, as the persistence mapping does") {
                val pastStart = TEST_NOW.minusDays(1L)
                val meeting = createMeeting(startAt = pastStart, endAt = pastStart.plusHours(1L))

                then("it loads without the future-start check") {
                    meeting.startAt shouldBe pastStart
                }
            }
        }

        given("Member creation") {
            `when`("userId is blank") {
                then("should throw ValidationExceptionWithName") {
                    shouldThrow<ValidationExceptionWithName> {
                        Member(userId = "")
                    }
                }
            }

            `when`("userId is valid") {
                val member = Member(userId = "U001", isGuest = true)

                then("should have correct fields") {
                    member.userId shouldBe "U001"
                    member.isGuest shouldBe true
                    member.isHost shouldBe false
                }
            }
        }
    })
