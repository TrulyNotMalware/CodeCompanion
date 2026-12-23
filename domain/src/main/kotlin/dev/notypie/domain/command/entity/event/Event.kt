package dev.notypie.domain.command.entity.event

import dev.notypie.domain.command.authorization.UserRole
import dev.notypie.domain.command.dto.CommandBasicInfo
import dev.notypie.domain.command.entity.CommandDetailType
import dev.notypie.domain.command.intent.StandupAnswerConfirmation
import dev.notypie.domain.command.outbound.ResponseReplaceHandle
import dev.notypie.domain.meet.entity.RejectReason
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

interface EventPayload {
    val eventId: UUID
}

interface CommandEvent<out T : EventPayload> {
    val idempotencyKey: UUID
    val name: String
    val type: CommandDetailType
    val payload: T
    val destination: String
    val isInternal: Boolean
    val timestamp: Long
}

class GetMeetingEventPayload(
    override val eventId: UUID = UUID.randomUUID(),
    val startDate: LocalDateTime,
    val endDate: LocalDateTime,
    val publisherId: String,
    val responseBasicInfo: CommandBasicInfo,
) : EventPayload

data class GetMeetingListEvent(
    override val idempotencyKey: UUID,
    override val name: String = GetMeetingListEvent::class.java.simpleName,
    override val timestamp: Long = System.currentTimeMillis(),
    override val isInternal: Boolean = true,
    override val destination: String = "",
    override val payload: GetMeetingEventPayload,
    override val type: CommandDetailType,
) : CommandEvent<GetMeetingEventPayload>

class UpdateMeetingAttendancePayload(
    override val eventId: UUID = UUID.randomUUID(),
    val meetingIdempotencyKey: UUID,
    val participantUserId: String,
    val isAttending: Boolean,
    val absentReason: RejectReason,
    val absentReasonDetail: String? = null,
) : EventPayload

data class UpdateMeetingAttendanceEvent(
    override val idempotencyKey: UUID,
    override val name: String = UpdateMeetingAttendanceEvent::class.java.simpleName,
    override val timestamp: Long = System.currentTimeMillis(),
    override val isInternal: Boolean = true,
    override val destination: String = "",
    override val payload: UpdateMeetingAttendancePayload,
    override val type: CommandDetailType,
) : CommandEvent<UpdateMeetingAttendancePayload>

class CancelMeetingPayload(
    override val eventId: UUID = UUID.randomUUID(),
    val meetingUid: UUID,
    val requesterId: String,
    val listHandle: ResponseReplaceHandle?,
    val responseBasicInfo: CommandBasicInfo,
) : EventPayload

data class CancelMeetingEvent(
    override val idempotencyKey: UUID,
    override val name: String = CancelMeetingEvent::class.java.simpleName,
    override val timestamp: Long = System.currentTimeMillis(),
    override val isInternal: Boolean = true,
    override val destination: String = "",
    override val payload: CancelMeetingPayload,
    override val type: CommandDetailType,
) : CommandEvent<CancelMeetingPayload>

class RescheduleMeetingPayload(
    override val eventId: UUID = UUID.randomUUID(),
    val meetingUid: UUID,
    val requesterId: String,
    val newStartAt: LocalDateTime,
    val newEndAt: LocalDateTime?,
    val newTitle: String?,
    val listHandle: ResponseReplaceHandle?,
    val responseBasicInfo: CommandBasicInfo,
) : EventPayload

data class RescheduleMeetingEvent(
    override val idempotencyKey: UUID,
    override val name: String = RescheduleMeetingEvent::class.java.simpleName,
    override val timestamp: Long = System.currentTimeMillis(),
    override val isInternal: Boolean = true,
    override val destination: String = "",
    override val payload: RescheduleMeetingPayload,
    override val type: CommandDetailType,
) : CommandEvent<RescheduleMeetingPayload>

class AddParticipantPayload(
    override val eventId: UUID = UUID.randomUUID(),
    val meetingUid: UUID,
    val requesterId: String,
    val participantUserIds: List<String>,
    val listHandle: ResponseReplaceHandle?,
    val responseBasicInfo: CommandBasicInfo,
) : EventPayload

data class AddParticipantEvent(
    override val idempotencyKey: UUID,
    override val name: String = AddParticipantEvent::class.java.simpleName,
    override val timestamp: Long = System.currentTimeMillis(),
    override val isInternal: Boolean = true,
    override val destination: String = "",
    override val payload: AddParticipantPayload,
    override val type: CommandDetailType,
) : CommandEvent<AddParticipantPayload>

class RemoveParticipantPayload(
    override val eventId: UUID = UUID.randomUUID(),
    val meetingUid: UUID,
    val requesterId: String,
    val participantUserIds: List<String>,
    val listHandle: ResponseReplaceHandle?,
    val responseBasicInfo: CommandBasicInfo,
) : EventPayload

