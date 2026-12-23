-- -----------------------------------------------------------------------------
-- Replay baseline for scripts/verify-migrations.sh. Never apply this to a real environment.
-- -----------------------------------------------------------------------------
-- `outbox_message`, `meetings` and `meeting_participants` are the three tables no script in
-- application/src/main/resources/db/migration creates: Hibernate created them before V1 existed, and
-- V1, V2, V3, V8, V11 and V18-V23 only alter them. This file gives the replay something to alter.
--
-- It is a reconstruction, not a dump of any environment: the JPA mappings of 2026-04-08 (commit
-- 116755b, the last one before the scripts were added) in the column types Hibernate generates on
-- MariaDB, with `meeting_participants.absent_reason` as VARCHAR(255) instead of the generated enum (no
-- script touches it) and two adjustments so that every script has work to do and none fails:
--   - `meetings.end_at` is left out (that mapping already had it; V3 adds it),
--   - `outbox_message.schema_version` is included (that mapping did not have it; V11 modifies it and
--     no script adds it).
-- Change it only when a script cannot run on it for a reason a real pre-V1 schema would share.
-- -----------------------------------------------------------------------------

CREATE TABLE outbox_message (
    idempotency_key     VARCHAR(255) NOT NULL,
    publisher_id        VARCHAR(255) NOT NULL,
    payload             JSON         NULL,
    metadata            JSON         NULL,
    command_detail_type VARCHAR(255) NULL,
    type                VARCHAR(255) NULL,
    schema_version      INT          NOT NULL DEFAULT 1,
    status              VARCHAR(255) NULL,
    version             BIGINT       NOT NULL,
    created_at          DATETIME(6)  NOT NULL,
    updated_at          DATETIME(6)  NULL,
    PRIMARY KEY (idempotency_key)
);

CREATE TABLE meetings (
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    idempotency_key UUID         NOT NULL,
    name            VARCHAR(255) NOT NULL,
    start_at        DATETIME(6)  NOT NULL,
    is_canceled     BIT(1)       NOT NULL,
    publisher_id    VARCHAR(255) NOT NULL,
    channel         VARCHAR(255) NOT NULL,
    reason          VARCHAR(255) NULL,
    created_at      DATETIME(6)  NOT NULL,
    updated_at      DATETIME(6)  NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_meetings_idempotency_key (idempotency_key)
);

CREATE TABLE meeting_participants (
    id            BIGINT       NOT NULL AUTO_INCREMENT,
    meeting_id    BIGINT       NULL,
    user_id       VARCHAR(255) NOT NULL,
    is_attending  BIT(1)       NOT NULL,
    absent_reason VARCHAR(255) NULL,
    created_at    DATETIME(6)  NOT NULL,
    updated_at    DATETIME(6)  NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_meeting_participants_meeting FOREIGN KEY (meeting_id) REFERENCES meetings (id)
);
