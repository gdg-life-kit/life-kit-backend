-- #20, #21, #31, #32의 참조 테이블은 Testcontainers에서만 생성한다.
CREATE TABLE delegations (id BIGINT PRIMARY KEY, public_id VARCHAR(64), owner_id BIGINT,
    delegate_id BIGINT, status VARCHAR(20));
CREATE TABLE handovers (id BIGINT PRIMARY KEY, public_id VARCHAR(64), owner_id BIGINT);
CREATE TABLE handover_recipients (id BIGINT PRIMARY KEY, handover_id BIGINT);
CREATE TABLE handover_tasks (id BIGINT PRIMARY KEY, handover_recipient_id BIGINT,
    task_template_id BIGINT, status VARCHAR(20), UNIQUE (handover_recipient_id, task_template_id));
CREATE TABLE task_templates (id BIGINT PRIMARY KEY, public_id VARCHAR(64), user_id BIGINT, deleted_at DATETIME(6));
CREATE TABLE task_share_settings (task_template_id BIGINT PRIMARY KEY, share_until DATETIME(6),
    expiry_notified_at DATETIME(6));
CREATE TABLE sms_messages (id BIGINT PRIMARY KEY, handover_task_id BIGINT, status VARCHAR(20),
    failure_code VARCHAR(30), stop_reason VARCHAR(30));
