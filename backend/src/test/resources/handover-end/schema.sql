-- 선행 PR 병합 전 HAND-05 전용 Testcontainers 참조 스키마
CREATE TABLE delegations (id BIGINT PRIMARY KEY, owner_id BIGINT, delegate_id BIGINT, status VARCHAR(20));
CREATE TABLE handovers (
    id BIGINT PRIMARY KEY, public_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    owner_id BIGINT NOT NULL, initiated_by BIGINT NOT NULL, delegation_id BIGINT, status VARCHAR(20),
    ended_at DATETIME(6), ended_by BIGINT,
    active_owner_id BIGINT GENERATED ALWAYS AS (IF(status='ACTIVE', owner_id, NULL)) STORED UNIQUE
);
CREATE TABLE handover_recipients (id BIGINT PRIMARY KEY, handover_id BIGINT NOT NULL);
CREATE TABLE handover_tasks (
    id BIGINT PRIMARY KEY, handover_recipient_id BIGINT, task_template_id BIGINT, status VARCHAR(20),
    share_until DATETIME(6), access_revoked_at DATETIME(6), updated_at DATETIME(6),
    version BIGINT NOT NULL DEFAULT 0, completed_at DATETIME(6), rejected_at DATETIME(6)
);
CREATE TABLE task_templates (id BIGINT PRIMARY KEY, user_id BIGINT, public_id VARCHAR(64) NOT NULL UNIQUE);
CREATE TABLE task_share_settings (
    task_template_id BIGINT PRIMARY KEY, share_until DATETIME(6), expiry_notified_at DATETIME(6), updated_at DATETIME(6)
);
CREATE TABLE test_keys (
    actor BIGINT, resource VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin, request_key CHAR(36),
    result_id BIGINT, PRIMARY KEY (actor,resource,request_key)
);
CREATE TABLE test_links (task_id BIGINT PRIMARY KEY, revoked_at DATETIME(6));
CREATE TABLE test_sms (task_id BIGINT PRIMARY KEY, status VARCHAR(20), stopped_at DATETIME(6));
