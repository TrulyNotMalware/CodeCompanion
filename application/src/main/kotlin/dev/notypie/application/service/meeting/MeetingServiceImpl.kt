package dev.notypie.application.service.meeting

import dev.notypie.application.common.IdempotencyCreator
import dev.notypie.application.service.calendar.MeetingCalendarMirror
import dev.notypie.application.service.command.CommandExecutor
import dev.notypie.domain.command.dto.CommandBasicInfo
import dev.notypie.domain.command.dto.modals.ApprovalContents
import dev.notypie.domain.command.entity.CommandDetailType
import dev.notypie.domain.command.entity.event.AddParticipantEvent
import dev.notypie.domain.command.entity.event.CancelMeetingEvent
import dev.notypie.domain.command.entity.event.DeclineModalOpenFailedEvent
import dev.notypie.domain.command.entity.event.EventPublisher
import dev.notypie.domain.command.entity.event.GetMeetingListEvent
import dev.notypie.domain.command.entity.event.RemoveParticipantEvent
import dev.notypie.domain.command.entity.event.RemovedParticipantAnsweredEvent
import dev.notypie.domain.command.entity.event.UpdateMeetingAttendanceEvent
import dev.notypie.domain.command.entity.event.publishOne
import dev.notypie.domain.command.entity.slash.RequestMeetingCommand
import dev.notypie.domain.command.entity.slash.RequestMeetingContextResult
import dev.notypie.domain.command.inbound.InboundCommand
import dev.notypie.domain.command.outbound.ConversationTarget
import dev.notypie.domain.command.outbound.MessageContent
import dev.notypie.domain.command.outbound.OutboundMessage
import dev.notypie.domain.command.outbound.OutboundMessageStager
import dev.notypie.domain.command.outbound.ResponseReplaceHandle
import dev.notypie.domain.command.outbound.UserRef
import dev.notypie.domain.command.outbound.channelRefusedNotice
import dev.notypie.domain.meet.dto.MeetingDto
import dev.notypie.domain.meet.entity.Meeting
import dev.notypie.impl.command.slack.SlashCommandRequestBody
import dev.notypie.repository.meeting.AddParticipantResult
import dev.notypie.repository.meeting.MeetingRepository
import dev.notypie.repository.meeting.RemoveParticipantResult
import dev.notypie.repository.meeting.isMeetingWriteConflict
import dev.notypie.templates.escapeMrkdwn
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.util.MultiValueMap
import java.time.Clock
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

private val log = KotlinLogging.logger {}