data class RemoveParticipantEvent(
    override val idempotencyKey: UUID,
    override val name: String = RemoveParticipantEvent::class.java.simpleName,
    override val timestamp: Long = System.currentTimeMillis(),
    override val isInternal: Boolean = true,
    override val destination: String = "",
    override val payload: RemoveParticipantPayload,
    override val type: CommandDetailType,
) : CommandEvent<RemoveParticipantPayload>

class StatusReportPayload(
    override val eventId: UUID = UUID.randomUUID(),
    val responseBasicInfo: CommandBasicInfo,
) : EventPayload

data class StatusReportRequestEvent(
    override val idempotencyKey: UUID,
    override val name: String = StatusReportRequestEvent::class.java.simpleName,
    override val timestamp: Long = System.currentTimeMillis(),
    override val isInternal: Boolean = true,
    override val destination: String = "",
    override val payload: StatusReportPayload,
    override val type: CommandDetailType,
) : CommandEvent<StatusReportPayload>

class AgentUsageReportPayload(
    override val eventId: UUID = UUID.randomUUID(),
    val days: Int,
    val responseBasicInfo: CommandBasicInfo,
) : EventPayload

data class AgentUsageReportRequestEvent(
    override val idempotencyKey: UUID,
    override val name: String = AgentUsageReportRequestEvent::class.java.simpleName,
    override val timestamp: Long = System.currentTimeMillis(),
    override val isInternal: Boolean = true,
    override val destination: String = "",
    override val payload: AgentUsageReportPayload,
    override val type: CommandDetailType,
) : CommandEvent<AgentUsageReportPayload>

enum class RoleManageAction {
    GRANT,
    REVOKE,
    LIST,
}

class RoleManagePayload(
    override val eventId: UUID = UUID.randomUUID(),
    val action: RoleManageAction,
    val targetUserId: String? = null,
    val role: UserRole? = null,
    val responseBasicInfo: CommandBasicInfo,
) : EventPayload

data class RoleManageRequestEvent(
    override val idempotencyKey: UUID,
    override val name: String = RoleManageRequestEvent::class.java.simpleName,
    override val timestamp: Long = System.currentTimeMillis(),
    override val isInternal: Boolean = true,
    override val destination: String = "",
    override val payload: RoleManagePayload,
    override val type: CommandDetailType,
) : CommandEvent<RoleManagePayload>

enum class CveSubscriptionAction {
    SUBSCRIBE,
    UNSUBSCRIBE,
    LIST,
}

class CveSubscriptionPayload(
    override val eventId: UUID = UUID.randomUUID(),
    val action: CveSubscriptionAction,
    val userId: String,
    val topicKeys: List<String> = emptyList(),
    val responseBasicInfo: CommandBasicInfo,
) : EventPayload

data class CveSubscriptionRequestEvent(
    override val idempotencyKey: UUID,
    override val name: String = CveSubscriptionRequestEvent::class.java.simpleName,
    override val timestamp: Long = System.currentTimeMillis(),
    override val isInternal: Boolean = true,
    override val destination: String = "",
    override val payload: CveSubscriptionPayload,
    override val type: CommandDetailType,
) : CommandEvent<CveSubscriptionPayload>

class CveLatestPayload(
    override val eventId: UUID = UUID.randomUUID(),
    val userId: String,
    val topicKey: String? = null,
    val responseBasicInfo: CommandBasicInfo,
) : EventPayload

data class CveLatestRequestEvent(
    override val idempotencyKey: UUID,
    override val name: String = CveLatestRequestEvent::class.java.simpleName,
    override val timestamp: Long = System.currentTimeMillis(),
    override val isInternal: Boolean = true,
    override val destination: String = "",
    override val payload: CveLatestPayload,
    override val type: CommandDetailType,
) : CommandEvent<CveLatestPayload>

enum class CveOpsAction {
    LIST_TOPICS,
    ACTIVATE_TOPIC,
    DEACTIVATE_TOPIC,
    RETRY_ALL,
    RETRY_EVENT,
}

class CveOpsPayload(
    override val eventId: UUID = UUID.randomUUID(),
    val action: CveOpsAction,
    val topicKey: String? = null,
    val targetEventId: Long? = null,
    val responseBasicInfo: CommandBasicInfo,
) : EventPayload

data class CveOpsRequestEvent(
    override val idempotencyKey: UUID,
    override val name: String = CveOpsRequestEvent::class.java.simpleName,
    override val timestamp: Long = System.currentTimeMillis(),
    override val isInternal: Boolean = true,
    override val destination: String = "",
    override val payload: CveOpsPayload,
    override val type: CommandDetailType,
) : CommandEvent<CveOpsPayload>

class AgentConversePayload(
    override val eventId: UUID = UUID.randomUUID(),
    val prompt: String,
    val threadId: String?,
    val requesterName: String,
    val channelName: String,
    val responseBasicInfo: CommandBasicInfo,
) : EventPayload

