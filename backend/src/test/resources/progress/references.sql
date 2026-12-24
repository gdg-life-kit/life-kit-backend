-- #21, #29 병합 전 Testcontainers에서만 사용할 LINK-04 참조 테이블
CREATE TABLE delegations (id BIGINT PRIMARY KEY, owner_id BIGINT, delegate_id BIGINT, status VARCHAR(20));
CREATE TABLE handovers (id BIGINT PRIMARY KEY, owner_id BIGINT, initiated_by BIGINT,
    delegation_id BIGINT, status VARCHAR(20));
CREATE TABLE handover_recipients (id BIGINT PRIMARY KEY, handover_id BIGINT);
CREATE TABLE handover_tasks (
    id BIGINT PRIMARY KEY, public_id VARCHAR(64) NOT NULL UNIQUE, handover_recipient_id BIGINT NOT NULL,
    status VARCHAR(20) NOT NULL, share_until DATETIME(6) NOT NULL, access_revoked_at DATETIME(6),
    title VARCHAR(100) NOT NULL, completed_at DATETIME(6),
    version BIGINT NOT NULL DEFAULT 0, updated_at DATETIME(6)
);
CREATE TABLE task_access_tokens (id BIGINT PRIMARY KEY, handover_task_id BIGINT,
    expires_at DATETIME(6) NOT NULL, revoked_at DATETIME(6));
CREATE TABLE task_progress_logs (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, handover_task_id BIGINT NOT NULL,
    record_type VARCHAR(16) NOT NULL, content TEXT NULL, previous_status VARCHAR(20) NOT NULL,
    changed_status VARCHAR(20) NOT NULL, created_at DATETIME(6) NOT NULL,
    INDEX ix_records (handover_task_id, created_at, id),
    FOREIGN KEY (handover_task_id) REFERENCES handover_tasks(id)
);
CREATE TABLE test_keys (
    token_id BIGINT NOT NULL, request_key CHAR(36) NOT NULL, body_hash BINARY(32) NOT NULL,
    record_id BIGINT, PRIMARY KEY (token_id, request_key)
);
INSERT INTO delegations VALUES (1, 11, 12, 'ACTIVE');
INSERT INTO handovers VALUES (1, 11, 12, 1, 'ACTIVE');
INSERT INTO handover_recipients VALUES (1, 1);
