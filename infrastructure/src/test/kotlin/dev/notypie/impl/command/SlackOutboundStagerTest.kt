package dev.notypie.impl.command

import ch.qos.logback.classic.Level
import dev.notypie.domain.command.createCommandBasicInfo
import dev.notypie.domain.command.dto.modals.ApprovalContents
import dev.notypie.domain.command.entity.CommandDetailType
import dev.notypie.domain.command.outbound.ConversationTarget
import dev.notypie.domain.command.outbound.MessageContent
import dev.notypie.domain.command.outbound.MessageRef
import dev.notypie.domain.command.outbound.ModalForm
import dev.notypie.domain.command.outbound.ModalOpenHandle
import dev.notypie.domain.command.outbound.OutboundMessage
import dev.notypie.domain.command.outbound.ResponseReplaceHandle
import dev.notypie.domain.command.outbound.TopicOption
import dev.notypie.domain.command.outbound.UserRef
import dev.notypie.domain.standup.createRoutineDto
import dev.notypie.domain.standup.createStandupSessionDto
import dev.notypie.impl.command.event.OpenViewEvent
import dev.notypie.impl.command.event.OutboundMessageEnqueued
import dev.notypie.impl.command.event.createOpenViewEvent
import dev.notypie.logging.captureLogs
import dev.notypie.logging.messagesAt
import dev.notypie.repository.standup.StandupRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID

private const val LIST_RESPONSE_URL = "https://hooks.slack.com/actions/T1/1/list"
private val FIXED_NOW = LocalDateTime.of(2026, 10, 27, 9, 30, 15)

