package dev.notypie.application.service.standup

import ch.qos.logback.classic.Level
import dev.notypie.application.configurations.AppConfig
import dev.notypie.application.outbox.createOutboxRow
import dev.notypie.application.service.meeting.createH2DataSource
import dev.notypie.application.service.meeting.createH2TransactionManager
import dev.notypie.domain.command.entity.CommandDetailType
import dev.notypie.domain.command.entity.event.StandupCutoffEvent
import dev.notypie.domain.command.outbound.ConversationTarget
import dev.notypie.domain.command.outbound.MessageContent
import dev.notypie.domain.command.outbound.OutboundMessage
import dev.notypie.domain.command.outbound.UserRef
import dev.notypie.domain.standup.createRoutineDto
import dev.notypie.domain.standup.createRoutineMemberDto
import dev.notypie.domain.standup.createSessionDispatchDto
import dev.notypie.domain.standup.createStandupSessionDto
import dev.notypie.domain.standup.dto.RoutineDto
import dev.notypie.domain.standup.dto.RoutineMemberDto
import dev.notypie.domain.standup.entity.StandupSession
import dev.notypie.domain.standup.entity.enums.SessionStatus
import dev.notypie.logging.captureLogs
import dev.notypie.repository.outbox.MessageOutboxRepository
import dev.notypie.repository.outbox.OutboundMessagePort
import dev.notypie.repository.standup.ReadyDispatch
import dev.notypie.repository.standup.StandupRepository
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import org.springframework.context.ApplicationEventPublisher
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionStatus
import java.time.Clock
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

