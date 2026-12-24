-- 선행 인계 테이블 병합 전 LINK-01·02·04 공용 Testcontainers 참조 스키마
CREATE TABLE delegations (id BIGINT PRIMARY KEY, owner_id BIGINT, delegate_id BIGINT, status VARCHAR(20));
CREATE TABLE handovers (id BIGINT PRIMARY KEY, owner_id BIGINT, initiated_by BIGINT,
    delegation_id BIGINT, status VARCHAR(20));
CREATE TABLE handover_recipients (id BIGINT PRIMARY KEY, handover_id BIGINT);
CREATE TABLE handover_tasks (
    id BIGINT PRIMARY KEY, public_id VARCHAR(64) NOT NULL UNIQUE, handover_recipient_id BIGINT NOT NULL,
    title VARCHAR(100) NOT NULL, status VARCHAR(20) NOT NULL, share_until DATETIME(6) NOT NULL,
    access_revoked_at DATETIME(6), accepted_at DATETIME(6), rejected_at DATETIME(6),
    rejection_reason VARCHAR(255), completed_at DATETIME(6), version BIGINT NOT NULL DEFAULT 0, updated_at DATETIME(6)
);
CREATE TABLE task_progress_logs (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, handover_task_id BIGINT NOT NULL,
    record_type VARCHAR(16) NOT NULL, content TEXT, previous_status VARCHAR(20) NOT NULL,
    changed_status VARCHAR(20) NOT NULL, created_at DATETIME(6) NOT NULL,
    FOREIGN KEY (handover_task_id) REFERENCES handover_tasks(id)
);
INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at)
VALUES (11, 'user_a', '소유자', 'dummy-a', 'GENERAL', NOW(), NOW());
INSERT INTO delegations VALUES (1, 11, 12, 'ACTIVE');
INSERT INTO handovers VALUES (1, 11, 12, 1, 'ACTIVE');
INSERT INTO handover_recipients VALUES (1, 1);
