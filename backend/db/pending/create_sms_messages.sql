-- #32: handover_tasks 병합 후 FK와 Flyway 버전을 확정한다. 시각은 UTC로 저장한다.
CREATE TABLE sms_messages (
    id BIGINT NOT NULL AUTO_INCREMENT,
    handover_task_id BIGINT NOT NULL,
    message_type VARCHAR(30) NOT NULL,
    recipient_phone_number VARCHAR(20) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'QUEUED',
    provider_message_id VARCHAR(100) NULL,
    retry_count INT NOT NULL DEFAULT 0,
    next_retry_at DATETIME(6) NULL,
    last_attempt_at DATETIME(6) NULL,
    failure_code VARCHAR(30) NULL,
    sent_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    version BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_sms_task_type (handover_task_id, message_type),
    KEY ix_delivery_queue (status, next_retry_at, id),
    CHECK (status IN ('QUEUED', 'SENT', 'FAILED')),
    CHECK (retry_count >= 0),
    FOREIGN KEY (handover_task_id) REFERENCES handover_tasks (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
