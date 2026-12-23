package dev.notypie.impl.command

import dev.notypie.domain.command.entity.CommandDetailType
import dev.notypie.domain.command.inbound.InboundAction
import dev.notypie.domain.command.inbound.InboundActionRole
import dev.notypie.domain.command.inbound.InboundActor
import dev.notypie.domain.command.inbound.InboundCommand
import dev.notypie.domain.command.inbound.InboundField
import dev.notypie.domain.command.inbound.InboundFieldKeys
import dev.notypie.domain.command.inbound.InboundFieldKind
import dev.notypie.domain.command.inbound.InboundForm
import dev.notypie.domain.command.inbound.InboundInteraction
import dev.notypie.domain.command.inbound.InboundKind
import dev.notypie.domain.command.inbound.InboundSubmission
import dev.notypie.domain.command.inbound.MessageHandle
import dev.notypie.domain.command.inbound.ReplyHandle
import dev.notypie.domain.command.inbound.TriggerHandle
import dev.notypie.domain.command.outbound.ResponseReplaceHandle
import dev.notypie.impl.command.slack.ActionElementTypes
import dev.notypie.impl.command.slack.InteractionPayload
import dev.notypie.impl.command.slack.States

private const val LIST_HANDLE_INDEX = 2

// fields order mirrors the parser's states order; some contexts read positionally (e.g. start/end TIME pickers).
fun InteractionPayload.toInbound(): InboundInteraction {
    val form = InboundForm(fields = states.map { it.toInboundField() })
    val submission = buildSubmission(form = form)
    return InboundInteraction(
        detailType = type,
        actor = InboundActor(id = user.id),
        channelId = channel.id,
        trigger = TriggerHandle(raw = triggerId),
        reply = ReplyHandle(raw = responseUrl),
        message = container.messageTs?.let { MessageHandle(raw = it) },
        idempotencyKey = idempotencyKey,
        routingExtras =
            if (submission.carriesListHandle()) {
                routingExtras.filterIndexed { index, _ -> index != LIST_HANDLE_INDEX }
            } else {
                routingExtras
            },
        form = form,
        action = currentAction.toInboundAction(),
        submission = submission,
    )
}

private fun InboundSubmission?.carriesListHandle(): Boolean =
    when (this) {
        is InboundSubmission.RescheduleMeeting,
        is InboundSubmission.AddParticipant,
        is InboundSubmission.RemoveParticipant,
        -> true

        is InboundSubmission.DeclineReason,
        is InboundSubmission.StandupAnswer,
        is InboundSubmission.StandupSetup,
        is InboundSubmission.CveSubscribe,
        is InboundSubmission.CveUnsubscribe,
        null,
        -> false
    }

private fun InteractionPayload.listHandle(): ResponseReplaceHandle? =
    routingExtras
        .getOrNull(index = LIST_HANDLE_INDEX)
        ?.takeIf { it.isNotBlank() }
        ?.let { ResponseReplaceHandle(raw = it) }

private fun InteractionPayload.buildSubmission(form: InboundForm): InboundSubmission? =
    when (type) {
        CommandDetailType.MEETING_RESCHEDULE_SUBMIT ->
            InboundSubmission.RescheduleMeeting(
                meetingUidRaw = idempotencyKey,
                requesterId = routingExtras.getOrNull(0).orEmpty(),
                title = form.value(key = InboundFieldKeys.RESCHEDULE_MEETING_TITLE),
                date = form.value(key = InboundFieldKeys.RESCHEDULE_MEETING_DATE),
                time = form.value(key = InboundFieldKeys.RESCHEDULE_MEETING_TIME),
                endTime = form.value(key = InboundFieldKeys.RESCHEDULE_MEETING_END_TIME),
                listHandle = listHandle(),
            )

        CommandDetailType.MEETING_ADD_PARTICIPANT_SUBMIT ->
            InboundSubmission.AddParticipant(
                meetingUidRaw = idempotencyKey,
                requesterId = routingExtras.getOrNull(0).orEmpty(),
                participantUserIdsRaw = form.value(key = InboundFieldKeys.ADD_PARTICIPANT_USERS),
                listHandle = listHandle(),
            )

        CommandDetailType.MEETING_REMOVE_PARTICIPANT_SUBMIT ->
            InboundSubmission.RemoveParticipant(
                meetingUidRaw = idempotencyKey,
                requesterId = routingExtras.getOrNull(0).orEmpty(),
                participantUserIdsRaw = form.value(key = InboundFieldKeys.REMOVE_PARTICIPANT_USERS),
                listHandle = listHandle(),
            )

        CommandDetailType.MEETING_DECLINE_REASON ->
            InboundSubmission.DeclineReason(
                meetingIdempotencyKeyRaw = idempotencyKey,
                participantUserId = routingExtras.getOrNull(0).orEmpty(),
                noticeChannel = routingExtras.getOrNull(1).orEmpty(),
                noticeMessageTs = routingExtras.getOrNull(2).orEmpty(),
                reasonRaw = form.firstValue(kind = InboundFieldKind.CHOICE).orEmpty(),
                detailRaw = form.firstValue(kind = InboundFieldKind.TEXT).orEmpty(),
            )

        CommandDetailType.STANDUP_ANSWER_SUBMIT ->
            InboundSubmission.StandupAnswer(
                sessionUidRaw = idempotencyKey,
                userId = routingExtras.getOrNull(0).orEmpty(),
                noticeChannel = routingExtras.getOrNull(1).orEmpty(),
                noticeMessageTs = routingExtras.getOrNull(2).orEmpty(),
                answers =
                    form
                        .all(kind = InboundFieldKind.TEXT)
                        .sortedBy { field -> standupAnswerIndex(blockId = field.key) }
                        .map { it.rawValue.trim() },
            )

        CommandDetailType.STANDUP_SETUP_SUBMIT ->
            InboundSubmission.StandupSetup(
                idempotencyKeyRaw = idempotencyKey,
                creatorId = routingExtras.getOrNull(0).orEmpty(),
                commandChannel = routingExtras.getOrNull(1).orEmpty(),
                name = form.value(key = InboundFieldKeys.STANDUP_SETUP_NAME),
                questionsRaw = form.value(key = InboundFieldKeys.STANDUP_SETUP_QUESTIONS),
                membersRaw = form.value(key = InboundFieldKeys.STANDUP_SETUP_MEMBERS),
                summaryChannel = form.value(key = InboundFieldKeys.STANDUP_SETUP_SUMMARY_CHANNEL),
                weekdaysRaw = form.value(key = InboundFieldKeys.STANDUP_SETUP_WEEKDAYS),
                timeRaw = form.value(key = InboundFieldKeys.STANDUP_SETUP_TIME),
                cutoffRaw = form.value(key = InboundFieldKeys.STANDUP_SETUP_CUTOFF),
                timezoneRaw = form.value(key = InboundFieldKeys.STANDUP_SETUP_TIMEZONE),
            )

        CommandDetailType.CVE_SUBSCRIBE_SUBMIT ->
            InboundSubmission.CveSubscribe(
                topicKeys = form.selectedTopicKeys(key = InboundFieldKeys.CVE_SUBSCRIBE_TOPICS),
            )

        CommandDetailType.CVE_UNSUBSCRIBE_SUBMIT ->
            InboundSubmission.CveUnsubscribe(
                topicKeys = form.selectedTopicKeys(key = InboundFieldKeys.CVE_UNSUBSCRIBE_TOPICS),
            )

        else -> null
    }

