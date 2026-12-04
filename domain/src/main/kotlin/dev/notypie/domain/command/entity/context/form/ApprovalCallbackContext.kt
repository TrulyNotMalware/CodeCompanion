package dev.notypie.domain.command.entity.context.form

import dev.notypie.domain.command.NoSubCommands
import dev.notypie.domain.command.SubCommand
import dev.notypie.domain.command.dto.CommandBasicInfo
import dev.notypie.domain.command.dto.modals.ApprovalContents
import dev.notypie.domain.command.dto.response.CommandOutput
import dev.notypie.domain.command.entity.CommandDetailType
import dev.notypie.domain.command.entity.CommandType
import dev.notypie.domain.command.entity.context.ReactionContext
import dev.notypie.domain.command.intent.IntentQueue
import dev.notypie.domain.command.outbound.ConversationTarget
import dev.notypie.domain.command.outbound.OutboundMessage
import dev.notypie.domain.command.outbound.UserRef

internal class ApprovalCallbackContext(
    commandBasicInfo: CommandBasicInfo,
    approvalContents: ApprovalContents? = null,
    private val participants: Set<String> = emptySet(),
    subCommand: SubCommand<NoSubCommands> = SubCommand.empty(),
    intents: IntentQueue,
) : ReactionContext<NoSubCommands>(
        commandBasicInfo = commandBasicInfo,
        subCommand = subCommand,
        intents = intents,
    ) {
    private val approvalContents: ApprovalContents = approvalContents ?: createDefaultApprovalContents()

    private fun createDefaultApprovalContents() =
        ApprovalContents(
            reason = "approve requests",
            idempotencyKey = commandBasicInfo.idempotencyKey,
            commandDetailType = commandDetailType,
            publisherId = commandBasicInfo.publisherId,
        )

    override fun parseCommandType(): CommandType = CommandType.PIPELINE

    override fun parseCommandDetailType(): CommandDetailType = CommandDetailType.APPROVAL_CALLBACK

    override fun runCommand(): CommandOutput = handleCommand()

    override fun runCommand(commandDetailType: CommandDetailType): CommandOutput =
        handleCommand(commandDetailType = commandDetailType)

    private fun handleCommand(commandDetailType: CommandDetailType = this.commandDetailType): CommandOutput {
        participants.forEach { participant ->
            addOutbound(
                message =
                    OutboundMessage.Approval(
                        target = ConversationTarget(id = commandBasicInfo.channel),
                        recipient = UserRef(id = participant),
                        approval = approvalContents,
                    ),
            )
        }
        return CommandOutput.success(
            basicInfo = commandBasicInfo,
            commandType = commandType,
            commandDetailType = commandDetailType,
        )
    }
}
