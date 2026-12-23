package dev.notypie.impl.command

import dev.notypie.domain.TEST_APP_ID
import dev.notypie.domain.TEST_BASE_URL
import dev.notypie.domain.TEST_BOT_ID
import dev.notypie.domain.TEST_CHANNEL_ID
import dev.notypie.domain.TEST_CHANNEL_NAME
import dev.notypie.domain.TEST_TEAM_DOMAIN
import dev.notypie.domain.TEST_TEAM_ID
import dev.notypie.domain.TEST_TOKEN
import dev.notypie.domain.TEST_USER_ID
import dev.notypie.domain.TEST_USER_NAME
import dev.notypie.domain.command.entity.CommandDetailType
import dev.notypie.impl.command.slack.ActionElementTypes
import dev.notypie.impl.command.slack.InteractionTypes
import dev.notypie.templates.ButtonType
import dev.notypie.templates.DeclineReasonModalIds
import java.util.UUID

fun buttonActionJson(
    buttonType: ButtonType = ButtonType.PRIMARY,
    value: String = "",
    actionId: String = "action_approve",
) =
    """[{"type":"${ActionElementTypes.BUTTON.elementName}","action_id":"$actionId","style":"${buttonType.name.lowercase()}","value":"$value"}]"""

fun buttonActionJsonWithoutStyle(value: String = "", actionId: String = "action_btn") =
    """[{"type":"${ActionElementTypes.BUTTON.elementName}","action_id":"$actionId","value":"$value"}]"""

fun multiStaticSelectActionJson(
    selectedValues: List<String>,
    actionId: String = ActionElementTypes.STATIC_SELECT.elementName,
) = """[{"type":"${ActionElementTypes.MULTI_STATIC_SELECT.elementName}","action_id":"$actionId","selected_options":[${
    selectedValues.joinToString(",") { """{"value":"$it"}""" }
}]}]"""

fun multiUsersSelectActionJson(selectedUsers: List<String>, actionId: String = "user_select") =
    """[{"type":"multi_users_select","action_id":"$actionId","selected_users":[${
        selectedUsers.joinToString(",") { """"$it"""" }
    }]}]"""

fun unknownActionJson(type: String = "overflow", actionId: String = "overflow_1") =
    """[{"type":"$type","action_id":"$actionId"}]"""

fun stateValuesJson(blockId: String = "block_1", actionId: String = "action_1", stateEntry: String) =
    """{"$blockId":{"$actionId":$stateEntry}}"""

fun stateValuesJson(vararg blocks: Pair<String, String>): String =
    blocks.joinToString(separator = ",", prefix = "{", postfix = "}") { (blockId, stateEntry) ->
        """"$blockId":{"${blockId}_action":$stateEntry}"""
    }

fun multiStaticSelectStateJson(selectedOptions: List<Pair<String, String>>) =
    if (selectedOptions.isEmpty()) {
        """{"type":"${ActionElementTypes.MULTI_STATIC_SELECT.elementName}","selected_options":[]}"""
    } else {
        """{"type":"${ActionElementTypes.MULTI_STATIC_SELECT.elementName}","selected_options":[${
            selectedOptions.joinToString(",") { (text, value) ->
                """{"text":{"type":"plain_text","text":"$text"},"value":"$value"}"""
            }
        }]}"""
    }

fun multiUsersSelectStateJson(selectedUsers: List<String>) =
    if (selectedUsers.isEmpty()) {
        """{"type":"multi_users_select","selected_users":[]}"""
    } else {
        """{"type":"multi_users_select","selected_users":[${
            selectedUsers.joinToString(",") { """"$it"""" }
        }]}"""
    }

private fun jsonEscaped(value: String): String =
    buildString {
        value.forEach { char ->
            when {
                char == '"' -> append("\\\"")
                char == '\\' -> append("\\\\")
                char.code < CONTROL_CHARACTER_LIMIT -> append("\\u%04x".format(char.code))
                else -> append(char)
            }
        }
    }

private const val CONTROL_CHARACTER_LIMIT = 0x20

fun plainTextInputStateJson(value: String) = """{"type":"plain_text_input","value":"${jsonEscaped(value = value)}"}"""

fun datepickerStateJson(selectedDate: String) = """{"type":"datepicker","selected_date":"$selectedDate"}"""

fun timepickerStateJson(selectedTime: String?) =
    if (selectedTime == null) {
        """{"type":"timepicker","selected_time":null}"""
    } else {
        """{"type":"timepicker","selected_time":"$selectedTime"}"""
    }

