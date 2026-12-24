-- #21, #29 병합 전 Testcontainers에서만 사용할 LINK-01 참조 테이블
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
INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at)
VALUES (11, 'user_a', '소유자', 'dummy-a', 'GENERAL', NOW(), NOW()),
       (12, 'user_b', '대리인', 'dummy-b', 'GENERAL', NOW(), NOW());
INSERT INTO delegations VALUES (1, 11, 12, 'ACTIVE');
INSERT INTO handovers VALUES (1, 11, 12, 1, 'ACTIVE');
INSERT INTO handover_recipients VALUES (1, 1);
