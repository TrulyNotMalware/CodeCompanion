-- -----------------------------------------------------------------------------
-- Standup: ledger of the AI digest posted under the summary
-- -----------------------------------------------------------------------------
-- Rationale:
--   With slack.app.standup.digest.enabled=true a worker asks the AI sidecar for
--   a short digest of a session's answers and posts it in the thread of the
--   session's summary message. This table is its claim and retry ledger. It is
--   separate from standup_session so that neither the summary path nor a
--   deployment with the flag off depends on it (docs/wiki/decisions.md #78).
--
-- Behaviour:
--   - One row per session, written by the first attempt (INSERT IGNORE on the
--     primary key, so two replicas cannot both start it).
--   - next_attempt_at doubles as the lease of the running attempt: a crashed or
--     failed attempt is simply due again once it passes, until the worker's
--     attempt limit. A busy sidecar gives its attempt back; attempt_count says
--     which attempt owns the row.
--   - completed_at is set once, in the transaction that stores the outbox row.
--   - Rows are kept, one small row per session, like the sessions themselves.
--
-- Apply BEFORE setting STANDUP_DIGEST_ENABLED=true in any environment with
-- `ddl-auto: none` (prod). With the flag off nothing reads or writes the table,
-- and the previous release does not know it, so the order relative to the
-- deploy does not matter. dev/local with auto-ddl pick this up automatically.
-- Re-runnable. Rollback: turn the flag off, then DROP TABLE standup_digest.
-- -----------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS standup_digest (
    session_id      BIGINT      NOT NULL PRIMARY KEY,
    attempt_count   INT         NOT NULL,
    next_attempt_at DATETIME(6) NOT NULL,
    completed_at    DATETIME(6) NULL,
    CONSTRAINT fk_standup_digest_session
        FOREIGN KEY (session_id) REFERENCES standup_session (id) ON DELETE CASCADE
);
