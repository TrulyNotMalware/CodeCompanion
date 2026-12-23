package dev.notypie.domain.command.entity.context.form

import dev.notypie.domain.command.NoSubCommands
import dev.notypie.domain.command.SubCommand
import dev.notypie.domain.command.dto.CommandBasicInfo
import dev.notypie.domain.command.dto.response.CommandOutput
import dev.notypie.domain.command.entity.CommandDetailType
import dev.notypie.domain.command.entity.context.ReactionContext
import dev.notypie.domain.command.inbound.InboundInteraction
import dev.notypie.domain.command.intent.IntentQueue
import dev.notypie.domain.command.outbound.ConversationTarget
import dev.notypie.domain.command.outbound.ModalForm
import dev.notypie.domain.command.outbound.ModalOpenHandle
import dev.notypie.domain.command.outbound.OutboundMessage
import dev.notypie.domain.command.outbound.replaceHandleOrNull

internal class RemoveParticipantContext(
    commandBasicInfo: CommandBasicInfo,
    subCommand: SubCommand<NoSubCommands> = SubCommand.empty(),
    intents: IntentQueue,
) : ReactionContext<NoSubCommands>(
        commandBasicInfo = commandBasicInfo,
        subCommand = subCommand,
        intents = intents,
    ) {
    override fun parseCommandDetailType(): CommandDetailType = CommandDetailType.MEETING_REMOVE_PARTICIPANT_REQUEST

    override fun handleInteraction(interaction: InboundInteraction): CommandOutput {
        val meetingUid =
            interaction.routingExtras
                .firstOrNull()
                ?.toUuidOrNull()
                ?: return successOutput()
        addOutbound(
            message =
                OutboundMessage.OpenModal(
                    handle = ModalOpenHandle(raw = interaction.trigger.raw),
                    form =
                        ModalForm.RemoveParticipant(
                            meetingUid = meetingUid,
                            requesterId = interaction.actor.id,
                            channel = ConversationTarget(id = interaction.channelId),
                            listHandle = replaceHandleOrNull(raw = interaction.reply.raw),
                        ),
                ),
        )
        return successOutput()
    }

    private fun successOutput() =
        CommandOutput.success(
            basicInfo = commandBasicInfo,
            commandDetailType = commandDetailType,
        )
}
