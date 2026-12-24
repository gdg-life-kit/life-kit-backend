-- 선행 PR의 조회·저장 열과 핵심 유니크 제약만 재현하는 격리된 테스트 스키마
CREATE TABLE delegations (
    id BIGINT PRIMARY KEY, public_id VARCHAR(64) UNIQUE, owner_id BIGINT, delegate_id BIGINT,
    status VARCHAR(20), settings_version BIGINT
);
CREATE TABLE contacts (
    id BIGINT PRIMARY KEY, user_id BIGINT, name VARCHAR(30), phone_number VARCHAR(20)
);
CREATE TABLE task_templates (
    id BIGINT PRIMARY KEY, public_id VARCHAR(64) UNIQUE, user_id BIGINT, contact_id BIGINT,
    title VARCHAR(50), description TEXT, deleted_at DATETIME(6)
);
CREATE TABLE delegation_permissions (
    delegation_id BIGINT, task_template_id BIGINT, revoked_at DATETIME(6),
    PRIMARY KEY (delegation_id, task_template_id)
);
CREATE TABLE task_share_settings (
    id BIGINT PRIMARY KEY, task_template_id BIGINT UNIQUE, share_until DATETIME(6)
);
CREATE TABLE task_share_fields (
    share_setting_id BIGINT, life_entry_id BIGINT, PRIMARY KEY (share_setting_id, life_entry_id)
);
CREATE TABLE life_entries (
    id BIGINT PRIMARY KEY, owner_id BIGINT, public_id VARCHAR(64), label_ciphertext TEXT, value_ciphertext TEXT
);
CREATE TABLE handovers (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, public_id VARCHAR(64) UNIQUE, owner_id BIGINT,
    initiated_by BIGINT, delegation_id BIGINT, handover_type VARCHAR(20), situation VARCHAR(30),
    status VARCHAR(20), started_at DATETIME(6), created_at DATETIME(6),
    active_owner_id BIGINT GENERATED ALWAYS AS (CASE WHEN status = 'ACTIVE' THEN owner_id END) STORED UNIQUE
);
CREATE TABLE handover_recipients (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, handover_id BIGINT,
    contact_id BIGINT, recipient_name VARCHAR(50), recipient_phone_number VARCHAR(20), created_at DATETIME(6),
    FOREIGN KEY (handover_id) REFERENCES handovers(id), UNIQUE (handover_id, contact_id)
);
CREATE TABLE handover_tasks (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, public_id VARCHAR(64) UNIQUE, handover_recipient_id BIGINT,
    task_template_id BIGINT, title VARCHAR(100), description TEXT, status VARCHAR(20),
    share_until DATETIME(6), created_at DATETIME(6), updated_at DATETIME(6),
    FOREIGN KEY (handover_recipient_id) REFERENCES handover_recipients(id)
);
CREATE TABLE handover_task_fields (
    handover_task_id BIGINT, life_entry_id BIGINT, snapshot_uid CHAR(36) UNIQUE,
    label_ciphertext VARCHAR(512), value_ciphertext TEXT,
    PRIMARY KEY (handover_task_id, life_entry_id),
    FOREIGN KEY (handover_task_id) REFERENCES handover_tasks(id)
);
CREATE TABLE test_sms (
    task_id BIGINT PRIMARY KEY, destination VARCHAR(20), status VARCHAR(20),
    FOREIGN KEY (task_id) REFERENCES handover_tasks(id)
);
CREATE TABLE test_keys (
    actor BIGINT, resource_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin, request_key CHAR(36),
    body TEXT, result_id BIGINT, PRIMARY KEY (actor, resource_id, request_key)
);