data class AgentConverseRequestEvent(
    override val idempotencyKey: UUID,
    override val name: String = AgentConverseRequestEvent::class.java.simpleName,
    override val timestamp: Long = System.currentTimeMillis(),
    override val isInternal: Boolean = true,
    override val destination: String = "",
    override val payload: AgentConversePayload,
    override val type: CommandDetailType,
) : CommandEvent<AgentConversePayload>

class RecordStandupAnswerPayload(
    override val eventId: UUID = UUID.randomUUID(),
    val sessionUid: UUID,
    val userId: String,
    val responses: List<String>,
    val confirmation: StandupAnswerConfirmation,
) : EventPayload

data class RecordStandupAnswerEvent(
    override val idempotencyKey: UUID,
    override val name: String = RecordStandupAnswerEvent::class.java.simpleName,
    override val timestamp: Long = System.currentTimeMillis(),
    override val isInternal: Boolean = true,
    override val destination: String = "",
    override val payload: RecordStandupAnswerPayload,
    override val type: CommandDetailType,
) : CommandEvent<RecordStandupAnswerPayload>

class RecordStandupSkipPayload(
    override val eventId: UUID = UUID.randomUUID(),
    val sessionUid: UUID,
    val userId: String,
    val confirmation: StandupAnswerConfirmation,
) : EventPayload

data class RecordStandupSkipEvent(
    override val idempotencyKey: UUID,
    override val name: String = RecordStandupSkipEvent::class.java.simpleName,
    override val timestamp: Long = System.currentTimeMillis(),
    override val isInternal: Boolean = true,
    override val destination: String = "",
    override val payload: RecordStandupSkipPayload,
    override val type: CommandDetailType,
) : CommandEvent<RecordStandupSkipPayload>

data class StandupCutoffEvent(
    val sessionId: Long,
    val sessionUid: UUID,
    val routineUid: UUID,
    val sessionDate: LocalDate,
)

class CreateStandupRoutinePayload(
    override val eventId: UUID = UUID.randomUUID(),
    val name: String,
    val creatorId: String,
    val commandChannel: String,
    val summaryChannel: String,
    val questions: List<String>,
    val memberIds: List<String>,
    val weekdays: Set<java.time.DayOfWeek>,
    val triggerLocalTime: java.time.LocalTime,
    val cutoffMinutes: Long?,
    val timezone: java.time.ZoneId,
    val responseBasicInfo: CommandBasicInfo,
) : EventPayload

data class CreateStandupRoutineEvent(
    override val idempotencyKey: UUID,
    override val name: String = CreateStandupRoutineEvent::class.java.simpleName,
    override val timestamp: Long = System.currentTimeMillis(),
    override val isInternal: Boolean = true,
    override val destination: String = "",
    override val payload: CreateStandupRoutinePayload,
    override val type: CommandDetailType,
) : CommandEvent<CreateStandupRoutinePayload>

enum class StandupOpsAction {
    LIST,
    STOP,
}

class StandupOpsPayload(
    override val eventId: UUID = UUID.randomUUID(),
    val action: StandupOpsAction,
    val routineName: String? = null,
    val responseBasicInfo: CommandBasicInfo,
) : EventPayload

data class StandupOpsRequestEvent(
    override val idempotencyKey: UUID,
    override val name: String = StandupOpsRequestEvent::class.java.simpleName,
    override val timestamp: Long = System.currentTimeMillis(),
    override val isInternal: Boolean = true,
    override val destination: String = "",
    override val payload: StandupOpsPayload,
    override val type: CommandDetailType,
) : CommandEvent<StandupOpsPayload>

enum class CalendarConnectionAction {
    CONNECT,
    DISCONNECT,
    STATUS,
}

class CalendarConnectionPayload(
    override val eventId: UUID = UUID.randomUUID(),
    val action: CalendarConnectionAction,
    val userId: String,
    val responseBasicInfo: CommandBasicInfo,
) : EventPayload

data class CalendarConnectionRequestEvent(
    override val idempotencyKey: UUID,
    override val name: String = CalendarConnectionRequestEvent::class.java.simpleName,
    override val timestamp: Long = System.currentTimeMillis(),
    override val isInternal: Boolean = true,
    override val destination: String = "",
    override val payload: CalendarConnectionPayload,
    override val type: CommandDetailType = CommandDetailType.CALENDAR_CONNECTION,
) : CommandEvent<CalendarConnectionPayload>

data class RemovedParticipantAnsweredEvent(
    val participantUserId: String,
    val apiAppId: String,
    val noticeHandle: ResponseReplaceHandle?,
)

data class DeclineModalOpenFailedEvent(
    val meetingIdempotencyKey: UUID,
    val participantUserId: String,
    val apiAppId: String,
    val channel: String,
    val idempotencyKey: UUID,
    val reason: String,
)

data class StandupModalOpenFailedEvent(
    val userId: String,
    val apiAppId: String,
    val channel: String,
    val idempotencyKey: UUID,
    val reason: String,
)
