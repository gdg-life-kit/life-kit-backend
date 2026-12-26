-- #29: handover_tasks 병합 후 FK와 Flyway 버전을 확정한다. 모든 시각은 UTC다.
CREATE TABLE task_access_tokens (
    id BIGINT NOT NULL AUTO_INCREMENT,
    handover_task_id BIGINT NOT NULL,
    token_hash VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    revoked_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_task_access_tokens_token_hash (token_hash),
    UNIQUE KEY uk_token_task (id, handover_task_id),
    KEY ix_token_expiry (expires_at, revoked_at),
    KEY ix_token_task_revocation (handover_task_id, revoked_at),
    CHECK (expires_at > created_at),
    FOREIGN KEY (handover_task_id) REFERENCES handover_tasks (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