fun checkboxesStateJson(selectedOptions: List<Pair<String, String>>) =
    if (selectedOptions.isEmpty()) {
        """{"type":"checkboxes","selected_options":[]}"""
    } else {
        """{"type":"checkboxes","selected_options":[${
            selectedOptions.joinToString(",") { (text, value) ->
                """{"text":{"type":"plain_text","text":"$text"},"value":"$value"}"""
            }
        }]}"""
    }

fun conversationsSelectStateJson(selectedConversation: String?) =
    if (selectedConversation == null) {
        """{"type":"conversations_select","selected_conversation":null}"""
    } else {
        """{"type":"conversations_select","selected_conversation":"$selectedConversation"}"""
    }

fun staticSelectStateJson(value: String, text: String = value) =
    """{"type":"static_select","selected_option":{"text":{"type":"plain_text","text":"$text"},"value":"$value"}}"""

data class StateValueEntry(
    val blockId: String,
    val actionId: String,
    val stateJson: String,
)

fun inputBlockStateValuesJson(entries: List<StateValueEntry>): String =
    entries.joinToString(separator = ",", prefix = "{", postfix = "}") { (blockId, actionId, stateJson) ->
        """"$blockId":{"$actionId":$stateJson}"""
    }

fun unknownStateJson(type: String = "some_unknown_type") = """{"type":"$type"}"""

fun createDeclineReasonViewSubmissionJson(
    meetingIdempotencyKey: UUID,
    participantUserId: String,
    selectedReason: String,
    noticeChannel: String = "",
    noticeMessageTs: String = "",
    teamId: String = TEST_TEAM_ID,
    teamDomain: String = TEST_TEAM_DOMAIN,
    userId: String = TEST_USER_ID,
    userName: String = TEST_USER_NAME,
    appId: String = TEST_APP_ID,
    token: String = TEST_TOKEN,
): String {
    val privateMetadata =
        if (noticeChannel.isBlank() && noticeMessageTs.isBlank()) {
            "$meetingIdempotencyKey,MEETING_DECLINE_REASON,$participantUserId"
        } else {
            "$meetingIdempotencyKey,MEETING_DECLINE_REASON,$participantUserId,$noticeChannel,$noticeMessageTs"
        }
    val stateValues =
        if (selectedReason.isNotBlank()) {
            """
            {
                "${DeclineReasonModalIds.BLOCK_ID}": {
                    "${DeclineReasonModalIds.ACTION_ID}": {
                        "type": "${ActionElementTypes.STATIC_SELECT.elementName}",
                        "selected_option": {
                            "text": {"type": "plain_text", "text": "$selectedReason"},
                            "value": "$selectedReason"
                        }
                    }
                }
            }
            """.trimIndent()
        } else {
            "{}"
        }
    return """
        {
            "type": "${InteractionTypes.VIEW_SUBMISSION}",
            "token": "$token",
            "api_app_id": "$appId",
            "trigger_id": "trigger_view_submission_123",
            "is_enterprise_install": false,
            "team": {"id": "$teamId", "domain": "$teamDomain"},
            "user": {
                "id": "$userId",
                "username": "$userName",
                "name": "$userName",
                "team_id": "$teamId"
            },
            "view": {
                "id": "V_TEST_123",
                "type": "modal",
                "callback_id": "${DeclineReasonModalIds.CALLBACK_ID}",
                "private_metadata": "$privateMetadata",
                "state": { "values": $stateValues }
            }
        }
        """.trimIndent()
}

fun createStandupAnswerViewSubmissionJson(
    sessionUid: UUID,
    userId: String,
    responses: List<String>,
    noticeChannel: String = "D_NOTICE",
    noticeMessageTs: String = "1700000000.000500",
    teamId: String = TEST_TEAM_ID,
    teamDomain: String = TEST_TEAM_DOMAIN,
    appId: String = TEST_APP_ID,
    token: String = TEST_TOKEN,
): String {
    val privateMetadata =
        "$sessionUid,STANDUP_ANSWER_SUBMIT,$userId,$noticeChannel,$noticeMessageTs"
    val stateValues =
        responses
            .mapIndexed { index, response ->
                """
                "${dev.notypie.templates.StandupModalIds.BLOCK_ID_PREFIX}$index": {
                    "${dev.notypie.templates.StandupModalIds.ACTION_ID_PREFIX}$index": {
                        "type": "${ActionElementTypes.PLAIN_TEXT_INPUT.elementName}",
                        "value": "$response"
                    }
                }
                """.trimIndent()
            }.joinToString(",")
    return """
        {
            "type": "${InteractionTypes.VIEW_SUBMISSION}",
            "token": "$token",
            "api_app_id": "$appId",
            "trigger_id": "trigger_view_submission_456",
            "is_enterprise_install": false,
            "team": {"id": "$teamId", "domain": "$teamDomain"},
            "user": {
                "id": "$userId",
                "username": "$userId",
                "name": "$userId",
                "team_id": "$teamId"
            },
            "view": {
                "id": "V_STANDUP_123",
                "type": "modal",
                "callback_id": "${dev.notypie.templates.StandupModalIds.CALLBACK_ID}",
                "private_metadata": "$privateMetadata",
                "state": { "values": { $stateValues } }
            }
        }
        """.trimIndent()
}

