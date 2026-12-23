package dev.notypie.domain.meet

import dev.notypie.domain.TEST_USER_ID
import dev.notypie.domain.command.createCommandBasicInfo
import dev.notypie.domain.command.dto.CommandBasicInfo
import dev.notypie.domain.command.dto.response.Status
import dev.notypie.domain.command.entity.CommandDetailType
import dev.notypie.domain.command.entity.event.AddParticipantEvent
import dev.notypie.domain.command.entity.event.AddParticipantPayload
import dev.notypie.domain.command.entity.event.CancelMeetingEvent
import dev.notypie.domain.command.entity.event.CancelMeetingPayload
import dev.notypie.domain.command.entity.event.GetMeetingEventPayload
import dev.notypie.domain.command.entity.event.GetMeetingListEvent
import dev.notypie.domain.command.entity.event.RemoveParticipantEvent
import dev.notypie.domain.command.entity.event.RemoveParticipantPayload
import dev.notypie.domain.command.entity.event.RescheduleMeetingEvent
import dev.notypie.domain.command.entity.event.RescheduleMeetingPayload
import dev.notypie.domain.command.entity.event.UpdateMeetingAttendanceEvent
import dev.notypie.domain.command.entity.event.UpdateMeetingAttendancePayload
import dev.notypie.domain.command.entity.slash.RequestMeetingContextResult
import dev.notypie.domain.command.outbound.ResponseReplaceHandle
import dev.notypie.domain.meet.entity.Meeting
import dev.notypie.domain.meet.entity.RejectReason
import java.time.LocalDateTime
import java.util.UUID

fun createMeeting(
    title: String = "Standup",
    publisher: String = "U001",
    members: Set<String> = setOf("U002", "U003"),
    reason: String = "Daily sync",
    startAt: LocalDateTime = LocalDateTime.now().plusDays(1L),
    endAt: LocalDateTime = startAt.plusHours(1L),
    isCanceled: Boolean = false,
    meetingUid: UUID = UUID.randomUUID(),
) = Meeting(
    title = title,
    publisher = publisher,
    members = members,
    reason = reason,
    startAt = startAt,
    endAt = endAt,
    isCanceled = isCanceled,
    meetingUid = meetingUid,
)

fun createRequestMeetingContextResult(
    meeting: Meeting = createMeeting(),
    commandBasicInfo: CommandBasicInfo = createCommandBasicInfo(),
) = RequestMeetingContextResult(
    ok = true,
    status = Status.SUCCESS,
    meeting = meeting,
    commandBasicInfo = commandBasicInfo,
)

fun createUpdateMeetingAttendanceEvent(
    meetingIdempotencyKey: UUID = UUID.randomUUID(),
    participantUserId: String = TEST_USER_ID,
    isAttending: Boolean = false,
    absentReason: RejectReason = RejectReason.OTHER,
    idempotencyKey: UUID = UUID.randomUUID(),
) = UpdateMeetingAttendanceEvent(
    idempotencyKey = idempotencyKey,
    payload =
        UpdateMeetingAttendancePayload(
            meetingIdempotencyKey = meetingIdempotencyKey,
            participantUserId = participantUserId,
            isAttending = isAttending,
            absentReason = absentReason,
        ),
    type = CommandDetailType.MEETING_APPROVAL_REQUEST,
)

fun createCancelMeetingEvent(
    meetingUid: UUID = UUID.randomUUID(),
    requesterId: String = TEST_USER_ID,
    idempotencyKey: UUID = UUID.randomUUID(),
    responseBasicInfo: CommandBasicInfo = createCommandBasicInfo(idempotencyKey = idempotencyKey),
    listHandle: ResponseReplaceHandle? = null,
) = CancelMeetingEvent(
    idempotencyKey = idempotencyKey,
    payload =
        CancelMeetingPayload(
            meetingUid = meetingUid,
            requesterId = requesterId,
            listHandle = listHandle,
            responseBasicInfo = responseBasicInfo,
        ),
    type = CommandDetailType.CANCEL_MEETING,
)

fun createAddParticipantEvent(
    meetingUid: UUID = UUID.randomUUID(),
    requesterId: String = TEST_USER_ID,
    participantUserIds: List<String> = listOf("U_NEW_PARTICIPANT"),
    idempotencyKey: UUID = UUID.randomUUID(),
    responseBasicInfo: CommandBasicInfo = createCommandBasicInfo(idempotencyKey = idempotencyKey),
    listHandle: ResponseReplaceHandle? = null,
) = AddParticipantEvent(
    idempotencyKey = idempotencyKey,
    payload =
        AddParticipantPayload(
            meetingUid = meetingUid,
            requesterId = requesterId,
            participantUserIds = participantUserIds,
            listHandle = listHandle,
            responseBasicInfo = responseBasicInfo,
        ),
    type = CommandDetailType.MEETING_ADD_PARTICIPANT_SUBMIT,
)

fun createRemoveParticipantEvent(
    meetingUid: UUID = UUID.randomUUID(),
    requesterId: String = TEST_USER_ID,
    participantUserIds: List<String> = listOf("U_PARTICIPANT"),
    idempotencyKey: UUID = UUID.randomUUID(),
    responseBasicInfo: CommandBasicInfo = createCommandBasicInfo(idempotencyKey = idempotencyKey),
    listHandle: ResponseReplaceHandle? = null,
) = RemoveParticipantEvent(
    idempotencyKey = idempotencyKey,
    payload =
        RemoveParticipantPayload(
            meetingUid = meetingUid,
            requesterId = requesterId,
            participantUserIds = participantUserIds,
            listHandle = listHandle,
            responseBasicInfo = responseBasicInfo,
        ),
    type = CommandDetailType.MEETING_REMOVE_PARTICIPANT_SUBMIT,
)

fun createGetMeetingListEvent(
    publisherId: String = TEST_USER_ID,
    startDate: LocalDateTime = LocalDateTime.now(),
    endDate: LocalDateTime = LocalDateTime.now().plusWeeks(1L),
    idempotencyKey: UUID = UUID.randomUUID(),
    responseBasicInfo: CommandBasicInfo =
        createCommandBasicInfo(publisherId = publisherId, idempotencyKey = idempotencyKey),
) = GetMeetingListEvent(
    idempotencyKey = idempotencyKey,
    payload =
        GetMeetingEventPayload(
            publisherId = publisherId,
            startDate = startDate,
            endDate = endDate,
            responseBasicInfo = responseBasicInfo,
        ),
    type = CommandDetailType.GET_MEETING_LIST,
)

fun createRescheduleMeetingEvent(
    meetingUid: UUID = UUID.randomUUID(),
    requesterId: String = TEST_USER_ID,
    newStartAt: LocalDateTime = LocalDateTime.now().plusDays(1L),
    newEndAt: LocalDateTime? = null,
    newTitle: String? = null,
    idempotencyKey: UUID = UUID.randomUUID(),
    responseBasicInfo: CommandBasicInfo = createCommandBasicInfo(idempotencyKey = idempotencyKey),
    listHandle: ResponseReplaceHandle? = null,
) = RescheduleMeetingEvent(
    idempotencyKey = idempotencyKey,
    payload =
        RescheduleMeetingPayload(
            meetingUid = meetingUid,
            requesterId = requesterId,
            newStartAt = newStartAt,
            newEndAt = newEndAt,
            newTitle = newTitle,
            listHandle = listHandle,
            responseBasicInfo = responseBasicInfo,
        ),
    type = CommandDetailType.MEETING_RESCHEDULE_SUBMIT,
)
