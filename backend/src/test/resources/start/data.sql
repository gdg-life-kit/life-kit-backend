DELETE FROM test_keys;
DELETE FROM test_sms;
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
-- V10은 소유자별 활성 연결을 하나만 허용한다. 두 번째 연결은 이전 대리인의 해제 이력이다.
INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at) VALUES
    (1,'user_a','소유자','dummy-a','GENERAL',NOW(),NOW()),
    (2,'user_b','대리인','dummy-b','GENERAL',NOW(),NOW()),
    (3,'user_c','이전 대리인','dummy-c','GENERAL',NOW(),NOW()),
    (9,'user_other','다른 회원','dummy-other','GENERAL',NOW(),NOW());
INSERT INTO delegations (id, public_id, owner_id, delegate_id, status, settings_version, delegate_name, created_at, updated_at) VALUES
    (10,'dl_A',1,2,'ACTIVE',3,'대리인',NOW(),NOW()), (11,'dl_B',1,3,'REVOKED',3,'이전 대리인',NOW(),NOW());
INSERT INTO contacts (id, user_id, name, phone_number) VALUES (20,1,'nameA','dummyA'), (21,1,'nameB','dummyB');
INSERT INTO task_templates (id, public_id, user_id, contact_id, title, description, category) VALUES
    (31,'tk_31',1,20,'one','internal','HOME'), (32,'tk_32',1,20,'two',NULL,'HOME'), (33,'tk_33',1,21,'three',NULL,'HOME');
INSERT INTO delegation_permissions (delegation_id, task_template_id) VALUES (10,31), (10,32), (10,33), (11,31);
INSERT INTO task_share_settings (id, task_template_id, share_until) VALUES
    (41,31,'2027-01-01 15:00:00'), (42,32,'2027-01-02 15:00:00'), (43,33,'2027-01-03 15:00:00');
INSERT INTO life_entries (id, owner_id, public_id, category, label_ciphertext, value_ciphertext, created_at, updated_at) VALUES
    (51,1,'le_A','HOME','sourceLabel','sourceValue',NOW(),NOW()), (52,1,'le_B','HOME','unused','unused',NOW(),NOW());
INSERT INTO task_share_fields (share_setting_id, life_entry_id) VALUES (41,51), (42,51);
