package dev.notypie.impl.command

import com.google.gson.JsonParser
import com.slack.api.app_backend.interactive_components.payload.BlockActionPayload
import com.slack.api.app_backend.interactive_components.payload.BlockActionPayload.Action
import com.slack.api.app_backend.views.payload.ViewSubmissionPayload
import com.slack.api.model.view.ViewState
import com.slack.api.util.json.GsonFactory
import dev.notypie.domain.command.entity.CommandDetailType
import dev.notypie.impl.command.slack.*
import dev.notypie.templates.ButtonType
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

class SlackInteractionRequestParser : InteractionPayloadParser {
    override fun parseStringPayload(payload: String): InteractionPayload {
        val rootType = peekPayloadType(payload = payload)
        return if (rootType == InteractionTypes.VIEW_SUBMISSION) {
            val viewSubmission =
                GsonFactory.createSnakeCase().fromJson(payload, ViewSubmissionPayload::class.java)
            toInteractionPayloads(viewSubmission = viewSubmission)
        } else {
            val blockActionPayload =
                GsonFactory.createSnakeCase().fromJson(payload, BlockActionPayload::class.java)
            toInteractionPayloads(blockActionPayload = blockActionPayload)
        }
    }

    private fun peekPayloadType(payload: String): String? =
        runCatching {
            JsonParser
                .parseString(payload)
                .asJsonObject
                ?.get("type")
                ?.asString
        }.getOrNull()

    private fun toInteractionPayloads(viewSubmission: ViewSubmissionPayload): InteractionPayload {
        val team = Team(domain = viewSubmission.team?.domain.orEmpty(), id = viewSubmission.team?.id.orEmpty())
        val user =
            User(
                id = viewSubmission.user?.id.orEmpty(),
                name = viewSubmission.user?.name.orEmpty(),
                teamId = viewSubmission.user?.teamId.orEmpty(),
                userName = viewSubmission.user?.username.orEmpty(),
            )
        val privateMetadata = viewSubmission.view?.privateMetadata.orEmpty()
        val tokens = privateMetadata.split(",").map { it.trim() }
        val idempotencyKey = tokens.getOrNull(0)?.takeIf { it.isNotBlank() } ?: ""
        val type =
            tokens
                .getOrNull(1)
                ?.takeIf { it.isNotBlank() }
                ?.let { CommandDetailType.valueOf(it) }
                ?: CommandDetailType.NOTHING
        val routingExtras =
            if (tokens.size > 2) tokens.subList(2, tokens.size).map(::decodeRoutingExtra) else emptyList()
        val recoveredChannel = recoverDeliveryChannel(type = type, routingExtras = routingExtras)

        val parsedStates =
            viewSubmission.view
                ?.state
                ?.let(::parseStates)
                .orEmpty()
        val states =
            if (type == CommandDetailType.MEETING_DECLINE_REASON &&
                parsedStates.none { it.type == ActionElementTypes.STATIC_SELECT }
            ) {
                parsedStates +
                    States(
                        type = ActionElementTypes.STATIC_SELECT,
                        isSelected = false,
                        selectedValue = "",
                    )
            } else {
                parsedStates
            }
        val selectedReasonValue =
            states
                .firstOrNull { it.type == ActionElementTypes.STATIC_SELECT }
                ?.selectedValue
                .orEmpty()
        val currentAction =
            States(
                type = ActionElementTypes.APPLY_BUTTON,
                isSelected = true,
                selectedValue = selectedReasonValue.ifBlank { states.firstOrNull()?.selectedValue.orEmpty() },
            )
        val container =
            Container(
                type = InteractionTypes.VIEW_SUBMISSION,
                isEphemeral = false,
                viewId = viewSubmission.view?.id,
            )
        return InteractionPayload(
            type = type,
            apiAppId = viewSubmission.apiAppId.orEmpty(),
            channel = Channel(id = recoveredChannel, name = ""),
            container = container,
            responseUrl = "",
            triggerId = viewSubmission.triggerId.orEmpty(),
            isEnterprise = viewSubmission.isEnterpriseInstall,
            team = team,
            user = user,
            states = states,
            currentAction = currentAction,
            botId = "",
            idempotencyKey = idempotencyKey,
            routingExtras = routingExtras,
            privateMetadata = privateMetadata,
        )
    }

