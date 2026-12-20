-- #21, #29 병합 전 Testcontainers에서만 사용할 LINK-03 참조 테이블
CREATE TABLE delegations (id BIGINT PRIMARY KEY, owner_id BIGINT, delegate_id BIGINT, status VARCHAR(20));
CREATE TABLE handovers (id BIGINT PRIMARY KEY, owner_id BIGINT, initiated_by BIGINT,
    delegation_id BIGINT, status VARCHAR(20));
CREATE TABLE handover_recipients (id BIGINT PRIMARY KEY, handover_id BIGINT);
CREATE TABLE handover_tasks (
    id BIGINT PRIMARY KEY, public_id VARCHAR(64) NOT NULL UNIQUE, handover_recipient_id BIGINT NOT NULL,
    title VARCHAR(100) NOT NULL, status VARCHAR(20) NOT NULL, share_until DATETIME(6) NOT NULL, access_revoked_at DATETIME(6),
    accepted_at DATETIME(6), rejected_at DATETIME(6), rejection_reason VARCHAR(255),
    version BIGINT NOT NULL DEFAULT 0, updated_at DATETIME(6)
);
CREATE TABLE task_access_tokens (id BIGINT PRIMARY KEY, handover_task_id BIGINT,
    expires_at DATETIME(6) NOT NULL, revoked_at DATETIME(6));
CREATE TABLE handover_task_fields (
    id BIGINT PRIMARY KEY, handover_task_id BIGINT NOT NULL, life_entry_id BIGINT,
    snapshot_uid CHAR(36) UNIQUE, label_ciphertext VARCHAR(512), value_ciphertext TEXT
);
CREATE TABLE task_progress_logs (
    id BIGINT PRIMARY KEY, handover_task_id BIGINT NOT NULL,
    record_type VARCHAR(16), content TEXT, created_at DATETIME(6)
);
CREATE TABLE test_reads (token_id BIGINT NOT NULL);
INSERT INTO delegations VALUES (1, 11, 12, 'ACTIVE');
INSERT INTO handovers VALUES (1, 11, 12, 1, 'ACTIVE');
INSERT INTO handover_recipients VALUES (1, 1);
