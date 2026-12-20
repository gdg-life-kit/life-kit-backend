-- #40: #21의 두 결과 테이블이 병합된 후 Flyway 버전을 확정한다.
CREATE TABLE idempotency_keys (
    id BIGINT NOT NULL AUTO_INCREMENT,
    actor_type VARCHAR(16) NOT NULL,
    actor_id BIGINT NOT NULL,
    request_path VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    idempotency_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash BINARY(32) NOT NULL,
    result_handover_id BIGINT NULL,
    result_progress_log_id BIGINT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_request (actor_type, actor_id, request_path, idempotency_key),
    KEY ix_idempotency_retention (actor_type, created_at, id),
    CHECK (actor_id > 0),
    CHECK ((actor_type = 'MEMBER' AND result_progress_log_id IS NULL)
        OR (actor_type = 'TASK_LINK' AND result_handover_id IS NULL)),
    FOREIGN KEY (result_handover_id) REFERENCES handovers (id),
    FOREIGN KEY (result_progress_log_id) REFERENCES task_progress_logs (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
