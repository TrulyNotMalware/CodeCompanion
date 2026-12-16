package dev.notypie.repository.standup

import dev.notypie.repository.standup.schema.StandupDigestSchema
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

data class StandupDigestCandidate(
    val sessionId: Long,
    val sessionUid: UUID,
    val summaryMessageTs: String,
    val attemptCount: Int,
) {
    val attempt: Int get() = attemptCount + 1
}

@Repository
interface StandupDigestRepository : JpaRepository<StandupDigestSchema, Long> {
    @Query(
        """
        SELECT new dev.notypie.repository.standup.StandupDigestCandidate(
            s.id, s.sessionUid, s.summaryMessageTs, COALESCE(d.attemptCount, 0)
        )
        FROM standup_session s
        LEFT JOIN standup_digest d ON d.sessionId = s.id
        WHERE s.status = dev.notypie.domain.standup.entity.enums.SessionStatus.SUMMARIZED
          AND s.cutoffAt > :closedAfter
          AND s.summaryMessageTs NOT LIKE '$UNDELIVERED_SUMMARY_PREFIX%'
          AND SIZE(s.answers) >= :minAnswers
          AND (
              d.sessionId IS NULL
              OR (d.completedAt IS NULL AND d.nextAttemptAt <= :now AND d.attemptCount < :maxAttempts)
          )
        ORDER BY s.cutoffAt ASC, s.id ASC
        LIMIT 1
    """,
    )
    fun findNextDue(
        @Param("now") now: Instant,
        @Param("closedAfter") closedAfter: Instant,
        @Param("minAnswers") minAnswers: Int,
        @Param("maxAttempts") maxAttempts: Int,
    ): StandupDigestCandidate?

    @Modifying
    @Transactional
    @Query(
        value = """
            INSERT IGNORE INTO standup_digest (session_id, attempt_count, next_attempt_at)
            VALUES (:sessionId, 1, :leaseUntil)
        """,
        nativeQuery = true,
    )
    fun startFirstAttempt(
        @Param("sessionId") sessionId: Long,
        @Param("leaseUntil") leaseUntil: Instant,
    ): Int

    @Modifying
    @Transactional
    @Query(
        value = """
            UPDATE standup_digest
            SET attempt_count = attempt_count + 1, next_attempt_at = :leaseUntil
            WHERE session_id = :sessionId
              AND completed_at IS NULL
              AND next_attempt_at <= :now
              AND attempt_count = :spentAttempts
        """,
        nativeQuery = true,
    )
    fun startRetry(
        @Param("sessionId") sessionId: Long,
        @Param("now") now: Instant,
        @Param("leaseUntil") leaseUntil: Instant,
        @Param("spentAttempts") spentAttempts: Int,
    ): Int

    @Modifying
    @Transactional
    @Query(
        value = """
            UPDATE standup_digest
            SET attempt_count = attempt_count - 1, next_attempt_at = :nextAttemptAt
            WHERE session_id = :sessionId
              AND completed_at IS NULL
              AND attempt_count = :attempt
        """,
        nativeQuery = true,
    )
    fun giveAttemptBack(
        @Param("sessionId") sessionId: Long,
        @Param("attempt") attempt: Int,
        @Param("nextAttemptAt") nextAttemptAt: Instant,
    ): Int

    @Modifying
    @Transactional
    @Query(
        value = """
            UPDATE standup_digest
            SET completed_at = :now
            WHERE session_id = :sessionId AND completed_at IS NULL
        """,
        nativeQuery = true,
    )
    fun complete(
        @Param("sessionId") sessionId: Long,
        @Param("now") now: Instant,
    ): Int
}

fun StandupDigestRepository.claim(candidate: StandupDigestCandidate, now: Instant, leaseUntil: Instant): Boolean =
    startFirstAttempt(sessionId = candidate.sessionId, leaseUntil = leaseUntil) == 1 ||
        startRetry(
            sessionId = candidate.sessionId,
            now = now,
            leaseUntil = leaseUntil,
            spentAttempts = candidate.attemptCount,
        ) == 1
