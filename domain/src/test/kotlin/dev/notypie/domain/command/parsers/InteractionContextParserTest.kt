package dev.notypie.domain.command.parsers

import dev.notypie.domain.TEST_NOW
import dev.notypie.domain.command.createInboundInteraction
import dev.notypie.domain.command.createIntentQueue
import dev.notypie.domain.command.createInteractionResponseInboundCommand
import dev.notypie.domain.command.entity.CommandDetailType
import dev.notypie.domain.command.entity.context.EmptyContext
import dev.notypie.domain.command.entity.context.IgnoredSubmissionContext
import dev.notypie.domain.command.entity.context.form.AddParticipantContext
import dev.notypie.domain.command.entity.context.form.ApprovalCallbackContext
import dev.notypie.domain.command.entity.context.form.CancelMeetingContext
import dev.notypie.domain.command.entity.context.form.MeetingApprovalResponseContext
import dev.notypie.domain.command.entity.context.form.RemoveParticipantContext
import dev.notypie.domain.command.entity.context.form.RequestMeetingContext
import dev.notypie.domain.command.entity.context.form.RescheduleMeetingContext
import dev.notypie.domain.command.entity.context.form.StandupAnswerSubmissionContext
import dev.notypie.domain.command.entity.context.form.StandupFillContext
import dev.notypie.domain.command.entity.context.form.StandupSlashContext
import dev.notypie.domain.command.entity.parsers.InteractionContextParser
import dev.notypie.domain.command.inbound.InboundSubmission
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.util.UUID
import kotlin.reflect.KClass

class InteractionContextParserTest :
    BehaviorSpec({
        val idempotencyKey = UUID.randomUUID()
        val intents = createIntentQueue()

        fun createParser(detailType: CommandDetailType): InteractionContextParser {
            val interaction =
                createInboundInteraction(
                    detailType = detailType,
                    idempotencyKey = idempotencyKey,
                )
            return InteractionContextParser(
                commandData = createInteractionResponseInboundCommand(interaction = interaction),
                interaction = interaction,
                idempotencyKey = idempotencyKey,
                intents = intents,
                now = TEST_NOW,
            )
        }

        given("parseContext") {
            `when`("interaction type is APPROVAL_REQUEST from a retired approval form") {
                val parser = createParser(detailType = CommandDetailType.APPROVAL_REQUEST)

                val result = parser.parseContext(idempotencyKey = idempotencyKey)

                then("should return EmptyContext") {
                    result.shouldBeInstanceOf<EmptyContext>()
                }
            }

            `when`("interaction type is APPROVAL_CALLBACK") {
                val parser = createParser(detailType = CommandDetailType.APPROVAL_CALLBACK)

                val result = parser.parseContext(idempotencyKey = idempotencyKey)

                then("should return ApprovalCallbackContext") {
                    result.shouldBeInstanceOf<ApprovalCallbackContext>()
                }
            }

            `when`("interaction type is MEETING_CREATE_REQUEST") {
                val parser = createParser(detailType = CommandDetailType.MEETING_CREATE_REQUEST)

                val result = parser.parseContext(idempotencyKey = idempotencyKey)

                then("should return RequestMeetingContext") {
                    result.shouldBeInstanceOf<RequestMeetingContext>()
                }
            }

            `when`("interaction type is MEETING_APPROVAL_REQUEST") {
                val parser = createParser(detailType = CommandDetailType.MEETING_APPROVAL_REQUEST)

                val result = parser.parseContext(idempotencyKey = idempotencyKey)

                then("should return MeetingApprovalResponseContext") {
                    result.shouldBeInstanceOf<MeetingApprovalResponseContext>()
                }
            }

            `when`("the five button detail types without a submission are parsed") {
                val expectedContexts: Map<CommandDetailType, KClass<*>> =
                    mapOf(
                        CommandDetailType.CANCEL_MEETING to CancelMeetingContext::class,
                        CommandDetailType.MEETING_RESCHEDULE_REQUEST to RescheduleMeetingContext::class,
                        CommandDetailType.MEETING_ADD_PARTICIPANT_REQUEST to AddParticipantContext::class,
                        CommandDetailType.MEETING_REMOVE_PARTICIPANT_REQUEST to RemoveParticipantContext::class,
                        CommandDetailType.STANDUP_PROMPT to StandupFillContext::class,
                        CommandDetailType.STANDUP_SETUP_REQUEST to StandupSlashContext::class,
                    )

                expectedContexts.forEach { (detailType, contextClass) ->
                    then("$detailType resolves to ${contextClass.simpleName} and nothing else") {
                        val result = createParser(detailType = detailType).parseContext(idempotencyKey = idempotencyKey)
                        result::class shouldBe contextClass
                    }
                }
            }

            `when`("interaction type is SIMPLE_TEXT (falls to else branch)") {
                val parser = createParser(detailType = CommandDetailType.SIMPLE_TEXT)

                val result = parser.parseContext(idempotencyKey = idempotencyKey)

                then("should return EmptyContext") {
                    result.shouldBeInstanceOf<EmptyContext>()
                }
            }

            `when`("the interaction carries a parseable submission variant") {
                val interaction =
                    createInboundInteraction(
                        detailType = CommandDetailType.STANDUP_ANSWER_SUBMIT,
                        idempotencyKey = idempotencyKey,
                        submission =
                            InboundSubmission.StandupAnswer(
                                sessionUidRaw = UUID.randomUUID().toString(),
                                userId = "U_M",
                                noticeChannel = "C",
                                noticeMessageTs = "1.2",
                                answers = listOf("a"),
                            ),
                    )
                val parser =
                    InteractionContextParser(
                        commandData = createInteractionResponseInboundCommand(interaction = interaction),
                        interaction = interaction,
                        idempotencyKey = idempotencyKey,
                        intents = intents,
                        now = TEST_NOW,
                    )

                val result = parser.parseContext(idempotencyKey = idempotencyKey)

                then("the submission route wins over detail-type routing") {
                    result.shouldBeInstanceOf<StandupAnswerSubmissionContext>()
                }
            }

            `when`("a SUBMIT detail type arrives without a submission payload") {
                val parser = createParser(detailType = CommandDetailType.STANDUP_ANSWER_SUBMIT)

                val result = parser.parseContext(idempotencyKey = idempotencyKey)

                then("it resolves to IgnoredSubmissionContext, never EmptyContext") {
                    result.shouldBeInstanceOf<IgnoredSubmissionContext>()
                }
            }
        }
    })
