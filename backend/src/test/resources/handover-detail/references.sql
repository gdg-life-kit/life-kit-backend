-- #20, #21, #32 병합 전 격리된 Testcontainers DB에서만 사용하는 HAND-04 참조 테이블
CREATE TABLE delegations (
    id BIGINT PRIMARY KEY, owner_id BIGINT NOT NULL, delegate_id BIGINT NOT NULL, status VARCHAR(20) NOT NULL
);
CREATE TABLE handovers (
    id BIGINT PRIMARY KEY, public_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE, owner_id BIGINT NOT NULL,
    initiated_by BIGINT NOT NULL, delegation_id BIGINT, status VARCHAR(20) NOT NULL, started_at DATETIME(6)
);
INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at) VALUES
    (1, 'user_a', '소유자A', 'dummy-a', 'GENERAL', NOW(), NOW()),
    (2, 'user_b', '소유자B', 'dummy-b', 'GENERAL', NOW(), NOW()),
    (3, 'user_c', '소유자C', 'dummy-c', 'GENERAL', NOW(), NOW()),
    (4, 'user_d', '소유자D', 'dummy-d', 'GENERAL', NOW(), NOW()),
    (5, 'user_e', '소유자E', 'dummy-e', 'GENERAL', NOW(), NOW());
CREATE TABLE handover_recipients (
    id BIGINT PRIMARY KEY, handover_id BIGINT NOT NULL, recipient_name VARCHAR(50) NOT NULL
);
CREATE TABLE handover_tasks (
    id BIGINT PRIMARY KEY, handover_recipient_id BIGINT NOT NULL, public_id VARCHAR(64) NOT NULL UNIQUE,
    title VARCHAR(100) NOT NULL, status VARCHAR(20) NOT NULL, share_until DATETIME(6) NOT NULL
);
CREATE TABLE sms_messages (
    handover_task_id BIGINT NOT NULL, message_type VARCHAR(30) NOT NULL, status VARCHAR(20) NOT NULL,
    UNIQUE (handover_task_id, message_type)
);
CREATE TABLE task_progress_logs (
    id BIGINT PRIMARY KEY, handover_task_id BIGINT NOT NULL, record_type VARCHAR(16) NOT NULL,
    content TEXT, created_at DATETIME(6) NOT NULL
);
