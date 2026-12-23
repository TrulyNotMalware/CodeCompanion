package dev.notypie.domain.meet.entity

import dev.notypie.domain.common.ValidationBuilder
import dev.notypie.domain.common.validate
import java.time.Duration
import java.time.LocalDateTime
import java.util.UUID

class Meeting(
    val title: String,
    publisher: String,
    members: Set<String>,
    val reason: String,
    val startAt: LocalDateTime,
    val endAt: LocalDateTime = startAt.plus(DEFAULT_DURATION),
    val isCanceled: Boolean = false,
    val meetingUid: UUID = UUID.randomUUID(),
) {
    private val participants: MutableSet<Member> = mutableSetOf()
    val host: Member

    init {

        validate(className = this.javaClass.simpleName) {
            notBlank { "publisher" of publisher }
            titleRules(title = title)
            "meeting participants" of members.size shouldBeLessThanOrEqualTo MAX_PARTICIPANTS
            "meeting reason" of reason shouldBeShorterThan MAX_REASON_LENGTH
            "meeting end time" of endAt shouldBeAfter startAt
        }
        host = Member(userId = publisher, isHost = true)
        participants.addAll(elements = members.map { Member(userId = it) })
    }

    companion object {
        const val MAX_PARTICIPANTS = 20
        const val MAX_TITLE_LENGTH = 20
        const val MAX_REASON_LENGTH = 200
        val DEFAULT_DURATION: Duration = Duration.ofHours(1L)

        fun validateTitle(title: String) {
            validate(className = Meeting::class.java.simpleName) { titleRules(title = title) }
        }

        private fun ValidationBuilder.titleRules(title: String) {
            notBlank { "title" of title }
            "meeting title length" of title shouldBeShorterThan MAX_TITLE_LENGTH
        }

        fun schedule(
            now: LocalDateTime,
            title: String,
            publisher: String,
            members: Set<String>,
            reason: String,
            startAt: LocalDateTime,
            endAt: LocalDateTime,
        ): Meeting {
            validate(className = Meeting::class.java.simpleName) {
                "meeting start time" of startAt shouldBeAfter now
            }
            return Meeting(
                title = title,
                publisher = publisher,
                members = members,
                reason = reason,
                startAt = startAt,
                endAt = endAt,
            )
        }
    }

    fun memberSnapshot(): List<Member> = participants.toList()

    fun memberIdSnapshot(): Set<String> = participants.map { it.userId }.toSet()
}

class Member(
    val userId: String,
    val isGuest: Boolean = false,
    val isHost: Boolean = false,
) {
    init {
        validate(className = this.javaClass.simpleName) {
            notBlank {
                "userId" of userId
            }
        }
    }
}
