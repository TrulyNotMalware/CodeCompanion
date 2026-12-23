package dev.notypie.domain.command.context

import dev.notypie.domain.command.createCommandBasicInfo
import dev.notypie.domain.command.createInboundInteraction
import dev.notypie.domain.command.createIntentQueue
import dev.notypie.domain.command.entity.CommandDetailType
import dev.notypie.domain.command.entity.context.IgnoredSubmissionContext
import dev.notypie.domain.command.entity.context.form.AddParticipantParsed
import dev.notypie.domain.command.entity.context.form.AddParticipantSubmissionContext
import dev.notypie.domain.command.entity.context.form.CveSubscribeParsed
import dev.notypie.domain.command.entity.context.form.CveSubscribeSubmissionContext
import dev.notypie.domain.command.entity.context.form.CveUnsubscribeParsed
import dev.notypie.domain.command.entity.context.form.CveUnsubscribeSubmissionContext
import dev.notypie.domain.command.entity.context.form.DeclineReasonParsed
import dev.notypie.domain.command.entity.context.form.DeclineReasonSubmissionContext
import dev.notypie.domain.command.entity.context.form.NoticeTarget
import dev.notypie.domain.command.entity.context.form.RemoveParticipantParsed
import dev.notypie.domain.command.entity.context.form.RemoveParticipantSubmissionContext
import dev.notypie.domain.command.entity.context.form.RescheduleMeetingParsed
import dev.notypie.domain.command.entity.context.form.RescheduleMeetingSubmissionContext
import dev.notypie.domain.command.entity.context.form.StandupAnswerParsed
import dev.notypie.domain.command.entity.context.form.StandupAnswerSubmissionContext
import dev.notypie.domain.command.entity.context.form.StandupSetupParsed
import dev.notypie.domain.command.entity.context.form.StandupSetupSubmissionContext
import dev.notypie.domain.command.intent.CommandIntent
import dev.notypie.domain.command.intent.StandupAnswerConfirmation
import dev.notypie.domain.command.outbound.ConversationTarget
import dev.notypie.domain.command.outbound.MessageRef
import dev.notypie.domain.command.outbound.OutboundMessage
import dev.notypie.domain.meet.entity.RejectReason
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