    private fun toInteractionPayloads(blockActionPayload: BlockActionPayload): InteractionPayload {
        val channel = Channel(id = blockActionPayload.channel.id, name = blockActionPayload.channel.name)
        val team = Team(domain = blockActionPayload.team.domain, id = blockActionPayload.team.id)
        val user =
            User(
                id = blockActionPayload.user.id,
                name = blockActionPayload.user.name,
                teamId = blockActionPayload.user.teamId,
                userName = blockActionPayload.user.username,
            )
        val container =
            Container(
                isEphemeral = blockActionPayload.container.isEphemeral,
                type = blockActionPayload.container.type,
                messageTs = blockActionPayload.container.messageTs,
            )

        val currentAction = parseCurrentAction(blockActionPayload.actions)
        val botId = if (container.isEphemeral) blockActionPayload.apiAppId else blockActionPayload.message.botId
        val buttonValue = if (currentAction.type.isPrimary) currentAction.selectedValue else ""
        val messageText = if (container.isEphemeral) "" else blockActionPayload.message.text.orEmpty()
        val tokens = routingTokens(buttonValue = buttonValue, messageText = messageText)
        val idempotencyKey = tokens.getOrNull(0)?.takeIf { it.isNotBlank() } ?: ""
        val type =
            tokens
                .getOrNull(1)
                ?.takeIf { it.isNotBlank() }
                ?.let { CommandDetailType.valueOf(it) }
                ?: CommandDetailType.NOTHING
        val routingExtras =
            if (tokens.size > 2) tokens.subList(2, tokens.size).map(::decodeRoutingExtra) else emptyList()
        return InteractionPayload(
            type = type,
            apiAppId = blockActionPayload.apiAppId,
            channel = channel,
            container = container,
            responseUrl = blockActionPayload.responseUrl,
            triggerId = blockActionPayload.triggerId,
            isEnterprise = blockActionPayload.isEnterpriseInstall,
            team = team,
            user = user,
            states = parseStates(blockActionPayload.state),
            currentAction = currentAction,
            botId = botId,
            idempotencyKey = idempotencyKey,
            routingExtras = routingExtras,
        )
    }

    // Notices posted before decision #80 carry their extras only in message.text, a standup prompt under another key.
    private fun routingTokens(buttonValue: String, messageText: String): List<String> {
        val buttonTokens = buttonValue.splitTokens()
        val textTokens = messageText.splitTokens()
        val isLegacyNotice =
            buttonTokens.size == 2 &&
                textTokens.size > 2 &&
                textTokens[1] == buttonTokens[1] &&
                buttonTokens[0] in textTokens
        return if (isLegacyNotice) buttonTokens + textTokens.drop(n = 2) else buttonTokens
    }

    private fun String.splitTokens(): List<String> = split(",").map { it.trim() }

    private fun recoverDeliveryChannel(type: CommandDetailType, routingExtras: List<String>): String =
        when (type) {
            CommandDetailType.MEETING_RESCHEDULE_SUBMIT,
            CommandDetailType.MEETING_ADD_PARTICIPANT_SUBMIT,
            CommandDetailType.MEETING_REMOVE_PARTICIPANT_SUBMIT,
            -> routingExtras.getOrNull(1).orEmpty()
            else -> ""
        }

