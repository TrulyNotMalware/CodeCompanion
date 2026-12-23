package dev.notypie.application.service.meeting

import ch.qos.logback.classic.Level
import dev.notypie.application.service.calendar.MeetingCalendarMirror
import dev.notypie.application.service.calendar.NoopMeetingCalendarMirror
import dev.notypie.domain.command.createCommandBasicInfo
import dev.notypie.domain.command.dto.CommandBasicInfo
import dev.notypie.domain.command.entity.CommandDetailType
import dev.notypie.domain.command.entity.event.EventPublisher
import dev.notypie.domain.command.outbound.ConversationTarget
import dev.notypie.domain.command.outbound.MessageContent
import dev.notypie.domain.command.outbound.OutboundMessage
import dev.notypie.domain.command.outbound.OutboundMessageStager
import dev.notypie.domain.command.outbound.ResponseReplaceHandle
import dev.notypie.domain.command.outbound.UserRef
import dev.notypie.domain.meet.createMeetingDto
import dev.notypie.domain.meet.createMeetingParticipantDto
import dev.notypie.domain.meet.createRescheduleMeetingEvent
import dev.notypie.domain.meet.entity.Meeting
import dev.notypie.impl.command.createSlackOutboundStager
import dev.notypie.impl.command.event.MessageType
import dev.notypie.impl.command.event.createSendSlackMessageEvent
import dev.notypie.logging.captureLogs
import dev.notypie.logging.eventsAt
import dev.notypie.repository.meeting.MeetingReminderRepository
import dev.notypie.repository.meeting.MeetingRepository
import dev.notypie.repository.meeting.RescheduleResult
import dev.notypie.schema.createRescheduleUpdated
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.mockk.Called
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDateTime
import java.util.UUID

