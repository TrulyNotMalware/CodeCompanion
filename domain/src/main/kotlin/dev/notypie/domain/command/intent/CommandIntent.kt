package dev.notypie.domain.command.intent

import dev.notypie.domain.command.authorization.UserRole
import dev.notypie.domain.command.outbound.ConversationTarget
import dev.notypie.domain.command.outbound.MessageRef
import dev.notypie.domain.command.outbound.ResponseReplaceHandle
import dev.notypie.domain.meet.entity.RejectReason
import java.time.LocalDateTime
import java.util.UUID

sealed class CommandIntent : CommandEffect {
    data class MeetingListRequest(
        val publisherId: String,
        val startDate: LocalDateTime,
        val endDate: LocalDateTime,
    ) : CommandIntent()

    data class MeetingAttendanceUpdate(
        val meetingIdempotencyKey: UUID,
        val participantUserId: String,
        val isAttending: Boolean,
        val absentReason: RejectReason,
        val absentReasonDetail: String? = null,
    ) : CommandIntent()

    data class CancelMeeting(
        val meetingUid: UUID,
        val requesterId: String,
        val listHandle: ResponseReplaceHandle?,
    ) : CommandIntent()

    data class RescheduleMeeting(
        val meetingUid: UUID,
        val requesterId: String,
        val newStartAt: LocalDateTime,
        val newEndAt: LocalDateTime?,
        val newTitle: String?,
        val listHandle: ResponseReplaceHandle?,
    ) : CommandIntent()

    data class AddParticipant(
        val meetingUid: UUID,
        val requesterId: String,
        val participantUserIds: List<String>,
        val listHandle: ResponseReplaceHandle?,
    ) : CommandIntent()

    data class RemoveParticipant(
        val meetingUid: UUID,
        val requesterId: String,
        val participantUserIds: List<String>,
        val listHandle: ResponseReplaceHandle?,
    ) : CommandIntent()

    data class CalendarConnect(
        val userId: String,
    ) : CommandIntent()

    data class CalendarDisconnect(
        val userId: String,
    ) : CommandIntent()

    data class CalendarStatus(
        val userId: String,
    ) : CommandIntent()

    data object StatusReport : CommandIntent()

    data class AgentUsageReport(
        val days: Int,
    ) : CommandIntent() {
        companion object {
            const val DEFAULT_DAYS: Int = 7
            const val MAX_DAYS: Int = 90
            val DAYS_RANGE: IntRange = 1..MAX_DAYS
        }
    }

    data class GrantRole(
        val targetUserId: String,
        val role: UserRole,
    ) : CommandIntent()

    data class RevokeRole(
        val targetUserId: String,
    ) : CommandIntent()

    data object ListRoles : CommandIntent()

    data class AgentConverse(
        val prompt: String,
        val threadId: String?,
        val requesterName: String,
        val channelName: String,
    ) : CommandIntent()

    data class RecordStandupAnswer(
        val sessionUid: UUID,
        val userId: String,
        val responses: List<String>,
        val confirmation: StandupAnswerConfirmation,
    ) : CommandIntent()

    data class RecordStandupSkip(
        val sessionUid: UUID,
        val userId: String,
        val confirmation: StandupAnswerConfirmation,
    ) : CommandIntent()

    data class CreateStandupRoutine(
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
    ) : CommandIntent()

    data object ListStandupRoutines : CommandIntent()

    data class StopStandupRoutine(
        val routineName: String,
    ) : CommandIntent()

    data class CveSubscribe(
        val userId: String,
        val topicKeys: List<String>,
    ) : CommandIntent()

    data class CveUnsubscribe(
        val userId: String,
        val topicKeys: List<String>,
    ) : CommandIntent()

    data class CveListSubscriptions(
        val userId: String,
    ) : CommandIntent()

    data class CveLatest(
        val userId: String,
        val topicKey: String?,
    ) : CommandIntent()

    data object CveListTopics : CommandIntent()

    data class CveSetTopicActive(
        val topicKey: String,
        val active: Boolean,
    ) : CommandIntent()

    data object CveRetryDeadLetters : CommandIntent()

    data class CveRetryDeadLetter(
        val eventId: Long,
    ) : CommandIntent()

    data object Nothing : CommandIntent()
}

sealed interface StandupAnswerConfirmation {
    data class UpdateNotice(
        val ref: MessageRef,
    ) : StandupAnswerConfirmation

    data class Ephemeral(
        val channel: ConversationTarget,
    ) : StandupAnswerConfirmation

    data object None : StandupAnswerConfirmation
}