private fun InboundForm.selectedTopicKeys(key: String): List<String> =
    value(key = key)
        .split(",")
        .map { it.trim() }
        .filter { it.isNotBlank() }

private fun standupAnswerIndex(blockId: String?): Int {
    val tail = blockId?.removePrefix(InboundFieldKeys.STANDUP_ANSWER_QUESTION_PREFIX)
    return tail?.toIntOrNull() ?: Int.MAX_VALUE
}

fun States.toInboundField(): InboundField =
    InboundField(
        key = blockId,
        kind = type.toInboundFieldKind(),
        isSelected = isSelected,
        rawValue = selectedValue,
    )

fun States.toInboundAction(): InboundAction =
    InboundAction(
        role =
            when (type) {
                ActionElementTypes.APPLY_BUTTON -> InboundActionRole.APPROVE
                ActionElementTypes.REJECT_BUTTON -> InboundActionRole.REJECT
                ActionElementTypes.BUTTON -> InboundActionRole.ACTIVATE
                ActionElementTypes.MULTI_STATIC_SELECT,
                ActionElementTypes.STATIC_SELECT,
                ActionElementTypes.MULTI_USERS_SELECT,
                ActionElementTypes.CONVERSATIONS_SELECT,
                ActionElementTypes.DATE_PICKER,
                ActionElementTypes.TIME_PICKER,
                ActionElementTypes.CHECKBOX,
                ActionElementTypes.PLAIN_TEXT_INPUT,
                ActionElementTypes.UNKNOWN,
                -> InboundActionRole.PASSIVE
            },
        isSelected = isSelected,
    )

private fun ActionElementTypes.toInboundFieldKind(): InboundFieldKind =
    when (this) {
        ActionElementTypes.PLAIN_TEXT_INPUT -> InboundFieldKind.TEXT
        ActionElementTypes.STATIC_SELECT -> InboundFieldKind.CHOICE
        ActionElementTypes.MULTI_STATIC_SELECT -> InboundFieldKind.MULTI_CHOICE
        ActionElementTypes.MULTI_USERS_SELECT -> InboundFieldKind.USERS
        ActionElementTypes.CONVERSATIONS_SELECT -> InboundFieldKind.CONVERSATION
        ActionElementTypes.DATE_PICKER -> InboundFieldKind.DATE
        ActionElementTypes.TIME_PICKER -> InboundFieldKind.TIME
        ActionElementTypes.CHECKBOX -> InboundFieldKind.TOGGLE
        ActionElementTypes.APPLY_BUTTON,
        ActionElementTypes.REJECT_BUTTON,
        ActionElementTypes.BUTTON,
        ActionElementTypes.UNKNOWN,
        -> InboundFieldKind.UNKNOWN
    }

fun InteractionPayload.toInboundCommand(): InboundCommand =
    InboundCommand(
        appId = apiAppId,
        actorId = user.id,
        actorName = user.name,
        channel = channel.id,
        channelName = channel.name,
        payload = toInbound(),
        kind = InboundKind.INTERACTION,
        teamId = team.id,
    )
