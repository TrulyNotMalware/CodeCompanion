package dev.notypie.repository.meeting

import dev.notypie.domain.meet.dto.MeetingDto

sealed interface RescheduleResult {
    data class Updated(
        val previous: MeetingDto,
        val meeting: MeetingDto,
    ) : RescheduleResult

    data object Unchanged : RescheduleResult

    data object NotAuthorized : RescheduleResult
}
