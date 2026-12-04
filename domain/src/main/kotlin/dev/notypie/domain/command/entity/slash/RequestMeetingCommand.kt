package dev.notypie.domain.command.entity.slash

import dev.notypie.domain.command.SubCommand
import dev.notypie.domain.command.SubCommandDefinition
import dev.notypie.domain.command.dto.CommandBasicInfo
import dev.notypie.domain.command.dto.response.CommandOutput
import dev.notypie.domain.command.dto.response.Status
import dev.notypie.domain.command.entity.Command
import dev.notypie.domain.command.entity.CommandDetailType
import dev.notypie.domain.command.entity.CommandType
import dev.notypie.domain.command.entity.context.CommandContext
import dev.notypie.domain.command.entity.context.form.RequestMeetingContext
import dev.notypie.domain.command.exceptions.CommandErrorCode
import dev.notypie.domain.command.exceptions.SubCommandParseException
import dev.notypie.domain.command.findSubCommandByIdentifier
import dev.notypie.domain.command.inbound.InboundCommand
import dev.notypie.domain.common.error.exceptionDetails
import dev.notypie.domain.meet.entity.Meeting
import java.time.LocalDateTime
import java.util.UUID

class RequestMeetingCommand(
    idempotencyKey: UUID,
    commandData: InboundCommand,
    private val now: LocalDateTime,
) : Command<MeetingSubCommandDefinition>(
        idempotencyKey = idempotencyKey,
        commandData = commandData,
    ) {
    override val slashCommandName: String = "/$MEETING_COMMAND_IDENTIFIER"

    override val subCommandDefinitions: List<MeetingSubCommandDefinition> = MeetingSubCommandDefinition.entries

    override fun parseContext(
        subCommand: SubCommand<MeetingSubCommandDefinition>,
    ): CommandContext<MeetingSubCommandDefinition> =
        RequestMeetingContext(
            commandBasicInfo = commandData.extractBasicInfo(idempotencyKey = idempotencyKey),
            subCommand = subCommand,
            intents = intents,
            now = now,
        )

    override fun findSubCommandDefinition(): MeetingSubCommandDefinition {
        val identifier =
            commandData.subCommands.firstOrNull()
                ?: return MeetingSubCommandDefinition.NONE
        return findSubCommandByIdentifier<MeetingSubCommandDefinition>(identifier = identifier)
            ?: throw SubCommandParseException(
                commandName = this::class.java.simpleName,
                subCommandName = identifier,
                errorCode = CommandErrorCode.SUBCOMMAND_NOT_FOUND,
                details =
                    exceptionDetails {
                        "subCommandIdentifier" value identifier because "subcommand $identifier not found"
                    },
            )
    }
}

internal const val MEETING_COMMAND_IDENTIFIER: String = "meetup"

enum class MeetingSubCommandDefinition(
    override val subCommandIdentifier: String,
    override val usage: String,
    override val requiresArguments: Boolean = false,
    override val minRequiredArgs: Int = 0,
) : SubCommandDefinition {
    NONE(
        subCommandIdentifier = "",
        usage = "/$MEETING_COMMAND_IDENTIFIER",
    ),
    LIST(
        subCommandIdentifier = "list",
        usage = "/${MEETING_COMMAND_IDENTIFIER} list [today | tomorrow | week | month]",
    ),
}

data class RequestMeetingContextResult(
    override val ok: Boolean,
    override val status: Status,
    val meeting: Meeting,
    val commandBasicInfo: CommandBasicInfo,
) : CommandOutput(
        ok = ok,
        status = status,
        apiAppId = commandBasicInfo.appId,
        idempotencyKey = commandBasicInfo.idempotencyKey,
        publisherId = commandBasicInfo.publisherId,
        channel = commandBasicInfo.channel,
        commandType = CommandType.PIPELINE,
        commandDetailType = CommandDetailType.MEETING_CREATE_REQUEST,
    )
