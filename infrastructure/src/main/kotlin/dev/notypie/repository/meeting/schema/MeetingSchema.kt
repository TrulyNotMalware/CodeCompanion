package dev.notypie.repository.meeting.schema

import com.fasterxml.jackson.annotation.JsonProperty
import dev.notypie.domain.meet.dto.MeetingDto
import dev.notypie.domain.meet.dto.MeetingParticipantDto
import dev.notypie.domain.meet.entity.Meeting
import dev.notypie.domain.meet.entity.RejectReason
import jakarta.persistence.*
import org.hibernate.annotations.CreationTimestamp
import org.hibernate.annotations.OptimisticLock
import org.hibernate.annotations.UpdateTimestamp
import java.time.Duration
import java.time.LocalDateTime
import java.util.UUID

@Entity(name = "meetings")
@Table(
    indexes = [
        Index(name = "idx_meetings_canceled_start_at", columnList = "is_canceled, start_at"),
        Index(name = "idx_meetings_publisher_start_at", columnList = "publisher_id, start_at"),
    ],
)
class MeetingSchema(
    @field:Id
    @field:GeneratedValue(strategy = GenerationType.IDENTITY)
    @field:Column(name = "id")
    val id: Long = 0,
    @field:Column(name = "meeting_uid", unique = true, nullable = false, length = 36)
    val meetingUid: UUID,
    @field:Column(name = "idempotency_key", unique = true, nullable = false)
    val idempotencyKey: UUID,
    name: String,
    startAt: LocalDateTime,
    endAt: LocalDateTime? = null,
    isCanceled: Boolean = false,
    @field:OptimisticLock(excluded = false)
    @field:OneToMany(
        mappedBy = "meeting",
        fetch = FetchType.LAZY,
        orphanRemoval = false,
        cascade = [CascadeType.MERGE, CascadeType.PERSIST],
    )
    val participants: MutableList<ParticipantsSchema> = mutableListOf(),
    @field:Column(name = "publisher_id", nullable = false)
    val publisherId: String,
    @field:Column(name = "channel", nullable = false)
    val channel: String,
    @field:Column(name = "reason")
    val reason: String? = null,
    @field:CreationTimestamp
    @field:JsonProperty("created_at")
    @field:Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: LocalDateTime = LocalDateTime.now(),
    @field:UpdateTimestamp
    @field:Column(name = "updated_at")
    val updatedAt: LocalDateTime? = null,
) {
    @field:Column(name = "name", nullable = false)
    var name: String = name
        protected set

    @field:Column(name = "start_at", nullable = false)
    var startAt: LocalDateTime = startAt
        protected set

    @field:Column(name = "end_at")
    var endAt: LocalDateTime? = endAt
        protected set

    @field:Column(name = "is_canceled", nullable = false)
    var isCanceled: Boolean = isCanceled
        protected set

    @field:Version
    @field:Column(name = "version", nullable = false)
    var version: Long = 0L
        protected set

    fun edit(newStartAt: LocalDateTime, newEndAt: LocalDateTime?, newTitle: String?) {
        if (newEndAt != null) {
            endAt = newEndAt
        } else if (newStartAt != startAt) {
            endAt = endAt?.takeIf { it.isAfter(startAt) }?.let { newStartAt.plus(Duration.between(startAt, it)) }
        }
        startAt = newStartAt
        if (newTitle != null) name = newTitle
    }

    fun cancel() {
        isCanceled = true
    }

    fun addParticipants(userIds: Collection<String>) {
        userIds.forEach { participants.add(ParticipantsSchema(meeting = this, userId = it)) }
    }

    fun removeParticipants(userIds: Collection<String>) {
        participants.removeAll { it.userId in userIds }
    }
}

fun Meeting.toSchema(idempotencyKey: UUID, channel: String): MeetingSchema {
    val meetingSchema =
        MeetingSchema(
            meetingUid = meetingUid,
            idempotencyKey = idempotencyKey,
            startAt = startAt,
            endAt = endAt,
            isCanceled = isCanceled,
            publisherId = host.userId,
            channel = channel,
            name = title,
            reason = reason,
        )

    val participants =
        memberIdSnapshot().map {
            ParticipantsSchema(
                meeting = meetingSchema,
                userId = it,
            )
        }
    meetingSchema.participants.addAll(participants)
    return meetingSchema
}

fun MeetingSchema.toDomainEntity(): Meeting =
    Meeting(
        startAt = startAt,
        endAt = endAt ?: startAt.plus(Meeting.DEFAULT_DURATION),
        isCanceled = isCanceled,
        publisher = publisherId,
        title = name,
        members = participants.map { it.userId }.toSet(),
        reason = reason ?: "",
        meetingUid = meetingUid,
    )

fun MeetingSchema.toMeetingDto(): MeetingDto =
    MeetingDto(
        meetingId = id,
        meetingUid = meetingUid,
        idempotencyKey = idempotencyKey,
        startAt = startAt,
        endAt = endAt,
        isCanceled = isCanceled,
        title = name,
        creator = publisherId,
        reason = "",
        participants =
            participants.map { p ->
                MeetingParticipantDto(
                    userId = p.userId,
                    isAttending = p.isAttending,
                    absentReason = p.absentReason,
                    absentReasonDetail = p.absentReasonDetail,
                )
            },
    )

const val PARTICIPANT_UNIQUE_KEY = "uk_meeting_participants_meeting_user"

@Entity(name = "meeting_participants")
@Table(
    uniqueConstraints = [
        UniqueConstraint(name = PARTICIPANT_UNIQUE_KEY, columnNames = ["meeting_id", "user_id"]),
    ],
    indexes = [
        Index(name = "idx_meeting_participants_user_id", columnList = "user_id"),
    ],
)
class ParticipantsSchema(
    @field:Id
    @field:GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long = 0,
    @field:ManyToOne(fetch = FetchType.LAZY)
    @field:JoinColumn(name = "meeting_id")
    val meeting: MeetingSchema,
    @field:Column(name = "user_id", nullable = false)
    val userId: String,
    @field:Column(name = "is_attending", nullable = false)
    val isAttending: Boolean = true,
    @field:Enumerated(EnumType.STRING)
    @field:Column(name = "absent_reason", nullable = false)
    val absentReason: RejectReason = RejectReason.ATTENDING,
    @field:Column(name = "absent_reason_detail", length = RejectReason.MAX_DETAIL_LENGTH)
    val absentReasonDetail: String? = null,
    @field:CreationTimestamp
    @field:Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: LocalDateTime = LocalDateTime.now(),
    @field:UpdateTimestamp
    @field:Column(name = "updated_at")
    val updatedAt: LocalDateTime? = null,
)