@Service
class MeetingServiceImpl(
    private val meetingRepository: MeetingRepository,
    private val commandExecutor: CommandExecutor,
    private val outboundStager: OutboundMessageStager,
    private val eventPublisher: EventPublisher,
    transactionManager: PlatformTransactionManager,
    private val calendarMirror: MeetingCalendarMirror,
    private val clock: Clock,
) : MeetingService {
    private val writeTemplate = isolatedWriteTemplate(transactionManager = transactionManager)
    private val replyTemplate = TransactionTemplate(transactionManager)

    @Transactional
    override fun handleMeeting(
        headers: MultiValueMap<String, String>,
        payload: SlashCommandRequestBody,
        commandData: InboundCommand,
    ) {
        val idempotencyKey = IdempotencyCreator.create(data = commandData)
        val command =
            RequestMeetingCommand(
                commandData = commandData,
                idempotencyKey = idempotencyKey,
                now = LocalDateTime.now(clock),
            )
        commandExecutor.execute(command = command)
    }

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT, fallbackExecution = false)
    fun createNewMeeting(event: RequestMeetingContextResult) {
        meetingRepository.createNewMeeting(
            meeting = event.meeting,
            idempotencyKey = event.idempotencyKey,
            channel = event.commandBasicInfo.channel,
        )
        calendarMirror.onMeetingCreated(
            meetingIdempotencyKey = event.idempotencyKey,
            hostId = event.meeting.host.userId,
        )
    }

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT, fallbackExecution = false)
    fun updateParticipantAttendance(event: UpdateMeetingAttendanceEvent) {
        val payload = event.payload
        val rowsUpdated =
            meetingRepository.updateParticipantAttendance(
                meetingIdempotencyKey = payload.meetingIdempotencyKey,
                userId = payload.participantUserId,
                isAttending = payload.isAttending,
                absentReason = payload.absentReason,
                absentReasonDetail = payload.absentReasonDetail,
            )
        if (rowsUpdated == 0 &&
            !meetingRepository.participantExists(
                meetingIdempotencyKey = payload.meetingIdempotencyKey,
                userId = payload.participantUserId,
            )
        ) {
            if (meetingRepository.findMeetingId(idempotencyKey = payload.meetingIdempotencyKey) != null) {
                throw NotOnMeetingException(
                    meetingIdempotencyKey = payload.meetingIdempotencyKey,
                    userId = payload.participantUserId,
                )
            }
            error(
                "No participant row matched meetingIdempotencyKey=${payload.meetingIdempotencyKey} " +
                    "userId=${payload.participantUserId}; refusing to acknowledge an unrecorded decision.",
            )
        }
        calendarMirror.onAttendanceChanged(
            meetingIdempotencyKey = payload.meetingIdempotencyKey,
            userId = payload.participantUserId,
            attending = payload.isAttending,
        )
    }

    @EventListener
    @Transactional
    fun onRemovedParticipantAnswered(event: RemovedParticipantAnsweredEvent) {
        val userId = event.participantUserId
        val content = MessageContent.Text(headline = null, markdown = "You are no longer on this meeting.")
        val message =
            event.noticeHandle?.let { OutboundMessage.ReplaceMessage(handle = it, content = content) }
                ?: removalDirectMessage(
                    userId = userId,
                    content = content,
                    detailType = CommandDetailType.MEETING_APPROVAL_REQUEST,
                )
        outboundStager
            .stage(
                message = message,
                basicInfo =
                    CommandBasicInfo.forOutbound(publisherId = userId, channel = userId, appId = event.apiAppId),
            )?.let { eventPublisher.publishOne(event = it) }
    }

    @EventListener
    @Transactional
    fun onDeclineModalOpenFailed(event: DeclineModalOpenFailedEvent) {
        log.warn {
            "views.open fallback triggered: meetingIdempotencyKey=${event.meetingIdempotencyKey} " +
                "participantUserId=${event.participantUserId} reason=${event.reason}"
        }
        val basicInfo =
            CommandBasicInfo.forOutbound(
                appId = event.apiAppId,
                publisherId = event.participantUserId,
                channel = event.channel,
                idempotencyKey = event.idempotencyKey,
            )
        outboundStager
            .stage(
                message =
                    OutboundMessage.Ephemeral(
                        target = ConversationTarget(id = basicInfo.channel),
                        recipient = UserRef(id = event.participantUserId),
                        content =
                            MessageContent.Text(
                                headline = null,
                                markdown =
                                    "We couldn't open the reason picker. Your decline was noted as *Other*. " +
                                        "_Tip: Click Deny again to pick a specific reason._",
                            ),
                    ),
                basicInfo = basicInfo,
            )?.let { eventPublisher.publishOne(event = it) }
    }

    @EventListener
    fun cancelMeeting(event: CancelMeetingEvent) {
        MeetingWriteDeferral.runOrDefer { cancel(event = event) }
    }

    private fun cancel(event: CancelMeetingEvent) {
        val payload = event.payload
        val basicInfo = payload.responseBasicInfo
        writeTemplate
            .executeRetryingOnConflict {
                val canceled =
                    meetingRepository.markMeetingCanceled(
                        meetingUid = payload.meetingUid,
                        requesterId = payload.requesterId,
                    )
                if (canceled == null) {
                    publishCancelEphemeral(
                        message = "Meeting was already canceled, or you are not the host.",
                        basicInfo = basicInfo,
                        targetUserId = payload.requesterId,
                    )
                } else {
                    calendarMirror.onMeetingCanceled(meetingUid = payload.meetingUid)
                    outboundStager.stageHostConfirmation(
                        reply =
                            cancelEphemeral(
                                message = "Meeting canceled.",
                                basicInfo = basicInfo,
                                targetUserId = payload.requesterId,
                            ),
                        listHandle = payload.listHandle,
                        listSummary = "*${canceled.title.escapeMrkdwn()}* canceled.",
                        basicInfo = basicInfo,
                        publisher = eventPublisher,
                    )
                }
            }.onFailure { exception ->
                replyTemplate.stageFailureReply(failure = exception) {
                    publishCancelEphemeral(
                        message = "Failed to cancel the meeting. Please try again later.",
                        basicInfo = basicInfo,
                        targetUserId = payload.requesterId,
                    )
                }
                log.error(exception) {
                    "Failed to cancel meeting meetingUid=${payload.meetingUid} " +
                        "requesterId=${payload.requesterId} idempotencyKey=${event.idempotencyKey}"
                }
            }
    }

    private fun publishCancelEphemeral(message: String, basicInfo: CommandBasicInfo, targetUserId: String) {
        outboundStager
            .stage(
                message = cancelEphemeral(message = message, basicInfo = basicInfo, targetUserId = targetUserId),
                basicInfo = basicInfo,
            )?.let { eventPublisher.publishOne(event = it) }
    }

    private fun cancelEphemeral(
        message: String,
        basicInfo: CommandBasicInfo,
        targetUserId: String,
    ): OutboundMessage.Ephemeral =
        OutboundMessage.Ephemeral(
            target = ConversationTarget(id = basicInfo.channel),
            recipient = UserRef(id = targetUserId),
            content = MessageContent.Text(headline = null, markdown = message),
            detailType = CommandDetailType.CANCEL_MEETING,
        )

    @EventListener
    fun addParticipants(event: AddParticipantEvent) {
        MeetingWriteDeferral.runOrDefer { addParticipantsNow(event = event) }
    }

    private fun addParticipantsNow(event: AddParticipantEvent) {
        val payload = event.payload
        val basicInfo = payload.responseBasicInfo
        writeTemplate
            .executeRetryingOnConflict {
                val result =
                    meetingRepository.addParticipants(
                        meetingUid = payload.meetingUid,
                        requesterId = payload.requesterId,
                        participantUserIds = payload.participantUserIds,
                    )
                val meeting = result.meeting
                val message = addParticipantMessage(result = result)
                if (result.outcome == AddParticipantResult.Outcome.ADDED && meeting != null) {
                    notifyAddedParticipants(
                        meeting = meeting,
                        addedUserIds = result.addedUserIds,
                        basicInfo = basicInfo,
                    )
                    outboundStager.stageHostConfirmation(
                        reply =
                            hostEphemeral(
                                message = message,
                                basicInfo = basicInfo,
                                targetUserId = payload.requesterId,
                                detailType = event.type,
                            ),
                        listHandle = payload.listHandle,
                        listSummary =
                            "Added ${mentionsOf(userIds = result.addedUserIds)} to *${meeting.title.escapeMrkdwn()}*.",
                        basicInfo = basicInfo,
                        publisher = eventPublisher,
                    )
                } else {
                    publishHostEphemeral(
                        message = message,
                        basicInfo = basicInfo,
                        targetUserId = payload.requesterId,
                        detailType = event.type,
                    )
                }
            }.onFailure { exception ->
                replyTemplate.stageFailureReply(failure = exception) {
                    publishHostEphemeral(
                        message = "Failed to add participants. Please try again later.",
                        basicInfo = basicInfo,
                        targetUserId = payload.requesterId,
                        detailType = event.type,
                    )
                }
                log.error(exception) {
                    "Failed to add participants meetingUid=${payload.meetingUid} " +
                        "requesterId=${payload.requesterId} idempotencyKey=${event.idempotencyKey}"
                }
            }
    }

    private fun addParticipantMessage(result: AddParticipantResult): String =
        when (result.outcome) {
            AddParticipantResult.Outcome.ADDED -> "Added ${mentionsOf(userIds = result.addedUserIds)} to the meeting."

            AddParticipantResult.Outcome.NO_NEW_PARTICIPANTS ->
                "Those people are already on this meeting."

            AddParticipantResult.Outcome.OVER_CAPACITY ->
                "That would exceed the ${Meeting.MAX_PARTICIPANTS}-participant limit for a meeting."

            AddParticipantResult.Outcome.MEETING_STARTED ->
                "This meeting has already started, so participants can no longer be added."

            AddParticipantResult.Outcome.NOT_AUTHORIZED ->
                "Meeting was canceled, or you are not the host."

            AddParticipantResult.Outcome.MEETING_NOT_FOUND ->
                "That meeting no longer exists."
        }

    private fun notifyAddedParticipants(meeting: MeetingDto, addedUserIds: List<String>, basicInfo: CommandBasicInfo) {
        val approvalContents =
            ApprovalContents(
                headLineText = "Meeting Request!",
                reason = "You've been added to this meeting.",
                subTitle = meeting.title,
                idempotencyKey = meeting.idempotencyKey,
                publisherId = meeting.creator,
                commandDetailType = CommandDetailType.MEETING_APPROVAL_REQUEST,
            )
        val noticeBasicInfo =
            CommandBasicInfo.forOutbound(
                publisherId = meeting.creator,
                channel = basicInfo.channel,
                appId = basicInfo.appId,
                idempotencyKey = meeting.idempotencyKey,
            )
        addedUserIds.forEach { userId ->
            outboundStager
                .stage(
                    message =
                        OutboundMessage.Approval(
                            target = ConversationTarget(id = noticeBasicInfo.channel),
                            recipient = UserRef(id = userId),
                            approval = approvalContents,
                            routingExtras = emptyList(),
                        ),
                    basicInfo = noticeBasicInfo,
                )?.let { eventPublisher.publishOne(event = it) }
        }
    }

    @EventListener
    fun removeParticipants(event: RemoveParticipantEvent) {
        MeetingWriteDeferral.runOrDefer { removeParticipantsNow(event = event) }
    }

    private fun removeParticipantsNow(event: RemoveParticipantEvent) {
        val payload = event.payload
        val basicInfo = payload.responseBasicInfo
        writeTemplate
            .executeRetryingOnConflict {
                val result =
                    meetingRepository.removeParticipants(
                        meetingUid = payload.meetingUid,
                        requesterId = payload.requesterId,
                        participantUserIds = payload.participantUserIds,
                    )
                when (result) {
                    is RemoveParticipantResult.Removed -> confirmRemoval(result = result, event = event)

                    is RemoveParticipantResult.Refused ->
                        publishHostEphemeral(
                            message = removalRefusedMessage(refused = result),
                            basicInfo = basicInfo,
                            targetUserId = payload.requesterId,
                            detailType = event.type,
                        )
                }
            }.onFailure { exception ->
                replyTemplate.stageFailureReply(failure = exception) {
                    publishHostEphemeral(
                        message = "Failed to remove participants. Please try again later.",
                        basicInfo = basicInfo,
                        targetUserId = payload.requesterId,
                        detailType = event.type,
                    )
                }
                log.error(exception) {
                    "Failed to remove participants meetingUid=${payload.meetingUid} " +
                        "requesterId=${payload.requesterId} idempotencyKey=${event.idempotencyKey}"
                }
            }
    }

    private fun confirmRemoval(result: RemoveParticipantResult.Removed, event: RemoveParticipantEvent) {
        val payload = event.payload
        val basicInfo = payload.responseBasicInfo
        val meeting = result.meeting
        val title = meeting.title.escapeMrkdwn()
        val content =
            MessageContent.Text(
                headline = null,
                markdown = "You were removed from *$title* (${meeting.startAt.format(MEETING_TIMESTAMP_FORMAT)}).",
            )
        result.removedUserIds.forEach { userId ->
            calendarMirror.onAttendanceChanged(
                meetingIdempotencyKey = meeting.idempotencyKey,
                userId = userId,
                attending = false,
            )
            outboundStager
                .stage(
                    message = removalDirectMessage(userId = userId, content = content, detailType = event.type),
                    basicInfo =
                        CommandBasicInfo.forOutbound(publisherId = userId, channel = userId, appId = basicInfo.appId),
                )?.let { eventPublisher.publishOne(event = it) }
        }
        val removed = mentionsOf(userIds = result.removedUserIds)
        outboundStager.stageHostConfirmation(
            reply =
                hostEphemeral(
                    message = "Removed $removed from the meeting.",
                    basicInfo = basicInfo,
                    targetUserId = payload.requesterId,
                    detailType = event.type,
                ),
            listHandle = payload.listHandle,
            listSummary = "Removed $removed from *$title*.",
            basicInfo = basicInfo,
            publisher = eventPublisher,
        )
    }

    private fun removalRefusedMessage(refused: RemoveParticipantResult.Refused): String =
        when (refused) {
            RemoveParticipantResult.Refused.HOST_ONLY ->
                "The host can't be removed. Use *Cancel* to call off the meeting."

            RemoveParticipantResult.Refused.NOT_PARTICIPANTS ->
                "Those people are not on this meeting."

            RemoveParticipantResult.Refused.MEETING_STARTED ->
                "This meeting has already started, so participants can no longer be removed."

            RemoveParticipantResult.Refused.NOT_AUTHORIZED ->
                "Meeting was canceled, or you are not the host."

            RemoveParticipantResult.Refused.MEETING_NOT_FOUND ->
                "That meeting no longer exists."
        }

    private fun removalDirectMessage(
        userId: String,
        content: MessageContent.Text,
        detailType: CommandDetailType,
    ): OutboundMessage.ChannelMessage =
        OutboundMessage.ChannelMessage(
            target = ConversationTarget(id = userId),
            content = content,
            detailType = detailType,
        )

    private fun publishHostEphemeral(
        message: String,
        basicInfo: CommandBasicInfo,
        targetUserId: String,
        detailType: CommandDetailType,
    ) {
        outboundStager
            .stage(
                message =
                    hostEphemeral(
                        message = message,
                        basicInfo = basicInfo,
                        targetUserId = targetUserId,
                        detailType = detailType,
                    ),
                basicInfo = basicInfo,
            )?.let { eventPublisher.publishOne(event = it) }
    }

    private fun hostEphemeral(
        message: String,
        basicInfo: CommandBasicInfo,
        targetUserId: String,
        detailType: CommandDetailType,
    ): OutboundMessage.Ephemeral =
        OutboundMessage.Ephemeral(
            target = ConversationTarget(id = basicInfo.channel),
            recipient = UserRef(id = targetUserId),
            content = MessageContent.Text(headline = null, markdown = message),
            detailType = detailType,
        )

    @EventListener
    fun getMeetingListEvent(event: GetMeetingListEvent) {
        val payload = event.payload
        val basicInfo = payload.responseBasicInfo
        val meetings =
            meetingRepository.getMeetingsByUserIdInRange(
                userId = payload.publisherId,
                startAt = payload.startDate,
                endAt = payload.endDate,
            )
        val channel = ConversationTarget(id = basicInfo.channel)
        val message =
            OutboundMessage.Ephemeral(
                target = channel,
                content = MessageContent.MeetingList(meetings = meetings, currentUserId = basicInfo.publisherId),
                fallback = channelRefusedNotice(channel = channel, recipient = UserRef(id = basicInfo.publisherId)),
            )
        outboundStager.stage(message = message, basicInfo = basicInfo)?.let { eventPublisher.publishOne(event = it) }
    }
}