fun createRoutingOnlyViewSubmissionJson(
    callbackId: String,
    privateMetadata: String,
    stateValues: String = "{}",
    teamId: String = TEST_TEAM_ID,
    teamDomain: String = TEST_TEAM_DOMAIN,
    userId: String = TEST_USER_ID,
    userName: String = TEST_USER_NAME,
    appId: String = TEST_APP_ID,
    token: String = TEST_TOKEN,
): String =
    """
    {
        "type": "${InteractionTypes.VIEW_SUBMISSION}",
        "token": "$token",
        "api_app_id": "$appId",
        "trigger_id": "trigger_view_submission_789",
        "is_enterprise_install": false,
        "team": {"id": "$teamId", "domain": "$teamDomain"},
        "user": {"id": "$userId", "username": "$userName", "name": "$userName", "team_id": "$teamId"},
        "view": {
            "id": "V_ROUTING_123",
            "type": "modal",
            "callback_id": "$callbackId",
            "private_metadata": "$privateMetadata",
            "state": { "values": $stateValues }
        }
    }
    """.trimIndent()

fun createBlockActionPayloadJson(
    idempotencyKey: UUID = UUID.randomUUID(),
    commandDetailType: CommandDetailType = CommandDetailType.APPROVAL_REQUEST,
    isEphemeral: Boolean = false,
    buttonType: ButtonType = ButtonType.PRIMARY,
    buttonValue: String? = null,
    messageText: String? = null,
    stateValues: String = "{}",
    actions: String? = null,
    appId: String = TEST_APP_ID,
    token: String = TEST_TOKEN,
    responseUrl: String = TEST_BASE_URL,
    teamId: String = TEST_TEAM_ID,
    teamDomain: String = TEST_TEAM_DOMAIN,
    userId: String = TEST_USER_ID,
    userName: String = TEST_USER_NAME,
    channelId: String = TEST_CHANNEL_ID,
    channelName: String = TEST_CHANNEL_NAME,
    botId: String = TEST_BOT_ID,
    messageTs: String? = "1234567890.123",
): String {
    val resolvedButtonValue = buttonValue ?: "$idempotencyKey, ${commandDetailType.name}"
    val resolvedMessageText = messageText ?: "$idempotencyKey, ${commandDetailType.name}"
    val resolvedActions =
        actions ?: buttonActionJson(buttonType = buttonType, value = resolvedButtonValue)
    val messageTsEntry = messageTs?.let { "\"message_ts\": \"$it\"," }.orEmpty()

    val messageSection =
        if (isEphemeral) {
            ""
        } else {
            """
            "message": {
                "bot_id": "$botId",
                "type": "message",
                "text": "${jsonEscaped(value = resolvedMessageText)}",
                "ts": "1234567890.123"
            },
            """.trimIndent()
        }

    return """
        {
            "type": "${InteractionTypes.BLOCK_ACTIONS}",
            "token": "$token",
            "trigger_id": "trigger_123",
            "api_app_id": "$appId",
            "is_enterprise_install": false,
            "response_url": "$responseUrl",
            "team": {
                "id": "$teamId",
                "domain": "$teamDomain"
            },
            "user": {
                "id": "$userId",
                "username": "$userName",
                "name": "$userName",
                "team_id": "$teamId"
            },
            "channel": {
                "id": "$channelId",
                "name": "$channelName"
            },
            "container": {
                "type": "message",
                $messageTsEntry
                "is_ephemeral": $isEphemeral
            },
            $messageSection
            "state": {
                "values": $stateValues
            },
            "actions": $resolvedActions
        }
        """.trimIndent()
}
