package dev.notypie.repository.meeting

import dev.notypie.domain.meet.dto.MeetingDto

sealed interface RemoveParticipantResult {
    data class Removed(
        val meeting: MeetingDto,
        val removedUserIds: List<String>,
    ) : RemoveParticipantResult

    enum class Refused : RemoveParticipantResult {
        HOST_ONLY,
        NOT_PARTICIPANTS,
        MEETING_STARTED,
        NOT_AUTHORIZED,
        MEETING_NOT_FOUND,
    }
}
