package dev.notypie.repository.meeting

import dev.notypie.domain.meet.dto.MeetingDto
import dev.notypie.schema.createMeetingSchema
import dev.notypie.schema.createMeetingSchemaWithParticipant
import dev.notypie.schema.createParticipants
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.orm.ObjectOptimisticLockingFailureException
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@DataJpaTest
@ApplyExtension(extensions = [SpringExtension::class])
class MeetingRepositoryWriteTest
    @Autowired
    constructor(
        private val jpaMeetingRepository: JpaMeetingRepository,
        transactionManager: PlatformTransactionManager,
    ) : BehaviorSpec({
            val repositoryImpl =
                MeetingRepositoryImpl(jpaMeetingRepository = jpaMeetingRepository, clock = Clock.systemDefaultZone())
            val transactionTemplate = TransactionTemplate(transactionManager)

            fun <T : Any> inTx(action: () -> T): T = transactionTemplate.execute { action() }

            fun addParticipants(meetingUid: UUID, requesterId: String, participantUserIds: List<String>) =
                inTx {
                    repositoryImpl.addParticipants(
                        meetingUid = meetingUid,
                        requesterId = requesterId,
                        participantUserIds = participantUserIds,
                    )
                }

            fun removeParticipants(meetingUid: UUID, requesterId: String, participantUserIds: List<String>) =
                inTx {
                    repositoryImpl.removeParticipants(
                        meetingUid = meetingUid,
                        requesterId = requesterId,
                        participantUserIds = participantUserIds,
                    )
                }

            fun reschedule(
                meetingUid: UUID,
                requesterId: String,
                newStartAt: LocalDateTime,
                newEndAt: LocalDateTime? = null,
                newTitle: String? = null,
            ) = inTx {
                repositoryImpl.rescheduleMeeting(
                    meetingUid = meetingUid,
                    requesterId = requesterId,
                    newStartAt = newStartAt,
                    newEndAt = newEndAt,
                    newTitle = newTitle,
                )
            }

            fun cancel(meetingUid: UUID, requesterId: String): MeetingDto? =
                transactionTemplate.execute {
                    repositoryImpl.markMeetingCanceled(meetingUid = meetingUid, requesterId = requesterId)
                }

            fun reload(meetingUid: UUID) =
                jpaMeetingRepository.findMeetingByUidWithParticipants(meetingUid = meetingUid)!!

            fun persistUpcomingMeeting(host: String, existing: String): UUID {
                val meeting =
                    createMeetingSchema(
                        publisherId = host,
                        startAt = LocalDateTime.now().plusDays(1L),
                    )
                meeting.participants.add(createParticipants(meeting = meeting, userId = existing))
                return jpaMeetingRepository.save(meeting).meetingUid
            }

            fun <A : Any, B : Any> raceAfterBothRead(
                meetingUid: UUID,
                first: () -> A,
                second: () -> B,
            ): Pair<Result<A>, Result<B>> {
                val bothRead = CountDownLatch(2)
                val firstCommitted = CountDownLatch(1)
                val executor = Executors.newFixedThreadPool(2)

                fun <T : Any> worker(action: () -> T, waitFor: CountDownLatch?, signalAfter: CountDownLatch?) =
                    executor.submit(
                        Callable {
                            runCatching {
                                inTx {
                                    jpaMeetingRepository.findMeetingByUidWithParticipants(meetingUid = meetingUid)
                                    bothRead.countDown()
                                    check(bothRead.await(5L, TimeUnit.SECONDS)) {
                                        "both workers must read before either writes"
                                    }
                                    waitFor?.let {
                                        check(it.await(5L, TimeUnit.SECONDS)) { "first commit must land first" }
                                    }
                                    action()
                                }
                            }.also { signalAfter?.countDown() }
                        },
                    )

                val firstResult = worker(action = first, waitFor = null, signalAfter = firstCommitted)
                val secondResult = worker(action = second, waitFor = firstCommitted, signalAfter = null)
                return (firstResult.get(10L, TimeUnit.SECONDS) to secondResult.get(10L, TimeUnit.SECONDS))
                    .also { executor.shutdownNow() }
            }

            given("addParticipants for an upcoming meeting") {
                `when`("the host adds a new user (also passing an existing member and themselves)") {
                    val meetingUid = persistUpcomingMeeting(host = "U_HOST", existing = "U_EXISTING")

                    val result =
                        addParticipants(
                            meetingUid = meetingUid,
                            requesterId = "U_HOST",
                            participantUserIds = listOf("U_NEW", "U_EXISTING", "U_HOST"),
                        )

                    then("only the genuinely new user is added") {
                        result.outcome shouldBe AddParticipantResult.Outcome.ADDED
                        result.addedUserIds shouldContainExactly listOf("U_NEW")
                    }

                    then("the new participant row is persisted and host/duplicate are not re-added") {
                        val userIds = reload(meetingUid = meetingUid).participants.map { it.userId }
                        userIds shouldContainAll listOf("U_EXISTING", "U_NEW")
                        userIds shouldNotContain "U_HOST"
                    }

                    then("the participant write bumps the meeting version") {
                        reload(meetingUid = meetingUid).version shouldBe 1L
                    }
                }
            }

            given("an add-participant submission is resubmitted") {
                `when`("the first submission committed and the host submits the same users again") {
                    val meetingUid = persistUpcomingMeeting(host = "U_HOST", existing = "U_EXISTING")

                    fun addNewUser() =
                        addParticipants(
                            meetingUid = meetingUid,
                            requesterId = "U_HOST",
                            participantUserIds = listOf("U_NEW"),
                        )
                    addNewUser()

                    val resubmitted = addNewUser()

                    then("nobody is added twice and the version is not bumped again") {
                        resubmitted.outcome shouldBe AddParticipantResult.Outcome.NO_NEW_PARTICIPANTS
                        val reloaded = reload(meetingUid = meetingUid)
                        reloaded.participants.map { it.userId } shouldContainExactlyInAnyOrder
                            listOf("U_EXISTING", "U_NEW")
                        reloaded.version shouldBe 1L
                    }
                }
            }

            given("two submissions add the same user at the same time") {
                `when`("both transactions read the meeting before either writes") {
                    val meetingUid = persistUpcomingMeeting(host = "U_HOST", existing = "U_EXISTING")

                    fun addSameUser() =
                        repositoryImpl.addParticipants(
                            meetingUid = meetingUid,
                            requesterId = "U_HOST",
                            participantUserIds = listOf("U_SAME"),
                        )

                    val (first, second) =
                        raceAfterBothRead(
                            meetingUid = meetingUid,
                            first = { addSameUser() },
                            second = { addSameUser() },
                        )

                    then("the loser trips the participant unique key, which is classified as a retryable conflict") {
                        first.getOrThrow().outcome shouldBe AddParticipantResult.Outcome.ADDED
                        val loss = second.exceptionOrNull().shouldBeInstanceOf<DataIntegrityViolationException>()
                        loss.isMeetingWriteConflict() shouldBe true
                        reload(meetingUid = meetingUid).participants.map { it.userId } shouldContainExactlyInAnyOrder
                            listOf("U_EXISTING", "U_SAME")
                    }
                }
            }

            given("addParticipants to a meeting whose host picked nobody else") {
                `when`("the host adds the first participant") {
                    val meetingUid =
                        jpaMeetingRepository
                            .save(
                                createMeetingSchema(publisherId = "U_SOLO", startAt = LocalDateTime.now().plusDays(1L)),
                            ).meetingUid

                    val result =
                        addParticipants(
                            meetingUid = meetingUid,
                            requesterId = "U_SOLO",
                            participantUserIds = listOf("U_FIRST_GUEST"),
                        )

                    then("the meeting is found and the participant is added") {
                        result.outcome shouldBe AddParticipantResult.Outcome.ADDED
                        reload(meetingUid = meetingUid).participants.map { it.userId } shouldBe listOf("U_FIRST_GUEST")
                    }
                }
            }

            given("addParticipants by a non-host") {
                `when`("a non-host requester tries to add a user") {
                    val meetingUid = persistUpcomingMeeting(host = "U_HOST", existing = "U_EXISTING")

                    val result =
                        addParticipants(
                            meetingUid = meetingUid,
                            requesterId = "U_INTRUDER",
                            participantUserIds = listOf("U_NEW"),
                        )

                    then("it is rejected, nothing is persisted and the version is untouched") {
                        result.outcome shouldBe AddParticipantResult.Outcome.NOT_AUTHORIZED
                        val reloaded = reload(meetingUid = meetingUid)
                        reloaded.participants.map { it.userId } shouldNotContain "U_NEW"
                        reloaded.version shouldBe 0L
                    }
                }
            }

            given("addParticipants for a meeting that has already started") {
                `when`("the host tries to add a user to a past-start meeting") {
                    val meeting =
                        createMeetingSchema(
                            publisherId = "U_HOST",
                            startAt = LocalDateTime.now().minusHours(1L),
                        )
                    val meetingUid = jpaMeetingRepository.save(meeting).meetingUid

                    val result =
                        addParticipants(
                            meetingUid = meetingUid,
                            requesterId = "U_HOST",
                            participantUserIds = listOf("U_NEW"),
                        )

                    then("it is rejected because the meeting has started") {
                        result.outcome shouldBe AddParticipantResult.Outcome.MEETING_STARTED
                    }
                }
            }

            given("a meeting in 2030, judged by a repository whose clock is already past its start") {
                `when`("the host adds a participant") {
                    val startAt = LocalDateTime.of(2030, 1, 1, 10, 0)
                    val meetingUid =
                        jpaMeetingRepository
                            .save(createMeetingSchema(publisherId = "U_CLOCK_HOST", startAt = startAt))
                            .meetingUid
                    val lateClock =
                        Clock.fixed(
                            startAt.plusMinutes(1L).atZone(ZoneId.systemDefault()).toInstant(),
                            ZoneId.systemDefault(),
                        )
                    val result =
                        inTx {
                            MeetingRepositoryImpl(jpaMeetingRepository = jpaMeetingRepository, clock = lateClock)
                                .addParticipants(
                                    meetingUid = meetingUid,
                                    requesterId = "U_CLOCK_HOST",
                                    participantUserIds = listOf("U_NEW"),
                                )
                        }

                    then("the injected clock, not the wall clock, decides that the meeting has started") {
                        result.outcome shouldBe AddParticipantResult.Outcome.MEETING_STARTED
                    }
                }
            }

            given("addParticipants that would exceed MAX_PARTICIPANTS") {
                `when`("the host adds one more to an already-full meeting") {
                    val meeting =
                        createMeetingSchema(
                            publisherId = "U_HOST",
                            startAt = LocalDateTime.now().plusDays(1L),
                        )
                    (1..20).forEach {
                        meeting.participants.add(
                            createParticipants(meeting = meeting, userId = "U_$it"),
                        )
                    }
                    val meetingUid = jpaMeetingRepository.save(meeting).meetingUid

                    val result =
                        addParticipants(
                            meetingUid = meetingUid,
                            requesterId = "U_HOST",
                            participantUserIds = listOf("U_OVERFLOW"),
                        )

                    then("it is rejected by the entity's capacity invariant") {
                        result.outcome shouldBe AddParticipantResult.Outcome.OVER_CAPACITY
                    }
                }
            }

            given("two hosts' requests race to fill the last seat") {
                `when`("both transactions read the meeting before either writes") {
                    val meeting =
                        createMeetingSchema(
                            publisherId = "U_HOST",
                            startAt = LocalDateTime.now().plusDays(1L),
                        )
                    (1..19).forEach {
                        meeting.participants.add(
                            createParticipants(meeting = meeting, userId = "U_$it"),
                        )
                    }
                    val meetingUid = jpaMeetingRepository.save(meeting).meetingUid

                    val (first, second) =
                        raceAfterBothRead(
                            meetingUid = meetingUid,
                            first = {
                                repositoryImpl.addParticipants(
                                    meetingUid = meetingUid,
                                    requesterId = "U_HOST",
                                    participantUserIds = listOf("U_FIRST"),
                                )
                            },
                            second = {
                                repositoryImpl.addParticipants(
                                    meetingUid = meetingUid,
                                    requesterId = "U_HOST",
                                    participantUserIds = listOf("U_SECOND"),
                                )
                            },
                        )

                    then("exactly one commit wins and the loser fails on the version check instead of overfilling") {
                        first.getOrThrow().outcome shouldBe AddParticipantResult.Outcome.ADDED
                        second.exceptionOrNull().shouldBeInstanceOf<ObjectOptimisticLockingFailureException>()
                        reload(meetingUid = meetingUid).participants.size shouldBe 20
                    }
                }
            }

            given("removeParticipants by the host") {
                fun persistMeetingOf(vararg guests: String, startAt: LocalDateTime = LocalDateTime.now().plusDays(1L)) =
                    createMeetingSchema(publisherId = "U_HOST", startAt = startAt)
                        .apply {
                            guests.forEach { participants.add(createParticipants(meeting = this, userId = it)) }
                        }.let { jpaMeetingRepository.save(it).meetingUid }

                fun participantsOf(meetingUid: UUID) = reload(meetingUid = meetingUid).participants.map { it.userId }

                `when`("some of the picked ids are on the meeting") {
                    val meetingUid = persistMeetingOf("U_HOST", "U_A", "U_B", "U_C")
                    val otherMeetingUid = persistMeetingOf("U_A")
                    val result =
                        removeParticipants(
                            meetingUid = meetingUid,
                            requesterId = "U_HOST",
                            participantUserIds = listOf(" U_A ", "U_B", "U_A", "U_STRANGER", "U_HOST"),
                        )

                    then("exactly those rows are deleted, the host's and the other meeting's stay") {
                        val removed = result.shouldBeInstanceOf<RemoveParticipantResult.Removed>()
                        removed.removedUserIds shouldContainExactlyInAnyOrder listOf("U_A", "U_B")
                        removed.meeting.participants.map { it.userId } shouldContainExactlyInAnyOrder
                            listOf("U_HOST", "U_C")
                        participantsOf(meetingUid = meetingUid) shouldContainExactlyInAnyOrder listOf("U_HOST", "U_C")
                        participantsOf(meetingUid = otherMeetingUid) shouldBe listOf("U_A")
                    }

                    then("the version moves once, so a concurrent edit conflicts") {
                        reload(meetingUid = meetingUid).version shouldBe 1L
                    }
                }

                `when`("everyone is removed and one of them is added back") {
                    val meetingUid = persistMeetingOf("U_A", "U_B")
                    val everyone = listOf("U_A", "U_B")
                    removeParticipants(
                        meetingUid = meetingUid,
                        requesterId = "U_HOST",
                        participantUserIds = everyone,
                    )
                    val afterRemoval = participantsOf(meetingUid = meetingUid)
                    val resubmitted =
                        removeParticipants(
                            meetingUid = meetingUid,
                            requesterId = "U_HOST",
                            participantUserIds = everyone,
                        )
                    val versionAfterResubmit = reload(meetingUid = meetingUid).version
                    addParticipants(
                        meetingUid = meetingUid,
                        requesterId = "U_HOST",
                        participantUserIds = listOf("U_A"),
                    )

                    then("the meeting stays, a resubmit changes nothing and the person can return") {
                        afterRemoval shouldBe emptyList()
                        resubmitted shouldBe RemoveParticipantResult.Refused.NOT_PARTICIPANTS
                        versionAfterResubmit shouldBe 1L
                        participantsOf(meetingUid = meetingUid) shouldBe listOf("U_A")
                    }
                }

                `when`("the request cannot be carried out") {
                    val meetingUid = persistMeetingOf("U_HOST", "U_A")
                    val startedUid = persistMeetingOf("U_A", startAt = LocalDateTime.now().minusMinutes(1L))
                    val canceledUid = persistMeetingOf("U_A").also { cancel(meetingUid = it, requesterId = "U_HOST") }

                    fun refusalOf(uid: UUID, userIds: List<String>, requesterId: String = "U_HOST") =
                        removeParticipants(
                            meetingUid = uid,
                            requesterId = requesterId,
                            participantUserIds = userIds,
                        )

                    then("each reason has its own outcome and nothing is written") {
                        refusalOf(uid = meetingUid, userIds = listOf("U_HOST")) shouldBe
                            RemoveParticipantResult.Refused.HOST_ONLY
                        refusalOf(uid = meetingUid, userIds = listOf("U_STRANGER", "U_HOST")) shouldBe
                            RemoveParticipantResult.Refused.HOST_ONLY
                        refusalOf(uid = meetingUid, userIds = listOf("U_STRANGER")) shouldBe
                            RemoveParticipantResult.Refused.NOT_PARTICIPANTS
                        refusalOf(uid = meetingUid, userIds = listOf("U_A"), requesterId = "U_A") shouldBe
                            RemoveParticipantResult.Refused.NOT_AUTHORIZED
                        refusalOf(uid = canceledUid, userIds = listOf("U_A")) shouldBe
                            RemoveParticipantResult.Refused.NOT_AUTHORIZED
                        refusalOf(uid = startedUid, userIds = listOf("U_A")) shouldBe
                            RemoveParticipantResult.Refused.MEETING_STARTED
                        refusalOf(uid = UUID.randomUUID(), userIds = listOf("U_A")) shouldBe
                            RemoveParticipantResult.Refused.MEETING_NOT_FOUND
                        reload(meetingUid = meetingUid).version shouldBe 0L
                        participantsOf(meetingUid = meetingUid) shouldContainExactlyInAnyOrder listOf("U_HOST", "U_A")
                    }
                }

                `when`("a removal and an edit both read the meeting before either writes") {
                    val meetingUid = persistMeetingOf("U_A")
                    val (first, second) =
                        raceAfterBothRead(
                            meetingUid = meetingUid,
                            first = {
                                repositoryImpl.rescheduleMeeting(
                                    meetingUid = meetingUid,
                                    requesterId = "U_HOST",
                                    newStartAt = LocalDateTime.now().plusDays(3L),
                                    newEndAt = null,
                                    newTitle = null,
                                )
                            },
                            second = {
                                repositoryImpl.removeParticipants(
                                    meetingUid = meetingUid,
                                    requesterId = "U_HOST",
                                    participantUserIds = listOf("U_A"),
                                )
                            },
                        )

                    then("the removal fails on the version check, is retryable and its delete is rolled back") {
                        first.isSuccess shouldBe true
                        val loss =
                            second
                                .exceptionOrNull()
                                .shouldBeInstanceOf<ObjectOptimisticLockingFailureException>()
                        loss.isMeetingWriteConflict() shouldBe true
                        participantsOf(meetingUid = meetingUid) shouldBe listOf("U_A")
                    }
                }
            }

            given("rescheduleMeeting by the host") {
                `when`("the host moves a 90-minute meeting two hours later") {
                    val originalStart = LocalDateTime.of(2026, 8, 1, 10, 0)
                    val meetingUid =
                        jpaMeetingRepository
                            .save(
                                createMeetingSchema(
                                    publisherId = "U_HOST",
                                    startAt = originalStart,
                                    endAt = originalStart.plusMinutes(90L),
                                ),
                            ).meetingUid

                    val rescheduled =
                        reschedule(
                            meetingUid = meetingUid,
                            requesterId = "U_HOST",
                            newStartAt = originalStart.plusHours(2L),
                        )

                    then("both times move by the same delta and the version is bumped") {
                        rescheduled.shouldBeInstanceOf<RescheduleResult.Updated>()
                        val reloaded = reload(meetingUid = meetingUid)
                        reloaded.startAt shouldBe originalStart.plusHours(2L)
                        reloaded.endAt shouldBe originalStart.plusHours(2L).plusMinutes(90L)
                        reloaded.version shouldBe 1L
                    }
                }

                `when`("the stored end is not after the start (a row written before end_at moved with start_at)") {
                    val originalStart = LocalDateTime.of(2026, 8, 1, 10, 0)
                    val meetingUid =
                        jpaMeetingRepository
                            .save(
                                createMeetingSchema(
                                    publisherId = "U_HOST",
                                    startAt = originalStart,
                                    endAt = originalStart.minusHours(1L),
                                ),
                            ).meetingUid

                    reschedule(meetingUid = meetingUid, requesterId = "U_HOST", newStartAt = originalStart.plusDays(1L))

                    then("the inverted duration is dropped and the end falls back to the default") {
                        val reloaded = reload(meetingUid = meetingUid)
                        reloaded.startAt shouldBe originalStart.plusDays(1L)
                        reloaded.endAt.shouldBeNull()
                    }
                }
            }

            given("the host edits a 90-minute meeting's title or end") {
                val start = LocalDateTime.of(2026, 8, 1, 10, 0)
                val end = start.plusMinutes(90L)

                fun persist(): UUID =
                    jpaMeetingRepository
                        .save(createMeetingSchema(name = "Sync", publisherId = "U_HOST", startAt = start, endAt = end))
                        .meetingUid

                `when`("only the title differs") {
                    val meetingUid = persist()
                    val result =
                        reschedule(
                            meetingUid = meetingUid,
                            requesterId = "U_HOST",
                            newStartAt = start,
                            newTitle = "Design sync",
                        ).shouldBeInstanceOf<RescheduleResult.Updated>()

                    then("the title is stored, the times stay and the result carries both states") {
                        result.previous.title shouldBe "Sync"
                        result.meeting.title shouldBe "Design sync"
                        val reloaded = reload(meetingUid = meetingUid)
                        reloaded.name shouldBe "Design sync"
                        reloaded.startAt shouldBe start
                        reloaded.endAt shouldBe end
                        reloaded.version shouldBe 1L
                    }
                }

                `when`("only the title differs and the meeting ends on the next day") {
                    val lateStart = LocalDateTime.of(2026, 8, 1, 23, 30)
                    val nextDayEnd = lateStart.plusHours(1L)
                    val meetingUid =
                        jpaMeetingRepository
                            .save(
                                createMeetingSchema(
                                    name = "Sync",
                                    publisherId = "U_HOST",
                                    startAt = lateStart,
                                    endAt = nextDayEnd,
                                ),
                            ).meetingUid
                    reschedule(
                        meetingUid = meetingUid,
                        requesterId = "U_HOST",
                        newStartAt = lateStart,
                        newTitle = "Night sync",
                    )

                    then("the end stays on the next day") {
                        val reloaded = reload(meetingUid = meetingUid)
                        reloaded.name shouldBe "Night sync"
                        reloaded.endAt shouldBe nextDayEnd
                    }
                }

                `when`("only the end differs") {
                    val meetingUid = persist()
                    val result =
                        reschedule(
                            meetingUid = meetingUid,
                            requesterId = "U_HOST",
                            newStartAt = start,
                            newEndAt = start.plusMinutes(30L),
                            newTitle = "Sync",
                        ).shouldBeInstanceOf<RescheduleResult.Updated>()

                    then("the end is stored and the start and title stay") {
                        result.previous.endAt shouldBe end
                        val reloaded = reload(meetingUid = meetingUid)
                        reloaded.startAt shouldBe start
                        reloaded.endAt shouldBe start.plusMinutes(30L)
                        reloaded.name shouldBe "Sync"
                    }
                }

                `when`("the start moves and an explicit end is given") {
                    val meetingUid = persist()
                    reschedule(
                        meetingUid = meetingUid,
                        requesterId = "U_HOST",
                        newStartAt = start.plusDays(1L),
                        newEndAt = start.plusDays(1L).plusMinutes(15L),
                    )

                    then("the given end wins over the kept duration") {
                        val reloaded = reload(meetingUid = meetingUid)
                        reloaded.startAt shouldBe start.plusDays(1L)
                        reloaded.endAt shouldBe start.plusDays(1L).plusMinutes(15L)
                    }
                }

                `when`("every submitted value equals the stored one") {
                    val meetingUid = persist()
                    val result =
                        reschedule(
                            meetingUid = meetingUid,
                            requesterId = "U_HOST",
                            newStartAt = start,
                            newEndAt = end,
                            newTitle = "Sync",
                        )

                    then("it is a no-op without a version bump") {
                        result shouldBe RescheduleResult.Unchanged
                        reload(meetingUid = meetingUid).version shouldBe 0L
                    }
                }

                `when`("someone else submits a new title") {
                    val meetingUid = persist()
                    val result =
                        reschedule(
                            meetingUid = meetingUid,
                            requesterId = "U_OTHER",
                            newStartAt = start,
                            newTitle = "Hijacked",
                        )

                    then("nothing is written") {
                        result shouldBe RescheduleResult.NotAuthorized
                        reload(meetingUid = meetingUid).name shouldBe "Sync"
                    }
                }
            }

            given("a reschedule is resubmitted with the time the meeting already has") {
                `when`("the first submission committed and the host submits the same time again") {
                    val originalStart = LocalDateTime.of(2026, 8, 1, 10, 0)
                    val meetingUid =
                        jpaMeetingRepository
                            .save(
                                createMeetingSchema(
                                    publisherId = "U_HOST",
                                    startAt = originalStart,
                                    endAt = originalStart.plusMinutes(30L),
                                ),
                            ).meetingUid
                    val movedStart = originalStart.plusDays(1L)

                    fun moveToSameTime() =
                        reschedule(meetingUid = meetingUid, requesterId = "U_HOST", newStartAt = movedStart)
                    moveToSameTime()

                    val resubmitted = moveToSameTime()

                    then("the second write is a no-op: same times, no version bump") {
                        resubmitted shouldBe RescheduleResult.Unchanged
                        val reloaded = reload(meetingUid = meetingUid)
                        reloaded.startAt shouldBe movedStart
                        reloaded.endAt shouldBe movedStart.plusMinutes(30L)
                        reloaded.version shouldBe 1L
                    }
                }
            }

            given("rescheduleMeeting rejections") {
                val newStartAt = LocalDateTime.of(2026, 8, 1, 9, 0)

                `when`("a non-host requests the reschedule") {
                    val originalStart = LocalDateTime.of(2026, 1, 1, 10, 0)
                    val meetingUid =
                        jpaMeetingRepository
                            .save(
                                createMeetingSchemaWithParticipant(
                                    publisherId = "U_HOST",
                                    participantUserId = "U_PARTICIPANT",
                                    startAt = originalStart,
                                ),
                            ).meetingUid

                    val rescheduled =
                        reschedule(meetingUid = meetingUid, requesterId = "U_PARTICIPANT", newStartAt = newStartAt)

                    then("nothing changes, including the version another writer may be holding") {
                        rescheduled shouldBe RescheduleResult.NotAuthorized
                        val reloaded = reload(meetingUid = meetingUid)
                        reloaded.startAt shouldBe originalStart
                        reloaded.version shouldBe 0L
                    }
                }

                `when`("the meeting is already canceled") {
                    val meetingUid =
                        jpaMeetingRepository
                            .save(createMeetingSchema(publisherId = "U_HOST", isCanceled = true))
                            .meetingUid

                    then("the reschedule is a no-op") {
                        reschedule(meetingUid = meetingUid, requesterId = "U_HOST", newStartAt = newStartAt) shouldBe
                            RescheduleResult.NotAuthorized
                        reload(meetingUid = meetingUid).version shouldBe 0L
                    }
                }

                `when`("no meeting matches the meetingUid") {
                    then("the reschedule reports NotAuthorized") {
                        reschedule(
                            meetingUid = UUID.randomUUID(),
                            requesterId = "U_HOST",
                            newStartAt = newStartAt,
                        ) shouldBe RescheduleResult.NotAuthorized
                    }
                }
            }

            given("two reschedules race on the same meeting") {
                `when`("both transactions read the meeting before either writes") {
                    val originalStart = LocalDateTime.of(2026, 8, 1, 10, 0)
                    val meetingUid =
                        jpaMeetingRepository
                            .save(createMeetingSchema(publisherId = "U_HOST", startAt = originalStart))
                            .meetingUid

                    val (first, second) =
                        raceAfterBothRead(
                            meetingUid = meetingUid,
                            first = {
                                repositoryImpl.rescheduleMeeting(
                                    meetingUid = meetingUid,
                                    requesterId = "U_HOST",
                                    newStartAt = originalStart.plusDays(1L),
                                    newEndAt = null,
                                    newTitle = null,
                                )
                            },
                            second = {
                                repositoryImpl.rescheduleMeeting(
                                    meetingUid = meetingUid,
                                    requesterId = "U_HOST",
                                    newStartAt = originalStart.plusDays(2L),
                                    newEndAt = null,
                                    newTitle = null,
                                )
                            },
                        )

                    then("the second writer conflicts instead of silently overwriting the first") {
                        first.getOrThrow().shouldBeInstanceOf<RescheduleResult.Updated>()
                        second.exceptionOrNull().shouldBeInstanceOf<ObjectOptimisticLockingFailureException>()
                        val reloaded = reload(meetingUid = meetingUid)
                        reloaded.startAt shouldBe originalStart.plusDays(1L)
                        reloaded.version shouldBe 1L
                    }
                }
            }

            given("markMeetingCanceled") {
                `when`("the host cancels their own active meeting") {
                    val meetingUid =
                        jpaMeetingRepository
                            .save(
                                createMeetingSchemaWithParticipant(
                                    publisherId = "U_HOST",
                                    participantUserId = "U_PARTICIPANT",
                                ),
                            ).meetingUid

                    val canceled = cancel(meetingUid = meetingUid, requesterId = "U_HOST")

                    then("the flag is persisted, the version is bumped and the canceled meeting is returned") {
                        canceled.shouldNotBeNull().meetingUid shouldBe meetingUid
                        canceled.isCanceled shouldBe true
                        val reloaded = reload(meetingUid = meetingUid)
                        reloaded.isCanceled shouldBe true
                        reloaded.version shouldBe 1L
                    }

                    then("a resubmitted cancellation is a no-op that leaves the version alone") {
                        cancel(meetingUid = meetingUid, requesterId = "U_HOST").shouldBeNull()
                        reload(meetingUid = meetingUid).version shouldBe 1L
                    }
                }

                `when`("a non-host requests cancellation") {
                    val meetingUid =
                        jpaMeetingRepository
                            .save(
                                createMeetingSchemaWithParticipant(
                                    publisherId = "U_HOST",
                                    participantUserId = "U_PARTICIPANT",
                                ),
                            ).meetingUid

                    val canceled = cancel(meetingUid = meetingUid, requesterId = "U_PARTICIPANT")

                    then("the meeting stays active and its version is untouched") {
                        canceled.shouldBeNull()
                        val reloaded = reload(meetingUid = meetingUid)
                        reloaded.isCanceled shouldBe false
                        reloaded.version shouldBe 0L
                    }
                }

                `when`("no meeting matches the meetingUid") {
                    then("the cancellation returns no meeting") {
                        cancel(meetingUid = UUID.randomUUID(), requesterId = "U_HOST").shouldBeNull()
                    }
                }
            }

            given("a cancel and an add race on the same meeting") {
                `when`("the cancel commits after both read the meeting as active") {
                    val meetingUid = persistUpcomingMeeting(host = "U_HOST", existing = "U_EXISTING")

                    val (canceled, added) =
                        raceAfterBothRead(
                            meetingUid = meetingUid,
                            first = {
                                repositoryImpl.markMeetingCanceled(
                                    meetingUid = meetingUid,
                                    requesterId = "U_HOST",
                                ) != null
                            },
                            second = {
                                repositoryImpl.addParticipants(
                                    meetingUid = meetingUid,
                                    requesterId = "U_HOST",
                                    participantUserIds = listOf("U_LATE"),
                                )
                            },
                        )

                    then("the add loses on the version check and the canceled meeting gains nobody") {
                        canceled.getOrThrow() shouldBe true
                        added.exceptionOrNull().shouldBeInstanceOf<ObjectOptimisticLockingFailureException>()
                        val reloaded = reload(meetingUid = meetingUid)
                        reloaded.isCanceled shouldBe true
                        reloaded.participants.map { it.userId } shouldBe listOf("U_EXISTING")
                    }
                }
            }
        })
