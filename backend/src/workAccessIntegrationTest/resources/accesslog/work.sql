-- #21 병합 전 토큰, 업무 상세, 열람 기록을 함께 검증하는 테스트 전용 참조 테이블
CREATE TABLE delegations (id BIGINT PRIMARY KEY, owner_id BIGINT, delegate_id BIGINT, status VARCHAR(20));
CREATE TABLE handovers (id BIGINT PRIMARY KEY, owner_id BIGINT, initiated_by BIGINT,
    delegation_id BIGINT, status VARCHAR(20));
CREATE TABLE handover_recipients (id BIGINT PRIMARY KEY, handover_id BIGINT);
CREATE TABLE handover_tasks (
    id BIGINT PRIMARY KEY, public_id VARCHAR(64) NOT NULL UNIQUE, handover_recipient_id BIGINT NOT NULL,
    title VARCHAR(100) NOT NULL, status VARCHAR(20) NOT NULL, share_until DATETIME(6) NOT NULL,
    access_revoked_at DATETIME(6)
);
CREATE TABLE handover_task_fields (
    id BIGINT PRIMARY KEY, handover_task_id BIGINT NOT NULL, snapshot_uid CHAR(36) UNIQUE,
    label_ciphertext VARCHAR(512), value_ciphertext TEXT
);
CREATE TABLE task_progress_logs (
    id BIGINT PRIMARY KEY, handover_task_id BIGINT NOT NULL,
    record_type VARCHAR(16), content TEXT, created_at DATETIME(6)
);
INSERT INTO delegations VALUES (1, 11, 12, 'ACTIVE');
INSERT INTO handovers VALUES (1, 11, 12, 1, 'ACTIVE');
INSERT INTO handover_recipients VALUES (1, 1);
INSERT INTO handover_task_fields VALUES (1, 1, UUID(), 'cipher-label', 'cipher-value'),
    (2, 2, UUID(), 'other-label', 'other-value');
INSERT INTO task_progress_logs VALUES (1, 1, 'NOTE', 'record-a', UTC_TIMESTAMP(6)),
    (2, 2, 'NOTE', 'record-b', UTC_TIMESTAMP(6));
