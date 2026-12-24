-- #21, #31, #27 병합 전 Testcontainers 전용 참조 테이블
CREATE TABLE handovers (id BIGINT PRIMARY KEY, status VARCHAR(20));
CREATE TABLE handover_recipients (id BIGINT PRIMARY KEY, handover_id BIGINT);
CREATE TABLE handover_tasks (
    id BIGINT PRIMARY KEY, handover_recipient_id BIGINT, status VARCHAR(20),
    share_until DATETIME(6), access_revoked_at DATETIME(6), updated_at DATETIME(6),
    version BIGINT DEFAULT 0
);
CREATE TABLE task_templates (id BIGINT PRIMARY KEY, user_id BIGINT, deleted_at DATETIME(6));
CREATE TABLE task_share_settings (
    id BIGINT PRIMARY KEY, task_template_id BIGINT UNIQUE, share_until DATETIME(6), expiry_notified_at DATETIME(6)
);
CREATE TABLE notification_settings (user_id BIGINT PRIMARY KEY, expiry_enabled BOOLEAN);
CREATE TABLE test_reminders (
    event_key VARCHAR(128) PRIMARY KEY, owner_id BIGINT, task_id BIGINT, message VARCHAR(200)
);
INSERT INTO handovers VALUES (1, 'ACTIVE');
INSERT INTO handover_recipients VALUES (1, 1);