internal val MEETING_TIMESTAMP_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

internal class NotOnMeetingException(
    meetingIdempotencyKey: UUID,
    userId: String,
) : RuntimeException("userId=$userId is not on the meeting meetingIdempotencyKey=$meetingIdempotencyKey")

private fun mentionsOf(userIds: List<String>): String = userIds.joinToString(separator = " ") { "<@$it>" }

internal fun OutboundMessageStager.stageHostConfirmation(
    reply: OutboundMessage.Ephemeral,
    listHandle: ResponseReplaceHandle?,
    listSummary: String,
    basicInfo: CommandBasicInfo,
    publisher: EventPublisher,
) {
    val message =
        if (listHandle == null) {
            reply
        } else {
            OutboundMessage.ReplaceMessage(
                handle = listHandle,
                content = MessageContent.Text(headline = null, markdown = listSummary),
                fallback = reply,
            )
        }
    stage(message = message, basicInfo = basicInfo)?.let { publisher.publishOne(event = it) }
}

internal fun isolatedWriteTemplate(transactionManager: PlatformTransactionManager): TransactionTemplate =
    TransactionTemplate(transactionManager).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
    }

internal fun TransactionTemplate.executeRetryingOnConflict(action: () -> Unit): Result<Unit> {
    val firstAttempt = attempt(action = action)
    val failure = firstAttempt.exceptionOrNull()
    if (failure !is RuntimeException || !failure.isMeetingWriteConflict()) return firstAttempt
    return attempt(action = action)
}

internal fun TransactionTemplate.stageFailureReply(failure: Throwable, reply: () -> Unit) {
    try {
        executeWithoutResult { reply() }
    } catch (replyFailure: RuntimeException) {
        failure.addSuppressed(replyFailure)
    }
}

private fun TransactionTemplate.attempt(action: () -> Unit): Result<Unit> =
    try {
        executeWithoutResult { action() }
        Result.success(Unit)
    } catch (exception: RuntimeException) {
        Result.failure(exception)
    }
