package dev.notypie.repository.meeting

import java.time.LocalDate
import java.time.LocalDateTime

data class AgendaCandidateMeeting(
    val meetingId: Long,
    val title: String,
    val startAt: LocalDateTime,
    val attendingUserIds: List<String>,
)

interface AgendaDispatchRepository {
    fun claim(agendaDate: LocalDate): Boolean

    fun findAttendingMeetingsForDay(from: LocalDateTime, to: LocalDateTime): List<AgendaCandidateMeeting>
}
