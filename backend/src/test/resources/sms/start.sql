-- 시작·종료 테스트는 각각 일회용 MySQL에서 실제 트랜잭션을 커밋한다.
DELETE FROM sms_messages;
DELETE FROM task_access_tokens;
DELETE FROM idempotency_keys;
DELETE FROM handover_task_fields;
DELETE FROM handover_tasks;
DELETE FROM handover_recipients;
DELETE FROM handovers;
DELETE FROM task_share_fields;
DELETE FROM task_share_settings;
DELETE FROM life_entries;
DELETE FROM delegation_permissions;
DELETE FROM task_templates;
DELETE FROM contacts;
DELETE FROM delegations;
DELETE FROM users;

INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at) VALUES
(1, 'u_owner', 'owner', 'dummy-owner', 'GENERAL', NOW(), NOW()),
(2, 'u_delegate', 'delegate', 'dummy-delegate', 'GENERAL', NOW(), NOW()),
(3, 'u_other', 'other', 'dummy-other', 'GENERAL', NOW(), NOW());

INSERT INTO delegations (id, public_id, owner_id, delegate_id, delegate_name, status, settings_version, created_at, updated_at)
VALUES (10, 'dl_A', 1, 2, 'delegate', 'ACTIVE', 3, NOW(), NOW());
INSERT INTO contacts (id, user_id, name, phone_number)
VALUES (20, 1, 'nameA', 'dummyA'), (21, 1, 'nameB', 'dummyB'), (22, 3, 'other', 'dummy');
INSERT INTO task_templates (id, public_id, user_id, contact_id, category, title, description) VALUES
(31, 'tk_31', 1, 20, 'HOME', 'one', 'internal'), (32, 'tk_32', 1, 20, 'HOME', 'two', NULL),
(33, 'tk_33', 1, 21, 'HOME', 'three', NULL), (34, 'tk_other', 3, 22, 'HOME', 'other', NULL);
INSERT INTO delegation_permissions (delegation_id, task_template_id) VALUES (10,31), (10,32), (10,33);
INSERT INTO task_share_settings (id, task_template_id) VALUES (41,31), (42,32), (43,33);
INSERT INTO life_entries (id, owner_id, public_id, category, label_ciphertext, value_ciphertext, created_at, updated_at)
VALUES (51, 1, 'le_A', 'HOME', 'sourceLabel', 'sourceValue', NOW(), NOW()),
       (52, 1, 'le_B', 'HOME', 'unused', 'unused', NOW(), NOW());
INSERT INTO task_share_fields (share_setting_id, life_entry_id) VALUES (41,51), (42,51);
