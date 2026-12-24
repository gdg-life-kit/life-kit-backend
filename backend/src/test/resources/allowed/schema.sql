-- #20·#31 병합 전 HAND-01 전용 참조 테이블. 연락처 전화번호와 생활 정보 없이 조회가 가능해야 한다.
CREATE TABLE delegations (
    id BIGINT PRIMARY KEY, public_id VARCHAR(64) NOT NULL UNIQUE, owner_id BIGINT NOT NULL,
    delegate_id BIGINT NOT NULL, status VARCHAR(20) NOT NULL, settings_version BIGINT NOT NULL DEFAULT 1
);
CREATE TABLE contacts (id BIGINT PRIMARY KEY, user_id BIGINT NOT NULL, name VARCHAR(50) NOT NULL);
CREATE TABLE task_templates (
    id BIGINT PRIMARY KEY, public_id VARCHAR(64) NOT NULL UNIQUE, user_id BIGINT NOT NULL,
    contact_id BIGINT NOT NULL, title VARCHAR(100) NOT NULL, deleted_at DATETIME(6)
);
CREATE TABLE task_share_settings (task_template_id BIGINT PRIMARY KEY, share_until DATETIME(6));
CREATE TABLE delegation_permissions (
    id BIGINT PRIMARY KEY, delegation_id BIGINT NOT NULL, task_template_id BIGINT NOT NULL, revoked_at DATETIME(6)
);
INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at) VALUES
    (1, 'user_a', '소유자A', 'dummy-a', 'GENERAL', NOW(), NOW()),
    (2, 'user_b', '소유자B', 'dummy-b', 'GENERAL', NOW(), NOW()),
    (3, 'user_c', '소유자C', 'dummy-c', 'GENERAL', NOW(), NOW()),
    (4, 'user_d', '소유자D', 'dummy-d', 'GENERAL', NOW(), NOW()),
    (5, 'user_e', '소유자E', 'dummy-e', 'GENERAL', NOW(), NOW());
