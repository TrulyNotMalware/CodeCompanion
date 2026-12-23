package dev.notypie.repository.meeting

import dev.notypie.domain.meet.dto.MeetingDto
import dev.notypie.domain.meet.entity.Meeting
import dev.notypie.domain.meet.entity.RejectReason
import dev.notypie.repository.meeting.schema.MeetingSchema
import dev.notypie.repository.meeting.schema.toDomainEntity
import dev.notypie.repository.meeting.schema.toMeetingDto
import dev.notypie.repository.meeting.schema.toSchema
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDateTime
import java.util.UUID

open class MeetingRepositoryImpl(
    private val jpaMeetingRepository: JpaMeetingRepository,
    private val clock: Clock,
) : MeetingRepository {
    @Transactional
    override fun createNewMeeting(meeting: Meeting, idempotencyKey: UUID, channel: String): Meeting =
        jpaMeetingRepository
            .save(
                meeting.toSchema(idempotencyKey = idempotencyKey, channel = channel),
            ).toDomainEntity()

    @Transactional(readOnly = true)
    override fun findMeetingId(idempotencyKey: UUID): Long? =
        jpaMeetingRepository.findIdByIdempotencyKey(idempotencyKey = idempotencyKey)

    @Transactional(readOnly = true)
    override fun getMeetingsByUserIdInRange(
        userId: String,
        startAt: LocalDateTime,
        endAt: LocalDateTime,
    ): List<MeetingDto> =
        jpaMeetingRepository
            .findMeetingsByUserIdAndDateRange(userId = userId, startAt = startAt, endAt = endAt)
            .map { it.toMeetingDto() }

    @Transactional
    override fun updateParticipantAttendance(
        meetingIdempotencyKey: UUID,
        userId: String,
        isAttending: Boolean,
        absentReason: RejectReason,
        absentReasonDetail: String?,
    ): Int =
        jpaMeetingRepository.updateParticipantAttendance(
            meetingIdempotencyKey = meetingIdempotencyKey,
            userId = userId,
            isAttending = isAttending,
            absentReason = absentReason,
            absentReasonDetail = absentReasonDetail,
        )

    @Transactional(readOnly = true)
    override fun participantExists(meetingIdempotencyKey: UUID, userId: String): Boolean =
        jpaMeetingRepository.existsParticipant(
            meetingIdempotencyKey = meetingIdempotencyKey,
            userId = userId,
        )

    @Transactional
    override fun markMeetingCanceled(meetingUid: UUID, requesterId: String): MeetingDto? {
        val schema = findActiveMeetingOwnedBy(meetingUid = meetingUid, requesterId = requesterId) ?: return null
        schema.cancel()
        jpaMeetingRepository.saveAndFlush(schema)
        return schema.toMeetingDto()
    }

    @Transactional
    override fun rescheduleMeeting(
        meetingUid: UUID,
        requesterId: String,
        newStartAt: LocalDateTime,
        newEndAt: LocalDateTime?,
        newTitle: String?,
    ): RescheduleResult {
        val schema =
            findActiveMeetingOwnedBy(meetingUid = meetingUid, requesterId = requesterId)
                ?: return RescheduleResult.NotAuthorized
        val previous = schema.toMeetingDto()
        schema.edit(newStartAt = newStartAt, newEndAt = newEndAt, newTitle = newTitle)
        val updated = schema.toMeetingDto()
        if (updated == previous) return RescheduleResult.Unchanged
        jpaMeetingRepository.saveAndFlush(schema)
        return RescheduleResult.Updated(previous = previous, meeting = updated)
    }

    private fun findActiveMeetingOwnedBy(meetingUid: UUID, requesterId: String): MeetingSchema? =
        jpaMeetingRepository
            .findMeetingByUidWithParticipants(meetingUid = meetingUid)
            ?.takeIf { it.publisherId == requesterId && !it.isCanceled }

    @Transactional
    override fun addParticipants(
        meetingUid: UUID,
        requesterId: String,
        participantUserIds: List<String>,
    ): AddParticipantResult {
        val schema =
            jpaMeetingRepository.findMeetingByUidWithParticipants(meetingUid = meetingUid)
                ?: return AddParticipantResult(outcome = AddParticipantResult.Outcome.MEETING_NOT_FOUND)
        if (schema.publisherId != requesterId || schema.isCanceled) {
            return AddParticipantResult(outcome = AddParticipantResult.Outcome.NOT_AUTHORIZED)
        }
        if (!schema.startAt.isAfter(LocalDateTime.now(clock))) {
            return AddParticipantResult(
                outcome = AddParticipantResult.Outcome.MEETING_STARTED,
                meeting = schema.toMeetingDto(),
            )
        }
        val existing = schema.participants.map { it.userId }.toSet() + schema.publisherId
        val newUserIds =
            participantUserIds
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .filter { it !in existing }
        if (newUserIds.isEmpty()) {
            return AddParticipantResult(
                outcome = AddParticipantResult.Outcome.NO_NEW_PARTICIPANTS,
                meeting = schema.toMeetingDto(),
            )
        }
        if (schema.participants.size + newUserIds.size > Meeting.MAX_PARTICIPANTS) {
            return AddParticipantResult(
                outcome = AddParticipantResult.Outcome.OVER_CAPACITY,
                meeting = schema.toMeetingDto(),
            )
        }
        schema.addParticipants(userIds = newUserIds)
        jpaMeetingRepository.saveAndFlush(schema)
        return AddParticipantResult(
            outcome = AddParticipantResult.Outcome.ADDED,
            addedUserIds = newUserIds,
            meeting = schema.toMeetingDto(),
        )
    }

    @Transactional
    override fun removeParticipants(
        meetingUid: UUID,
        requesterId: String,
        participantUserIds: List<String>,
    ): RemoveParticipantResult {
        val schema =
            jpaMeetingRepository.findMeetingByUidWithParticipants(meetingUid = meetingUid)
                ?: return RemoveParticipantResult.Refused.MEETING_NOT_FOUND
        if (schema.publisherId != requesterId || schema.isCanceled) {
            return RemoveParticipantResult.Refused.NOT_AUTHORIZED
        }
        if (!schema.startAt.isAfter(LocalDateTime.now(clock))) return RemoveParticipantResult.Refused.MEETING_STARTED
        val pickedUserIds = participantUserIds.map { it.trim() }.toSet()
        val removedUserIds =
            schema.participants
                .map { it.userId }
                .filter { it in pickedUserIds && it != schema.publisherId }
        if (removedUserIds.isEmpty()) {
            return if (schema.publisherId in pickedUserIds) {
                RemoveParticipantResult.Refused.HOST_ONLY
            } else {
                RemoveParticipantResult.Refused.NOT_PARTICIPANTS
            }
        }
        jpaMeetingRepository.deleteParticipants(meetingId = schema.id, userIds = removedUserIds)
        schema.removeParticipants(userIds = removedUserIds)
        jpaMeetingRepository.saveAndFlush(schema)
        return RemoveParticipantResult.Removed(meeting = schema.toMeetingDto(), removedUserIds = removedUserIds)
    }
}
