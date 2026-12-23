package dev.notypie.application.service.meeting

import dev.notypie.application.service.calendar.MeetingCalendarMirror
import dev.notypie.domain.command.dto.CommandBasicInfo
import dev.notypie.domain.command.entity.CommandDetailType
import dev.notypie.domain.command.entity.event.EventPublisher
import dev.notypie.domain.command.entity.event.RescheduleMeetingEvent
import dev.notypie.domain.command.entity.event.RescheduleMeetingPayload
import dev.notypie.domain.command.entity.event.publishOne
import dev.notypie.domain.command.outbound.ConversationTarget
import dev.notypie.domain.command.outbound.MessageContent
import dev.notypie.domain.command.outbound.OutboundMessage
import dev.notypie.domain.command.outbound.OutboundMessageStager
import dev.notypie.domain.command.outbound.UserRef
import dev.notypie.domain.common.error.CodeCompanionRuntimeException
import dev.notypie.domain.meet.dto.MeetingDto
import dev.notypie.domain.meet.entity.Meeting
import dev.notypie.repository.meeting.MeetingReminderRepository
import dev.notypie.repository.meeting.MeetingRepository
import dev.notypie.repository.meeting.RescheduleResult
import dev.notypie.templates.escapeMrkdwn
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

private val log = KotlinLogging.logger {}