    private fun parseStates(viewState: ViewState): List<States> =
        viewState.values.entries.flatMap { (blockId, innerMap) ->
            innerMap.values.mapNotNull { value ->
                when (value.type) {
                    ActionElementTypes.STATIC_SELECT.elementName -> {
                        val selectedValue = value.selectedOption?.value.orEmpty()
                        States(
                            type = ActionElementTypes.STATIC_SELECT,
                            isSelected = selectedValue.isNotBlank(),
                            selectedValue = selectedValue,
                            blockId = blockId,
                        )
                    }
                    ActionElementTypes.MULTI_STATIC_SELECT.elementName -> {
                        if (value.selectedOptions.isEmpty()) {
                            States(type = ActionElementTypes.MULTI_STATIC_SELECT, blockId = blockId)
                        } else {
                            val selectedValue = value.selectedOptions.joinToString { it.value }
                            States(
                                type = ActionElementTypes.MULTI_STATIC_SELECT,
                                isSelected = true,
                                selectedValue = selectedValue,
                                blockId = blockId,
                            )
                        }
                    }
                    ActionElementTypes.PLAIN_TEXT_INPUT.elementName -> {
                        States(
                            type = ActionElementTypes.PLAIN_TEXT_INPUT,
                            isSelected = true,
                            selectedValue =
                                value.value ?: "",
                            blockId = blockId,
                        )
                    }
                    ActionElementTypes.MULTI_USERS_SELECT.elementName -> {
                        if (value.selectedUsers.isEmpty()) {
                            States(type = ActionElementTypes.MULTI_USERS_SELECT, blockId = blockId)
                        } else {
                            States(
                                type = ActionElementTypes.MULTI_USERS_SELECT,
                                isSelected = true,
                                selectedValue = value.selectedUsers.joinToString(","),
                                blockId = blockId,
                            )
                        }
                    }
                    ActionElementTypes.CONVERSATIONS_SELECT.elementName -> {
                        val selectedConversation = value.selectedConversation.orEmpty()
                        States(
                            type = ActionElementTypes.CONVERSATIONS_SELECT,
                            isSelected = selectedConversation.isNotBlank(),
                            selectedValue = selectedConversation,
                            blockId = blockId,
                        )
                    }
                    ActionElementTypes.DATE_PICKER.elementName ->
                        States(
                            type = ActionElementTypes.DATE_PICKER,
                            isSelected = true,
                            selectedValue = value.selectedDate,
                            blockId = blockId,
                        )
                    ActionElementTypes.TIME_PICKER.elementName ->
                        States(
                            type = ActionElementTypes.TIME_PICKER,
                            isSelected = value.selectedTime != null,
                            selectedValue = value.selectedTime ?: "",
                            blockId = blockId,
                        )
                    ActionElementTypes.CHECKBOX.elementName ->
                        if (value.selectedOptions.isEmpty()) {
                            States(type = ActionElementTypes.CHECKBOX, blockId = blockId)
                        } else {
                            States(
                                type = ActionElementTypes.CHECKBOX,
                                isSelected = value.selectedOptions.isNotEmpty(),
                                selectedValue = value.selectedOptions.joinToString { it.text.text },
                                blockId = blockId,
                            )
                        }
                    else -> States(type = ActionElementTypes.UNKNOWN, blockId = blockId)
                }
            }
        }

    private fun parseCurrentAction(actions: List<Action>): States =
        actions.firstNotNullOfOrNull { action ->
            when (action.type) {
                ActionElementTypes.MULTI_STATIC_SELECT.elementName ->
                    States(
                        type = ActionElementTypes.MULTI_STATIC_SELECT,
                        isSelected = true,
                        selectedValue = action.selectedOptions.joinToString { it.value },
                    )

                ActionElementTypes.MULTI_USERS_SELECT.elementName ->
                    States(
                        type = ActionElementTypes.MULTI_USERS_SELECT,
                        isSelected = true,
                        selectedValue = action.selectedUsers.joinToString(", "),
                    )

                ActionElementTypes.BUTTON.elementName -> buttonParser(action = action)
                else -> null
            }
        } ?: States(type = ActionElementTypes.UNKNOWN)

    private fun decodeRoutingExtra(raw: String): String =
        runCatching { URLDecoder.decode(raw, StandardCharsets.UTF_8) }.getOrDefault(raw)

    private fun buttonParser(action: Action): States =
        if (action.type !=
            ActionElementTypes.BUTTON.elementName
        ) {
            throw IllegalArgumentException("Action type is not button.")
        } else {
            when (action.style) {
                ButtonType.PRIMARY.name.lowercase() ->
                    States(
                        type = ActionElementTypes.APPLY_BUTTON,
                        isSelected = true,
                        selectedValue = action.value,
                    )

                ButtonType.DANGER.name.lowercase() ->
                    States(
                        type = ActionElementTypes.REJECT_BUTTON,
                        isSelected = true,
                        selectedValue = action.value,
                    )

                else ->
                    States(
                        type = ActionElementTypes.BUTTON,
                        isSelected = true,
                        selectedValue = action.value,
                    )
            }
        }
}