class SubmissionContextsTest :
    BehaviorSpec({
        val interaction = createInboundInteraction()

        given("AddParticipantSubmissionContext with a parsed model") {
            val meetingUid = UUID.randomUUID()
            val intents = createIntentQueue()
            val context =
                AddParticipantSubmissionContext(
                    commandBasicInfo = createCommandBasicInfo(),
                    intents = intents,
                    model =
                        AddParticipantParsed(
                            meetingUid = meetingUid,
                            requesterId = "U_HOST",
                            participantUserIds = listOf("U_A", "U_B"),
                            listHandle = null,
                        ),
                )

            `when`("handleInteraction runs") {
                val output = context.handleInteraction(interaction = interaction)

                then("it succeeds and emits the AddParticipant intent") {
                    output.ok shouldBe true
                    output.commandDetailType shouldBe CommandDetailType.MEETING_ADD_PARTICIPANT_SUBMIT
                    val intent = intents.drainSnapshot().filterIsInstance<CommandIntent.AddParticipant>().single()
                    intent.meetingUid shouldBe meetingUid
                    intent.requesterId shouldBe "U_HOST"
                    intent.participantUserIds shouldContainExactly listOf("U_A", "U_B")
                }
            }
        }

        given("RemoveParticipantSubmissionContext with a parsed model") {
            val meetingUid = UUID.randomUUID()
            val intents = createIntentQueue()
            val context =
                RemoveParticipantSubmissionContext(
                    commandBasicInfo = createCommandBasicInfo(),
                    intents = intents,
                    model =
                        RemoveParticipantParsed(
                            meetingUid = meetingUid,
                            requesterId = "U_HOST",
                            participantUserIds = listOf("U_A", "U_B"),
                            listHandle = null,
                        ),
                )

            `when`("handleInteraction runs") {
                val output = context.handleInteraction(interaction = interaction)

                then("it succeeds and emits the RemoveParticipant intent") {
                    output.ok shouldBe true
                    output.commandDetailType shouldBe CommandDetailType.MEETING_REMOVE_PARTICIPANT_SUBMIT
                    val intent = intents.drainSnapshot().filterIsInstance<CommandIntent.RemoveParticipant>().single()
                    intent.meetingUid shouldBe meetingUid
                    intent.requesterId shouldBe "U_HOST"
                    intent.participantUserIds shouldContainExactly listOf("U_A", "U_B")
                }
            }
        }

        given("RescheduleMeetingSubmissionContext with a parsed model") {
            val meetingUid = UUID.randomUUID()
            val intents = createIntentQueue()
            val context =
                RescheduleMeetingSubmissionContext(
                    commandBasicInfo = createCommandBasicInfo(),
                    intents = intents,
                    model =
                        RescheduleMeetingParsed(
                            meetingUid = meetingUid,
                            requesterId = "U_HOST",
                            newStartAt = LocalDateTime.of(2026, 10, 1, 14, 30),
                            newEndAt = LocalDateTime.of(2026, 10, 1, 16, 0),
                            newTitle = "Design sync",
                            listHandle = null,
                        ),
                )

            `when`("handleInteraction runs") {
                val output = context.handleInteraction(interaction = interaction)

                then("it succeeds and emits the RescheduleMeeting intent") {
                    output.ok shouldBe true
                    val intent = intents.drainSnapshot().filterIsInstance<CommandIntent.RescheduleMeeting>().single()
                    intent.meetingUid shouldBe meetingUid
                    intent.newStartAt shouldBe LocalDateTime.of(2026, 10, 1, 14, 30)
                    intent.newEndAt shouldBe LocalDateTime.of(2026, 10, 1, 16, 0)
                    intent.newTitle shouldBe "Design sync"
                }
            }
        }

        given("DeclineReasonSubmissionContext") {
            val key = UUID.randomUUID()

            fun model(notice: NoticeTarget) =
                DeclineReasonParsed(
                    meetingIdempotencyKey = key,
                    participantUserId = "U_P",
                    reason = RejectReason.OTHER,
                    reasonDetail = "family matters",
                    notice = notice,
                )

            `when`("the notice target is an Update") {
                val intents = createIntentQueue()
                val context =
                    DeclineReasonSubmissionContext(
                        commandBasicInfo = createCommandBasicInfo(),
                        intents = intents,
                        model = model(notice = NoticeTarget.Update(channel = "C_N", messageTs = "1.2")),
                    )
                val output = context.handleInteraction(interaction = interaction)

                then("the attendance intent and the notice update are both emitted, persistence first") {
                    output.ok shouldBe true
                    val effects = intents.drainSnapshot()
                    effects.indexOfFirst { it is CommandIntent.MeetingAttendanceUpdate } shouldBe 0
                    effects.indexOfFirst { it is OutboundMessage.UpdateMessage } shouldBe 1
                    val intent = effects.filterIsInstance<CommandIntent.MeetingAttendanceUpdate>().single()
                    intent.meetingIdempotencyKey shouldBe key
                    intent.isAttending shouldBe false
                    intent.absentReason shouldBe RejectReason.OTHER
                    intent.absentReasonDetail shouldBe "family matters"
                    val update = effects.filterIsInstance<OutboundMessage.UpdateMessage>().single()
                    update.ref.conversation.id shouldBe "C_N"
                    update.content.markdown shouldContain "family matters"
                }
            }

            `when`("the notice target is None") {
                val intents = createIntentQueue()
                val context =
                    DeclineReasonSubmissionContext(
                        commandBasicInfo = createCommandBasicInfo(),
                        intents = intents,
                        model = model(notice = NoticeTarget.None),
                    )
                context.handleInteraction(interaction = interaction)

                then("only the message update is suppressed") {
                    val effects = intents.drainSnapshot()
                    effects.filterIsInstance<CommandIntent.MeetingAttendanceUpdate>().shouldHaveSize(1)
                    effects.filterIsInstance<OutboundMessage.UpdateMessage>().shouldBeEmpty()
                }
            }

            `when`("the note was too long to store") {
                val intents = createIntentQueue()
                DeclineReasonSubmissionContext(
                    commandBasicInfo = createCommandBasicInfo(),
                    intents = intents,
                    model =
                        model(notice = NoticeTarget.Update(channel = "C_N", messageTs = "1.2"))
                            .copy(reasonDetail = null, detailTooLong = true),
                ).handleInteraction(interaction = interaction)

                then("the decline is recorded without a detail and the participant is told the note was not saved") {
                    val effects = intents.drainSnapshot()
                    val intent = effects.filterIsInstance<CommandIntent.MeetingAttendanceUpdate>().single()
                    intent.absentReason shouldBe RejectReason.OTHER
                    intent.absentReasonDetail shouldBe null
                    val update = effects.filterIsInstance<OutboundMessage.UpdateMessage>().single()
                    update.content.markdown shouldContain "was not saved"
                }
            }
        }

        given("StandupAnswerSubmissionContext") {
            val sessionUid = UUID.randomUUID()
            val updateNotice =
                StandupAnswerConfirmation.UpdateNotice(
                    ref = MessageRef(conversation = ConversationTarget(id = "C"), messageId = "1"),
                )
            val ephemeral = StandupAnswerConfirmation.Ephemeral(channel = ConversationTarget(id = "C_CMD"))

            fun model(responses: List<String>, confirmation: StandupAnswerConfirmation) =
                StandupAnswerParsed(
                    sessionUid = sessionUid,
                    userId = "U_M",
                    responses = responses,
                    confirmation = confirmation,
                )

            `when`("responses are present with an UpdateNotice confirmation") {
                val intents = createIntentQueue()
                StandupAnswerSubmissionContext(
                    commandBasicInfo = createCommandBasicInfo(),
                    intents = intents,
                    model = model(responses = listOf("a"), confirmation = updateNotice),
                ).handleInteraction(interaction = interaction)

                then("the record intent carries the notice and no update goes out before the outcome is known") {
                    val effects = intents.drainSnapshot()
                    effects.filterIsInstance<CommandIntent.RecordStandupAnswer>().single().confirmation shouldBe
                        updateNotice
                    effects.filterIsInstance<OutboundMessage.UpdateMessage>().shouldBeEmpty()
                }
            }

            `when`("responses are present with an Ephemeral confirmation from /standup answer") {
                val intents = createIntentQueue()
                StandupAnswerSubmissionContext(
                    commandBasicInfo = createCommandBasicInfo(),
                    intents = intents,
                    model = model(responses = listOf("a"), confirmation = ephemeral),
                ).handleInteraction(interaction = interaction)

                then("the record intent carries the ephemeral confirmation and nothing goes out yet") {
                    val effects = intents.drainSnapshot()
                    effects.filterIsInstance<CommandIntent.RecordStandupAnswer>().single().confirmation shouldBe
                        ephemeral
                    effects.filterIsInstance<OutboundMessage>().shouldBeEmpty()
                }
            }

            `when`("responses are empty and the confirmation is an Ephemeral") {
                val intents = createIntentQueue()
                StandupAnswerSubmissionContext(
                    commandBasicInfo = createCommandBasicInfo(),
                    intents = intents,
                    model = model(responses = emptyList(), confirmation = ephemeral),
                ).handleInteraction(interaction = interaction)

                then("nothing is recorded and there is no message to collapse") {
                    intents.drainSnapshot().shouldBeEmpty()
                }
            }

            `when`("responses are empty but the confirmation is an UpdateNotice") {
                val intents = createIntentQueue()
                StandupAnswerSubmissionContext(
                    commandBasicInfo = createCommandBasicInfo(),
                    intents = intents,
                    model = model(responses = emptyList(), confirmation = updateNotice),
                ).handleInteraction(interaction = interaction)

                then("persistence is suppressed but the update still goes out") {
                    val effects = intents.drainSnapshot()
                    effects.filterIsInstance<CommandIntent.RecordStandupAnswer>().shouldBeEmpty()
                    effects.filterIsInstance<OutboundMessage.UpdateMessage>().single().ref shouldBe updateNotice.ref
                }
            }
        }

        given("StandupSetupSubmissionContext with a parsed model") {
            val intents = createIntentQueue()
            val context =
                StandupSetupSubmissionContext(
                    commandBasicInfo = createCommandBasicInfo(),
                    intents = intents,
                    model =
                        StandupSetupParsed(
                            name = "daily",
                            creatorId = "U_C",
                            commandChannel = "C_CMD",
                            summaryChannel = "C_SUM",
                            questions = listOf("Q1"),
                            memberIds = listOf("U_A"),
                            weekdays = setOf(DayOfWeek.MONDAY),
                            triggerLocalTime = LocalTime.of(10, 0),
                            cutoffMinutes = 120L,
                            timezone = ZoneId.of("Asia/Seoul"),
                        ),
                )

            `when`("handleInteraction runs") {
                val output = context.handleInteraction(interaction = interaction)

                then("it emits the CreateStandupRoutine intent verbatim") {
                    output.ok shouldBe true
                    val intent = intents.drainSnapshot().filterIsInstance<CommandIntent.CreateStandupRoutine>().single()
                    intent.name shouldBe "daily"
                    intent.weekdays shouldBe setOf(DayOfWeek.MONDAY)
                }
            }
        }

        given("the CVE subscription contexts") {
            `when`("subscribe and unsubscribe models are accepted") {
                val subscribeIntents = createIntentQueue()
                CveSubscribeSubmissionContext(
                    commandBasicInfo = createCommandBasicInfo(),
                    intents = subscribeIntents,
                    model = CveSubscribeParsed(userId = "U", topicKeys = listOf("spring")),
                ).handleInteraction(interaction = interaction)

                val unsubscribeIntents = createIntentQueue()
                CveUnsubscribeSubmissionContext(
                    commandBasicInfo = createCommandBasicInfo(),
                    intents = unsubscribeIntents,
                    model = CveUnsubscribeParsed(userId = "U", topicKeys = emptyList()),
                ).handleInteraction(interaction = interaction)

                then("each emits its intent, empty key lists included") {
                    subscribeIntents
                        .drainSnapshot()
                        .filterIsInstance<CommandIntent.CveSubscribe>()
                        .single()
                        .topicKeys shouldContainExactly listOf("spring")
                    unsubscribeIntents
                        .drainSnapshot()
                        .filterIsInstance<CommandIntent.CveUnsubscribe>()
                        .single()
                        .topicKeys
                        .shouldBeEmpty()
                }
            }
        }

        given("IgnoredSubmissionContext") {
            val intents = createIntentQueue()
            val context =
                IgnoredSubmissionContext(
                    commandBasicInfo = createCommandBasicInfo(),
                    intents = intents,
                    detailType = CommandDetailType.STANDUP_ANSWER_SUBMIT,
                )

            `when`("handleInteraction runs") {
                val output = context.handleInteraction(interaction = interaction)

                then("it succeeds with the routed detail type and queues nothing — not even a replacement message") {
                    output.ok shouldBe true
                    output.commandDetailType shouldBe CommandDetailType.STANDUP_ANSWER_SUBMIT
                    intents.drainSnapshot().shouldBeEmpty()
                }

                then("it is a plain success, not the ReactionContext default") {
                    context.shouldBeInstanceOf<IgnoredSubmissionContext>()
                }
            }
        }
    })
