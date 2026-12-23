package dev.notypie.domain.command

import dev.notypie.domain.TEST_BASE_URL
import dev.notypie.domain.TEST_CHANNEL_ID
import dev.notypie.domain.TEST_USER_ID
import dev.notypie.domain.TEST_USER_NAME
import dev.notypie.domain.command.entity.CommandDetailType
import dev.notypie.domain.command.inbound.InboundAction
import dev.notypie.domain.command.inbound.InboundActionRole
import dev.notypie.domain.command.inbound.InboundActor
import dev.notypie.domain.command.inbound.InboundField
import dev.notypie.domain.command.inbound.InboundFieldKind
import dev.notypie.domain.command.inbound.InboundForm
import dev.notypie.domain.command.inbound.InboundInteraction
import dev.notypie.domain.command.inbound.InboundSubmission
import dev.notypie.domain.command.inbound.MessageHandle
import dev.notypie.domain.command.inbound.ReplyHandle
import dev.notypie.domain.command.inbound.TriggerHandle
import dev.notypie.domain.command.outbound.ResponseReplaceHandle
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.UUID

const val SEPARATOR = ","

fun createInboundInteraction(
    detailType: CommandDetailType = CommandDetailType.NOTHING,
    action: InboundAction = passiveAction(),
    form: List<InboundField> = emptyList(),
    actor: InboundActor = InboundActor(id = TEST_USER_ID),
    channelId: String = TEST_CHANNEL_ID,
    trigger: TriggerHandle = TriggerHandle(raw = ""),
    reply: ReplyHandle = ReplyHandle(raw = TEST_BASE_URL),
    message: MessageHandle? = null,
    idempotencyKey: UUID = UUID.randomUUID(),
    routingExtras: List<String> = emptyList(),
    submission: InboundSubmission? = null,
): InboundInteraction =
    InboundInteraction(
        detailType = detailType,
        actor = actor,
        channelId = channelId,
        trigger = trigger,
        reply = reply,
        message = message,
        idempotencyKey = idempotencyKey.toString(),
        routingExtras = routingExtras,
        form = InboundForm(fields = form),
        action = action,
        submission = submission,
    )

fun createAddParticipantSubmission(
    meetingUidRaw: String = UUID.randomUUID().toString(),
    requesterId: String = "U_HOST",
    participantUserIdsRaw: String = "U_A",
    listHandle: ResponseReplaceHandle? = null,
): InboundSubmission.AddParticipant =
    InboundSubmission.AddParticipant(
        meetingUidRaw = meetingUidRaw,
        requesterId = requesterId,
        participantUserIdsRaw = participantUserIdsRaw,
        listHandle = listHandle,
    )

fun createRemoveParticipantSubmission(
    meetingUidRaw: String = UUID.randomUUID().toString(),
    requesterId: String = "U_HOST",
    participantUserIdsRaw: String = "U_A",
    listHandle: ResponseReplaceHandle? = null,
): InboundSubmission.RemoveParticipant =
    InboundSubmission.RemoveParticipant(
        meetingUidRaw = meetingUidRaw,
        requesterId = requesterId,
        participantUserIdsRaw = participantUserIdsRaw,
        listHandle = listHandle,
    )

fun createRescheduleMeetingSubmission(
    meetingUidRaw: String = UUID.randomUUID().toString(),
    requesterId: String = "U_HOST",
    title: String = "",
    date: String = "2099-10-01",
    time: String = "14:30",
    endTime: String = "",
    listHandle: ResponseReplaceHandle? = null,
): InboundSubmission.RescheduleMeeting =
    InboundSubmission.RescheduleMeeting(
        meetingUidRaw = meetingUidRaw,
        requesterId = requesterId,
        title = title,
        date = date,
        time = time,
        endTime = endTime,
        listHandle = listHandle,
    )

fun approveAction(isSelected: Boolean = true) = InboundAction(role = InboundActionRole.APPROVE, isSelected = isSelected)

fun rejectAction(isSelected: Boolean = true) = InboundAction(role = InboundActionRole.REJECT, isSelected = isSelected)

fun passiveAction(isSelected: Boolean = false) =
    InboundAction(role = InboundActionRole.PASSIVE, isSelected = isSelected)

fun inboundField(
    kind: InboundFieldKind,
    rawValue: String = "",
    isSelected: Boolean = false,
    key: String? = null,
) = InboundField(key = key, kind = kind, isSelected = isSelected, rawValue = rawValue)

fun applyButtonField() = inboundField(kind = InboundFieldKind.UNKNOWN, isSelected = true, rawValue = "apply")

fun rejectButtonField() = inboundField(kind = InboundFieldKind.UNKNOWN, isSelected = true)

fun plainTextField(text: String) = inboundField(kind = InboundFieldKind.TEXT, isSelected = true, rawValue = text)

fun datePickerField(date: LocalDate, format: String) =
    inboundField(
        kind = InboundFieldKind.DATE,
        isSelected = true,
        rawValue = date.format(DateTimeFormatter.ofPattern(format)),
    )

fun timePickerField(time: LocalTime, format: String) =
    inboundField(
        kind = InboundFieldKind.TIME,
        isSelected = true,
        rawValue = time.format(DateTimeFormatter.ofPattern(format)),
    )

fun unselectedTimePickerField() = inboundField(kind = InboundFieldKind.TIME, isSelected = false, rawValue = "")

fun toggleField(isSelected: Boolean = false) = inboundField(kind = InboundFieldKind.TOGGLE, isSelected = isSelected)

fun usersField(userIds: List<String>) =
    inboundField(kind = InboundFieldKind.USERS, isSelected = true, rawValue = userIds.joinToString(SEPARATOR))

fun multiUsersField(userName: String = TEST_USER_NAME, maximumSequence: Int = 0) =
    inboundField(
        kind = InboundFieldKind.USERS,
        isSelected = true,
        rawValue =
            if (maximumSequence > 0) {
                (1..maximumSequence).joinToString(SEPARATOR) { "$userName$it" }
            } else {
                userName
            },
    )
