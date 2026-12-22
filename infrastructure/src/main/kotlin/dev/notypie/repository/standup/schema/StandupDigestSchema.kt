package dev.notypie.repository.standup.schema

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import java.time.Instant

@Entity(name = "standup_digest")
class StandupDigestSchema(
    @field:Id
    @field:Column(name = "session_id", nullable = false)
    val sessionId: Long,
    @field:Column(name = "attempt_count", nullable = false)
    val attemptCount: Int,
    @field:Column(name = "next_attempt_at", nullable = false)
    val nextAttemptAt: Instant,
    @field:Column(name = "completed_at")
    val completedAt: Instant? = null,
)