@Service
class MeetingRescheduleService(
    private val meetingRepository: MeetingRepository,
    private val reminderRepository: MeetingReminderRepository,
    private val outboundStager: OutboundMessageStager,
    private val eventPublisher: EventPublisher,
    transactionManager: PlatformTransactionManager,
    private val clock: Clock,
    private val calendarMirror: MeetingCalendarMirror,
) {
    private val writeTemplate = isolatedWriteTemplate(transactionManager = transactionManager)
    private val replyTemplate = TransactionTemplate(transactionManager)

    @EventListener
    fun rescheduleMeeting(event: RescheduleMeetingEvent) {
        val payload = event.payload
        val rejection = rejectionOrNull(payload = payload)
        if (rejection != null) {
            publishEphemeral(
                message = "$rejection The meeting was not changed.",
                basicInfo = payload.responseBasicInfo,
                targetUserId = payload.requesterId,
            )
            return
        }
        MeetingWriteDeferral.runOrDefer { reschedule(event = event) }
    }

    private fun rejectionOrNull(payload: RescheduleMeetingPayload): String? {
        val newEndAt = payload.newEndAt
        return when {
            !payload.newStartAt.isAfter(LocalDateTime.now(clock).truncatedTo(ChronoUnit.MINUTES)) ->
                "Pick a future time."

            newEndAt != null && !newEndAt.isAfter(payload.newStartAt) ->
                "End time must be after start time. Leave it blank to keep the current length."

            else -> payload.newTitle?.let { titleRejectionOrNull(title = it) }
        }
    }

    private fun titleRejectionOrNull(title: String): String? =
        try {
            Meeting.validateTitle(title = title)
            null
        } catch (_: CodeCompanionRuntimeException) {
            "The title can be at most ${Meeting.MAX_TITLE_LENGTH} characters long."
        }

    private fun reschedule(event: RescheduleMeetingEvent) {
        val payload = event.payload
        val basicInfo = payload.responseBasicInfo
        writeTemplate
            .executeRetryingOnConflict { applyReschedule(payload = payload) }
            .onFailure { exception ->
                replyTemplate.stageFailureReply(failure = exception) {
                    publishEphemeral(
                        message = "Failed to update the meeting. Please try again later.",
                        basicInfo = basicInfo,
                        targetUserId = payload.requesterId,
                    )
                }
                log.error(exception) {
                    "Failed to reschedule meeting meetingUid=${payload.meetingUid} " +
                        "requesterId=${payload.requesterId} idempotencyKey=${event.idempotencyKey}"
                }
            }
    }

    private fun applyReschedule(payload: RescheduleMeetingPayload) {
        val basicInfo = payload.responseBasicInfo
        val result =
            meetingRepository.rescheduleMeeting(
                meetingUid = payload.meetingUid,
                requesterId = payload.requesterId,
                newStartAt = payload.newStartAt,
                newEndAt = payload.newEndAt,
                newTitle = payload.newTitle,
            )
        when (result) {
            RescheduleResult.NotAuthorized ->
                publishEphemeral(
                    message = "Meeting was canceled, or you are not the host.",
                    basicInfo = basicInfo,
                    targetUserId = payload.requesterId,
                )

            RescheduleResult.Unchanged ->
                publishEphemeral(
                    message =
                        "The meeting is already scheduled for " +
                            "${payload.newStartAt.format(RESCHEDULE_TIMESTAMP_FORMAT)}. Nothing was changed.",
                    basicInfo = basicInfo,
                    targetUserId = payload.requesterId,
                )

            is RescheduleResult.Updated -> {
                val previousTitle = result.previous.title.escapeMrkdwn()
                val changes = describeChanges(result = result)
                if (result.meeting.startAt != result.previous.startAt) {
                    reminderRepository.deleteByMeetingId(meetingId = result.meeting.meetingId)
                }
                calendarMirror.onMeetingRescheduled(meetingId = result.meeting.meetingId)
                notifyParticipantsByDm(
                    meeting = result.meeting,
                    hostId = payload.requesterId,
                    headline = if (result.isTimeChanged()) "Meeting rescheduled" else "Meeting renamed",
                    markdown = "*$previousTitle* has been $changes.",
                    appId = basicInfo.appId,
                )
                outboundStager.stageHostConfirmation(
                    reply =
                        hostEphemeral(
                            message = "Meeting $changes.",
                            basicInfo = basicInfo,
                            targetUserId = payload.requesterId,
                        ),
                    listHandle = payload.listHandle,
                    listSummary = "*$previousTitle* $changes.",
                    basicInfo = basicInfo,
                    publisher = eventPublisher,
                )
            }
        }
    }

    private fun describeChanges(result: RescheduleResult.Updated): String =
        buildList {
            if (result.meeting.title != result.previous.title) {
                add("renamed to *${result.meeting.title.escapeMrkdwn()}*")
            }
            if (result.isTimeChanged()) add("rescheduled to ${result.meeting.formattedTimeRange()}")
        }.joinToString(separator = " and ")

    private fun RescheduleResult.Updated.isTimeChanged(): Boolean =
        meeting.startAt != previous.startAt || meeting.endAt != previous.endAt

    private fun MeetingDto.formattedTimeRange(): String =
        listOfNotNull(startAt, endAt).joinToString(separator = " ~ ") { it.format(RESCHEDULE_TIMESTAMP_FORMAT) }

    private fun notifyParticipantsByDm(
        meeting: MeetingDto,
        hostId: String,
        headline: String,
        markdown: String,
        appId: String,
    ) {
        val content = MessageContent.Text(headline = headline, markdown = markdown)
        meeting.participants
            .map { it.userId }
            .distinct()
            .filter { it != hostId }
            .forEach { userId ->
                outboundStager
                    .stage(
                        message =
                            OutboundMessage.ChannelMessage(
                                target = ConversationTarget(id = userId),
                                content = content,
                                detailType = CommandDetailType.MEETING_RESCHEDULE_SUBMIT,
                            ),
                        basicInfo = CommandBasicInfo.forOutbound(publisherId = userId, channel = userId, appId = appId),
                    )?.let { eventPublisher.publishOne(event = it) }
            }
    }

    private fun publishEphemeral(message: String, basicInfo: CommandBasicInfo, targetUserId: String) {
        outboundStager
            .stage(
                message = hostEphemeral(message = message, basicInfo = basicInfo, targetUserId = targetUserId),
                basicInfo = basicInfo,
            )?.let { eventPublisher.publishOne(event = it) }
    }

    private fun hostEphemeral(
        message: String,
        basicInfo: CommandBasicInfo,
        targetUserId: String,
    ): OutboundMessage.Ephemeral =
        OutboundMessage.Ephemeral(
            target = ConversationTarget(id = basicInfo.channel),
            recipient = UserRef(id = targetUserId),
            content = MessageContent.Text(headline = null, markdown = message),
            detailType = CommandDetailType.MEETING_RESCHEDULE_SUBMIT,
        )

    companion object {
        private val RESCHEDULE_TIMESTAMP_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    }
}
