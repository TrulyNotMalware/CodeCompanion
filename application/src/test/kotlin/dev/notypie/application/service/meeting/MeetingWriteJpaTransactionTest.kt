package dev.notypie.application.service.meeting

import dev.notypie.application.service.calendar.MeetingCalendarMirror
import dev.notypie.application.service.calendar.MeetingCalendarMirrorService
import dev.notypie.application.service.calendar.NoopMeetingCalendarMirror
import dev.notypie.domain.command.authorization.UserRole
import dev.notypie.domain.command.createCommandBasicInfo
import dev.notypie.domain.command.entity.InteractionCommand
import dev.notypie.domain.command.entity.event.RescheduleMeetingEvent
import dev.notypie.domain.command.intent.CommandIntent
import dev.notypie.domain.command.outbound.ConversationTarget
import dev.notypie.domain.command.outbound.MessageContent
import dev.notypie.domain.command.outbound.OutboundMessage
import dev.notypie.domain.command.outbound.ResponseReplaceHandle
import dev.notypie.domain.meet.createAddParticipantEvent
import dev.notypie.domain.meet.createCancelMeetingEvent
import dev.notypie.domain.meet.createMeeting
import dev.notypie.domain.meet.createRemoveParticipantEvent
import dev.notypie.domain.meet.createRequestMeetingContextResult
import dev.notypie.domain.meet.createRescheduleMeetingEvent
import dev.notypie.domain.meet.dto.MeetingDto
import dev.notypie.impl.command.SlackIntentResolver
import dev.notypie.impl.command.SlackInteractionRequestParser
import dev.notypie.impl.command.StateValueEntry
import dev.notypie.impl.command.createRoutingOnlyViewSubmissionJson
import dev.notypie.impl.command.createSlackOutboundStager
import dev.notypie.impl.command.datepickerStateJson
import dev.notypie.impl.command.inputBlockStateValuesJson
import dev.notypie.impl.command.plainTextInputStateJson
import dev.notypie.impl.command.timepickerStateJson
import dev.notypie.impl.command.toInboundCommand
import dev.notypie.repository.calendar.GoogleCalendarConnectionRepository
import dev.notypie.repository.calendar.schema.CalendarSyncStatus
import dev.notypie.repository.createSnapshotIsolationFailure
import dev.notypie.repository.meeting.AgendaDispatchRepositoryImpl
import dev.notypie.repository.meeting.MeetingRepository
import dev.notypie.repository.meeting.RescheduleResult
import dev.notypie.repository.meeting.schema.MeetingSchema
import dev.notypie.schema.createMeetingSchema
import dev.notypie.schema.createMeetingSchemaWithParticipant
import dev.notypie.templates.RescheduleMeetingModalIds
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID

class MeetingWriteJpaTransactionTest :
    BehaviorSpec({
        val store = createH2MeetingJpaStore()
        val calendarStore = createH2MeetingJpaStore(mariaDbMode = true)
        afterSpec {
            store.close()
            calendarStore.close()
        }

        val publisher = CommitRecordingEventPublisher()
        val clock = createFixedClock(now = LocalDateTime.of(2026, 6, 30, 12, 0))
        val stager = createSlackOutboundStager(clock = clock)
        val host = "U_HOST_JPA"

        fun rescheduleService(
            meetingRepository: MeetingRepository = store.meetingRepository,
            calendarMirror: MeetingCalendarMirror = NoopMeetingCalendarMirror,
        ) = MeetingRescheduleService(
            meetingRepository = meetingRepository,
            reminderRepository = store.reminderRepository,
            outboundStager = stager,
            eventPublisher = publisher,
            transactionManager = store.transactionManager,
            clock = clock,
            calendarMirror = calendarMirror,
        )

        val meetingService =
            MeetingServiceImpl(
                meetingRepository = store.meetingRepository,
                commandExecutor = mockk(),
                outboundStager = stager,
                eventPublisher = publisher,
                transactionManager = store.transactionManager,
                calendarMirror = NoopMeetingCalendarMirror,
                clock = clock,
            )

        fun interaction(action: () -> Unit) {
            publisher.committedMessages.clear()
            TransactionTemplate(store.transactionManager).executeWithoutResult { action() }
        }

        fun persistMeeting(startAt: LocalDateTime, endAt: LocalDateTime? = null): MeetingSchema =
            store.inNewTransaction {
                store.jpaMeetingRepository.save(
                    createMeetingSchemaWithParticipant(
                        publisherId = host,
                        participantUserId = "U_GUEST",
                        startAt = startAt,
                        endAt = endAt,
                    ),
                )
            }

        fun reload(meetingUid: UUID): MeetingSchema =
            store.inNewTransaction {
                checkNotNull(store.jpaMeetingRepository.findMeetingByUidWithParticipants(meetingUid = meetingUid))
            }

        fun armReminder(meetingId: Long) =
            store.reminderRepository.ensureReminder(
                meetingId = meetingId,
                offsetMinutes = 10,
                scheduledAt = Instant.parse("2026-07-01T00:00:00Z"),
                startAt = LocalDateTime.of(2026, 7, 1, 10, 0),
                now = clock.instant(),
            )

        fun reminderArmed(meetingId: Long): Boolean =
            store.inNewTransaction {
                store.reminderRepository.reminderExists(meetingId = meetingId, offsetMinutes = 10)
            }

        given("a reschedule submission that is resubmitted after it already committed") {
            val meeting = persistMeeting(startAt = LocalDateTime.of(2026, 7, 1, 10, 0))
            val basicInfo = createCommandBasicInfo()
            val event =
                createRescheduleMeetingEvent(
                    meetingUid = meeting.meetingUid,
                    requesterId = host,
                    newStartAt = LocalDateTime.of(2026, 7, 2, 10, 0),
                    responseBasicInfo = basicInfo,
                )
            armReminder(meetingId = meeting.id)

            `when`("the first submission commits") {
                interaction { rescheduleService().rescheduleMeeting(event = event) }

                then("the meeting moves, its reminders are dropped and the guest gets one DM") {
                    publisher.committedEphemeralMarkdowns shouldBe listOf("Meeting rescheduled to 2026-07-02 10:00.")
                    publisher.committedMessages.filterIsInstance<OutboundMessage.ChannelMessage>().map {
                        it.target.id
                    } shouldBe listOf("U_GUEST")
                    reminderArmed(meetingId = meeting.id) shouldBe false
                    reload(meetingUid = meeting.meetingUid).version shouldBe 1L
                }
            }

            `when`("the host resubmits the same time") {
                armReminder(meetingId = meeting.id)
                interaction { rescheduleService().rescheduleMeeting(event = event) }

                then("only a neutral reply is sent: no DM, no reminder change, no version bump") {
                    publisher.committedEphemeralMarkdowns shouldBe
                        listOf("The meeting is already scheduled for 2026-07-02 10:00. Nothing was changed.")
                    publisher.committedMessages.filterIsInstance<OutboundMessage.ChannelMessage>().size shouldBe 0
                    reminderArmed(meetingId = meeting.id) shouldBe true
                    reload(meetingUid = meeting.meetingUid).version shouldBe 1L
                }
            }
        }

        given("a cancel submission that is resubmitted after it already committed") {
            val meeting = persistMeeting(startAt = LocalDateTime.now().plusDays(1L))
            val event = createCancelMeetingEvent(meetingUid = meeting.meetingUid, requesterId = host)

            `when`("the host submits it twice") {
                interaction { meetingService.cancelMeeting(event = event) }
                val first = publisher.committedEphemeralMarkdowns
                interaction { meetingService.cancelMeeting(event = event) }
                val second = publisher.committedEphemeralMarkdowns

                then("the second one only answers the host and leaves the version alone") {
                    first shouldBe listOf("Meeting canceled.")
                    second shouldBe listOf("Meeting was already canceled, or you are not the host.")
                    reload(meetingUid = meeting.meetingUid).version shouldBe 1L
                }
            }
        }

        given("a cancel whose calendar mirror hook fails") {
            val meeting = persistMeeting(startAt = LocalDateTime.now().plusDays(1L))
            val hookSawTransaction = mutableListOf<Boolean>()
            val failingMirror =
                object : MeetingCalendarMirror by NoopMeetingCalendarMirror {
                    override fun onMeetingCanceled(meetingUid: UUID) {
                        hookSawTransaction.add(TransactionSynchronizationManager.isActualTransactionActive())
                        error("calendar queue unavailable")
                    }
                }
            val hookedService =
                MeetingServiceImpl(
                    meetingRepository = store.meetingRepository,
                    commandExecutor = mockk(),
                    outboundStager = stager,
                    eventPublisher = publisher,
                    transactionManager = store.transactionManager,
                    calendarMirror = failingMirror,
                    clock = clock,
                )

            `when`("the host cancels") {
                interaction {
                    hookedService.cancelMeeting(
                        event = createCancelMeetingEvent(meetingUid = meeting.meetingUid, requesterId = host),
                    )
                }

                then("the hook ran inside the write transaction, so its failure rolled the cancel back") {
                    hookSawTransaction shouldBe listOf(true)
                    val reloaded = reload(meetingUid = meeting.meetingUid)
                    reloaded.isCanceled shouldBe false
                    reloaded.version shouldBe 0L
                    publisher.committedEphemeralMarkdowns shouldBe
                        listOf("Failed to cancel the meeting. Please try again later.")
                }
            }
        }

        given("a host who renames a meeting whose reminder is already armed") {
            val startAt = LocalDateTime.of(2026, 7, 1, 10, 0)
            val meeting = persistMeeting(startAt = startAt)
            armReminder(meetingId = meeting.id)

            `when`("only the title is edited") {
                interaction {
                    rescheduleService().rescheduleMeeting(
                        event =
                            createRescheduleMeetingEvent(
                                meetingUid = meeting.meetingUid,
                                requesterId = host,
                                newStartAt = startAt,
                                newTitle = "Design sync",
                            ),
                    )
                }

                then("the reminder stays armed and is sent under the new title") {
                    reminderArmed(meetingId = meeting.id) shouldBe true
                    store.reminderRepository
                        .findDueBefore(before = Instant.parse("2026-07-01T00:00:01Z"), limit = 10)
                        .single { it.meetingId == meeting.id }
                        .meetingTitle shouldBe "Design sync"
                }
            }
        }

        given("a host who changes only the start of a 90-minute meeting in the edit modal") {
            val startAt = LocalDateTime.of(2026, 7, 1, 10, 0)
            val meeting = persistMeeting(startAt = startAt, endAt = startAt.plusMinutes(90L))
            val stateEntries =
                listOf(
                    StateValueEntry(
                        blockId = RescheduleMeetingModalIds.TITLE_BLOCK_ID,
                        actionId = RescheduleMeetingModalIds.TITLE_ACTION_ID,
                        stateJson = plainTextInputStateJson(value = meeting.name),
                    ),
                    StateValueEntry(
                        blockId = RescheduleMeetingModalIds.DATE_BLOCK_ID,
                        actionId = RescheduleMeetingModalIds.DATE_ACTION_ID,
                        stateJson = datepickerStateJson(selectedDate = "2026-07-01"),
                    ),
                    StateValueEntry(
                        blockId = RescheduleMeetingModalIds.TIME_BLOCK_ID,
                        actionId = RescheduleMeetingModalIds.TIME_ACTION_ID,
                        stateJson = timepickerStateJson(selectedTime = "14:00"),
                    ),
                    StateValueEntry(
                        blockId = RescheduleMeetingModalIds.END_TIME_BLOCK_ID,
                        actionId = RescheduleMeetingModalIds.END_TIME_ACTION_ID,
                        stateJson = timepickerStateJson(selectedTime = null),
                    ),
                )

            `when`("the submission, with the end time left blank, runs from the Slack payload to the database") {
                val payload =
                    createRoutingOnlyViewSubmissionJson(
                        callbackId = RescheduleMeetingModalIds.CALLBACK_ID,
                        privateMetadata = "${meeting.meetingUid},MEETING_RESCHEDULE_SUBMIT,$host,C_ORIGIN",
                        stateValues = inputBlockStateValuesJson(entries = stateEntries),
                    )
                val command =
                    InteractionCommand(
                        appName = "meeting-write-test",
                        idempotencyKey = UUID.randomUUID(),
                        commandData =
                            SlackInteractionRequestParser().parseStringPayload(payload = payload).toInboundCommand(),
                        actorRole = UserRole.USER,
                        now = LocalDateTime.now(clock),
                    )
                command.handleEvent()
                val event =
                    SlackIntentResolver()
                        .resolveAll(
                            intents = command.drainIntents().filterIsInstance<CommandIntent>(),
                            basicInfo = createCommandBasicInfo(),
                        ).filterIsInstance<RescheduleMeetingEvent>()
                        .single()
                interaction { rescheduleService().rescheduleMeeting(event = event) }

                then("the meeting moves past its old end and is still 90 minutes long") {
                    val reloaded = reload(meetingUid = meeting.meetingUid)
                    reloaded.startAt shouldBe LocalDateTime.of(2026, 7, 1, 14, 0)
                    reloaded.endAt shouldBe LocalDateTime.of(2026, 7, 1, 15, 30)
                    reloaded.name shouldBe meeting.name
                    publisher.committedEphemeralMarkdowns shouldBe
                        listOf("Meeting rescheduled to 2026-07-01 14:00 ~ 2026-07-01 15:30.")
                }
            }
        }

        given("a reschedule whose calendar mirror hook fails") {
            val originalStart = LocalDateTime.of(2026, 7, 1, 10, 0)
            val meeting = persistMeeting(startAt = originalStart)
            armReminder(meetingId = meeting.id)
            val hookSawTransaction = mutableListOf<Boolean>()
            val failingMirror =
                object : MeetingCalendarMirror by NoopMeetingCalendarMirror {
                    override fun onMeetingRescheduled(meetingId: Long) {
                        hookSawTransaction.add(TransactionSynchronizationManager.isActualTransactionActive())
                        error("calendar queue unavailable")
                    }
                }

            `when`("the host reschedules") {
                interaction {
                    rescheduleService(calendarMirror = failingMirror).rescheduleMeeting(
                        event =
                            createRescheduleMeetingEvent(
                                meetingUid = meeting.meetingUid,
                                requesterId = host,
                                newStartAt = LocalDateTime.of(2026, 7, 2, 10, 0),
                            ),
                    )
                }

                then("the hook ran inside the write, so its failure rolled back the move and the reminder delete") {
                    hookSawTransaction shouldBe listOf(true)
                    val reloaded = reload(meetingUid = meeting.meetingUid)
                    reloaded.startAt shouldBe originalStart
                    reloaded.version shouldBe 0L
                    reminderArmed(meetingId = meeting.id) shouldBe true
                    publisher.committedEphemeralMarkdowns shouldBe
                        listOf("Failed to update the meeting. Please try again later.")
                    publisher.committedMessages.filterIsInstance<OutboundMessage.ChannelMessage>().size shouldBe 0
                }
            }
        }

        given("a cancel whose calendar mirror hook hits a write conflict once") {
            val meeting = persistMeeting(startAt = LocalDateTime.now().plusDays(1L))
            val hookSawTransaction = mutableListOf<Boolean>()
            val hookEntityManagers = mutableListOf<Any>()
            val conflictingOnceMirror =
                object : MeetingCalendarMirror by NoopMeetingCalendarMirror {
                    override fun onMeetingCanceled(meetingUid: UUID) {
                        hookSawTransaction.add(TransactionSynchronizationManager.isActualTransactionActive())
                        hookEntityManagers.add(store.currentEntityManager())
                        if (hookSawTransaction.size == 1) {
                            throw createSnapshotIsolationFailure(table = "meeting_calendar_event")
                        }
                    }
                }
            val hookedService =
                MeetingServiceImpl(
                    meetingRepository = store.meetingRepository,
                    commandExecutor = mockk(),
                    outboundStager = stager,
                    eventPublisher = publisher,
                    transactionManager = store.transactionManager,
                    calendarMirror = conflictingOnceMirror,
                    clock = clock,
                )

            `when`("the host cancels") {
                interaction {
                    hookedService.cancelMeeting(
                        event = createCancelMeetingEvent(meetingUid = meeting.meetingUid, requesterId = host),
                    )
                }

                then("the retry repeats the hook in a fresh transaction, and both calls ran inside one") {
                    hookSawTransaction shouldBe listOf(true, true)
                    hookEntityManagers[0] shouldNotBe hookEntityManagers[1]
                }

                then("only the retry's cancel and reply commit") {
                    val reloaded = reload(meetingUid = meeting.meetingUid)
                    reloaded.isCanceled shouldBe true
                    reloaded.version shouldBe 1L
                    publisher.committedEphemeralMarkdowns shouldBe listOf("Meeting canceled.")
                }
            }
        }

        given("a new meeting whose host has an active Google connection, with the real calendar mirror") {
            val connections =
                mockk<GoogleCalendarConnectionRepository> {
                    every { hasActiveConnection(userId = host) } returns true
                }
            val creatingService =
                MeetingServiceImpl(
                    meetingRepository = calendarStore.meetingRepository,
                    commandExecutor = mockk(),
                    outboundStager = stager,
                    eventPublisher = publisher,
                    transactionManager = calendarStore.transactionManager,
                    calendarMirror =
                        MeetingCalendarMirrorService(
                            queue = calendarStore.calendarEventRepository,
                            connections = connections,
                            meetings = calendarStore.meetingRepository,
                            clock = clock,
                        ),
                    clock = clock,
                )
            val result = createRequestMeetingContextResult(meeting = createMeeting(publisher = host))

            `when`("the meeting is persisted at the slash command's BEFORE_COMMIT") {
                TransactionTemplate(calendarStore.transactionManager).executeWithoutResult {
                    creatingService.createNewMeeting(event = result)
                }

                then("one PENDING queue row for the host points at the meeting inserted in that same transaction") {
                    val meetingId =
                        calendarStore.inNewTransaction {
                            checkNotNull(
                                calendarStore.jpaMeetingRepository.findIdByIdempotencyKey(
                                    idempotencyKey = result.idempotencyKey,
                                ),
                            )
                        }
                    val rows =
                        calendarStore.inNewTransaction {
                            calendarStore.jpaMeetingCalendarEventRepository.findAll().map { row ->
                                listOf(row.meeting.id, row.slackUserId, row.status, row.changeSeq)
                            }
                        }
                    rows shouldBe listOf(listOf(meetingId, host, CalendarSyncStatus.PENDING, 1L))
                }
            }
        }

        given("a host who removes a participant from an open /meetup list") {
            val startAt = LocalDateTime.now().plusDays(1L).withNano(0)
            val meeting = persistMeeting(startAt = startAt)
            val listHandle = ResponseReplaceHandle(raw = "https://hooks.slack.test/list")
            val calendarMirror = mockk<MeetingCalendarMirror>(relaxed = true)
            val removingService =
                MeetingServiceImpl(
                    meetingRepository = store.meetingRepository,
                    commandExecutor = mockk(),
                    outboundStager = stager,
                    eventPublisher = publisher,
                    transactionManager = store.transactionManager,
                    calendarMirror = calendarMirror,
                    clock = clock,
                )

            fun attendeesReadBySchedulers(): List<List<String>> {
                val from = startAt.minusHours(1L)
                val to = startAt.plusHours(1L)
                return store.inNewTransaction {
                    val reminderCandidates = store.reminderRepository.findActiveMeetingsInWindow(from = from, to = to)
                    val dueReminders =
                        store.reminderRepository.findDueBefore(
                            before = Instant.parse("2026-07-02T00:00:00Z"),
                            limit = 50,
                        )
                    val agenda =
                        AgendaDispatchRepositoryImpl(
                            jpaMeetingRepository = store.jpaMeetingRepository,
                            jpaAgendaDispatchRepository = mockk(),
                        ).findAttendingMeetingsForDay(from = from, to = to)
                    listOf(
                        reminderCandidates.single { it.meetingId == meeting.id }.attendingUserIds,
                        dueReminders.single { it.meetingId == meeting.id }.attendingUserIds,
                        agenda.single { it.meetingId == meeting.id }.attendingUserIds,
                    )
                }
            }

            `when`("the submission also names someone who is not on the meeting") {
                armReminder(meetingId = meeting.id)
                val attendeesBefore = attendeesReadBySchedulers()
                interaction {
                    removingService.removeParticipants(
                        event =
                            createRemoveParticipantEvent(
                                meetingUid = meeting.meetingUid,
                                requesterId = host,
                                participantUserIds = listOf("U_GUEST", "U_STRANGER"),
                                listHandle = listHandle,
                            ),
                    )
                }

                then("the list is replaced by a line naming the removed person and the meeting") {
                    val replacement =
                        publisher.committedMessages.filterIsInstance<OutboundMessage.ReplaceMessage>().single()
                    replacement.handle shouldBe listHandle
                    replacement.content shouldBe
                        MessageContent.Text(headline = null, markdown = "Removed <@U_GUEST> from *${meeting.name}*.")
                    (replacement.fallback?.content as MessageContent.Text).markdown shouldBe
                        "Removed <@U_GUEST> from the meeting."
                }

                then("only the removed person gets a direct message with the title and the start") {
                    val notice = publisher.committedMessages.filterIsInstance<OutboundMessage.ChannelMessage>().single()
                    notice.target shouldBe ConversationTarget(id = "U_GUEST")
                    (notice.content as MessageContent.Text).markdown shouldBe
                        "You were removed from *${meeting.name}* " +
                        "(${startAt.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))})."
                }

                then("the calendar mirror hears of that person alone") {
                    verify(exactly = 1) {
                        calendarMirror.onAttendanceChanged(
                            meetingIdempotencyKey = meeting.idempotencyKey,
                            userId = "U_GUEST",
                            attending = false,
                        )
                    }
                    confirmVerified(calendarMirror)
                }

                then("reminders, one already armed included, and the agenda no longer list the person") {
                    attendeesBefore shouldBe List(size = 3) { listOf("U_GUEST") }
                    attendeesReadBySchedulers() shouldBe List(size = 3) { emptyList() }
                }
            }
        }

        given("an add-participant submission that is resubmitted after it already committed") {
            val meeting = persistMeeting(startAt = LocalDateTime.now().plusDays(1L))
            val event =
                createAddParticipantEvent(
                    meetingUid = meeting.meetingUid,
                    requesterId = host,
                    participantUserIds = listOf("U_NEW"),
                )

            `when`("the host submits it twice") {
                interaction { meetingService.addParticipants(event = event) }
                val firstApprovals = publisher.committedMessages.filterIsInstance<OutboundMessage.Approval>().size
                interaction { meetingService.addParticipants(event = event) }

                then("the second one sends no approval request and does not bump the version") {
                    firstApprovals shouldBe 1
                    publisher.committedMessages.filterIsInstance<OutboundMessage.Approval>().size shouldBe 0
                    publisher.committedEphemeralMarkdowns shouldBe listOf("Those people are already on this meeting.")
                    reload(meetingUid = meeting.meetingUid).version shouldBe 1L
                }
            }
        }

        given("a reschedule whose first attempt read the meeting before a concurrent add committed") {
            val startAt = LocalDateTime.now().plusDays(1L).truncatedTo(ChronoUnit.MINUTES)
            val meeting = persistMeeting(startAt = startAt)
            val newStartAt = startAt.plusDays(1L)
            val attemptEntityManagers = mutableListOf<Any>()
            val racingRepository =
                object : MeetingRepository by store.meetingRepository {
                    override fun rescheduleMeeting(
                        meetingUid: UUID,
                        requesterId: String,
                        newStartAt: LocalDateTime,
                        newEndAt: LocalDateTime?,
                        newTitle: String?,
                    ): RescheduleResult {
                        attemptEntityManagers.add(store.currentEntityManager())
                        if (attemptEntityManagers.size == 1) {
                            store.jpaMeetingRepository.findMeetingByUidWithParticipants(meetingUid = meetingUid)
                            TransactionTemplate(store.transactionManager)
                                .apply { propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW }
                                .executeWithoutResult {
                                    store.meetingRepository.addParticipants(
                                        meetingUid = meetingUid,
                                        requesterId = host,
                                        participantUserIds = listOf("U_COMPETITOR"),
                                    )
                                }
                        }
                        return store.meetingRepository.rescheduleMeeting(
                            meetingUid = meetingUid,
                            requesterId = requesterId,
                            newStartAt = newStartAt,
                            newEndAt = newEndAt,
                            newTitle = newTitle,
                        )
                    }
                }
            val event =
                createRescheduleMeetingEvent(
                    meetingUid = meeting.meetingUid,
                    requesterId = host,
                    newStartAt = newStartAt,
                )
            lateinit var outerEntityManager: Any

            `when`("the write runs under JpaTransactionManager inside the interaction transaction") {
                interaction {
                    outerEntityManager = store.currentEntityManager()
                    store.jpaMeetingRepository.findMeetingByUidWithParticipants(meetingUid = meeting.meetingUid)
                    rescheduleService(meetingRepository = racingRepository).rescheduleMeeting(event = event)
                }

                then("each attempt gets its own persistence context, separate from the interaction's") {
                    attemptEntityManagers.size shouldBe 2
                    attemptEntityManagers[0] shouldNotBe attemptEntityManagers[1]
                    attemptEntityManagers.forEach { it shouldNotBe outerEntityManager }
                }

                then("the retry sees the concurrent add and applies the reschedule on top of it") {
                    val reloaded = reload(meetingUid = meeting.meetingUid)
                    reloaded.startAt shouldBe newStartAt
                    reloaded.participants.map { it.userId } shouldContainExactlyInAnyOrder
                        listOf("U_GUEST", "U_COMPETITOR")
                    reloaded.version shouldBe 2L
                }

                then("participants are DMed from the fresh state and the host gets one confirmation") {
                    publisher.committedMessages.filterIsInstance<OutboundMessage.ChannelMessage>().map {
                        it.target.id
                    } shouldContainExactlyInAnyOrder listOf("U_GUEST", "U_COMPETITOR")
                    publisher.committedEphemeralMarkdowns.size shouldBe 1
                }
            }
        }

        given("the V21 end_at repair lands between a cancel's read and its flush") {
            val startAt = LocalDateTime.now().plusDays(1L).truncatedTo(ChronoUnit.MINUTES)
            val meeting =
                store.inNewTransaction {
                    store.jpaMeetingRepository.save(
                        createMeetingSchema(publisherId = host, startAt = startAt, endAt = startAt.minusHours(1L)),
                    )
                }
            val repairSql =
                checkNotNull(javaClass.classLoader.getResource("db/migration/V21__fix_inverted_meeting_end_at.sql"))
                    .readText()
                    .lines()
                    .filterNot { it.trimStart().startsWith("--") }
                    .joinToString(separator = " ")
                    .trim()
                    .removeSuffix(";")
            var repaired = 0
            val racingRepository =
                object : MeetingRepository by store.meetingRepository {
                    override fun markMeetingCanceled(meetingUid: UUID, requesterId: String): MeetingDto? {
                        if (repaired == 0) {
                            store.jpaMeetingRepository.findMeetingByUidWithParticipants(meetingUid = meetingUid)
                            repaired =
                                checkNotNull(
                                    TransactionTemplate(store.transactionManager)
                                        .apply { propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW }
                                        .execute {
                                            store.currentEntityManager().createNativeQuery(repairSql).executeUpdate()
                                        },
                                )
                        }
                        return store.meetingRepository.markMeetingCanceled(
                            meetingUid = meetingUid,
                            requesterId = requesterId,
                        )
                    }
                }
            val cancelingService =
                MeetingServiceImpl(
                    meetingRepository = racingRepository,
                    commandExecutor = mockk(),
                    outboundStager = stager,
                    eventPublisher = publisher,
                    transactionManager = store.transactionManager,
                    calendarMirror = NoopMeetingCalendarMirror,
                    clock = clock,
                )

            `when`("the cancel flushes the entity it loaded before the repair") {
                interaction {
                    cancelingService.cancelMeeting(
                        event = createCancelMeetingEvent(meetingUid = meeting.meetingUid, requesterId = host),
                    )
                }

                then("the repair's version bump forces a retry, so the inverted end_at is not written back") {
                    repaired shouldBe 1
                    val reloaded = reload(meetingUid = meeting.meetingUid)
                    reloaded.isCanceled shouldBe true
                    reloaded.endAt.shouldBeNull()
                    reloaded.version shouldBe 2L
                    publisher.committedEphemeralMarkdowns shouldBe listOf("Meeting canceled.")
                }
            }
        }
    })
