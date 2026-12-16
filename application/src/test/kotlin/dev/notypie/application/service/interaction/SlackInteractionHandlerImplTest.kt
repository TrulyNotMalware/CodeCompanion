package dev.notypie.application.service.interaction

import dev.notypie.application.service.calendar.NoopMeetingCalendarMirror
import dev.notypie.application.service.command.CommandExecutor
import dev.notypie.application.service.command.CommandRoleResolver
import dev.notypie.application.service.meeting.CommitRecordingEventPublisher
import dev.notypie.application.service.meeting.MeetingServiceImpl
import dev.notypie.application.service.meeting.MeetingWriteDeferral
import dev.notypie.application.service.meeting.createBoundedH2DataSource
import dev.notypie.application.service.meeting.createFixedClock
import dev.notypie.application.service.meeting.createH2TransactionManager
import dev.notypie.domain.TEST_NOW
import dev.notypie.domain.command.authorization.UserRole
import dev.notypie.domain.command.dto.response.CommandOutput
import dev.notypie.domain.command.dto.response.Status
import dev.notypie.domain.command.entity.Command
import dev.notypie.domain.command.entity.CommandDetailType
import dev.notypie.domain.command.entity.InteractionCommand
import dev.notypie.domain.command.entity.ReplaceTextResponseCommand
import dev.notypie.domain.command.entity.slash.RequestMeetingContextResult
import dev.notypie.domain.command.inbound.SubmissionParseObserver
import dev.notypie.domain.command.outbound.MessageContent
import dev.notypie.domain.command.outbound.OutboundMessage
import dev.notypie.domain.meet.createAddParticipantEvent
import dev.notypie.domain.meet.createMeetingDto
import dev.notypie.domain.meet.createRequestMeetingContextResult
import dev.notypie.domain.meet.entity.RejectReason
import dev.notypie.impl.command.InteractionPayloadParser
import dev.notypie.impl.command.SlackViewOpenDispatcher
import dev.notypie.impl.command.createSlackOutboundStager
import dev.notypie.impl.command.event.MessageDispatcher
import dev.notypie.impl.command.event.createOpenViewEvent
import dev.notypie.impl.command.slack.ActionElementTypes
import dev.notypie.impl.command.slack.States
import dev.notypie.impl.command.slack.createInteractionPayloadInput
import dev.notypie.impl.command.slack.meetingFormStates
import dev.notypie.impl.command.slack.selectedApplyButtonStates
import dev.notypie.impl.command.slack.selectedRejectButtonStates
import dev.notypie.repository.meeting.AddParticipantResult
import dev.notypie.repository.meeting.MeetingRepository
import dev.notypie.templates.DeclineReasonModalIds
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.collections.shouldNotContainAnyOf
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.util.LinkedMultiValueMap
import java.io.IOException
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class SlackInteractionHandlerImplTest :
    BehaviorSpec({
        val payloadParser = mockk<InteractionPayloadParser>()
        val applicationEventPublisher = mockk<ApplicationEventPublisher>(relaxed = true)
        val commandExecutor = mockk<CommandExecutor>(relaxed = true)
        val commandRoleResolver = mockk<CommandRoleResolver>()
        every { commandRoleResolver.resolve(userId = any()) } returns UserRole.USER
        val clock = createFixedClock(now = TEST_NOW)
        val handler =
            SlackInteractionHandlerImpl(
                interactionPayloadParser = payloadParser,
                applicationEventPublisher = applicationEventPublisher,
                commandExecutor = commandExecutor,
                submissionParseObserver = SubmissionParseObserver.NONE,
                commandRoleResolver = commandRoleResolver,
                transactionManager = createH2TransactionManager(),
                clock = clock,
            )

        val poolSize = 3
        val pool = createBoundedH2DataSource(maxConnections = poolSize)
        afterSpec { pool.close() }

        fun primaryPayload() =
            createInteractionPayloadInput(
                commandDetailType = CommandDetailType.MEETING_CREATE_REQUEST,
                currentAction = selectedApplyButtonStates(),
                states = listOf(selectedApplyButtonStates()),
                idempotencyKey = UUID.randomUUID(),
            )

        fun isolatedHandler(
            transactionManager: PlatformTransactionManager,
            executor: CommandExecutor,
            roleResolver: CommandRoleResolver,
        ): SlackInteractionHandlerImpl {
            val parser = mockk<InteractionPayloadParser>()
            every { parser.parseStringPayload(payload = any()) } answers { primaryPayload() }
            return SlackInteractionHandlerImpl(
                interactionPayloadParser = parser,
                applicationEventPublisher = mockk(relaxed = true),
                commandExecutor = executor,
                submissionParseObserver = SubmissionParseObserver.NONE,
                commandRoleResolver = roleResolver,
                transactionManager = transactionManager,
                clock = clock,
            )
        }

        given("a command that queues a meeting write") {
            val events = CopyOnWriteArrayList<String>()
            val executor = mockk<CommandExecutor>()
            val deferringHandler =
                isolatedHandler(
                    transactionManager = createH2TransactionManager(),
                    executor = executor,
                    roleResolver = commandRoleResolver,
                )

            fun stubExecution(failAfterQueueing: Boolean) {
                events.clear()
                every { executor.execute(command = any<Command<*>>()) } answers {
                    val inTransaction = TransactionSynchronizationManager.isActualTransactionActive()
                    events.add("command in transaction=$inTransaction")
                    TransactionSynchronizationManager.registerSynchronization(
                        object : TransactionSynchronization {
                            override fun afterCompletion(status: Int) {
                                events.add("interaction transaction completed")
                            }
                        },
                    )
                    MeetingWriteDeferral.runOrDefer {
                        val writeInTransaction = TransactionSynchronizationManager.isActualTransactionActive()
                        events.add("meeting write in transaction=$writeInTransaction")
                    }
                    if (failAfterQueueing) throw IllegalStateException("later intent failed")
                    CommandOutput.empty()
                }
            }

            `when`("the interaction transaction commits") {
                stubExecution(failAfterQueueing = false)
                deferringHandler.handleInteraction(headers = LinkedMultiValueMap(), payload = "dummy-payload")

                then("the command runs inside it and the meeting write runs only after it has completed") {
                    events shouldBe
                        listOf(
                            "command in transaction=true",
                            "interaction transaction completed",
                            "meeting write in transaction=false",
                        )
                }
            }

            `when`("the interaction transaction fails after the write was queued") {
                stubExecution(failAfterQueueing = true)
                val escaped =
                    runCatching {
                        deferringHandler.handleInteraction(headers = LinkedMultiValueMap(), payload = "dummy-payload")
                    }.exceptionOrNull()

                then("the request fails and the meeting write never runs") {
                    (escaped is IllegalStateException) shouldBe true
                    events shouldBe listOf("command in transaction=true", "interaction transaction completed")
                }
            }
        }

        given("a command that fails with a checked exception after queueing a meeting write") {
            val completions = CopyOnWriteArrayList<Int>()
            val meetingWrites = CopyOnWriteArrayList<String>()
            val executor = mockk<CommandExecutor>()
            every { executor.execute(command = any<Command<*>>()) } answers {
                TransactionSynchronizationManager.registerSynchronization(
                    object : TransactionSynchronization {
                        override fun afterCompletion(status: Int) {
                            completions.add(status)
                        }
                    },
                )
                MeetingWriteDeferral.runOrDefer { meetingWrites.add("meeting write") }
                throw IOException("checked failure")
            }
            val checkedHandler =
                isolatedHandler(
                    transactionManager = createH2TransactionManager(),
                    executor = executor,
                    roleResolver = commandRoleResolver,
                )

            `when`("the interaction is handled") {
                val escaped =
                    runCatching {
                        checkedHandler.handleInteraction(headers = LinkedMultiValueMap(), payload = "dummy-payload")
                    }.exceptionOrNull()

                then("the interaction rolls back instead of committing without its queued meeting write") {
                    escaped.shouldBeInstanceOf<IOException>()
                    completions shouldBe listOf(TransactionSynchronization.STATUS_ROLLED_BACK)
                    meetingWrites shouldBe emptyList()
                }
            }
        }

        given("an interaction whose rollback fails too") {
            val failingTransactionManager = mockk<PlatformTransactionManager>()
            every { failingTransactionManager.getTransaction(any()) } returns mockk<TransactionStatus>()
            every { failingTransactionManager.rollback(any()) } throws IllegalStateException("rollback failed")
            val executor = mockk<CommandExecutor>()
            every { executor.execute(command = any<Command<*>>()) } throws IllegalArgumentException("original failure")
            val rollbackFailingHandler =
                isolatedHandler(
                    transactionManager = failingTransactionManager,
                    executor = executor,
                    roleResolver = commandRoleResolver,
                )

            `when`("the command throws") {
                val escaped =
                    runCatching {
                        rollbackFailingHandler.handleInteraction(
                            headers = LinkedMultiValueMap(),
                            payload = "dummy-payload",
                        )
                    }.exceptionOrNull()

                then("the original exception escapes with the rollback failure attached as suppressed") {
                    escaped?.message shouldBe "original failure"
                    escaped?.suppressed?.map { it.message } shouldBe listOf("rollback failed")
                }
            }
        }

        given("a command that opens a modal") {
            val events = CopyOnWriteArrayList<String>()
            val messageDispatcher = mockk<MessageDispatcher>()
            every { messageDispatcher.dispatchImmediate(event = any()) } answers {
                events.add(
                    "view opened in transaction=${TransactionSynchronizationManager.isActualTransactionActive()}",
                )
                CommandOutput.empty()
            }
            val viewOpenDispatcher = SlackViewOpenDispatcher(messageDispatcher = messageDispatcher)
            val executor = mockk<CommandExecutor>()
            every { executor.execute(command = any<Command<*>>()) } answers {
                events.add("command in transaction=${TransactionSynchronizationManager.isActualTransactionActive()}")
                TransactionSynchronizationManager.registerSynchronization(
                    object : TransactionSynchronization {
                        override fun afterCompletion(status: Int) {
                            events.add("interaction transaction completed")
                        }
                    },
                )
                viewOpenDispatcher.listenOpenViewEvent(event = createOpenViewEvent())
                CommandOutput.empty()
            }
            val handler =
                isolatedHandler(
                    transactionManager = createH2TransactionManager(),
                    executor = executor,
                    roleResolver = commandRoleResolver,
                )

            `when`("the interaction transaction commits") {
                handler.handleInteraction(headers = LinkedMultiValueMap(), payload = "dummy-payload")

                then("views.open runs only after the transaction has completed, outside it") {
                    events shouldBe
                        listOf(
                            "command in transaction=true",
                            "interaction transaction completed",
                            "view opened in transaction=false",
                        )
                }
            }
        }

        given("as many concurrent meeting interactions as the pool has connections") {
            val transactionManager = createH2TransactionManager(dataSource = pool)
            val publisher = CommitRecordingEventPublisher()
            val meetingRepository = mockk<MeetingRepository>()
            every {
                meetingRepository.addParticipants(meetingUid = any(), requesterId = any(), participantUserIds = any())
            } returns
                AddParticipantResult(
                    outcome = AddParticipantResult.Outcome.ADDED,
                    addedUserIds = listOf("U_A"),
                    meeting = createMeetingDto(),
                )
            val meetingService =
                MeetingServiceImpl(
                    meetingRepository = meetingRepository,
                    commandExecutor = mockk(),
                    outboundStager =
                        createSlackOutboundStager(),
                    eventPublisher = publisher,
                    transactionManager = transactionManager,
                    calendarMirror = NoopMeetingCalendarMirror,
                    clock = clock,
                )
            val event = createAddParticipantEvent(participantUserIds = listOf("U_A"))

            fun runConcurrently(interaction: (CyclicBarrier) -> Unit) {
                publisher.committedMessages.clear()
                val allHoldAConnection = CyclicBarrier(poolSize)
                val executor = Executors.newFixedThreadPool(poolSize)
                try {
                    (1..poolSize)
                        .map { executor.submit { interaction(allHoldAConnection) } }
                        .forEach { it.get(20L, TimeUnit.SECONDS) }
                } finally {
                    executor.shutdownNow()
                }
            }

            `when`("each write runs inside its interaction transaction, as before this change") {
                val allWritesTried = CyclicBarrier(poolSize)
                runConcurrently { allHoldAConnection ->
                    TransactionTemplate(transactionManager).executeWithoutResult {
                        allHoldAConnection.await(5L, TimeUnit.SECONDS)
                        meetingService.addParticipants(event = event)
                        allWritesTried.await(10L, TimeUnit.SECONDS)
                    }
                }

                then("every isolated write times out waiting for a second connection") {
                    publisher.committedEphemeralMarkdowns shouldBe
                        List(size = poolSize) { "Failed to add participants. Please try again later." }
                }
            }

            `when`("the interactions go through handleInteraction") {
                val executor = mockk<CommandExecutor>()
                val allHoldAConnection = CyclicBarrier(poolSize)
                every { executor.execute(command = any<Command<*>>()) } answers {
                    allHoldAConnection.await(5L, TimeUnit.SECONDS)
                    meetingService.addParticipants(event = event)
                    CommandOutput.empty()
                }
                val poolHandler =
                    isolatedHandler(
                        transactionManager = transactionManager,
                        executor = executor,
                        roleResolver = commandRoleResolver,
                    )

                runConcurrently {
                    poolHandler.handleInteraction(headers = LinkedMultiValueMap(), payload = "dummy-payload")
                }

                then("every write succeeds because each thread holds at most one connection at a time") {
                    publisher.committedEphemeralMarkdowns shouldBe
                        List(size = poolSize) { "Added <@U_A> to the meeting." }
                }
            }
        }

        given("legacy whitelist constant") {
            `when`("LEGACY_AUTO_REJECT_TYPES is inspected") {
                then("contains exactly APPROVAL_REQUEST") {
                    SlackInteractionHandlerImpl.LEGACY_AUTO_REJECT_TYPES shouldBe
                        setOf(CommandDetailType.APPROVAL_REQUEST)
                }

                then("does NOT contain new CommandDetailType values that need context routing") {
                    SlackInteractionHandlerImpl.LEGACY_AUTO_REJECT_TYPES shouldNotContainAnyOf
                        setOf(
                            CommandDetailType.MEETING_APPROVAL_REQUEST,
                            CommandDetailType.MEETING_CREATE_REQUEST,
                            CommandDetailType.APPROVAL_CALLBACK,
                            CommandDetailType.NOTHING,
                        )
                }
            }
        }

        given("constructor") {
            `when`("handler is instantiated with required dependencies") {
                then("resolves without error") {
                    handler.shouldNotBeNull()
                }
            }
        }

        given("handleInteraction for a primary APPLY action on a context-routed type") {
            `when`("handler processes the payload") {
                then("commandExecutor executes an InteractionCommand (not the legacy reject path)") {
                    clearMocks(payloadParser, commandExecutor, applicationEventPublisher)
                    val payload =
                        createInteractionPayloadInput(
                            commandDetailType = CommandDetailType.MEETING_CREATE_REQUEST,
                            currentAction = selectedApplyButtonStates(),
                            states = listOf(selectedApplyButtonStates()),
                            idempotencyKey = UUID.randomUUID(),
                        )
                    every { payloadParser.parseStringPayload(payload = any()) } returns payload

                    handler.handleInteraction(
                        headers = LinkedMultiValueMap(),
                        payload = "dummy-payload",
                    )

                    verify(exactly = 1) {
                        commandExecutor.execute(command = match<Command<*>> { it is InteractionCommand })
                    }
                    verify(exactly = 0) {
                        commandExecutor.execute(command = match<Command<*>> { it is ReplaceTextResponseCommand })
                    }
                }

                then("the actor's role is resolved from the repository instead of being assumed USER") {
                    clearMocks(payloadParser, commandExecutor, applicationEventPublisher, commandRoleResolver)
                    val payload =
                        createInteractionPayloadInput(
                            commandDetailType = CommandDetailType.MEETING_CREATE_REQUEST,
                            currentAction = selectedApplyButtonStates(),
                            states = listOf(selectedApplyButtonStates()),
                            idempotencyKey = UUID.randomUUID(),
                        )
                    every { payloadParser.parseStringPayload(payload = any()) } returns payload
                    every { commandRoleResolver.resolve(userId = any()) } returns UserRole.ADMIN

                    handler.handleInteraction(headers = LinkedMultiValueMap(), payload = "dummy-payload")

                    verify(exactly = 1) { commandRoleResolver.resolve(userId = payload.user.id) }
                }
            }
        }

        given("handleInteraction publishing the interaction result") {
            fun stubPrimaryInteraction() {
                clearMocks(payloadParser, commandExecutor, applicationEventPublisher)
                every { payloadParser.parseStringPayload(payload = any()) } returns primaryPayload()
            }

            `when`("an InteractionCommand returns an ok result") {
                then("the same result instance is published for the meeting listener") {
                    stubPrimaryInteraction()
                    val result = createRequestMeetingContextResult()
                    every { commandExecutor.execute(command = any<Command<*>>()) } returns result

                    handler.handleInteraction(headers = LinkedMultiValueMap(), payload = "dummy-payload")

                    verify(exactly = 1) { applicationEventPublisher.publishEvent(refEq(result)) }
                }
            }

            `when`("an InteractionCommand returns an ok result whose status is FAILED") {
                then("it is still published because the guard is ok, not status") {
                    stubPrimaryInteraction()
                    val result = createRequestMeetingContextResult().copy(status = Status.FAILED)
                    every { commandExecutor.execute(command = any<Command<*>>()) } returns result

                    handler.handleInteraction(headers = LinkedMultiValueMap(), payload = "dummy-payload")

                    verify(exactly = 1) { applicationEventPublisher.publishEvent(refEq(result)) }
                }
            }

            `when`("an InteractionCommand returns a meeting result with ok = false") {
                then("nothing is published") {
                    stubPrimaryInteraction()
                    every { commandExecutor.execute(command = any<Command<*>>()) } returns
                        createRequestMeetingContextResult().copy(ok = false)

                    handler.handleInteraction(headers = LinkedMultiValueMap(), payload = "dummy-payload")

                    verify(exactly = 1) {
                        commandExecutor.execute(command = match<Command<*>> { it is InteractionCommand })
                    }
                    verify(exactly = 0) { applicationEventPublisher.publishEvent(any<Any>()) }
                }
            }

            `when`("an InteractionCommand returns a result that is not ok") {
                then("nothing is published") {
                    stubPrimaryInteraction()
                    every { commandExecutor.execute(command = any<Command<*>>()) } returns CommandOutput.empty()

                    handler.handleInteraction(headers = LinkedMultiValueMap(), payload = "dummy-payload")

                    verify(exactly = 1) {
                        commandExecutor.execute(command = match<Command<*>> { it is InteractionCommand })
                    }
                    verify(exactly = 0) { applicationEventPublisher.publishEvent(any<Any>()) }
                }
            }

            `when`("the legacy ReplaceTextResponseCommand path returns an ok result") {
                then("nothing is published") {
                    clearMocks(payloadParser, commandExecutor, applicationEventPublisher)
                    every { payloadParser.parseStringPayload(payload = any()) } returns
                        createInteractionPayloadInput(
                            commandDetailType = CommandDetailType.APPROVAL_REQUEST,
                            currentAction = selectedRejectButtonStates(),
                            states = listOf(selectedRejectButtonStates()),
                            idempotencyKey = UUID.randomUUID(),
                        )
                    every { commandExecutor.execute(command = any<Command<*>>()) } returns
                        mockk<CommandOutput> { every { ok } returns true }

                    handler.handleInteraction(headers = LinkedMultiValueMap(), payload = "dummy-payload")

                    verify(exactly = 1) {
                        commandExecutor.execute(command = match<Command<*>> { it is ReplaceTextResponseCommand })
                    }
                    verify(exactly = 0) { applicationEventPublisher.publishEvent(any<Any>()) }
                }
            }
        }

        given("a meeting form submitted through handleInteraction") {
            fun submitForm(startTime: LocalTime): Command<*> {
                clearMocks(payloadParser, commandExecutor, applicationEventPublisher)
                every { payloadParser.parseStringPayload(payload = any()) } returns
                    createInteractionPayloadInput(
                        commandDetailType = CommandDetailType.MEETING_CREATE_REQUEST,
                        currentAction = selectedApplyButtonStates(),
                        states =
                            meetingFormStates(
                                participantIds = listOf("U_A"),
                                date = TEST_NOW.toLocalDate().toString(),
                                time = startTime.format(DateTimeFormatter.ofPattern("HH:mm")),
                            ) + selectedApplyButtonStates(),
                        idempotencyKey = UUID.randomUUID(),
                    )
                val executed = slot<Command<*>>()
                every { commandExecutor.execute(command = capture(executed)) } answers {
                    executed.captured.handleEvent()
                }
                handler.handleInteraction(headers = LinkedMultiValueMap(), payload = "dummy-payload")
                return executed.captured
            }

            `when`("the start is the minute after the handler's clock") {
                then("the meeting is created and published for the listener") {
                    val startTime = TEST_NOW.toLocalTime().plusMinutes(1L)
                    submitForm(startTime = startTime)

                    val published = slot<Any>()
                    verify(exactly = 1) { applicationEventPublisher.publishEvent(capture(published)) }
                    published.captured
                        .shouldBeInstanceOf<RequestMeetingContextResult>()
                        .meeting
                        .startAt shouldBe LocalDateTime.of(TEST_NOW.toLocalDate(), startTime)
                }
            }

            `when`("the start is the handler's clock minute itself") {
                then("the form is rejected with the future-time hint and nothing is published") {
                    val command = submitForm(startTime = TEST_NOW.toLocalTime())

                    verify(exactly = 0) { applicationEventPublisher.publishEvent(any<Any>()) }
                    command
                        .drainIntents()
                        .single()
                        .shouldBeInstanceOf<OutboundMessage.Ephemeral>()
                        .content
                        .shouldBeInstanceOf<MessageContent.Text>()
                        .markdown shouldBe "Make sure to choose a time in the *future* rather than now."
                }
            }
        }

        given("handleInteraction for REJECT on a legacy type (APPROVAL_REQUEST)") {
            `when`("handler processes the payload") {
                then("commandExecutor executes the legacy ReplaceTextResponseCommand") {
                    clearMocks(payloadParser, commandExecutor, applicationEventPublisher)
                    val payload =
                        createInteractionPayloadInput(
                            commandDetailType = CommandDetailType.APPROVAL_REQUEST,
                            currentAction = selectedRejectButtonStates(),
                            states = listOf(selectedRejectButtonStates()),
                            idempotencyKey = UUID.randomUUID(),
                        )
                    every { payloadParser.parseStringPayload(payload = any()) } returns payload

                    handler.handleInteraction(
                        headers = LinkedMultiValueMap(),
                        payload = "dummy-payload",
                    )

                    verify(exactly = 1) {
                        commandExecutor.execute(command = match<Command<*>> { it is ReplaceTextResponseCommand })
                    }
                    verify(exactly = 0) {
                        commandExecutor.execute(command = match<Command<*>> { it is InteractionCommand })
                    }
                }
            }
        }

        given("handleInteraction for a MEETING_DECLINE_REASON submission with Other and a blank detail") {
            `when`("handler processes the payload") {
                then("returns response_action errors targeting the detail block and skips execution") {
                    clearMocks(payloadParser, commandExecutor, applicationEventPublisher)
                    val payload =
                        createInteractionPayloadInput(
                            commandDetailType = CommandDetailType.MEETING_DECLINE_REASON,
                            currentAction = selectedApplyButtonStates(),
                            states =
                                listOf(
                                    States(
                                        type = ActionElementTypes.STATIC_SELECT,
                                        isSelected = true,
                                        selectedValue = RejectReason.OTHER.name,
                                    ),
                                    States(
                                        type = ActionElementTypes.PLAIN_TEXT_INPUT,
                                        isSelected = true,
                                        selectedValue = "   ",
                                    ),
                                ),
                            idempotencyKey = UUID.randomUUID(),
                        )
                    every { payloadParser.parseStringPayload(payload = any()) } returns payload

                    val ackBody =
                        handler.handleInteraction(headers = LinkedMultiValueMap(), payload = "dummy-payload")
                            ?: error("expected a response_action ack body")

                    ackBody shouldContain "\"response_action\":\"errors\""
                    ackBody shouldContain DeclineReasonModalIds.DETAIL_BLOCK_ID
                    verify(exactly = 0) { commandExecutor.execute(command = any<Command<*>>()) }
                }
            }
        }

        given("handleInteraction for a MEETING_DECLINE_REASON submission with Other and a filled detail") {
            `when`("handler processes the payload") {
                then("returns null and executes the persistence command") {
                    clearMocks(payloadParser, commandExecutor, applicationEventPublisher)
                    val payload =
                        createInteractionPayloadInput(
                            commandDetailType = CommandDetailType.MEETING_DECLINE_REASON,
                            currentAction = selectedApplyButtonStates(),
                            states =
                                listOf(
                                    States(
                                        type = ActionElementTypes.STATIC_SELECT,
                                        isSelected = true,
                                        selectedValue = RejectReason.OTHER.name,
                                    ),
                                    States(
                                        type = ActionElementTypes.PLAIN_TEXT_INPUT,
                                        isSelected = true,
                                        selectedValue = "Visiting family abroad",
                                    ),
                                ),
                            idempotencyKey = UUID.randomUUID(),
                        )
                    every { payloadParser.parseStringPayload(payload = any()) } returns payload

                    val ackBody =
                        handler.handleInteraction(headers = LinkedMultiValueMap(), payload = "dummy-payload")

                    ackBody.shouldBeNull()
                    verify(exactly = 1) {
                        commandExecutor.execute(command = match<Command<*>> { it is InteractionCommand })
                    }
                }
            }
        }

        given("handleInteraction for APPLY on MEETING_APPROVAL_REQUEST") {
            `when`("handler processes the payload") {
                then("routes APPLY through InteractionCommand, not the legacy path") {
                    clearMocks(payloadParser, commandExecutor, applicationEventPublisher)
                    val payload =
                        createInteractionPayloadInput(
                            commandDetailType = CommandDetailType.MEETING_APPROVAL_REQUEST,
                            currentAction = selectedApplyButtonStates(),
                            states = listOf(selectedApplyButtonStates()),
                            idempotencyKey = UUID.randomUUID(),
                        )
                    every { payloadParser.parseStringPayload(payload = any()) } returns payload

                    handler.handleInteraction(
                        headers = LinkedMultiValueMap(),
                        payload = "dummy-payload",
                    )

                    verify(exactly = 1) {
                        commandExecutor.execute(command = match<Command<*>> { it is InteractionCommand })
                    }
                    verify(exactly = 0) {
                        commandExecutor.execute(command = match<Command<*>> { it is ReplaceTextResponseCommand })
                    }
                }
            }
        }

        given("handleInteraction for REJECT on MEETING_APPROVAL_REQUEST") {
            `when`("handler processes the payload") {
                then("routes REJECT through InteractionCommand, not the legacy path") {
                    clearMocks(payloadParser, commandExecutor, applicationEventPublisher)
                    val payload =
                        createInteractionPayloadInput(
                            commandDetailType = CommandDetailType.MEETING_APPROVAL_REQUEST,
                            currentAction = selectedRejectButtonStates(),
                            states = listOf(selectedRejectButtonStates()),
                            idempotencyKey = UUID.randomUUID(),
                        )
                    every { payloadParser.parseStringPayload(payload = any()) } returns payload

                    handler.handleInteraction(
                        headers = LinkedMultiValueMap(),
                        payload = "dummy-payload",
                    )

                    verify(exactly = 1) {
                        commandExecutor.execute(command = match<Command<*>> { it is InteractionCommand })
                    }
                    verify(exactly = 0) {
                        commandExecutor.execute(command = match<Command<*>> { it is ReplaceTextResponseCommand })
                    }
                }
            }
        }

        given("handleInteraction for REJECT on a context-routed type (MEETING_CREATE_REQUEST)") {
            `when`("handler processes the payload") {
                then("commandExecutor routes the reject through an InteractionCommand, not the legacy path") {
                    clearMocks(payloadParser, commandExecutor, applicationEventPublisher)
                    val payload =
                        createInteractionPayloadInput(
                            commandDetailType = CommandDetailType.MEETING_CREATE_REQUEST,
                            currentAction = selectedRejectButtonStates(),
                            states = listOf(selectedRejectButtonStates()),
                            idempotencyKey = UUID.randomUUID(),
                        )
                    every { payloadParser.parseStringPayload(payload = any()) } returns payload

                    handler.handleInteraction(
                        headers = LinkedMultiValueMap(),
                        payload = "dummy-payload",
                    )

                    verify(exactly = 1) {
                        commandExecutor.execute(command = match<Command<*>> { it is InteractionCommand })
                    }
                    verify(exactly = 0) {
                        commandExecutor.execute(command = match<Command<*>> { it is ReplaceTextResponseCommand })
                    }
                }
            }
        }
    })
