package dev.notypie.impl.command

import dev.notypie.domain.TEST_APP_ID
import dev.notypie.domain.TEST_BASE_URL
import dev.notypie.domain.TEST_CHANNEL_ID
import dev.notypie.domain.TEST_CHANNEL_NAME
import dev.notypie.domain.TEST_TEAM_DOMAIN
import dev.notypie.domain.TEST_TEAM_ID
import dev.notypie.domain.TEST_TOKEN
import dev.notypie.domain.TEST_USER_ID
import dev.notypie.domain.TEST_USER_NAME
import dev.notypie.domain.command.entity.CommandDetailType
import dev.notypie.domain.meet.entity.RejectReason
import dev.notypie.impl.command.slack.ActionElementTypes
import dev.notypie.templates.ButtonType
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import java.util.UUID

class SlackInteractionRequestParserTest :
    BehaviorSpec({
        val parser = SlackInteractionRequestParser()

        given("parseStringPayload") {
            `when`("payload contains a primary button action") {
                val idempotencyKey = UUID.randomUUID()
                val payload =
                    createBlockActionPayloadJson(
                        idempotencyKey = idempotencyKey,
                        commandDetailType = CommandDetailType.APPROVAL_REQUEST,
                        buttonType = ButtonType.PRIMARY,
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("should parse basic fields correctly") {
                    result.apiAppId shouldBe TEST_APP_ID
                    result.channel.id shouldBe TEST_CHANNEL_ID
                    result.channel.name shouldBe TEST_CHANNEL_NAME
                    result.team.id shouldBe TEST_TEAM_ID
                    result.team.domain shouldBe TEST_TEAM_DOMAIN
                    result.user.id shouldBe TEST_USER_ID
                    result.user.userName shouldBe TEST_USER_NAME
                    result.responseUrl shouldBe TEST_BASE_URL
                }

                then("a body carrying the verification token parses, and printing hides the response URL") {
                    payload shouldContain "\"token\": \"$TEST_TOKEN\""
                    val printed = result.toString()
                    printed shouldStartWith "InteractionPayload("
                    printed shouldContain "responseUrl=redacted"
                    printed shouldNotContain TEST_BASE_URL
                    printed shouldNotContain TEST_TOKEN
                }

                then("should parse command detail type from the pressed button's value") {
                    result.type shouldBe CommandDetailType.APPROVAL_REQUEST
                    result.idempotencyKey shouldBe idempotencyKey.toString()
                }

                then("current action should be APPLY_BUTTON") {
                    result.currentAction.type shouldBe ActionElementTypes.APPLY_BUTTON
                    result.currentAction.isSelected shouldBe true
                }
            }

            `when`("payload contains a danger button action") {
                val idempotencyKey = UUID.randomUUID()
                val payload =
                    createBlockActionPayloadJson(
                        idempotencyKey = idempotencyKey,
                        commandDetailType = CommandDetailType.APPROVAL_REQUEST,
                        buttonType = ButtonType.DANGER,
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("current action should be REJECT_BUTTON") {
                    result.currentAction.type shouldBe ActionElementTypes.REJECT_BUTTON
                    result.currentAction.isSelected shouldBe true
                }
            }

            `when`("payload contains a button with no style") {
                val idempotencyKey = UUID.randomUUID()
                val payload =
                    createBlockActionPayloadJson(
                        idempotencyKey = idempotencyKey,
                        commandDetailType = CommandDetailType.SIMPLE_TEXT,
                        actions =
                            buttonActionJsonWithoutStyle(
                                value = "$idempotencyKey, ${CommandDetailType.SIMPLE_TEXT.name}",
                            ),
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("current action should be BUTTON") {
                    result.currentAction.type shouldBe ActionElementTypes.BUTTON
                    result.currentAction.isSelected shouldBe true
                }
            }

            `when`("payload is ephemeral with primary button") {
                val idempotencyKey = UUID.randomUUID()
                val payload =
                    createBlockActionPayloadJson(
                        idempotencyKey = idempotencyKey,
                        commandDetailType = CommandDetailType.APPROVAL_REQUEST,
                        isEphemeral = true,
                        buttonType = ButtonType.PRIMARY,
                        buttonValue = "$idempotencyKey, ${CommandDetailType.APPROVAL_REQUEST.name}",
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("should use button value for idempotency key and type") {
                    result.idempotencyKey shouldBe idempotencyKey.toString()
                    result.type shouldBe CommandDetailType.APPROVAL_REQUEST
                }

                then("container should be ephemeral") {
                    result.container.isEphemeral shouldBe true
                }

                then("botId should come from apiAppId for ephemeral") {
                    result.botId shouldBe TEST_APP_ID
                }
            }

            `when`("payload is ephemeral with non-primary action") {
                val payload =
                    createBlockActionPayloadJson(
                        isEphemeral = true,
                        actions = multiStaticSelectActionJson(selectedValues = listOf("opt1")),
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("type should be NOTHING for non-primary ephemeral action") {
                    result.type shouldBe CommandDetailType.NOTHING
                }
            }

            `when`("payload contains multi_static_select state") {
                val payload =
                    createBlockActionPayloadJson(
                        stateValues =
                            stateValuesJson(
                                stateEntry =
                                    multiStaticSelectStateJson(
                                        selectedOptions = listOf("A" to "a", "B" to "b"),
                                    ),
                            ),
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("states should contain MULTI_STATIC_SELECT with selected values") {
                    val state = result.states.first { it.type == ActionElementTypes.MULTI_STATIC_SELECT }
                    state.isSelected shouldBe true
                    state.selectedValue shouldBe "a, b"
                }
            }

            `when`("payload contains empty multi_static_select state") {
                val payload =
                    createBlockActionPayloadJson(
                        stateValues =
                            stateValuesJson(
                                stateEntry = multiStaticSelectStateJson(selectedOptions = emptyList()),
                            ),
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("states should contain unselected MULTI_STATIC_SELECT") {
                    val state = result.states.first { it.type == ActionElementTypes.MULTI_STATIC_SELECT }
                    state.isSelected shouldBe false
                }
            }

            `when`("payload contains multi_users_select state") {
                val payload =
                    createBlockActionPayloadJson(
                        stateValues =
                            stateValuesJson(
                                stateEntry = multiUsersSelectStateJson(selectedUsers = listOf("U001", "U002")),
                            ),
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("states should contain MULTI_USERS_SELECT with joined user ids") {
                    val state = result.states.first { it.type == ActionElementTypes.MULTI_USERS_SELECT }
                    state.isSelected shouldBe true
                    state.selectedValue shouldBe "U001,U002"
                }
            }

            `when`("payload contains plain_text_input state") {
                val payload =
                    createBlockActionPayloadJson(
                        stateValues =
                            stateValuesJson(
                                stateEntry = plainTextInputStateJson(value = "user input text"),
                            ),
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("states should contain PLAIN_TEXT_INPUT with value") {
                    val state = result.states.first { it.type == ActionElementTypes.PLAIN_TEXT_INPUT }
                    state.isSelected shouldBe true
                    state.selectedValue shouldBe "user input text"
                }
            }

            `when`("a plain_text_input value carries quotes, a backslash and control characters") {
                val typed = "say \"hi\" C:\\temp\nline\u0008back\u000cform\ttab"
                val payload =
                    createBlockActionPayloadJson(
                        stateValues =
                            stateValuesJson(
                                stateEntry = plainTextInputStateJson(value = typed),
                            ),
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("the value round-trips unchanged") {
                    val state = result.states.first { it.type == ActionElementTypes.PLAIN_TEXT_INPUT }
                    state.selectedValue shouldBe typed
                }
            }

            `when`("payload contains datepicker state") {
                val payload =
                    createBlockActionPayloadJson(
                        stateValues =
                            stateValuesJson(
                                stateEntry = datepickerStateJson(selectedDate = "2026-04-01"),
                            ),
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("states should contain DATE_PICKER with selected date") {
                    val state = result.states.first { it.type == ActionElementTypes.DATE_PICKER }
                    state.isSelected shouldBe true
                    state.selectedValue shouldBe "2026-04-01"
                }
            }

            `when`("payload contains timepicker state") {
                val payload =
                    createBlockActionPayloadJson(
                        stateValues =
                            stateValuesJson(
                                stateEntry = timepickerStateJson(selectedTime = "14:30"),
                            ),
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("states should contain TIME_PICKER with selected time") {
                    val state = result.states.first { it.type == ActionElementTypes.TIME_PICKER }
                    state.isSelected shouldBe true
                    state.selectedValue shouldBe "14:30"
                }
            }

            `when`("payload contains two timepicker entries in the same block") {
                val stateValues =
                    """{"block_1":{""" +
                        """"action_1":${timepickerStateJson(selectedTime = "10:00")},""" +
                        """"action_2":${timepickerStateJson(selectedTime = "11:30")}""" +
                        """}}"""
                val payload = createBlockActionPayloadJson(stateValues = stateValues)

                val result = parser.parseStringPayload(payload = payload)
                val timePickers = result.states.filter { it.type == ActionElementTypes.TIME_PICKER }

                then("both TIME_PICKERs are preserved in insertion order (start, end)") {
                    timePickers.size shouldBe 2
                    timePickers[0].selectedValue shouldBe "10:00"
                    timePickers[1].selectedValue shouldBe "11:30"
                }
            }

            `when`("payload contains an empty timepicker state") {
                val payload =
                    createBlockActionPayloadJson(
                        stateValues =
                            stateValuesJson(
                                stateEntry = """{"type":"timepicker","selected_time":null}""",
                            ),
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("TIME_PICKER state is not selected and carries an empty value") {
                    val state = result.states.first { it.type == ActionElementTypes.TIME_PICKER }
                    state.isSelected shouldBe false
                    state.selectedValue shouldBe ""
                }
            }

            `when`("payload contains checkboxes state with selections") {
                val payload =
                    createBlockActionPayloadJson(
                        stateValues =
                            stateValuesJson(
                                stateEntry =
                                    checkboxesStateJson(
                                        selectedOptions = listOf("Option A" to "a", "Option B" to "b"),
                                    ),
                            ),
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("states should contain CHECKBOX with selected option texts") {
                    val state = result.states.first { it.type == ActionElementTypes.CHECKBOX }
                    state.isSelected shouldBe true
                    state.selectedValue shouldBe "Option A, Option B"
                }
            }

            `when`("payload contains empty checkboxes state") {
                val payload =
                    createBlockActionPayloadJson(
                        stateValues =
                            stateValuesJson(
                                stateEntry = checkboxesStateJson(selectedOptions = emptyList()),
                            ),
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("states should contain unselected CHECKBOX") {
                    val state = result.states.first { it.type == ActionElementTypes.CHECKBOX }
                    state.isSelected shouldBe false
                }
            }

            `when`("payload contains conversations_select state with a selection") {
                val payload =
                    createBlockActionPayloadJson(
                        stateValues =
                            stateValuesJson(
                                stateEntry = conversationsSelectStateJson(selectedConversation = "C_PICKED"),
                            ),
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("states should contain a selected CONVERSATIONS_SELECT with the conversation id") {
                    val state = result.states.first { it.type == ActionElementTypes.CONVERSATIONS_SELECT }
                    state.isSelected shouldBe true
                    state.selectedValue shouldBe "C_PICKED"
                }
            }

            `when`("payload contains conversations_select state without a selection") {
                val payload =
                    createBlockActionPayloadJson(
                        stateValues =
                            stateValuesJson(
                                stateEntry = conversationsSelectStateJson(selectedConversation = null),
                            ),
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("states should contain an unselected CONVERSATIONS_SELECT with an empty value") {
                    val state = result.states.first { it.type == ActionElementTypes.CONVERSATIONS_SELECT }
                    state.isSelected shouldBe false
                    state.selectedValue shouldBe ""
                }
            }

            `when`("payload contains unknown state type") {
                val payload =
                    createBlockActionPayloadJson(
                        stateValues = stateValuesJson(stateEntry = unknownStateJson()),
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("states should contain UNKNOWN type") {
                    val state = result.states.first()
                    state.type shouldBe ActionElementTypes.UNKNOWN
                }
            }

            `when`("payload contains multi_users_select action") {
                val payload =
                    createBlockActionPayloadJson(
                        actions = multiUsersSelectActionJson(selectedUsers = listOf("U001", "U002")),
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("current action should be MULTI_USERS_SELECT") {
                    result.currentAction.type shouldBe ActionElementTypes.MULTI_USERS_SELECT
                    result.currentAction.isSelected shouldBe true
                    result.currentAction.selectedValue shouldBe "U001, U002"
                }
            }

            `when`("payload contains multi_static_select action") {
                val payload =
                    createBlockActionPayloadJson(
                        actions = multiStaticSelectActionJson(selectedValues = listOf("opt1", "opt2")),
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("current action should be MULTI_STATIC_SELECT") {
                    result.currentAction.type shouldBe ActionElementTypes.MULTI_STATIC_SELECT
                    result.currentAction.isSelected shouldBe true
                    result.currentAction.selectedValue shouldBe "opt1, opt2"
                }
            }

            `when`("payload contains unrecognized action type") {
                val payload =
                    createBlockActionPayloadJson(
                        actions = unknownActionJson(),
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("current action should be UNKNOWN") {
                    result.currentAction.type shouldBe ActionElementTypes.UNKNOWN
                }
            }

            `when`("payload is invalid JSON") {
                then("should throw JsonSyntaxException") {
                    shouldThrow<com.google.gson.JsonSyntaxException> {
                        parser.parseStringPayload(payload = "{ invalid json }")
                    }
                }
            }

            `when`("the button value contains an invalid CommandDetailType") {
                val idempotencyKey = UUID.randomUUID()
                val payload =
                    createBlockActionPayloadJson(
                        idempotencyKey = idempotencyKey,
                        buttonValue = "$idempotencyKey, INVALID_TYPE",
                        messageText = "Approval Requests",
                    )

                then("fails fast on the unknown routing token") {
                    shouldThrow<IllegalArgumentException> {
                        parser.parseStringPayload(payload = payload)
                    }
                }
            }

            `when`("a message button carries the extras and the message text is a readable fallback") {
                val idempotencyKey = UUID.randomUUID()
                val sessionUid = UUID.randomUUID()
                val routineUid = UUID.randomUUID()
                val payload =
                    createBlockActionPayloadJson(
                        idempotencyKey = idempotencyKey,
                        buttonValue = "$idempotencyKey,STANDUP_PROMPT,$sessionUid,$routineUid",
                        messageText = "Daily Standup, 2026-12-09, please fill in",
                    )

                then("key, type and extras come from the button, and the commas in the text are not tokens") {
                    val result = parser.parseStringPayload(payload = payload)
                    result.idempotencyKey shouldBe idempotencyKey.toString()
                    result.type shouldBe CommandDetailType.STANDUP_PROMPT
                    result.routingExtras shouldBe listOf(sessionUid.toString(), routineUid.toString())
                }
            }

            `when`("a URL-encoded extra arrives in a message button's value") {
                val idempotencyKey = UUID.randomUUID()
                val payload =
                    createBlockActionPayloadJson(
                        idempotencyKey = idempotencyKey,
                        buttonValue = "$idempotencyKey,MEETING_APPROVAL_REQUEST,%ED%9A%8C%EC%9D%98%2C+1%EC%B0%A8",
                        messageText = "Approval Requests",
                    )

                then("the extra is decoded back, comma and space included") {
                    parser.parseStringPayload(payload = payload).routingExtras shouldBe listOf("회의, 1차")
                }
            }

            `when`("a standup prompt posted before the token moved is answered") {
                val sessionUid = UUID.randomUUID()
                val routineUid = UUID.randomUUID()
                val payload =
                    createBlockActionPayloadJson(
                        idempotencyKey = sessionUid,
                        buttonValue = "$sessionUid, STANDUP_PROMPT",
                        messageText = "${UUID.randomUUID()},STANDUP_PROMPT,$sessionUid,$routineUid",
                    )

                then("the extras come from the text although its key is not the button's") {
                    val result = parser.parseStringPayload(payload = payload)
                    result.idempotencyKey shouldBe sessionUid.toString()
                    result.type shouldBe CommandDetailType.STANDUP_PROMPT
                    result.routingExtras shouldBe listOf(sessionUid.toString(), routineUid.toString())
                }
            }

            `when`("a meeting request posted before the token moved is answered") {
                val meetingKey = UUID.randomUUID()
                val payload =
                    createBlockActionPayloadJson(
                        idempotencyKey = meetingKey,
                        buttonValue = "$meetingKey, MEETING_APPROVAL_REQUEST",
                        messageText = "$meetingKey,MEETING_APPROVAL_REQUEST,%ED%9A%8C%EC%9D%98",
                    )

                then("the title comes from the text") {
                    val result = parser.parseStringPayload(payload = payload)
                    result.idempotencyKey shouldBe meetingKey.toString()
                    result.type shouldBe CommandDetailType.MEETING_APPROVAL_REQUEST
                    result.routingExtras shouldBe listOf("회의")
                }
            }

            `when`("the message text names the button's type but not its key") {
                val idempotencyKey = UUID.randomUUID()
                val payload =
                    createBlockActionPayloadJson(
                        idempotencyKey = idempotencyKey,
                        buttonValue = "$idempotencyKey, STANDUP_PROMPT",
                        messageText = "${UUID.randomUUID()},STANDUP_PROMPT,${UUID.randomUUID()},${UUID.randomUUID()}",
                    )

                then("the text's extras are ignored") {
                    parser.parseStringPayload(payload = payload).routingExtras shouldBe emptyList()
                }
            }

            `when`("the message text looks like a token for another key and type") {
                val idempotencyKey = UUID.randomUUID()
                val payload =
                    createBlockActionPayloadJson(
                        idempotencyKey = idempotencyKey,
                        buttonValue = "$idempotencyKey, MEETING_APPROVAL_REQUEST",
                        messageText = "${UUID.randomUUID()},CANCEL_MEETING,${UUID.randomUUID()}",
                    )

                then("the text is ignored: the pressed button alone decides the route") {
                    val result = parser.parseStringPayload(payload = payload)
                    result.idempotencyKey shouldBe idempotencyKey.toString()
                    result.type shouldBe CommandDetailType.MEETING_APPROVAL_REQUEST
                    result.routingExtras shouldBe emptyList()
                }
            }

            `when`("a non-button action arrives on a message whose text looks like a token") {
                val payload =
                    createBlockActionPayloadJson(
                        actions = multiStaticSelectActionJson(selectedValues = listOf("opt1")),
                        messageText = "${UUID.randomUUID()},CANCEL_MEETING,${UUID.randomUUID()}",
                    )

                then("nothing is routed from the text") {
                    val result = parser.parseStringPayload(payload = payload)
                    result.idempotencyKey shouldBe ""
                    result.type shouldBe CommandDetailType.NOTHING
                    result.routingExtras shouldBe emptyList()
                }
            }

            `when`("an ephemeral /meetup list's Reschedule button value carries the meeting's start as a 4th token") {
                val listKey = UUID.randomUUID()
                val meetingUid = UUID.randomUUID()
                val payload =
                    createBlockActionPayloadJson(
                        idempotencyKey = listKey,
                        isEphemeral = true,
                        buttonType = ButtonType.PRIMARY,
                        buttonValue = "$listKey,MEETING_RESCHEDULE_REQUEST,$meetingUid,2026-11-03T10:00:00",
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("both tokens after the type surface as routingExtras and the inbound mapper keeps them") {
                    result.type shouldBe CommandDetailType.MEETING_RESCHEDULE_REQUEST
                    result.routingExtras shouldBe listOf(meetingUid.toString(), "2026-11-03T10:00:00")
                    result.toInbound().routingExtras shouldBe listOf(meetingUid.toString(), "2026-11-03T10:00:00")
                }
            }

            `when`("the button value is only an idempotencyKey (1 token)") {
                val idempotencyKey = UUID.randomUUID()
                val payload =
                    createBlockActionPayloadJson(
                        idempotencyKey = idempotencyKey,
                        buttonValue = idempotencyKey.toString(),
                        messageText = "Approval Requests",
                    )

                then("type falls back to NOTHING, no throw") {
                    val result = parser.parseStringPayload(payload = payload)
                    result.idempotencyKey shouldBe idempotencyKey.toString()
                    result.type shouldBe CommandDetailType.NOTHING
                    result.routingExtras shouldBe emptyList()
                }
            }
        }

        given("parseStringPayload for view_submission") {
            `when`("a decline-reason modal submission arrives with a selected reason") {
                val meetingKey = UUID.randomUUID()
                val participantUserId = "U_PARTICIPANT_A"
                val payload =
                    createDeclineReasonViewSubmissionJson(
                        meetingIdempotencyKey = meetingKey,
                        participantUserId = participantUserId,
                        selectedReason = RejectReason.HEALTH_ISSUE.name,
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("routing type is recovered from private_metadata, not message text") {
                    result.type shouldBe CommandDetailType.MEETING_DECLINE_REASON
                    result.idempotencyKey shouldBe meetingKey.toString()
                    result.routingExtras shouldBe listOf(participantUserId)
                    result.privateMetadata shouldBe
                        "$meetingKey,MEETING_DECLINE_REASON,$participantUserId"
                }

                then("currentAction is synthesized as APPLY_BUTTON so routing treats submission as primary") {
                    result.currentAction.type shouldBe ActionElementTypes.APPLY_BUTTON
                    result.currentAction.isSelected shouldBe true
                }

                then("dropdown selection is surfaced as a STATIC_SELECT state carrying the enum name") {
                    val selection =
                        result.states.single { it.type == ActionElementTypes.STATIC_SELECT }
                    selection.isSelected shouldBe true
                    selection.selectedValue shouldBe RejectReason.HEALTH_ISSUE.name
                }
            }

            `when`("a submission arrives with no reason selected") {
                val meetingKey = UUID.randomUUID()
                val payload =
                    createDeclineReasonViewSubmissionJson(
                        meetingIdempotencyKey = meetingKey,
                        participantUserId = "U_P",
                        selectedReason = "",
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("the STATIC_SELECT state marks isSelected=false with a blank value") {
                    val selection =
                        result.states.single { it.type == ActionElementTypes.STATIC_SELECT }
                    selection.isSelected shouldBe false
                    selection.selectedValue shouldBe ""
                }

                then("routing still resolves from private_metadata") {
                    result.type shouldBe CommandDetailType.MEETING_DECLINE_REASON
                }
            }

            `when`("a submission carries the 5-token private_metadata (Wave 2 chat.update format)") {
                val meetingKey = UUID.randomUUID()
                val participantUserId = "U_WAVE2"
                val noticeChannel = "C_NOTICE_WAVE2"
                val noticeMessageTs = "1700000000.000400"
                val payload =
                    createDeclineReasonViewSubmissionJson(
                        meetingIdempotencyKey = meetingKey,
                        participantUserId = participantUserId,
                        selectedReason = RejectReason.HEALTH_ISSUE.name,
                        noticeChannel = noticeChannel,
                        noticeMessageTs = noticeMessageTs,
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("routingExtras surfaces participant + channel + messageTs in order") {
                    result.routingExtras shouldBe listOf(participantUserId, noticeChannel, noticeMessageTs)
                    result.privateMetadata shouldBe
                        "$meetingKey,MEETING_DECLINE_REASON,$participantUserId," +
                        "$noticeChannel,$noticeMessageTs"
                }
            }

            `when`("a standup answer modal submission arrives") {
                val sessionUid = UUID.randomUUID()
                val payload =
                    createStandupAnswerViewSubmissionJson(
                        sessionUid = sessionUid,
                        userId = "U_STANDUP",
                        responses = listOf("Finished #12", "Working on #13"),
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("routing type and notice metadata are recovered from private_metadata") {
                    result.type shouldBe CommandDetailType.STANDUP_ANSWER_SUBMIT
                    result.idempotencyKey shouldBe sessionUid.toString()
                    result.routingExtras shouldBe listOf("U_STANDUP", "D_NOTICE", "1700000000.000500")
                }

                then("plain_text_input responses are surfaced in modal order") {
                    val responses =
                        result.states
                            .filter { it.type == ActionElementTypes.PLAIN_TEXT_INPUT }
                            .map { it.selectedValue }

                    responses shouldBe listOf("Finished #12", "Working on #13")
                }

                then("each plain_text_input state carries its originating block_id") {
                    val blockIds =
                        result.states
                            .filter { it.type == ActionElementTypes.PLAIN_TEXT_INPUT }
                            .map { it.blockId }

                    blockIds shouldBe listOf("standup_q_0", "standup_q_1")
                }
            }
        }

        given("parseStringPayload for view_submission — delivery channel recovery") {
            `when`("a reschedule submission ferries the originating channel in private_metadata") {
                val meetingUid = UUID.randomUUID()
                val payload =
                    createRoutingOnlyViewSubmissionJson(
                        callbackId = "reschedule_meeting_modal",
                        privateMetadata =
                            "$meetingUid,MEETING_RESCHEDULE_SUBMIT,U_REQUESTER,C_ORIGIN_CHANNEL",
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("channel.id is recovered so basicInfo routes the confirmation in-channel") {
                    result.type shouldBe CommandDetailType.MEETING_RESCHEDULE_SUBMIT
                    result.channel.id shouldBe "C_ORIGIN_CHANNEL"
                }
            }

            `when`("an add-participant submission ferries the originating channel") {
                val meetingUid = UUID.randomUUID()
                val payload =
                    createRoutingOnlyViewSubmissionJson(
                        callbackId = "add_participant_modal",
                        privateMetadata =
                            "$meetingUid,MEETING_ADD_PARTICIPANT_SUBMIT,U_REQUESTER,C_ADD_CHANNEL",
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("channel.id is recovered from routingExtras[1]") {
                    result.type shouldBe CommandDetailType.MEETING_ADD_PARTICIPANT_SUBMIT
                    result.channel.id shouldBe "C_ADD_CHANNEL"
                }
            }

            `when`("a remove-participant submission ferries the originating channel") {
                val meetingUid = UUID.randomUUID()
                val payload =
                    createRoutingOnlyViewSubmissionJson(
                        callbackId = "add_participant_modal",
                        privateMetadata =
                            "$meetingUid,MEETING_REMOVE_PARTICIPANT_SUBMIT,U_REQUESTER,C_REMOVE_CHANNEL",
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("channel.id is recovered from routingExtras[1]") {
                    result.type shouldBe CommandDetailType.MEETING_REMOVE_PARTICIPANT_SUBMIT
                    result.channel.id shouldBe "C_REMOVE_CHANNEL"
                }
            }

            `when`("a decline-reason submission carries a notice channel (not a delivery channel)") {
                val meetingKey = UUID.randomUUID()
                val payload =
                    createDeclineReasonViewSubmissionJson(
                        meetingIdempotencyKey = meetingKey,
                        participantUserId = "U_P",
                        selectedReason = RejectReason.HEALTH_ISSUE.name,
                        noticeChannel = "C_NOTICE",
                        noticeMessageTs = "1700000000.000900",
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("channel stays blank — notice routing is read from routingExtras, not basicInfo") {
                    result.channel.id shouldBe ""
                }
            }
        }

        given("parseStringPayload for block_actions — Container.messageTs") {
            `when`("a non-ephemeral block_actions arrives with a message_ts") {
                val idempotencyKey = UUID.randomUUID()
                val payload =
                    createBlockActionPayloadJson(
                        idempotencyKey = idempotencyKey,
                        messageText = "$idempotencyKey,${CommandDetailType.MEETING_APPROVAL_REQUEST.name}",
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("Container.messageTs carries the raw ts string so chat.update can use it later") {
                    result.container.messageTs shouldBe "1234567890.123"
                }
            }

            `when`("an ephemeral block_actions arrives without a message_ts") {
                val idempotencyKey = UUID.randomUUID()
                val payload =
                    createBlockActionPayloadJson(
                        idempotencyKey = idempotencyKey,
                        commandDetailType = CommandDetailType.MEETING_APPROVAL_REQUEST,
                        isEphemeral = true,
                        messageTs = null,
                    )

                val result = parser.parseStringPayload(payload = payload)

                then("the payload still parses: routing comes from the button value and messageTs stays null") {
                    result.container.messageTs shouldBe null
                    result.idempotencyKey shouldBe idempotencyKey.toString()
                    result.type shouldBe CommandDetailType.MEETING_APPROVAL_REQUEST
                }
            }
        }
    })