class MeetingRescheduleServiceTest :
    BehaviorSpec({
        val clock = createFixedClock(now = LocalDateTime.of(2026, 7, 1, 14, 29, 40))
        val meetingRepository = mockk<MeetingRepository>()
        val reminderRepository = mockk<MeetingReminderRepository>(relaxed = true)
        val stager = mockk<OutboundMessageStager>()
        val eventPublisher = mockk<EventPublisher>(relaxed = true)
        val calendarMirror = mockk<MeetingCalendarMirror>(relaxed = true)
        val service =
            MeetingRescheduleService(
                meetingRepository = meetingRepository,
                reminderRepository = reminderRepository,
                outboundStager = stager,
                eventPublisher = eventPublisher,
                transactionManager = createH2TransactionManager(),
                clock = clock,
                calendarMirror = calendarMirror,
            )

        given("rescheduleMeeting receives a RescheduleMeetingEvent") {
            val meetingUid = UUID.randomUUID()
            val requesterId = "U_HOST_LISTENER"
            val meetingId = 42L
            val newStartAt = LocalDateTime.of(2026, 7, 1, 14, 30)
            val basic = createCommandBasicInfo()
            val event =
                createRescheduleMeetingEvent(
                    meetingUid = meetingUid,
                    requesterId = requesterId,
                    newStartAt = newStartAt,
                    idempotencyKey = basic.idempotencyKey,
                    responseBasicInfo = basic,
                )
            val ephemeralEvent =
                createSendSlackMessageEvent(
                    commandDetailType = CommandDetailType.MEETING_RESCHEDULE_SUBMIT,
                    idempotencyKey = basic.idempotencyKey,
                    messageType = MessageType.EPHEMERAL_MESSAGE,
                )

            `when`("the repository confirms the reschedule succeeded") {
                every {
                    meetingRepository.rescheduleMeeting(
                        meetingUid = meetingUid,
                        requesterId = requesterId,
                        newStartAt = newStartAt,
                        newEndAt = null,
                        newTitle = null,
                    )
                } returns
                    createRescheduleUpdated(
                        meeting =
                            createMeetingDto(
                                meetingId = meetingId,
                                meetingUid = meetingUid,
                                creator = requesterId,
                                startAt = newStartAt,
                                participants =
                                    listOf(
                                        createMeetingParticipantDto(userId = "U_P1"),
                                        createMeetingParticipantDto(userId = "U_P2"),
                                    ),
                            ),
                    )
                every { stager.stage(message = any(), basicInfo = any()) } returns ephemeralEvent

                service.rescheduleMeeting(event = event)

                then("the meeting's reminders are cleared so the scheduler re-arms them") {
                    verify(exactly = 1) { reminderRepository.deleteByMeetingId(meetingId = meetingId) }
                }

                then("the calendar mirror is told the meeting moved, inside the write") {
                    verify(exactly = 1) { calendarMirror.onMeetingRescheduled(meetingId = meetingId) }
                }

                then("each participant gets their own DM, keyed to them under the event's app") {
                    listOf("U_P1", "U_P2").forEach { participant ->
                        verify(exactly = 1) {
                            stager.stage(
                                message =
                                    OutboundMessage.ChannelMessage(
                                        target = ConversationTarget(id = participant),
                                        content =
                                            MessageContent.Text(
                                                headline = "Meeting rescheduled",
                                                markdown =
                                                    "*Test Meeting* has been rescheduled to " +
                                                        "2026-07-01 14:30 ~ 2026-07-01 15:30.",
                                            ),
                                        detailType = CommandDetailType.MEETING_RESCHEDULE_SUBMIT,
                                    ),
                                basicInfo =
                                    match {
                                        it.publisherId == participant && it.channel == participant &&
                                            it.appId == basic.appId && it.idempotencyKey != basic.idempotencyKey
                                    },
                            )
                        }
                    }
                }

                then("nothing is posted to the meeting's channel") {
                    verify(exactly = 0) {
                        stager.stage(
                            message = match { it is OutboundMessage.ChannelMessage && it.target.id == basic.channel },
                            basicInfo = any(),
                        )
                    }
                }

                then("a success ephemeral is published to the requester") {
                    verify(exactly = 1) {
                        stager.stage(
                            message =
                                OutboundMessage.Ephemeral(
                                    target = ConversationTarget(id = basic.channel),
                                    recipient = UserRef(id = requesterId),
                                    content =
                                        MessageContent.Text(
                                            headline = null,
                                            markdown = "Meeting rescheduled to 2026-07-01 14:30 ~ 2026-07-01 15:30.",
                                        ),
                                    detailType = CommandDetailType.MEETING_RESCHEDULE_SUBMIT,
                                ),
                            basicInfo = basic,
                        )
                    }
                }
            }

            `when`("the first attempt loses an optimistic-lock race and the retry wins") {
                val transactionManager = createH2TransactionManager()
                val recordingPublisher = CommitRecordingEventPublisher()
                val localMeetingRepository = mockk<MeetingRepository>()
                val localReminderRepository = mockk<MeetingReminderRepository>(relaxed = true)
                val localService =
                    MeetingRescheduleService(
                        meetingRepository = localMeetingRepository,
                        reminderRepository = localReminderRepository,
                        outboundStager =
                            createSlackOutboundStager(),
                        eventPublisher = recordingPublisher,
                        transactionManager = transactionManager,
                        clock = clock,
                        calendarMirror = NoopMeetingCalendarMirror,
                    )
                every {
                    localMeetingRepository.rescheduleMeeting(
                        meetingUid = meetingUid,
                        requesterId = requesterId,
                        newStartAt = newStartAt,
                        newEndAt = null,
                        newTitle = null,
                    )
                } answers {
                    transactionManager.failInsideParticipatingTx(exception = createMeetingVersionConflict())
                } andThen
                    createRescheduleUpdated(
                        meeting =
                            createMeetingDto(
                                meetingId = meetingId,
                                meetingUid = meetingUid,
                                creator = requesterId,
                                startAt = newStartAt,
                            ),
                    )

                val escaped =
                    runCatching {
                        TransactionTemplate(transactionManager).executeWithoutResult {
                            localService.rescheduleMeeting(event = event)
                        }
                    }.exceptionOrNull()

                then("the retry's confirmation is committed and reminders are cleared once") {
                    escaped shouldBe null
                    recordingPublisher.committedEphemeralMarkdowns shouldBe
                        listOf("Meeting rescheduled to 2026-07-01 14:30 ~ 2026-07-01 15:30.")
                    verify(exactly = 1) { localReminderRepository.deleteByMeetingId(meetingId = meetingId) }
                }
            }

            `when`("the write conflicts after the participant DMs were staged and the retry wins") {
                val transactionManager = createH2TransactionManager()
                val recordingPublisher = CommitRecordingEventPublisher()
                val slackStager =
                    createSlackOutboundStager()
                var hostReplies = 0
                val conflictingOnFirstReply =
                    object : OutboundMessageStager by slackStager {
                        override fun stage(message: OutboundMessage, basicInfo: CommandBasicInfo) =
                            if (message is OutboundMessage.Ephemeral && ++hostReplies == 1) {
                                throw createMeetingVersionConflict()
                            } else {
                                slackStager.stage(message = message, basicInfo = basicInfo)
                            }
                    }
                val localMeetingRepository = mockk<MeetingRepository>()
                every {
                    localMeetingRepository.rescheduleMeeting(
                        meetingUid = meetingUid,
                        requesterId = requesterId,
                        newStartAt = newStartAt,
                        newEndAt = null,
                        newTitle = null,
                    )
                } returns
                    createRescheduleUpdated(
                        meeting =
                            createMeetingDto(
                                meetingId = meetingId,
                                meetingUid = meetingUid,
                                creator = requesterId,
                                startAt = newStartAt,
                                participants =
                                    listOf(
                                        createMeetingParticipantDto(userId = "U_P1"),
                                        createMeetingParticipantDto(userId = "U_P2"),
                                    ),
                            ),
                    )

                val escaped =
                    runCatching {
                        TransactionTemplate(transactionManager).executeWithoutResult {
                            MeetingRescheduleService(
                                meetingRepository = localMeetingRepository,
                                reminderRepository = mockk(relaxed = true),
                                outboundStager = conflictingOnFirstReply,
                                eventPublisher = recordingPublisher,
                                transactionManager = transactionManager,
                                clock = clock,
                                calendarMirror = NoopMeetingCalendarMirror,
                            ).rescheduleMeeting(event = event)
                        }
                    }.exceptionOrNull()

                then("the first attempt's DMs roll back with it, so each participant is sent exactly one") {
                    escaped shouldBe null
                    hostReplies shouldBe 2
                    recordingPublisher.committedMessages
                        .filterIsInstance<OutboundMessage.ChannelMessage>()
                        .map { it.target.id } shouldBe listOf("U_P1", "U_P2")
                    recordingPublisher.committedEphemeralMarkdowns shouldBe
                        listOf("Meeting rescheduled to 2026-07-01 14:30 ~ 2026-07-01 15:30.")
                }
            }

            `when`("the reschedule came from a /meetup list row's modal, so the event carries the list's handle") {
                val listHandle = ResponseReplaceHandle(raw = "https://hooks.slack.com/actions/T1/1/list")
                val listEvent =
                    createRescheduleMeetingEvent(
                        meetingUid = meetingUid,
                        requesterId = requesterId,
                        newStartAt = newStartAt,
                        responseBasicInfo = basic,
                        listHandle = listHandle,
                    )
                val transactionManager = createH2TransactionManager()
                val localMeetingRepository = mockk<MeetingRepository>()

                fun runWith(result: RescheduleResult): CommitRecordingEventPublisher {
                    every {
                        localMeetingRepository.rescheduleMeeting(
                            meetingUid = meetingUid,
                            requesterId = requesterId,
                            newStartAt = newStartAt,
                            newEndAt = null,
                            newTitle = null,
                        )
                    } returns result
                    val recordingPublisher = CommitRecordingEventPublisher()
                    TransactionTemplate(transactionManager).executeWithoutResult {
                        MeetingRescheduleService(
                            meetingRepository = localMeetingRepository,
                            reminderRepository = mockk(relaxed = true),
                            outboundStager =
                                createSlackOutboundStager(),
                            eventPublisher = recordingPublisher,
                            transactionManager = transactionManager,
                            clock = clock,
                            calendarMirror = NoopMeetingCalendarMirror,
                        ).rescheduleMeeting(event = listEvent)
                    }
                    return recordingPublisher
                }

                val updatedMeeting =
                    createMeetingDto(
                        meetingId = meetingId,
                        meetingUid = meetingUid,
                        creator = requesterId,
                        startAt = newStartAt,
                        title = "R&D <Sync>",
                        participants = listOf(createMeetingParticipantDto(userId = "U_P1")),
                    )
                val rescheduled = runWith(result = createRescheduleUpdated(meeting = updatedMeeting))
                val renamed =
                    runWith(
                        result =
                            createRescheduleUpdated(
                                meeting = updatedMeeting,
                                previousTitle = "<Old>",
                                previousStartAt = updatedMeeting.startAt,
                                previousEndAt = updatedMeeting.endAt,
                            ),
                    )
                val unchanged = runWith(result = RescheduleResult.Unchanged)

                then("a success replaces the list with the escaped one-line result instead of the host ephemeral") {
                    rescheduled.committedMessages.filterNot { it is OutboundMessage.ChannelMessage } shouldBe
                        listOf(
                            OutboundMessage.ReplaceMessage(
                                handle = listHandle,
                                content =
                                    MessageContent.Text(
                                        headline = null,
                                        markdown =
                                            "*R&amp;D &lt;Sync&gt;* rescheduled to " +
                                                "2026-07-01 14:30 ~ 2026-07-01 15:30.",
                                    ),
                                fallback =
                                    OutboundMessage.Ephemeral(
                                        target = ConversationTarget(id = basic.channel),
                                        recipient = UserRef(id = requesterId),
                                        content =
                                            MessageContent.Text(
                                                headline = null,
                                                markdown =
                                                    "Meeting rescheduled to " +
                                                        "2026-07-01 14:30 ~ 2026-07-01 15:30.",
                                            ),
                                        detailType = CommandDetailType.MEETING_RESCHEDULE_SUBMIT,
                                    ),
                            ),
                        )
                    rescheduled.committedMessages.filterIsInstance<OutboundMessage.ChannelMessage>().map {
                        it.target.id
                    } shouldBe listOf("U_P1")
                }

                then("a rename names the old title first and then the new one, both escaped") {
                    val replacement =
                        renamed.committedMessages.filterIsInstance<OutboundMessage.ReplaceMessage>().single()
                    replacement.content shouldBe
                        MessageContent.Text(
                            headline = null,
                            markdown = "*&lt;Old&gt;* renamed to *R&amp;D &lt;Sync&gt;*.",
                        )
                    replacement.fallback?.content shouldBe
                        MessageContent.Text(
                            headline = null,
                            markdown = "Meeting renamed to *R&amp;D &lt;Sync&gt;*.",
                        )
                }

                then("a time the meeting already has leaves the list and answers with the ephemeral") {
                    unchanged.committedMessages.filterIsInstance<OutboundMessage.ReplaceMessage>() shouldBe emptyList()
                    unchanged.committedEphemeralMarkdowns shouldBe
                        listOf("The meeting is already scheduled for 2026-07-01 14:30. Nothing was changed.")
                }
            }

            fun serviceCapturing(
                localMeetingRepository: MeetingRepository,
                localReminderRepository: MeetingReminderRepository,
                localStager: OutboundMessageStager,
                localMirror: MeetingCalendarMirror = NoopMeetingCalendarMirror,
            ) = MeetingRescheduleService(
                meetingRepository = localMeetingRepository,
                reminderRepository = localReminderRepository,
                outboundStager = localStager,
                eventPublisher = mockk(relaxed = true),
                transactionManager = createH2TransactionManager(),
                clock = clock,
                calendarMirror = localMirror,
            )

            `when`("the repository reports a no-op (non-host or canceled)") {
                val localMeetingRepository = mockk<MeetingRepository>()
                val localReminderRepository = mockk<MeetingReminderRepository>(relaxed = true)
                val localStager = mockk<OutboundMessageStager>()
                val localMirror = mockk<MeetingCalendarMirror>(relaxed = true)
                val capturedMessage = slot<OutboundMessage>()
                every {
                    localMeetingRepository.rescheduleMeeting(
                        meetingUid = meetingUid,
                        requesterId = requesterId,
                        newStartAt = newStartAt,
                        newEndAt = null,
                        newTitle = null,
                    )
                } returns RescheduleResult.NotAuthorized
                every {
                    localStager.stage(message = capture(capturedMessage), basicInfo = any())
                } returns ephemeralEvent

                serviceCapturing(
                    localMeetingRepository = localMeetingRepository,
                    localReminderRepository = localReminderRepository,
                    localStager = localStager,
                    localMirror = localMirror,
                ).rescheduleMeeting(event = event)

                then("a friendly non-host-or-canceled ephemeral is published instead of throwing") {
                    val ephemeral = capturedMessage.captured as OutboundMessage.Ephemeral
                    val body = (ephemeral.content as MessageContent.Text).markdown
                    body shouldBe "Meeting was canceled, or you are not the host."
                }

                then(
                    "reminders are NOT cleared, the calendar mirror is not touched and no participant DM is sent",
                ) {
                    verify(exactly = 0) { localReminderRepository.deleteByMeetingId(any()) }
                    verify(exactly = 0) { localMirror.onMeetingRescheduled(meetingId = any()) }
                    verify(exactly = 0) {
                        localStager.stage(
                            message = match { it is OutboundMessage.ChannelMessage },
                            basicInfo = any(),
                        )
                    }
                }
            }

            `when`("the meeting already starts at the requested time (a resubmitted reschedule)") {
                val localMeetingRepository = mockk<MeetingRepository>()
                val localReminderRepository = mockk<MeetingReminderRepository>(relaxed = true)
                val localStager = mockk<OutboundMessageStager>()
                val localMirror = mockk<MeetingCalendarMirror>(relaxed = true)
                val capturedMessage = slot<OutboundMessage>()
                every {
                    localMeetingRepository.rescheduleMeeting(
                        meetingUid = meetingUid,
                        requesterId = requesterId,
                        newStartAt = newStartAt,
                        newEndAt = null,
                        newTitle = null,
                    )
                } returns RescheduleResult.Unchanged
                every {
                    localStager.stage(message = capture(capturedMessage), basicInfo = any())
                } returns ephemeralEvent

                serviceCapturing(
                    localMeetingRepository = localMeetingRepository,
                    localReminderRepository = localReminderRepository,
                    localStager = localStager,
                    localMirror = localMirror,
                ).rescheduleMeeting(event = event)

                then("only a neutral ephemeral goes to the host: no notice and no reminder change") {
                    val ephemeral = capturedMessage.captured as OutboundMessage.Ephemeral
                    ephemeral.recipient shouldBe UserRef(id = requesterId)
                    (ephemeral.content as MessageContent.Text).markdown shouldBe
                        "The meeting is already scheduled for 2026-07-01 14:30. Nothing was changed."
                    verify(exactly = 1) { localStager.stage(message = any(), basicInfo = any()) }
                    verify(exactly = 0) { localReminderRepository.deleteByMeetingId(any()) }
                    verify(exactly = 0) { localMirror.onMeetingRescheduled(meetingId = any()) }
                }
            }

            `when`("the new start is not after the current minute") {
                val localMeetingRepository = mockk<MeetingRepository>()
                val localStager = mockk<OutboundMessageStager>()
                val capturedMessages = mutableListOf<OutboundMessage>()
                every {
                    localStager.stage(message = capture(capturedMessages), basicInfo = any())
                } returns ephemeralEvent
                val localService =
                    serviceCapturing(
                        localMeetingRepository = localMeetingRepository,
                        localReminderRepository = mockk(relaxed = true),
                        localStager = localStager,
                    )

                listOf(LocalDateTime.of(2026, 7, 1, 9, 0), LocalDateTime.of(2026, 7, 1, 14, 29)).forEach { start ->
                    localService.rescheduleMeeting(
                        event =
                            createRescheduleMeetingEvent(
                                meetingUid = meetingUid,
                                requesterId = requesterId,
                                newStartAt = start,
                                responseBasicInfo = basic,
                            ),
                    )
                }

                then("the host is told to pick a future time and the meeting is never touched") {
                    val ephemerals = capturedMessages.map { it as OutboundMessage.Ephemeral }
                    ephemerals.map { (it.content as MessageContent.Text).markdown } shouldBe
                        List(size = 2) { "Pick a future time. The meeting was not changed." }
                    ephemerals.map { it.recipient } shouldBe List(size = 2) { UserRef(id = requesterId) }
                    verify(exactly = 0) {
                        localMeetingRepository.rescheduleMeeting(
                            meetingUid = any(),
                            requesterId = any(),
                            newStartAt = any(),
                            newEndAt = any(),
                            newTitle = any(),
                        )
                    }
                }
            }

            fun applied(result: RescheduleResult.Updated, reminders: MeetingReminderRepository): List<OutboundMessage> {
                val staged = mutableListOf<OutboundMessage>()
                val localStager = mockk<OutboundMessageStager>()
                val localMeetingRepository = mockk<MeetingRepository>()
                every {
                    localMeetingRepository.rescheduleMeeting(
                        meetingUid = meetingUid,
                        requesterId = requesterId,
                        newStartAt = newStartAt,
                        newEndAt = any(),
                        newTitle = any(),
                    )
                } returns result
                every { localStager.stage(message = capture(staged), basicInfo = any()) } returns ephemeralEvent
                val mirror = mockk<MeetingCalendarMirror>(relaxed = true)

                serviceCapturing(
                    localMeetingRepository = localMeetingRepository,
                    localReminderRepository = reminders,
                    localStager = localStager,
                    localMirror = mirror,
                ).rescheduleMeeting(event = event)

                verify(exactly = 1) { mirror.onMeetingRescheduled(meetingId = meetingId) }
                return staged
            }

            fun List<OutboundMessage>.dmText(): MessageContent.Text =
                filterIsInstance<OutboundMessage.ChannelMessage>().single().content as MessageContent.Text

            fun List<OutboundMessage>.hostMarkdown(): String =
                (filterIsInstance<OutboundMessage.Ephemeral>().single().content as MessageContent.Text).markdown

            val edited =
                createMeetingDto(
                    meetingId = meetingId,
                    meetingUid = meetingUid,
                    creator = requesterId,
                    title = "R&D sync",
                    startAt = newStartAt,
                    participants = listOf(createMeetingParticipantDto(userId = "U_P1")),
                )

            `when`("only the title changed") {
                val reminders = mockk<MeetingReminderRepository>(relaxed = true)
                val staged =
                    applied(
                        result =
                            createRescheduleUpdated(
                                meeting = edited,
                                previousTitle = "<Old>",
                                previousStartAt = edited.startAt,
                                previousEndAt = edited.endAt,
                            ),
                        reminders = reminders,
                    )

                then("the DM and the host reply name the new title, escaped, and no time") {
                    staged.dmText() shouldBe
                        MessageContent.Text(
                            headline = "Meeting renamed",
                            markdown = "*&lt;Old&gt;* has been renamed to *R&amp;D sync*.",
                        )
                    staged.hostMarkdown() shouldBe "Meeting renamed to *R&amp;D sync*."
                }

                then("the reminders are kept") {
                    verify(exactly = 0) { reminders.deleteByMeetingId(meetingId = any()) }
                }
            }

            `when`("only the end changed") {
                val reminders = mockk<MeetingReminderRepository>(relaxed = true)
                val staged =
                    applied(
                        result =
                            createRescheduleUpdated(
                                meeting = edited,
                                previousStartAt = edited.startAt,
                                previousEndAt = edited.startAt.plusHours(2L),
                            ),
                        reminders = reminders,
                    )

                then("the DM lists the time but no title change") {
                    staged.dmText() shouldBe
                        MessageContent.Text(
                            headline = "Meeting rescheduled",
                            markdown = "*R&amp;D sync* has been rescheduled to 2026-07-01 14:30 ~ 2026-07-01 15:30.",
                        )
                }

                then("the reminders are kept") {
                    verify(exactly = 0) { reminders.deleteByMeetingId(meetingId = any()) }
                }
            }

            `when`("the title and the start both changed") {
                val reminders = mockk<MeetingReminderRepository>(relaxed = true)
                val staged =
                    applied(
                        result = createRescheduleUpdated(meeting = edited, previousTitle = "Old"),
                        reminders = reminders,
                    )

                then("one DM lists both changes and the reminders are cleared") {
                    staged.dmText() shouldBe
                        MessageContent.Text(
                            headline = "Meeting rescheduled",
                            markdown =
                                "*Old* has been renamed to *R&amp;D sync* and " +
                                    "rescheduled to 2026-07-01 14:30 ~ 2026-07-01 15:30.",
                        )
                    verify(exactly = 1) { reminders.deleteByMeetingId(meetingId = meetingId) }
                }
            }

            `when`("the submitted end or title is invalid") {
                val localMeetingRepository = mockk<MeetingRepository>()
                val localStager = mockk<OutboundMessageStager>()

                fun replyTo(newEndAt: LocalDateTime? = null, newTitle: String? = null): String {
                    val staged = mutableListOf<OutboundMessage>()
                    every { localStager.stage(message = capture(staged), basicInfo = any()) } returns ephemeralEvent
                    serviceCapturing(
                        localMeetingRepository = localMeetingRepository,
                        localReminderRepository = mockk(relaxed = true),
                        localStager = localStager,
                    ).rescheduleMeeting(
                        event =
                            createRescheduleMeetingEvent(
                                meetingUid = meetingUid,
                                requesterId = requesterId,
                                newStartAt = newStartAt,
                                newEndAt = newEndAt,
                                newTitle = newTitle,
                                responseBasicInfo = basic,
                            ),
                    )
                    return staged.hostMarkdown()
                }

                then("an end at or before the start and a title over the limit are answered without a write") {
                    listOf(newStartAt, newStartAt.minusMinutes(30L)).forEach { end ->
                        replyTo(newEndAt = end) shouldBe
                            "End time must be after start time. Leave it blank to keep the current length. " +
                            "The meeting was not changed."
                    }
                    replyTo(newTitle = "x".repeat(Meeting.MAX_TITLE_LENGTH + 1)) shouldBe
                        "The title can be at most ${Meeting.MAX_TITLE_LENGTH} characters long. " +
                        "The meeting was not changed."
                    verify { localMeetingRepository wasNot Called }
                }
            }

            `when`("the title is at the limit and the end is one minute after the start") {
                val longestTitle = "x".repeat(Meeting.MAX_TITLE_LENGTH)
                val newEndAt = newStartAt.plusMinutes(1L)
                val localMeetingRepository = mockk<MeetingRepository>()
                every {
                    localMeetingRepository.rescheduleMeeting(
                        meetingUid = any(),
                        requesterId = any(),
                        newStartAt = any(),
                        newEndAt = any(),
                        newTitle = any(),
                    )
                } returns RescheduleResult.Unchanged
                val localStager = mockk<OutboundMessageStager>()
                every { localStager.stage(message = any(), basicInfo = any()) } returns ephemeralEvent
                serviceCapturing(
                    localMeetingRepository = localMeetingRepository,
                    localReminderRepository = mockk(relaxed = true),
                    localStager = localStager,
                ).rescheduleMeeting(
                    event =
                        createRescheduleMeetingEvent(
                            meetingUid = meetingUid,
                            requesterId = requesterId,
                            newStartAt = newStartAt,
                            newEndAt = newEndAt,
                            newTitle = longestTitle,
                            responseBasicInfo = basic,
                        ),
                )

                then("both reach the repository as submitted") {
                    verify(exactly = 1) {
                        localMeetingRepository.rescheduleMeeting(
                            meetingUid = meetingUid,
                            requesterId = requesterId,
                            newStartAt = newStartAt,
                            newEndAt = newEndAt,
                            newTitle = longestTitle,
                        )
                    }
                }
            }

            `when`("the participant list repeats a user and names the host") {
                val localStager = mockk<OutboundMessageStager>()
                val staged = mutableListOf<OutboundMessage>()
                val localMeetingRepository = mockk<MeetingRepository>()
                every {
                    localMeetingRepository.rescheduleMeeting(
                        meetingUid = meetingUid,
                        requesterId = requesterId,
                        newStartAt = newStartAt,
                        newEndAt = null,
                        newTitle = null,
                    )
                } returns
                    createRescheduleUpdated(
                        meeting =
                            createMeetingDto(
                                meetingId = meetingId,
                                meetingUid = meetingUid,
                                creator = requesterId,
                                startAt = newStartAt,
                                participants =
                                    listOf(
                                        createMeetingParticipantDto(userId = "U_P1"),
                                        createMeetingParticipantDto(userId = requesterId),
                                        createMeetingParticipantDto(userId = "U_P1"),
                                    ),
                            ),
                    )
                every { localStager.stage(message = capture(staged), basicInfo = any()) } returns ephemeralEvent

                serviceCapturing(
                    localMeetingRepository = localMeetingRepository,
                    localReminderRepository = mockk(relaxed = true),
                    localStager = localStager,
                ).rescheduleMeeting(event = event)

                then("one DM goes to each other participant, and the host only gets the confirmation") {
                    staged.filterIsInstance<OutboundMessage.ChannelMessage>().map { it.target.id } shouldBe
                        listOf("U_P1")
                    staged.filterIsInstance<OutboundMessage.Ephemeral>().map { it.recipient } shouldBe
                        listOf(UserRef(id = requesterId))
                }
            }

            `when`("the rescheduled meeting's title carries mrkdwn control sequences") {
                val localStager = mockk<OutboundMessageStager>()
                val staged = mutableListOf<OutboundMessage>()
                val localMeetingRepository = mockk<MeetingRepository>()
                every {
                    localMeetingRepository.rescheduleMeeting(
                        meetingUid = meetingUid,
                        requesterId = requesterId,
                        newStartAt = newStartAt,
                        newEndAt = null,
                        newTitle = null,
                    )
                } returns
                    createRescheduleUpdated(
                        meeting =
                            createMeetingDto(
                                meetingId = meetingId,
                                meetingUid = meetingUid,
                                creator = requesterId,
                                title = "<!channel> R&D <https://evil.example|docs>",
                                startAt = newStartAt,
                                participants = listOf(createMeetingParticipantDto(userId = "U_P1")),
                            ),
                    )
                every { localStager.stage(message = capture(staged), basicInfo = any()) } returns ephemeralEvent

                serviceCapturing(
                    localMeetingRepository = localMeetingRepository,
                    localReminderRepository = mockk(relaxed = true),
                    localStager = localStager,
                ).rescheduleMeeting(event = event)

                then("the DM escapes the title") {
                    val dm = staged.filterIsInstance<OutboundMessage.ChannelMessage>().single()
                    (dm.content as MessageContent.Text).markdown shouldBe
                        "*&lt;!channel&gt; R&amp;D &lt;https://evil.example|docs&gt;* " +
                        "has been rescheduled to 2026-07-01 14:30 ~ 2026-07-01 15:30."
                }
            }

            `when`("the repository throws an unexpected error") {
                val localMeetingRepository = mockk<MeetingRepository>()
                val localReminderRepository = mockk<MeetingReminderRepository>(relaxed = true)
                val localStager = mockk<OutboundMessageStager>()
                val capturedMessage = slot<OutboundMessage>()
                every {
                    localMeetingRepository.rescheduleMeeting(
                        meetingUid = meetingUid,
                        requesterId = requesterId,
                        newStartAt = newStartAt,
                        newEndAt = null,
                        newTitle = null,
                    )
                } throws RuntimeException("db down")
                every {
                    localStager.stage(message = capture(capturedMessage), basicInfo = any())
                } returns ephemeralEvent

                serviceCapturing(
                    localMeetingRepository = localMeetingRepository,
                    localReminderRepository = localReminderRepository,
                    localStager = localStager,
                ).rescheduleMeeting(event = event)

                then("the listener swallows the failure and surfaces a retry-later ephemeral without retrying") {
                    val ephemeral = capturedMessage.captured as OutboundMessage.Ephemeral
                    val body = (ephemeral.content as MessageContent.Text).markdown
                    body shouldBe "Failed to update the meeting. Please try again later."
                    verify(exactly = 1) {
                        localMeetingRepository.rescheduleMeeting(
                            meetingUid = any(),
                            requesterId = any(),
                            newStartAt = any(),
                            newEndAt = any(),
                            newTitle = any(),
                        )
                    }
                    verify(exactly = 0) { localReminderRepository.deleteByMeetingId(any()) }
                }
            }

            `when`("the write fails and the failure reply cannot be staged either") {
                val localMeetingRepository = mockk<MeetingRepository>()
                val localStager = mockk<OutboundMessageStager>()
                val writeFailure = RuntimeException("db down")
                every {
                    localMeetingRepository.rescheduleMeeting(
                        meetingUid = meetingUid,
                        requesterId = requesterId,
                        newStartAt = newStartAt,
                        newEndAt = null,
                        newTitle = null,
                    )
                } throws writeFailure
                every { localStager.stage(message = any(), basicInfo = any()) } throws
                    IllegalStateException("outbox insert failed: database down")

                val (escaped, logs) =
                    captureLogs(loggerName = MeetingRescheduleService::class.java.name) {
                        runCatching {
                            serviceCapturing(
                                localMeetingRepository = localMeetingRepository,
                                localReminderRepository = mockk(relaxed = true),
                                localStager = localStager,
                            ).rescheduleMeeting(event = event)
                        }.exceptionOrNull()
                    }

                then("nothing escapes and one ERROR line carries the reply failure as suppressed") {
                    escaped shouldBe null
                    writeFailure.suppressed.map { it.message } shouldBe listOf("outbox insert failed: database down")
                    logs.eventsAt(level = Level.ERROR).map { it.throwableProxy.message } shouldBe listOf("db down")
                }
            }
        }
    })
