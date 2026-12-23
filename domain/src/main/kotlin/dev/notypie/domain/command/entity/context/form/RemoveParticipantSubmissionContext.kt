package dev.notypie.domain.command.entity.context.form

import dev.notypie.domain.command.dto.CommandBasicInfo
import dev.notypie.domain.command.entity.CommandDetailType
import dev.notypie.domain.command.entity.context.SubmissionContext
import dev.notypie.domain.command.intent.CommandIntent
import dev.notypie.domain.command.intent.IntentQueue

internal class RemoveParticipantSubmissionContext(
    commandBasicInfo: CommandBasicInfo,
    intents: IntentQueue,
    model: RemoveParticipantParsed,
) : SubmissionContext<RemoveParticipantParsed>(
        commandBasicInfo = commandBasicInfo,
        intents = intents,
        model = model,
    ) {
    override fun parseCommandDetailType(): CommandDetailType = CommandDetailType.MEETING_REMOVE_PARTICIPANT_SUBMIT

    override fun accept(model: RemoveParticipantParsed): Unit =
        addIntent(
            intent =
                CommandIntent.RemoveParticipant(
                    meetingUid = model.meetingUid,
                    requesterId = model.requesterId,
                    participantUserIds = model.participantUserIds,
                    listHandle = model.listHandle,
                ),
        )
}