class StandupSchedulingServiceTest :
    BehaviorSpec({
        val seoul = ZoneId.of("Asia/Seoul")
        val la = ZoneId.of("America/Los_Angeles")

        val nowInstant =
            LocalDate
                .of(2026, 5, 4)
                .atTime(LocalTime.NOON)
                .atZone(seoul)
                .toInstant()
        val clock = Clock.fixed(nowInstant, ZoneOffset.UTC)
        val today = LocalDate.ofInstant(nowInstant, seoul)

        fun stubPort(): OutboundMessagePort {
            val port = mockk<OutboundMessagePort>()
            every { port.toRow(message = any(), basicInfo = any()) } answers {
                createOutboxRow(eventId = UUID.randomUUID().toString())
            }
            return port
        }

        fun stubEventPublisher(): ApplicationEventPublisher = mockk(relaxed = true)

        fun stubTransactionManager(status: TransactionStatus = mockk(relaxed = true)): PlatformTransactionManager {
            val tm = mockk<PlatformTransactionManager>()
            every { tm.getTransaction(any()) } returns status
            every { tm.commit(any()) } just Runs
            every { tm.rollback(any()) } just Runs
            return tm
        }

        given("openSessionsForToday") {
            fun routineDueLaterToday(members: List<RoutineMemberDto> = emptyList()): RoutineDto =
                createRoutineDto(
                    triggerLocalTime = LocalTime.of(13, 0),
                    weekdays = setOf(DayOfWeek.MONDAY),
                    routineTimezone = seoul,
                    members = members,
                )

            `when`("today is a configured weekday and no session exists yet") {
                val repo = mockk<StandupRepository>()
                val outboxRepo = mockk<MessageOutboxRepository>(relaxed = true)
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = outboxRepo,
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val routine =
                    createRoutineDto(
                        triggerLocalTime = LocalTime.of(10, 0),
                        cutoffOffset = Duration.ofHours(1L),
                        weekdays = setOf(DayOfWeek.MONDAY),
                        routineTimezone = seoul,
                        members =
                            listOf(
                                createRoutineMemberDto(userId = "U_A", userTimezone = seoul),
                                createRoutineMemberDto(userId = "U_B", userTimezone = la),
                            ),
                    )

                every { repo.listActiveRoutines() } returns listOf(routine)
                every { repo.findSession(routineUid = routine.routineUid, sessionDate = today) } returns null
                val createdSession = slot<StandupSession>()
                every { repo.createSession(session = capture(createdSession)) } answers { firstArg() }

                service.openSessionsForToday()

                then("creates session with cutoffAt anchored at the LATEST member trigger + offset") {
                    val session = createdSession.captured
                    session.routineUid shouldBe routine.routineUid
                    session.sessionDate shouldBe today
                    session.cutoffAt shouldBe
                        LocalDate
                            .of(2026, 5, 4)
                            .atTime(11, 0)
                            .atZone(la)
                            .toInstant()

                    val byUser = session.dispatchSnapshot().associateBy { it.userId }
                    byUser["U_A"]!!.dmTriggerAt shouldBe
                        LocalDate
                            .of(2026, 5, 4)
                            .atTime(10, 0)
                            .atZone(seoul)
                            .toInstant()
                    byUser["U_B"]!!.dmTriggerAt shouldBe
                        LocalDate
                            .of(2026, 5, 4)
                            .atTime(10, 0)
                            .atZone(la)
                            .toInstant()
                }
            }

            `when`("today is NOT in the routine's weekday set") {
                val repo = mockk<StandupRepository>()
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = mockk(relaxed = true),
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                every { repo.listActiveRoutines() } returns
                    listOf(
                        createRoutineDto(
                            weekdays = setOf(DayOfWeek.SATURDAY),
                            routineTimezone = seoul,
                            members = listOf(createRoutineMemberDto(userId = "U_A", userTimezone = seoul)),
                        ),
                    )

                service.openSessionsForToday()

                then("findSession is never consulted and createSession is never called") {
                    verify(exactly = 0) { repo.findSession(routineUid = any(), sessionDate = any()) }
                    verify(exactly = 0) { repo.createSession(session = any()) }
                }
            }

            `when`("a session already exists for today") {
                val repo = mockk<StandupRepository>()
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = mockk(relaxed = true),
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val routine =
                    createRoutineDto(
                        weekdays = setOf(DayOfWeek.MONDAY),
                        routineTimezone = seoul,
                    )
                every { repo.listActiveRoutines() } returns listOf(routine)
                every { repo.findSession(routineUid = routine.routineUid, sessionDate = today) } returns
                    mockk(relaxed = true)

                service.openSessionsForToday()

                then("createSession is skipped — idempotent across ticks") {
                    verify(exactly = 0) { repo.createSession(session = any()) }
                }
            }

            `when`("the cutoff for today has already passed") {
                val repo = mockk<StandupRepository>()
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = mockk(relaxed = true),
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val routine =
                    createRoutineDto(
                        triggerLocalTime = LocalTime.of(10, 0),
                        cutoffOffset = Duration.ofHours(1L),
                        weekdays = setOf(DayOfWeek.MONDAY),
                        routineTimezone = seoul,
                        members = listOf(createRoutineMemberDto(userId = "U_A", userTimezone = seoul)),
                    )
                every { repo.listActiveRoutines() } returns listOf(routine)
                every { repo.findSession(routineUid = routine.routineUid, sessionDate = today) } returns null

                service.openSessionsForToday()

                then("no session is opened, so no prompt-less summary can follow") {
                    verify(exactly = 0) { repo.createSession(session = any()) }
                }
            }

            `when`("the cutoff for today is exactly now") {
                val repo = mockk<StandupRepository>()
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = mockk(relaxed = true),
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val routine =
                    createRoutineDto(
                        triggerLocalTime = LocalTime.of(11, 0),
                        cutoffOffset = Duration.ofHours(1L),
                        weekdays = setOf(DayOfWeek.MONDAY),
                        routineTimezone = seoul,
                    )
                every { repo.listActiveRoutines() } returns listOf(routine)
                every { repo.findSession(routineUid = routine.routineUid, sessionDate = today) } returns null

                service.openSessionsForToday()

                then("no session is opened — the dispatch phase would refuse to send at that instant") {
                    verify(exactly = 0) { repo.createSession(session = any()) }
                }
            }

            `when`("the trigger has passed but the cutoff is still ahead") {
                val repo = mockk<StandupRepository>()
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = mockk(relaxed = true),
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val routine =
                    createRoutineDto(
                        triggerLocalTime = LocalTime.of(11, 30),
                        cutoffOffset = Duration.ofHours(1L),
                        weekdays = setOf(DayOfWeek.MONDAY),
                        routineTimezone = seoul,
                        members = listOf(createRoutineMemberDto(userId = "U_A", userTimezone = seoul)),
                    )
                every { repo.listActiveRoutines() } returns listOf(routine)
                every { repo.findSession(routineUid = routine.routineUid, sessionDate = today) } returns null
                every { repo.createSession(session = any()) } answers { firstArg() }

                service.openSessionsForToday()

                then("the session still opens, so the late prompt goes out") {
                    verify(exactly = 1) { repo.createSession(session = any()) }
                }
            }

            `when`("createSession throws DataIntegrityViolationException AND a session exists (concurrent race)") {
                val repo = mockk<StandupRepository>()
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = mockk(relaxed = true),
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val routine = routineDueLaterToday()
                every { repo.listActiveRoutines() } returns listOf(routine)
                every { repo.findSession(routineUid = routine.routineUid, sessionDate = today) } returnsMany
                    listOf(null, mockk(relaxed = true))
                every { repo.createSession(session = any()) } throws
                    DataIntegrityViolationException("uk_standup_session_routine_date violated")

                service.openSessionsForToday()

                then("the exception is swallowed because the racing row is confirmed to exist") {
                    verify(exactly = 1) { repo.createSession(session = any()) }
                    verify(exactly = 2) { repo.findSession(routineUid = routine.routineUid, sessionDate = today) }
                }
            }

            `when`("createSession throws DataIntegrityViolationException but NO session exists (real bug)") {
                val repo = mockk<StandupRepository>()
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = mockk(relaxed = true),
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val routine = routineDueLaterToday()
                val healthy = routineDueLaterToday()
                every { repo.listActiveRoutines() } returns listOf(routine, healthy)
                every { repo.findSession(routineUid = any(), sessionDate = today) } returns null
                every { repo.createSession(session = any()) } answers { firstArg() }
                every { repo.createSession(session = match { it.routineUid == routine.routineUid }) } throws
                    DataIntegrityViolationException("UUID collision on session_uid")

                service.openSessionsForToday()

                then("the violation is re-raised for its own routine only, so the next routine still opens") {
                    verify(exactly = 2) { repo.findSession(routineUid = routine.routineUid, sessionDate = today) }
                    verify(exactly = 1) {
                        repo.createSession(session = match { it.routineUid == healthy.routineUid })
                    }
                }
            }

            `when`("createSession throws an unexpected runtime error (not a constraint violation)") {
                val repo = mockk<StandupRepository>()
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = mockk(relaxed = true),
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val routine = routineDueLaterToday()
                val healthy = routineDueLaterToday()
                every { repo.listActiveRoutines() } returns listOf(routine, healthy)
                every { repo.findSession(routineUid = any(), sessionDate = today) } returns null
                every { repo.createSession(session = any()) } answers { firstArg() }
                every { repo.createSession(session = match { it.routineUid == routine.routineUid }) } throws
                    RuntimeException("DB outage")

                then("the failure is contained to its routine instead of aborting every routine's session") {
                    shouldNotThrowAny { service.openSessionsForToday() }
                    verify(exactly = 1) {
                        repo.createSession(session = match { it.routineUid == healthy.routineUid })
                    }
                }
            }

            `when`("one routine's stored cutoff overflows Instant arithmetic") {
                val repo = mockk<StandupRepository>()
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = mockk(relaxed = true),
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val overflowing =
                    createRoutineDto(
                        weekdays = setOf(DayOfWeek.MONDAY),
                        routineTimezone = seoul,
                        cutoffOffset = Duration.ofMinutes(1_000_000_000_000_000L),
                        members = listOf(createRoutineMemberDto(userId = "U_A", userTimezone = seoul)),
                    )
                val healthy =
                    routineDueLaterToday(
                        members = listOf(createRoutineMemberDto(userId = "U_B", userTimezone = seoul)),
                    )
                every { repo.listActiveRoutines() } returns listOf(overflowing, healthy)
                every { repo.findSession(routineUid = any(), sessionDate = today) } returns null
                val created = slot<StandupSession>()
                every { repo.createSession(session = capture(created)) } answers { firstArg() }

                service.openSessionsForToday()

                then("only the broken routine is skipped; the healthy routine's session is still created") {
                    verify(exactly = 1) { repo.createSession(session = any()) }
                    created.captured.routineUid shouldBe healthy.routineUid
                }
            }

            `when`("opening a routine's session is interrupted") {
                val repo = mockk<StandupRepository>()
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = mockk(relaxed = true),
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val first = routineDueLaterToday()
                val second = routineDueLaterToday()
                every { repo.listActiveRoutines() } returns listOf(first, second)
                every { repo.findSession(routineUid = any(), sessionDate = today) } returns null
                every { repo.createSession(session = any()) } throws InterruptedException("shutdown")

                val escaped = runCatching { service.openSessionsForToday() }.exceptionOrNull()
                val interruptFlag = Thread.interrupted()

                then("the interrupt is rethrown with the flag restored and no further routine is tried") {
                    escaped.shouldBeInstanceOf<InterruptedException>()
                    interruptFlag shouldBe true
                    verify(exactly = 1) { repo.createSession(session = any()) }
                }
            }
        }

        given("sendPendingDispatches") {
            val routineUid = UUID.randomUUID()
            val routine =
                createRoutineDto(
                    routineUid = routineUid,
                    name = "Daily Standup",
                    weekdays = setOf(DayOfWeek.MONDAY),
                    routineTimezone = seoul,
                    members = listOf(createRoutineMemberDto(userId = "U_A", userTimezone = seoul)),
                )

            fun readyDispatchOf(dispatchId: Long, userId: String, triggerOffsetSeconds: Long): ReadyDispatch =
                ReadyDispatch(
                    dispatch =
                        createSessionDispatchDto(
                            id = dispatchId,
                            userId = userId,
                            dmTriggerAt = nowInstant.plusSeconds(triggerOffsetSeconds),
                        ),
                    sessionUid = UUID.randomUUID(),
                    sessionDate = today,
                    cutoffAt = nowInstant.plusSeconds(3600L),
                    sessionStatus = SessionStatus.COLLECTING,
                    summaryMessageTs = null,
                    routineUid = routineUid,
                )

            `when`("a dispatch is ready and claim succeeds") {
                val repo = mockk<StandupRepository>()
                val outboxRepo = mockk<MessageOutboxRepository>()
                val port = stubPort()
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = outboxRepo,
                        outboundMessagePort = port,
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val ready = readyDispatchOf(dispatchId = 42L, userId = "U_A", triggerOffsetSeconds = -60L)

                val claimedToken = slot<String>()
                val sentToken = slot<String>()
                every { repo.resetStuckDispatches(olderThan = any(), now = any()) } returns 0
                every { repo.findPendingDispatchesBefore(before = any(), limit = any()) } returns listOf(ready)
                every { repo.listActiveRoutines() } returns listOf(routine)
                every { repo.claimDispatch(dispatchId = 42L, claimToken = capture(claimedToken), now = any()) } returns
                    true
                every {
                    repo.markDispatchSent(dispatchId = 42L, claimToken = capture(sentToken), sentAt = any())
                } returns true
                every { outboxRepo.save(any()) } answers { firstArg() }

                service.sendPendingDispatches()

                then("dispatch is claimed, outbox row persisted, markSent called") {
                    verify(exactly = 1) { repo.claimDispatch(dispatchId = 42L, claimToken = any(), now = any()) }
                    verify(exactly = 1) { outboxRepo.save(any()) }
                    verify(exactly = 1) { repo.markDispatchSent(dispatchId = 42L, claimToken = any(), sentAt = any()) }
                }

                then("the same claim token is threaded from claim through markDispatchSent") {
                    sentToken.captured shouldBe claimedToken.captured
                }

                then("the member is enqueued a STANDUP_PROMPT approval DM carrying the session/routine routing") {
                    val enqueued = slot<OutboundMessage>()
                    verify(exactly = 1) { port.toRow(message = capture(enqueued), basicInfo = any()) }
                    val approval = enqueued.captured as OutboundMessage.Approval
                    approval.target.id shouldBe "U_A"
                    approval.recipient shouldBe UserRef(id = "U_A")
                    approval.approval.commandDetailType shouldBe CommandDetailType.STANDUP_PROMPT
                    approval.approval.headLineText shouldBe "Daily Standup — 2026-05-04"
                    approval.approval.approvalButtonName shouldBe "Fill in standup"
                    approval.approval.rejectButtonName shouldBe "Skip"
                    approval.approval.subTitle shouldBe ""
                    approval.approval.publisherId shouldBe "U_A"
                    approval.routingExtras shouldBe listOf(ready.sessionUid.toString(), routineUid.toString())
                }
            }

            `when`("the claim fails (race lost)") {
                val repo = mockk<StandupRepository>()
                val outboxRepo = mockk<MessageOutboxRepository>(relaxed = true)
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = outboxRepo,
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val ready = readyDispatchOf(dispatchId = 42L, userId = "U_A", triggerOffsetSeconds = -60L)

                every { repo.resetStuckDispatches(olderThan = any(), now = any()) } returns 0
                every { repo.findPendingDispatchesBefore(before = any(), limit = any()) } returns listOf(ready)
                every { repo.listActiveRoutines() } returns listOf(routine)
                every { repo.claimDispatch(dispatchId = 42L, claimToken = any(), now = any()) } returns false

                service.sendPendingDispatches()

                then("no outbox save, no markSent") {
                    verify(exactly = 0) { outboxRepo.save(any()) }
                    verify(
                        exactly = 0,
                    ) { repo.markDispatchSent(dispatchId = any(), claimToken = any(), sentAt = any()) }
                }
            }

            `when`("the row build throws after the claim") {
                val repo = mockk<StandupRepository>()
                val outboxRepo = mockk<MessageOutboxRepository>(relaxed = true)
                val port = mockk<OutboundMessagePort>()
                every {
                    port.toRow(message = any(), basicInfo = any())
                } throws RuntimeException("Slack API error")
                val status = mockk<TransactionStatus>(relaxed = true)
                val transactionManager = stubTransactionManager(status = status)
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = outboxRepo,
                        outboundMessagePort = port,
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = transactionManager,
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val ready = readyDispatchOf(dispatchId = 42L, userId = "U_A", triggerOffsetSeconds = -60L)

                every { repo.resetStuckDispatches(olderThan = any(), now = any()) } returns 0
                every { repo.findPendingDispatchesBefore(before = any(), limit = any()) } returns listOf(ready)
                every { repo.listActiveRoutines() } returns listOf(routine)
                every { repo.claimDispatch(dispatchId = 42L, claimToken = any(), now = any()) } returns true
                every { repo.recordDispatchFailure(dispatchId = 42L, reason = any(), now = any()) } returns true

                service.sendPendingDispatches()

                then("the claim runs inside the enqueue transaction and rolls back instead of ending in FAILED") {
                    verifyOrder {
                        transactionManager.getTransaction(any())
                        repo.claimDispatch(dispatchId = 42L, claimToken = any(), now = any())
                    }
                    verify(exactly = 1) { status.setRollbackOnly() }
                    verify(
                        exactly = 0,
                    ) { repo.markDispatchSent(dispatchId = any(), claimToken = any(), sentAt = any()) }
                    verify(exactly = 0) { outboxRepo.save(any()) }
                }

                then("the cause is kept on the still-PENDING row for the next tick or the cutoff to report") {
                    verify(exactly = 1) {
                        repo.recordDispatchFailure(
                            dispatchId = 42L,
                            reason = match { it.contains("Slack API error") },
                            now = nowInstant,
                        )
                    }
                }
            }

            `when`("a dispatch that kept failing reaches its session's cutoff") {
                val repo = mockk<StandupRepository>()
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = mockk(relaxed = true),
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val failing =
                    readyDispatchOf(dispatchId = 43L, userId = "U_A", triggerOffsetSeconds = -3_600L).let { item ->
                        item.copy(
                            dispatch = item.dispatch.copy(failureReason = "connection timeout"),
                            cutoffAt = nowInstant,
                        )
                    }
                every { repo.resetStuckDispatches(olderThan = any(), now = any()) } returns 0
                every { repo.findPendingDispatchesBefore(before = any(), limit = any()) } returns listOf(failing)
                every { repo.listActiveRoutines() } returns listOf(routine)
                every { repo.markDispatchSkipped(dispatchId = 43L, reason = any(), now = any()) } returns true

                service.sendPendingDispatches()

                then("it is retired with the last failure, not as a DM the session closed before") {
                    verify(exactly = 1) {
                        repo.markDispatchSkipped(
                            dispatchId = 43L,
                            reason = "enqueue failed until cutoff: connection timeout",
                            now = nowInstant,
                        )
                    }
                }
            }

            `when`("nothing is pending") {
                val repo = mockk<StandupRepository>()
                val outboxRepo = mockk<MessageOutboxRepository>(relaxed = true)
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = outboxRepo,
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                every { repo.resetStuckDispatches(olderThan = any(), now = any()) } returns 0
                every { repo.findPendingDispatchesBefore(before = any(), limit = any()) } returns emptyList()

                service.sendPendingDispatches()

                then("no work is done downstream") {
                    verify(exactly = 0) { repo.listActiveRoutines() }
                    verify(exactly = 0) { repo.claimDispatch(dispatchId = any(), claimToken = any(), now = any()) }
                    verify(exactly = 0) { outboxRepo.save(any()) }
                }
            }

            `when`("a ready dispatch points at an inactive/unknown routine") {
                val repo = mockk<StandupRepository>()
                val outboxRepo = mockk<MessageOutboxRepository>(relaxed = true)
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = outboxRepo,
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val ready = readyDispatchOf(dispatchId = 99L, userId = "U_A", triggerOffsetSeconds = -60L)

                every { repo.resetStuckDispatches(olderThan = any(), now = any()) } returns 0
                every { repo.findPendingDispatchesBefore(before = any(), limit = any()) } returns listOf(ready)
                every { repo.listActiveRoutines() } returns emptyList()
                every { repo.markDispatchSkipped(dispatchId = 99L, reason = any(), now = any()) } returns true

                service.sendPendingDispatches()

                then("no claim is attempted and the row is retired so it leaves the PENDING queue") {
                    verify(exactly = 0) { repo.claimDispatch(dispatchId = any(), claimToken = any(), now = any()) }
                    verify(exactly = 0) { outboxRepo.save(any()) }
                    verify(exactly = 1) {
                        repo.markDispatchSkipped(dispatchId = 99L, reason = "routine inactive", now = nowInstant)
                    }
                }
            }

            `when`("an inactive routine's stale dispatch sits ahead of an active routine's dispatch in the batch") {
                val repo = mockk<StandupRepository>()
                val outboxRepo = mockk<MessageOutboxRepository>()
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = outboxRepo,
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val stale =
                    readyDispatchOf(dispatchId = 1L, userId = "U_OLD", triggerOffsetSeconds = -86_400L)
                        .copy(routineUid = UUID.randomUUID())
                val active = readyDispatchOf(dispatchId = 2L, userId = "U_A", triggerOffsetSeconds = -60L)
                every { repo.resetStuckDispatches(olderThan = any(), now = any()) } returns 0
                every { repo.findPendingDispatchesBefore(before = any(), limit = any()) } returns listOf(stale, active)
                every { repo.listActiveRoutines() } returns listOf(routine)
                every { repo.markDispatchSkipped(dispatchId = 1L, reason = any(), now = any()) } returns true
                every { repo.claimDispatch(dispatchId = 2L, claimToken = any(), now = any()) } returns true
                every { repo.markDispatchSent(dispatchId = 2L, claimToken = any(), sentAt = any()) } returns true
                every { outboxRepo.save(any()) } answers { firstArg() }

                service.sendPendingDispatches()

                then("the stale row is retired and the active routine's member is still DM'd in the same tick") {
                    verify(exactly = 1) { repo.markDispatchSkipped(dispatchId = 1L, reason = any(), now = any()) }
                    verify(exactly = 0) { repo.claimDispatch(dispatchId = 1L, claimToken = any(), now = any()) }
                    verify(exactly = 1) { repo.markDispatchSent(dispatchId = 2L, claimToken = any(), sentAt = any()) }
                    verify(exactly = 1) { outboxRepo.save(any()) }
                }
            }

            `when`("a ready dispatch belongs to a session that is summarized or past its cutoff") {
                val repo = mockk<StandupRepository>()
                val outboxRepo = mockk<MessageOutboxRepository>(relaxed = true)
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = outboxRepo,
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val summarized =
                    readyDispatchOf(dispatchId = 3L, userId = "U_A", triggerOffsetSeconds = -60L)
                        .copy(sessionStatus = SessionStatus.SUMMARIZED)
                val pastCutoff =
                    readyDispatchOf(dispatchId = 4L, userId = "U_A", triggerOffsetSeconds = -60L)
                        .copy(cutoffAt = nowInstant)
                every { repo.resetStuckDispatches(olderThan = any(), now = any()) } returns 0
                every { repo.findPendingDispatchesBefore(before = any(), limit = any()) } returns
                    listOf(summarized, pastCutoff)
                every { repo.listActiveRoutines() } returns listOf(routine)
                every { repo.markDispatchSkipped(dispatchId = any(), reason = any(), now = any()) } returns true

                service.sendPendingDispatches()

                then("neither is DM'd: both are retired as skipped because their answer could no longer count") {
                    listOf(3L, 4L).forEach { id ->
                        verify(exactly = 1) {
                            repo.markDispatchSkipped(
                                dispatchId = id,
                                reason = "session closed before the DM was sent",
                                now = nowInstant,
                            )
                        }
                    }
                    verify(exactly = 0) { repo.claimDispatch(dispatchId = any(), claimToken = any(), now = any()) }
                    verify(exactly = 0) { outboxRepo.save(any()) }
                }
            }
        }

        given("the dispatch and nudge claims run against a real transaction manager") {
            val dataSource = createH2DataSource()
            val jdbc = JdbcTemplate(dataSource)
            jdbc.execute("CREATE TABLE dispatch_claim (id BIGINT PRIMARY KEY, dm_status VARCHAR(16))")
            jdbc.execute("CREATE TABLE nudge_claim (id BIGINT PRIMARY KEY, nudged BOOLEAN)")
            val transactionManager = createH2TransactionManager(dataSource = dataSource)
            val routineUid = UUID.randomUUID()
            val routine = createRoutineDto(routineUid = routineUid, name = "Daily Standup", routineTimezone = seoul)

            fun dispatchStatus(id: Long): String =
                jdbc.queryForObject("SELECT dm_status FROM dispatch_claim WHERE id = ?", String::class.java, id)!!

            fun nudged(id: Long): Boolean =
                jdbc.queryForObject("SELECT nudged FROM nudge_claim WHERE id = ?", Boolean::class.java, id)!!

            fun claimingRepo(dispatchId: Long, sessionId: Long): StandupRepository {
                jdbc.update("INSERT INTO dispatch_claim (id, dm_status) VALUES (?, 'PENDING')", dispatchId)
                jdbc.update("INSERT INTO nudge_claim (id, nudged) VALUES (?, FALSE)", sessionId)
                val repo = mockk<StandupRepository>()
                every { repo.resetStuckDispatches(olderThan = any(), now = any()) } returns 0
                every { repo.findPendingDispatchesBefore(before = any(), limit = any()) } returns
                    listOf(
                        ReadyDispatch(
                            dispatch =
                                createSessionDispatchDto(
                                    id = dispatchId,
                                    userId = "U_A",
                                    dmTriggerAt = nowInstant,
                                ),
                            sessionUid = UUID.randomUUID(),
                            sessionDate = today,
                            cutoffAt = nowInstant.plusSeconds(3_600L),
                            sessionStatus = SessionStatus.COLLECTING,
                            summaryMessageTs = null,
                            routineUid = routineUid,
                        ),
                    )
                val candidate =
                    createNudgeCandidateSession(
                        sessionId = sessionId,
                        routineUid = routineUid,
                        cutoffAt = nowInstant.plusSeconds(600L),
                        sentMemberIds = setOf("U_A"),
                    )
                every { repo.findCollectingSessionsForNudge(now = any(), nudgeWindowEnd = any()) } returns
                    listOf(candidate)
                every { repo.findLockedNudgeRecipients(sessionUid = candidate.sessionUid) } returns candidate
                every { repo.listActiveRoutines() } returns listOf(routine)
                every { repo.claimDispatch(dispatchId = dispatchId, claimToken = any(), now = any()) } answers {
                    jdbc.update(
                        "UPDATE dispatch_claim SET dm_status = 'SENDING' WHERE id = ? AND dm_status = 'PENDING'",
                        dispatchId,
                    ) == 1
                }
                every { repo.markDispatchSent(dispatchId = dispatchId, claimToken = any(), sentAt = any()) } answers {
                    jdbc.update(
                        "UPDATE dispatch_claim SET dm_status = 'SENT' WHERE id = ? AND dm_status = 'SENDING'",
                        dispatchId,
                    ) == 1
                }
                every { repo.recordDispatchFailure(dispatchId = dispatchId, reason = any(), now = any()) } returns true
                every { repo.claimNudge(sessionId = sessionId) } answers {
                    jdbc.update("UPDATE nudge_claim SET nudged = TRUE WHERE id = ? AND nudged = FALSE", sessionId) == 1
                }
                return repo
            }

            fun serviceOf(repo: StandupRepository, outboxRepo: MessageOutboxRepository) =
                StandupSchedulingService(
                    standupRepository = repo,
                    outboxRepository = outboxRepo,
                    outboundMessagePort = stubPort(),
                    applicationEventPublisher = stubEventPublisher(),
                    transactionManager = transactionManager,
                    clock = clock,
                    appConfig = AppConfig(),
                )

            `when`("the outbox write fails after both claims were taken") {
                val outboxRepo = mockk<MessageOutboxRepository>()
                every { outboxRepo.save(any()) } throws IllegalStateException("connection timeout")
                val service = serviceOf(repo = claimingRepo(dispatchId = 1L, sessionId = 1L), outboxRepo = outboxRepo)

                service.sendPendingDispatches()
                service.nudgeNonResponders()

                then("both claims roll back: the dispatch stays PENDING and the session un-nudged for the next tick") {
                    dispatchStatus(id = 1L) shouldBe "PENDING"
                    nudged(id = 1L) shouldBe false
                }
            }

            `when`("the outbox write succeeds") {
                val outboxRepo = mockk<MessageOutboxRepository>()
                every { outboxRepo.save(any()) } answers { firstArg() }
                val service = serviceOf(repo = claimingRepo(dispatchId = 2L, sessionId = 2L), outboxRepo = outboxRepo)

                service.sendPendingDispatches()
                service.nudgeNonResponders()

                then("both claims commit together with their outbox rows") {
                    dispatchStatus(id = 2L) shouldBe "SENT"
                    nudged(id = 2L) shouldBe true
                    verify(exactly = 2) { outboxRepo.save(any()) }
                }
            }
        }

        given("detectCutoffs") {
            `when`("a COLLECTING session is past its cutoff") {
                val repo = mockk<StandupRepository>()
                val publisher = mockk<ApplicationEventPublisher>(relaxed = true)
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = mockk(relaxed = true),
                        outboundMessagePort = stubPort(),
                        transactionManager = stubTransactionManager(),
                        applicationEventPublisher = publisher,
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val sessionUid = UUID.randomUUID()
                val routineUid = UUID.randomUUID()
                every { repo.findCollectingSessionsPastCutoff(before = any()) } returns
                    listOf(
                        createStandupSessionDto(
                            sessionId = 9L,
                            sessionUid = sessionUid,
                            routineUid = routineUid,
                            sessionDate = LocalDate.of(2026, 5, 4),
                        ),
                    )

                service.detectCutoffs()

                then("a StandupCutoffEvent is published for the summary service") {
                    verify(exactly = 1) { repo.findCollectingSessionsPastCutoff(before = any()) }
                    verify(exactly = 1) {
                        publisher.publishEvent(
                            StandupCutoffEvent(
                                sessionId = 9L,
                                sessionUid = sessionUid,
                                routineUid = routineUid,
                                sessionDate = LocalDate.of(2026, 5, 4),
                            ),
                        )
                    }
                }
            }

            `when`("the synchronous summary listener throws for the first of two sessions") {
                val repo = mockk<StandupRepository>()
                val publisher = mockk<ApplicationEventPublisher>()
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = mockk(relaxed = true),
                        outboundMessagePort = stubPort(),
                        transactionManager = stubTransactionManager(),
                        applicationEventPublisher = publisher,
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val broken = createStandupSessionDto(sessionId = 1L)
                val healthy = createStandupSessionDto(sessionId = 2L)
                every { repo.findCollectingSessionsPastCutoff(before = any()) } returns listOf(broken, healthy)
                every { publisher.publishEvent(any<Any>()) } just Runs
                every { publisher.publishEvent(match<Any> { (it as StandupCutoffEvent).sessionId == 1L }) } throws
                    IllegalStateException("routine row missing")

                then("the failure is contained and the next session is still summarized") {
                    shouldNotThrowAny { service.detectCutoffs() }
                    verify(exactly = 1) {
                        publisher.publishEvent(match<Any> { (it as StandupCutoffEvent).sessionId == 2L })
                    }
                }
            }
        }

        given("nudgeNonResponders") {
            val routineUid = UUID.randomUUID()
            val routine =
                createRoutineDto(
                    routineUid = routineUid,
                    name = "Daily Standup",
                    routineTimezone = seoul,
                )

            `when`("a session in the nudge window has two non-responders") {
                val repo = mockk<StandupRepository>()
                val outboxRepo = mockk<MessageOutboxRepository>()
                val port = stubPort()
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = outboxRepo,
                        outboundMessagePort = port,
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val candidate =
                    createNudgeCandidateSession(
                        sessionId = 7L,
                        routineUid = routineUid,
                        cutoffAt = nowInstant.plusSeconds(600L),
                        sentMemberIds = setOf("U_A", "U_B", "U_C"),
                        answeredUserIds = setOf("U_C"),
                    )

                every {
                    repo.findCollectingSessionsForNudge(now = any(), nudgeWindowEnd = any())
                } returns listOf(candidate)
                every { repo.listActiveRoutines() } returns listOf(routine)
                every { repo.claimNudge(sessionId = 7L) } returns true
                every { repo.findLockedNudgeRecipients(sessionUid = candidate.sessionUid) } returns candidate
                every { outboxRepo.save(any()) } answers { firstArg() }

                service.nudgeNonResponders()

                then("the nudge is claimed once and one outbox row is saved per non-responder") {
                    verify(exactly = 1) { repo.claimNudge(sessionId = 7L) }
                    verify(exactly = 2) { outboxRepo.save(any()) }
                }

                then("each non-responder is enqueued a STANDUP_PROMPT nudge ChannelMessage to their own channel") {
                    listOf("U_A", "U_B").forEach { userId ->
                        verify(exactly = 1) {
                            port.toRow(
                                message =
                                    OutboundMessage.ChannelMessage(
                                        target = ConversationTarget(id = userId),
                                        content =
                                            MessageContent.Text(
                                                headline = "Standup reminder",
                                                markdown =
                                                    "⏰ Standup for *Daily Standup* closes at 12:10 — " +
                                                        "you haven't responded yet. " +
                                                        "Tap the *Fill in standup* button in your DM.",
                                            ),
                                        detailType = CommandDetailType.STANDUP_PROMPT,
                                    ),
                                basicInfo = match { it.publisherId == userId && it.channel == userId },
                            )
                        }
                    }
                }
            }

            `when`("one member skipped, one answered after skipping, and two neither answered nor skipped") {
                val repo = mockk<StandupRepository>()
                val outboxRepo = mockk<MessageOutboxRepository>()
                val port = stubPort()
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = outboxRepo,
                        outboundMessagePort = port,
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val candidate =
                    createNudgeCandidateSession(
                        sessionId = 10L,
                        routineUid = routineUid,
                        cutoffAt = nowInstant.plusSeconds(600L),
                        sentMemberIds = setOf("U_A", "U_SKIP", "U_BOTH", "U_D"),
                        answeredUserIds = setOf("U_BOTH"),
                        skippedUserIds = setOf("U_SKIP", "U_BOTH"),
                    )

                every {
                    repo.findCollectingSessionsForNudge(now = any(), nudgeWindowEnd = any())
                } returns listOf(candidate)
                every { repo.listActiveRoutines() } returns listOf(routine)
                every { repo.claimNudge(sessionId = 10L) } returns true
                every { repo.findLockedNudgeRecipients(sessionUid = candidate.sessionUid) } returns candidate
                every { outboxRepo.save(any()) } answers { firstArg() }

                service.nudgeNonResponders()

                then("only the two members who neither answered nor skipped are nudged") {
                    verify(exactly = 1) { repo.claimNudge(sessionId = 10L) }
                    verify(exactly = 2) { outboxRepo.save(any()) }
                    listOf("U_A", "U_D").forEach { userId ->
                        verify(exactly = 1) {
                            port.toRow(message = any(), basicInfo = match { it.channel == userId })
                        }
                    }
                    listOf("U_SKIP", "U_BOTH").forEach { userId ->
                        verify(exactly = 0) {
                            port.toRow(message = any(), basicInfo = match { it.channel == userId })
                        }
                    }
                }
            }

            `when`("one member answers and another skips between the nudge read and the claim") {
                val repo = mockk<StandupRepository>()
                val outboxRepo = mockk<MessageOutboxRepository>()
                val port = stubPort()
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = outboxRepo,
                        outboundMessagePort = port,
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val snapshot =
                    createNudgeCandidateSession(
                        sessionId = 12L,
                        routineUid = routineUid,
                        cutoffAt = nowInstant.plusSeconds(600L),
                        sentMemberIds = setOf("U_A", "U_B", "U_C"),
                    )

                every {
                    repo.findCollectingSessionsForNudge(now = any(), nudgeWindowEnd = any())
                } returns listOf(snapshot)
                every { repo.listActiveRoutines() } returns listOf(routine)
                every { repo.claimNudge(sessionId = 12L) } returns true
                every { repo.findLockedNudgeRecipients(sessionUid = snapshot.sessionUid) } returns
                    snapshot.copy(answeredUserIds = setOf("U_A"), skippedUserIds = setOf("U_C"))
                every { outboxRepo.save(any()) } answers { firstArg() }

                service.nudgeNonResponders()

                then("the recipients are re-read under the claim's lock and only the member still owing is nudged") {
                    verifyOrder {
                        repo.claimNudge(sessionId = 12L)
                        repo.findLockedNudgeRecipients(sessionUid = snapshot.sessionUid)
                        outboxRepo.save(any())
                    }
                    verify(exactly = 1) { outboxRepo.save(any()) }
                    verify(exactly = 1) { port.toRow(message = any(), basicInfo = match { it.channel == "U_B" }) }
                    listOf("U_A", "U_C").forEach { userId ->
                        verify(exactly = 0) {
                            port.toRow(message = any(), basicInfo = match { it.channel == userId })
                        }
                    }
                }
            }

            `when`("every member the read saw as silent has answered or skipped once the claim holds the lock") {
                val repo = mockk<StandupRepository>()
                val outboxRepo = mockk<MessageOutboxRepository>()
                val status = mockk<TransactionStatus>(relaxed = true)
                val transactionManager = stubTransactionManager(status = status)
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = outboxRepo,
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = transactionManager,
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val snapshot =
                    createNudgeCandidateSession(
                        sessionId = 13L,
                        routineUid = routineUid,
                        cutoffAt = nowInstant.plusSeconds(600L),
                        sentMemberIds = setOf("U_A", "U_B"),
                    )

                every {
                    repo.findCollectingSessionsForNudge(now = any(), nudgeWindowEnd = any())
                } returns listOf(snapshot)
                every { repo.listActiveRoutines() } returns listOf(routine)
                every { repo.claimNudge(sessionId = 13L) } returns true
                every { repo.findLockedNudgeRecipients(sessionUid = snapshot.sessionUid) } returns
                    snapshot.copy(answeredUserIds = setOf("U_A"), skippedUserIds = setOf("U_B"))

                val infos =
                    captureLogs(loggerName = StandupSchedulingService::class.java.name) {
                        service.nudgeNonResponders()
                    }.messagesAt(level = Level.INFO)

                then("the claim is committed, nothing is enqueued, and an INFO line records it") {
                    verify(exactly = 1) { repo.claimNudge(sessionId = 13L) }
                    verify(exactly = 0) { outboxRepo.save(any()) }
                    verify(exactly = 1) { transactionManager.commit(status) }
                    verify(exactly = 0) { status.setRollbackOnly() }
                    infos shouldBe
                        listOf(
                            "Standup nudge claimed with no non-responder left under the session lock: " +
                                "sessionUid=${snapshot.sessionUid} routineUid=$routineUid",
                        )
                }
            }

            `when`("every member who received the prompt skipped it") {
                val repo = mockk<StandupRepository>()
                val outboxRepo = mockk<MessageOutboxRepository>(relaxed = true)
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = outboxRepo,
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val candidate =
                    createNudgeCandidateSession(
                        sessionId = 11L,
                        routineUid = routineUid,
                        cutoffAt = nowInstant.plusSeconds(600L),
                        sentMemberIds = setOf("U_A", "U_B"),
                        answeredUserIds = emptySet(),
                        skippedUserIds = setOf("U_A", "U_B"),
                    )

                every {
                    repo.findCollectingSessionsForNudge(now = any(), nudgeWindowEnd = any())
                } returns listOf(candidate)
                every { repo.listActiveRoutines() } returns listOf(routine)

                service.nudgeNonResponders()

                then("the nudge is NOT claimed and no DM is sent") {
                    verify(exactly = 0) { repo.claimNudge(sessionId = any()) }
                    verify(exactly = 0) { outboxRepo.save(any()) }
                }
            }

            `when`("every member who received the prompt has answered") {
                val repo = mockk<StandupRepository>()
                val outboxRepo = mockk<MessageOutboxRepository>(relaxed = true)
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = outboxRepo,
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val candidate =
                    createNudgeCandidateSession(
                        sessionId = 8L,
                        routineUid = routineUid,
                        cutoffAt = nowInstant.plusSeconds(600L),
                        sentMemberIds = setOf("U_A", "U_B"),
                        answeredUserIds = setOf("U_A", "U_B"),
                    )

                every {
                    repo.findCollectingSessionsForNudge(now = any(), nudgeWindowEnd = any())
                } returns listOf(candidate)
                every { repo.listActiveRoutines() } returns listOf(routine)

                service.nudgeNonResponders()

                then("the nudge is NOT claimed and no DM is sent — nudged_at stays NULL") {
                    verify(exactly = 0) { repo.claimNudge(sessionId = any()) }
                    verify(exactly = 0) { outboxRepo.save(any()) }
                }
            }

            `when`("the claim is lost (already nudged by another tick)") {
                val repo = mockk<StandupRepository>()
                val outboxRepo = mockk<MessageOutboxRepository>(relaxed = true)
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = outboxRepo,
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig = AppConfig(),
                    )
                val candidate =
                    createNudgeCandidateSession(
                        sessionId = 9L,
                        routineUid = routineUid,
                        cutoffAt = nowInstant.plusSeconds(600L),
                        sentMemberIds = setOf("U_A"),
                        answeredUserIds = emptySet(),
                    )

                every {
                    repo.findCollectingSessionsForNudge(now = any(), nudgeWindowEnd = any())
                } returns listOf(candidate)
                every { repo.listActiveRoutines() } returns listOf(routine)
                every { repo.claimNudge(sessionId = 9L) } returns false

                service.nudgeNonResponders()

                then("no DM is sent — the winning tick owns the reminder") {
                    verify(exactly = 1) { repo.claimNudge(sessionId = 9L) }
                    verify(exactly = 0) { outboxRepo.save(any()) }
                }
            }

            `when`("the nudge offset is disabled (<= 0)") {
                val repo = mockk<StandupRepository>()
                val outboxRepo = mockk<MessageOutboxRepository>(relaxed = true)
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = outboxRepo,
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig =
                            AppConfig(standup = AppConfig.Standup(nudge = AppConfig.Standup.Nudge(offsetMinutes = 0L))),
                    )

                service.nudgeNonResponders()

                then("the phase short-circuits with zero repository work") {
                    verify(exactly = 0) { repo.findCollectingSessionsForNudge(now = any(), nudgeWindowEnd = any()) }
                    verify(exactly = 0) { repo.claimNudge(sessionId = any()) }
                    verify(exactly = 0) { outboxRepo.save(any()) }
                }
            }

            `when`("the selection window is computed from now + nudgeOffset") {
                val repo = mockk<StandupRepository>()
                val outboxRepo = mockk<MessageOutboxRepository>(relaxed = true)
                val service =
                    StandupSchedulingService(
                        standupRepository = repo,
                        outboxRepository = outboxRepo,
                        outboundMessagePort = stubPort(),
                        applicationEventPublisher = stubEventPublisher(),
                        transactionManager = stubTransactionManager(),
                        clock = clock,
                        appConfig =
                            AppConfig(
                                standup = AppConfig.Standup(nudge = AppConfig.Standup.Nudge(offsetMinutes = 30L)),
                            ),
                    )
                val passedNow = slot<java.time.Instant>()
                val passedWindowEnd = slot<java.time.Instant>()
                every {
                    repo.findCollectingSessionsForNudge(
                        now = capture(passedNow),
                        nudgeWindowEnd = capture(passedWindowEnd),
                    )
                } returns emptyList()

                service.nudgeNonResponders()

                then("the window is [now, now + 30m] so a cutoff beyond it is excluded by the query") {
                    passedNow.captured shouldBe nowInstant
                    passedWindowEnd.captured shouldBe nowInstant.plus(Duration.ofMinutes(30L))
                }
            }
        }
    })