class SlackOutboundStagerTest :
    BehaviorSpec({
        val slackEventBuilder = mockk<SlackApiEventConstructor>()
        val standupRepository = mockk<StandupRepository>()
        val stager =
            SlackOutboundStager(
                slackEventBuilder = slackEventBuilder,
                standupRepository = standupRepository,
                clock = Clock.fixed(FIXED_NOW.toInstant(ZoneOffset.UTC), ZoneOffset.UTC),
            )

        beforeContainer { testCase -> if (testCase.parent == null) clearMocks(slackEventBuilder, standupRepository) }

        val basicInfo = createCommandBasicInfo()
        val target = ConversationTarget(id = basicInfo.channel)

        given("messages staged in order") {
            val parts =
                (1..3).map { index ->
                    OutboundMessage.ChannelMessage(
                        target = target,
                        content = MessageContent.Text(headline = "($index/3)", markdown = "part $index"),
                    )
                }

            `when`("stageInOrder is called") {
                val event = stager.stageInOrder(messages = parts, basicInfo = basicInfo)

                then("one event carries the first part with the rest as its continuation") {
                    val enqueued = event.shouldBeInstanceOf<OutboundMessageEnqueued>()
                    enqueued.payload.message shouldBe parts[0]
                    enqueued.payload.continuation shouldBe parts.drop(n = 1)
                    enqueued.payload.basicInfo shouldBe basicInfo
                    enqueued.idempotencyKey shouldBe basicInfo.idempotencyKey
                }
            }

            `when`("the list is empty or holds a modal") {
                then("it is refused, since neither can ride the outbox") {
                    shouldThrow<IllegalArgumentException> {
                        stager.stageInOrder(messages = emptyList(), basicInfo = basicInfo)
                    }
                    shouldThrow<IllegalArgumentException> {
                        stager.stageInOrder(
                            messages =
                                listOf(
                                    OutboundMessage.OpenModal(
                                        handle = ModalOpenHandle(raw = "trigger"),
                                        form = ModalForm.CveSubscribe(topics = emptyList()),
                                    ),
                                ),
                            basicInfo = basicInfo,
                        )
                    }
                }
            }
        }

        given("a ChannelMessage with Text content") {
            val message =
                OutboundMessage.ChannelMessage(
                    target = target,
                    content = MessageContent.Text(headline = "hi", markdown = "hello world"),
                    detailType = CommandDetailType.DAILY_AGENDA,
                )

            `when`("stage is called") {
                val event = stager.stage(message = message, basicInfo = basicInfo)

                then("it is enqueued transport-neutral, carrying the message and command context") {
                    val enqueued = event.shouldBeInstanceOf<OutboundMessageEnqueued>()
                    enqueued.payload.message shouldBe message
                    enqueued.payload.basicInfo shouldBe basicInfo
                    enqueued.idempotencyKey shouldBe basicInfo.idempotencyKey
                }
            }
        }

        given("an Ephemeral with a recipient") {
            val message =
                OutboundMessage.Ephemeral(
                    target = target,
                    recipient = UserRef(id = "U_TARGET"),
                    content = MessageContent.Text(headline = null, markdown = "secret"),
                )

            `when`("stage is called") {
                val event = stager.stage(message = message, basicInfo = basicInfo)

                then("it is enqueued transport-neutral without touching the renderer") {
                    event.shouldBeInstanceOf<OutboundMessageEnqueued>().payload.message shouldBe message
                }
            }
        }

        given("an Approval") {
            val approval =
                ApprovalContents(
                    reason = "approve this",
                    subTitle = "Sprint Planning",
                    publisherId = basicInfo.publisherId,
                    idempotencyKey = basicInfo.idempotencyKey,
                    commandDetailType = CommandDetailType.MEETING_APPROVAL_REQUEST,
                )
            val message =
                OutboundMessage.Approval(
                    target = target,
                    recipient = UserRef(id = "U_PARTICIPANT"),
                    approval = approval,
                )

            `when`("stage is called") {
                val event = stager.stage(message = message, basicInfo = basicInfo)

                then("it is enqueued transport-neutral") {
                    event.shouldBeInstanceOf<OutboundMessageEnqueued>().payload.message shouldBe message
                }
            }
        }

        given("an OpenModal with a Reschedule form") {
            val meetingUid = UUID.randomUUID()
            val meetingStartAt = LocalDateTime.of(2026, 11, 3, 10, 0)
            val meetingEndAt = meetingStartAt.plusMinutes(90L)
            val message =
                OutboundMessage.OpenModal(
                    handle = ModalOpenHandle(raw = "trigger-reschedule"),
                    form =
                        ModalForm.Reschedule(
                            meetingUid = meetingUid,
                            requesterId = "U_HOST",
                            channel = ConversationTarget(id = "C_LIST"),
                            listHandle = ResponseReplaceHandle(raw = LIST_RESPONSE_URL),
                            currentStartAt = meetingStartAt,
                            currentEndAt = meetingEndAt,
                            currentTitle = "Design sync",
                        ),
                )

            `when`("stage is called") {
                every {
                    slackEventBuilder.openRescheduleMeetingModalRequest(
                        commandBasicInfo = any(),
                        commandDetailType = any(),
                        triggerId = any(),
                        meetingUid = any(),
                        requesterId = any(),
                        channel = any(),
                        currentStartAt = any(),
                        currentEndAt = any(),
                        currentTitle = any(),
                        listResponseUrl = any(),
                    )
                } returns createOpenViewEvent(commandDetailType = CommandDetailType.MEETING_RESCHEDULE_REQUEST)

                val (_, logs) =
                    captureLogs(loggerName = SlackOutboundStager::class.java.name) {
                        stager.stage(message = message, basicInfo = basicInfo)
                    }

                then("delegates with the ferried channel, list response URL and the meeting's carried values") {
                    verify(exactly = 1) {
                        slackEventBuilder.openRescheduleMeetingModalRequest(
                            commandBasicInfo = basicInfo,
                            commandDetailType = CommandDetailType.MEETING_RESCHEDULE_REQUEST,
                            triggerId = "trigger-reschedule",
                            meetingUid = meetingUid,
                            requesterId = "U_HOST",
                            channel = "C_LIST",
                            currentStartAt = meetingStartAt,
                            currentEndAt = meetingEndAt,
                            currentTitle = "Design sync",
                            listResponseUrl = LIST_RESPONSE_URL,
                        )
                    }
                }

                then("nothing is logged at WARN") {
                    logs.messagesAt(level = Level.WARN).shouldBeEmpty()
                }
            }
        }

        given("an OpenModal with a Reschedule form from a list rendered before the start was carried") {
            val meetingUid = UUID.randomUUID()
            val message =
                OutboundMessage.OpenModal(
                    handle = ModalOpenHandle(raw = "trigger-reschedule-old"),
                    form =
                        ModalForm.Reschedule(
                            meetingUid = meetingUid,
                            requesterId = "U_HOST",
                            channel = ConversationTarget(id = "C_LIST"),
                            listHandle = null,
                            currentStartAt = null,
                            currentEndAt = null,
                            currentTitle = "",
                        ),
                )

            `when`("stage is called") {
                val startSlot = slot<LocalDateTime>()
                every {
                    slackEventBuilder.openRescheduleMeetingModalRequest(
                        commandBasicInfo = any(),
                        commandDetailType = any(),
                        triggerId = any(),
                        meetingUid = any(),
                        requesterId = any(),
                        channel = any(),
                        currentStartAt = capture(startSlot),
                        currentEndAt = any(),
                        currentTitle = any(),
                        listResponseUrl = any(),
                    )
                } returns createOpenViewEvent(commandDetailType = CommandDetailType.MEETING_RESCHEDULE_REQUEST)

                val (event, logs) =
                    captureLogs(loggerName = SlackOutboundStager::class.java.name) {
                        stager.stage(message = message, basicInfo = basicInfo)
                    }

                then("the modal still opens, pre-filled with the injected clock's time") {
                    event.shouldBeInstanceOf<OpenViewEvent>()
                    verify(exactly = 1) {
                        slackEventBuilder.openRescheduleMeetingModalRequest(
                            commandBasicInfo = basicInfo,
                            commandDetailType = CommandDetailType.MEETING_RESCHEDULE_REQUEST,
                            triggerId = "trigger-reschedule-old",
                            meetingUid = meetingUid,
                            requesterId = "U_HOST",
                            channel = "C_LIST",
                            currentStartAt = any(),
                            currentEndAt = any(),
                            currentTitle = any(),
                            listResponseUrl = "",
                        )
                    }
                    startSlot.captured shouldBe FIXED_NOW
                }

                then("one WARN names the meeting uid") {
                    logs.messagesAt(level = Level.WARN) shouldContainExactly
                        listOf(
                            "Reschedule click carried no usable meeting start " +
                                "(a list rendered by an earlier release or an unparsable value); " +
                                "pre-filling the current time for meetingUid=$meetingUid",
                        )
                }
            }
        }

        given("an OpenModal with a Reschedule form and a blank trigger") {
            val message =
                OutboundMessage.OpenModal(
                    handle = ModalOpenHandle(raw = ""),
                    form =
                        ModalForm.Reschedule(
                            meetingUid = UUID.randomUUID(),
                            requesterId = "U_HOST",
                            channel = ConversationTarget(id = "C_LIST"),
                            listHandle = null,
                            currentStartAt = null,
                            currentEndAt = null,
                            currentTitle = "",
                        ),
                )

            `when`("stage is called") {
                val event = stager.stage(message = message, basicInfo = basicInfo)

                then("a blank trigger yields null (an accidental builder call would throw, unstubbed)") {
                    event shouldBe null
                }
            }
        }

        given("an OpenModal with an AddParticipant form") {
            val meetingUid = UUID.randomUUID()
            val message =
                OutboundMessage.OpenModal(
                    handle = ModalOpenHandle(raw = "trigger-add"),
                    form =
                        ModalForm.AddParticipant(
                            meetingUid = meetingUid,
                            requesterId = "U_HOST",
                            channel = ConversationTarget(id = "C_LIST"),
                            listHandle = ResponseReplaceHandle(raw = LIST_RESPONSE_URL),
                        ),
                )

            `when`("stage is called") {
                every {
                    slackEventBuilder.openAddParticipantModalRequest(
                        commandBasicInfo = any(),
                        commandDetailType = any(),
                        triggerId = any(),
                        meetingUid = any(),
                        requesterId = any(),
                        channel = any(),
                        listResponseUrl = any(),
                    )
                } returns createOpenViewEvent(commandDetailType = CommandDetailType.MEETING_ADD_PARTICIPANT_REQUEST)

                stager.stage(message = message, basicInfo = basicInfo)

                then("delegates to openAddParticipantModalRequest with the ferried channel and list response URL") {
                    verify(exactly = 1) {
                        slackEventBuilder.openAddParticipantModalRequest(
                            commandBasicInfo = basicInfo,
                            commandDetailType = CommandDetailType.MEETING_ADD_PARTICIPANT_REQUEST,
                            triggerId = "trigger-add",
                            meetingUid = meetingUid,
                            requesterId = "U_HOST",
                            channel = "C_LIST",
                            listResponseUrl = LIST_RESPONSE_URL,
                        )
                    }
                }
            }
        }

        given("an OpenModal with a RemoveParticipant form") {
            val meetingUid = UUID.randomUUID()
            val message =
                OutboundMessage.OpenModal(
                    handle = ModalOpenHandle(raw = "trigger-add"),
                    form =
                        ModalForm.RemoveParticipant(
                            meetingUid = meetingUid,
                            requesterId = "U_HOST",
                            channel = ConversationTarget(id = "C_LIST"),
                            listHandle = ResponseReplaceHandle(raw = LIST_RESPONSE_URL),
                        ),
                )

            `when`("stage is called") {
                every {
                    slackEventBuilder.openRemoveParticipantModalRequest(
                        commandBasicInfo = any(),
                        commandDetailType = any(),
                        triggerId = any(),
                        meetingUid = any(),
                        requesterId = any(),
                        channel = any(),
                        listResponseUrl = any(),
                    )
                } returns createOpenViewEvent(commandDetailType = CommandDetailType.MEETING_REMOVE_PARTICIPANT_REQUEST)

                stager.stage(message = message, basicInfo = basicInfo)

                then("delegates to openRemoveParticipantModalRequest with the ferried channel and list response URL") {
                    verify(exactly = 1) {
                        slackEventBuilder.openRemoveParticipantModalRequest(
                            commandBasicInfo = basicInfo,
                            commandDetailType = CommandDetailType.MEETING_REMOVE_PARTICIPANT_REQUEST,
                            triggerId = "trigger-add",
                            meetingUid = meetingUid,
                            requesterId = "U_HOST",
                            channel = "C_LIST",
                            listResponseUrl = LIST_RESPONSE_URL,
                        )
                    }
                }
            }
        }

        given("an OpenModal with an AddParticipant form and a blank trigger") {
            val message =
                OutboundMessage.OpenModal(
                    handle = ModalOpenHandle(raw = ""),
                    form =
                        ModalForm.AddParticipant(
                            meetingUid = UUID.randomUUID(),
                            requesterId = "U_HOST",
                            channel = ConversationTarget(id = "C_LIST"),
                            listHandle = null,
                        ),
                )

            `when`("stage is called") {
                val event = stager.stage(message = message, basicInfo = basicInfo)

                then("a blank trigger yields null (an accidental builder call would throw, unstubbed)") {
                    event shouldBe null
                }
            }
        }

        given("an OpenModal with a RemoveParticipant form and a blank trigger") {
            val message =
                OutboundMessage.OpenModal(
                    handle = ModalOpenHandle(raw = ""),
                    form =
                        ModalForm.RemoveParticipant(
                            meetingUid = UUID.randomUUID(),
                            requesterId = "U_HOST",
                            channel = ConversationTarget(id = "C_LIST"),
                            listHandle = null,
                        ),
                )

            `when`("stage is called") {
                val event = stager.stage(message = message, basicInfo = basicInfo)

                then("a blank trigger yields null (an accidental builder call would throw, unstubbed)") {
                    event shouldBe null
                }
            }
        }

        given("an OpenModal with a StandupSetup form") {
            val message =
                OutboundMessage.OpenModal(
                    handle = ModalOpenHandle(raw = "trigger-setup"),
                    form =
                        ModalForm.StandupSetup(
                            creatorId = "U_CREATOR",
                            commandChannel = ConversationTarget(id = "C_SETUP"),
                        ),
                )

            `when`("stage is called") {
                every {
                    slackEventBuilder.openStandupSetupModalRequest(
                        commandBasicInfo = any(),
                        commandDetailType = any(),
                        triggerId = any(),
                        creatorId = any(),
                        commandChannel = any(),
                    )
                } returns createOpenViewEvent(commandDetailType = CommandDetailType.STANDUP_SETUP_REQUEST)

                stager.stage(message = message, basicInfo = basicInfo)

                then("delegates to openStandupSetupModalRequest with STANDUP_SETUP_REQUEST and the ferried channel") {
                    verify(exactly = 1) {
                        slackEventBuilder.openStandupSetupModalRequest(
                            commandBasicInfo = basicInfo,
                            commandDetailType = CommandDetailType.STANDUP_SETUP_REQUEST,
                            triggerId = "trigger-setup",
                            creatorId = "U_CREATOR",
                            commandChannel = "C_SETUP",
                        )
                    }
                }
            }
        }

        given("an OpenModal with a StandupSetup form and a blank trigger") {
            val message =
                OutboundMessage.OpenModal(
                    handle = ModalOpenHandle(raw = ""),
                    form =
                        ModalForm.StandupSetup(
                            creatorId = "U_CREATOR",
                            commandChannel = ConversationTarget(id = "C_SETUP"),
                        ),
                )

            `when`("stage is called") {
                val event = stager.stage(message = message, basicInfo = basicInfo)

                then("a blank trigger yields null (an accidental builder call would throw, unstubbed)") {
                    event shouldBe null
                }
            }
        }

        given("an OpenModal with a StandupFill form") {
            val routineUid = UUID.randomUUID()
            val sessionUid = UUID.randomUUID()
            val sessionDate = LocalDate.of(2026, 5, 4)
            val message =
                OutboundMessage.OpenModal(
                    handle = ModalOpenHandle(raw = "trigger-fill"),
                    form =
                        ModalForm.StandupFill(
                            sessionUid = sessionUid,
                            routineUid = routineUid,
                            requesterId = "U_STANDUP",
                            originNotice =
                                MessageRef(
                                    conversation = ConversationTarget(id = "D_NOTICE"),
                                    messageId = "1700000000.000600",
                                ),
                        ),
                )

            `when`("stage is called with an existing session") {
                every { standupRepository.getRoutine(routineUid = routineUid) } returns
                    createRoutineDto(
                        routineUid = routineUid,
                        name = "Daily Standup",
                        questions = listOf("Yesterday?", "Today?"),
                    )
                every { standupRepository.findSession(sessionUid = sessionUid) } returns
                    createStandupSessionDto(
                        sessionUid = sessionUid,
                        routineUid = routineUid,
                        sessionDate = sessionDate,
                    )
                every {
                    slackEventBuilder.openStandupModalRequest(
                        commandBasicInfo = any(),
                        commandDetailType = any(),
                        triggerId = any(),
                        sessionUid = any(),
                        routineName = any(),
                        sessionDate = any(),
                        questions = any(),
                        userId = any(),
                        noticeChannel = any(),
                        noticeMessageTs = any(),
                    )
                } returns createOpenViewEvent(commandDetailType = CommandDetailType.STANDUP_PROMPT)

                stager.stage(message = message, basicInfo = basicInfo)

                then("loads routine/session and delegates to openStandupModalRequest with STANDUP_PROMPT") {
                    verify(exactly = 1) {
                        slackEventBuilder.openStandupModalRequest(
                            commandBasicInfo = basicInfo,
                            commandDetailType = CommandDetailType.STANDUP_PROMPT,
                            triggerId = "trigger-fill",
                            sessionUid = sessionUid,
                            routineName = "Daily Standup",
                            sessionDate = sessionDate,
                            questions = listOf("Yesterday?", "Today?"),
                            userId = "U_STANDUP",
                            noticeChannel = "D_NOTICE",
                            noticeMessageTs = "1700000000.000600",
                        )
                    }
                }
            }
        }

        given("an OpenModal with a StandupFill form whose session is missing") {
            val routineUid = UUID.randomUUID()
            val sessionUid = UUID.randomUUID()
            val message =
                OutboundMessage.OpenModal(
                    handle = ModalOpenHandle(raw = "trigger-fill"),
                    form =
                        ModalForm.StandupFill(
                            sessionUid = sessionUid,
                            routineUid = routineUid,
                            requesterId = "U_STANDUP",
                            originNotice =
                                MessageRef(
                                    conversation = ConversationTarget(id = "D_NOTICE"),
                                    messageId = "1700000000.000600",
                                ),
                        ),
                )

            `when`("stage is called") {
                every { standupRepository.getRoutine(routineUid = routineUid) } returns
                    createRoutineDto(routineUid = routineUid)
                every { standupRepository.findSession(sessionUid = sessionUid) } returns null

                val event = stager.stage(message = message, basicInfo = basicInfo)

                then("a missing session yields null (an accidental modal open would throw, unstubbed)") {
                    event shouldBe null
                }
            }
        }

        given("an OpenModal with a StandupFill form and a blank trigger") {
            val message =
                OutboundMessage.OpenModal(
                    handle = ModalOpenHandle(raw = ""),
                    form =
                        ModalForm.StandupFill(
                            sessionUid = UUID.randomUUID(),
                            routineUid = UUID.randomUUID(),
                            requesterId = "U_STANDUP",
                            originNotice =
                                MessageRef(
                                    conversation = ConversationTarget(id = "D_NOTICE"),
                                    messageId = "1700000000.000600",
                                ),
                        ),
                )

            `when`("stage is called") {
                val event = stager.stage(message = message, basicInfo = basicInfo)

                then("a blank trigger yields null without touching the repository (unstubbed calls would throw)") {
                    event shouldBe null
                }
            }
        }

        given("an OpenModal with a CveSubscribe form") {
            val topics = listOf(TopicOption(key = "kotlin", label = "Kotlin"))
            val message =
                OutboundMessage.OpenModal(
                    handle = ModalOpenHandle(raw = "trigger-subscribe"),
                    form = ModalForm.CveSubscribe(topics = topics),
                )

            `when`("stage is called") {
                every {
                    slackEventBuilder.openCveSubscribeModalRequest(
                        commandBasicInfo = any(),
                        commandDetailType = any(),
                        triggerId = any(),
                        topics = any(),
                    )
                } returns createOpenViewEvent(commandDetailType = CommandDetailType.CVE_SUBSCRIBE_REQUEST)

                stager.stage(message = message, basicInfo = basicInfo)

                then("delegates to openCveSubscribeModalRequest with CVE_SUBSCRIBE_REQUEST and the topics") {
                    verify(exactly = 1) {
                        slackEventBuilder.openCveSubscribeModalRequest(
                            commandBasicInfo = basicInfo,
                            commandDetailType = CommandDetailType.CVE_SUBSCRIBE_REQUEST,
                            triggerId = "trigger-subscribe",
                            topics = topics,
                        )
                    }
                }
            }
        }

        given("an OpenModal with a CveSubscribe form and a blank trigger") {
            val message =
                OutboundMessage.OpenModal(
                    handle = ModalOpenHandle(raw = ""),
                    form = ModalForm.CveSubscribe(topics = listOf(TopicOption(key = "kotlin", label = "Kotlin"))),
                )

            `when`("stage is called") {
                val event = stager.stage(message = message, basicInfo = basicInfo)

                then("a blank trigger yields null (an accidental builder call would throw, unstubbed)") {
                    event shouldBe null
                }
            }
        }

        given("an OpenModal with a CveUnsubscribe form") {
            val topics = listOf(TopicOption(key = "cve-java", label = "Java CVE"))
            val message =
                OutboundMessage.OpenModal(
                    handle = ModalOpenHandle(raw = "trigger-unsubscribe"),
                    form = ModalForm.CveUnsubscribe(topics = topics),
                )

            `when`("stage is called") {
                every {
                    slackEventBuilder.openCveUnsubscribeModalRequest(
                        commandBasicInfo = any(),
                        commandDetailType = any(),
                        triggerId = any(),
                        topics = any(),
                    )
                } returns createOpenViewEvent(commandDetailType = CommandDetailType.CVE_UNSUBSCRIBE_REQUEST)

                stager.stage(message = message, basicInfo = basicInfo)

                then("delegates to openCveUnsubscribeModalRequest with CVE_UNSUBSCRIBE_REQUEST and the topics") {
                    verify(exactly = 1) {
                        slackEventBuilder.openCveUnsubscribeModalRequest(
                            commandBasicInfo = basicInfo,
                            commandDetailType = CommandDetailType.CVE_UNSUBSCRIBE_REQUEST,
                            triggerId = "trigger-unsubscribe",
                            topics = topics,
                        )
                    }
                }
            }
        }

        given("an OpenModal with a DeclineReason form") {
            val meetingKey = UUID.randomUUID()
            val message =
                OutboundMessage.OpenModal(
                    handle = ModalOpenHandle(raw = "trigger-decline"),
                    form =
                        ModalForm.DeclineReason(
                            meetingIdempotencyKey = meetingKey,
                            participantUserId = "U_PARTICIPANT",
                            meetingTitle = "Weekly sync",
                            originNotice =
                                MessageRef(
                                    conversation = ConversationTarget(id = "C_NOTICE"),
                                    messageId = "1700000000.000200",
                                ),
                        ),
                )

            `when`("stage is called") {
                every {
                    slackEventBuilder.openDeclineReasonModalRequest(
                        commandBasicInfo = any(),
                        commandDetailType = any(),
                        triggerId = any(),
                        meetingIdempotencyKey = any(),
                        participantUserId = any(),
                        meetingTitle = any(),
                        noticeChannel = any(),
                        noticeMessageTs = any(),
                    )
                } returns createOpenViewEvent(commandDetailType = CommandDetailType.MEETING_DECLINE_REASON)

                stager.stage(message = message, basicInfo = basicInfo)

                then("delegates to openDeclineReasonModalRequest with MEETING_DECLINE_REASON and the notice ref") {
                    verify(exactly = 1) {
                        slackEventBuilder.openDeclineReasonModalRequest(
                            commandBasicInfo = basicInfo,
                            commandDetailType = CommandDetailType.MEETING_DECLINE_REASON,
                            triggerId = "trigger-decline",
                            meetingIdempotencyKey = meetingKey,
                            participantUserId = "U_PARTICIPANT",
                            meetingTitle = "Weekly sync",
                            noticeChannel = "C_NOTICE",
                            noticeMessageTs = "1700000000.000200",
                        )
                    }
                }
            }
        }

        given("an OpenModal with a DeclineReason form and a blank trigger (no guard)") {
            val meetingKey = UUID.randomUUID()
            val message =
                OutboundMessage.OpenModal(
                    handle = ModalOpenHandle(raw = ""),
                    form =
                        ModalForm.DeclineReason(
                            meetingIdempotencyKey = meetingKey,
                            participantUserId = "U_PARTICIPANT",
                            meetingTitle = "",
                            originNotice = null,
                        ),
                )

            `when`("stage is called") {
                every {
                    slackEventBuilder.openDeclineReasonModalRequest(
                        commandBasicInfo = any(),
                        commandDetailType = any(),
                        triggerId = any(),
                        meetingIdempotencyKey = any(),
                        participantUserId = any(),
                        meetingTitle = any(),
                        noticeChannel = any(),
                        noticeMessageTs = any(),
                    )
                } returns createOpenViewEvent(commandDetailType = CommandDetailType.MEETING_DECLINE_REASON)

                stager.stage(message = message, basicInfo = basicInfo)

                then("DeclineReason has NO blank-trigger guard: the blank triggerId passes straight through") {
                    verify(exactly = 1) {
                        slackEventBuilder.openDeclineReasonModalRequest(
                            commandBasicInfo = basicInfo,
                            commandDetailType = CommandDetailType.MEETING_DECLINE_REASON,
                            triggerId = "",
                            meetingIdempotencyKey = meetingKey,
                            participantUserId = "U_PARTICIPANT",
                            meetingTitle = "",
                            noticeChannel = "",
                            noticeMessageTs = "",
                        )
                    }
                }
            }
        }
    })
