-- 실제 종료 트랜잭션의 커밋을 확인하므로 전용 DB에서 자식 테이블부터 정리한다.
DELETE FROM sms_messages;
DELETE FROM task_access_tokens;
DELETE FROM idempotency_keys;
DELETE FROM handover_tasks;
DELETE FROM handover_recipients;
DELETE FROM handovers;
DELETE FROM task_share_settings;
DELETE FROM task_templates;
DELETE FROM contacts;
DELETE FROM delegations;
DELETE FROM users;

INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at) VALUES
(1, 'u_first', 'owner', 'dummy-first', 'GENERAL', NOW(), NOW()),
(2, 'u_second', 'delegate', 'dummy-second', 'GENERAL', NOW(), NOW()),
(3, 'u_other', 'other', 'dummy-other', 'GENERAL', NOW(), NOW());

INSERT INTO delegations (id, public_id, owner_id, delegate_id, delegate_name, status, created_at, updated_at)
VALUES (5, 'd_end', 1, 2, 'delegate', 'ACTIVE', NOW(), NOW());

INSERT INTO contacts (id, user_id, name, phone_number) VALUES
(1, 1, 'first', 'dummy'), (2, 1, 'second', 'dummy-second'), (3, 3, 'other', 'dummy-other');

INSERT INTO handovers (id, public_id, owner_id, initiated_by, delegation_id, handover_type, situation)
VALUES (1, 'ho_A', 1, 2, 5, 'DELEGATE', 'OTHER'), (2, 'ho_B', 3, 3, NULL, 'SELF', 'OTHER');

INSERT INTO handover_recipients (id, handover_id, contact_id, recipient_name, recipient_phone_number)
SELECT id, IF(user_id = 1, 1, 2), id, name, phone_number FROM contacts;

INSERT INTO task_templates (id, public_id, user_id, contact_id, category, title) VALUES
(11, 'tk_a', 1, 1, 'HOME', 'first'), (12, 'tk_b', 1, 1, 'HOME', 'accepted'),
(13, 'tk_changed', 1, 2, 'HOME', 'changed'), (14, 'tk_done', 1, 2, 'HOME', 'done'),
(15, 'tk_empty', 1, 2, 'HOME', 'empty'), (16, 'tk_expired', 1, 2, 'HOME', 'expired'),
(17, 'tk_other', 3, 3, 'HOME', 'other'), (18, 'tk_b2', 3, 3, 'HOME', 'second'),
(19, 'tk_unused', 1, 1, 'HOME', 'unused');

INSERT INTO handover_tasks (id, public_id, handover_recipient_id, task_template_id, title, status, share_until)
SELECT id - 10, CONCAT('ht_', id), IF(id = 17, 2, contact_id), id, title,
       ELT(id - 10, 'PENDING', 'ACCEPTED', 'IN_PROGRESS', 'COMPLETED', 'REJECTED', 'EXPIRED', 'REVOKED', 'PENDING'),
       IF(id = 16, UTC_TIMESTAMP() - INTERVAL 1 DAY, UTC_TIMESTAMP() + INTERVAL 1 DAY)
FROM task_templates WHERE id < 19;
UPDATE handover_tasks SET completed_at = UTC_TIMESTAMP() WHERE id = 4;
UPDATE handover_tasks SET rejected_at = UTC_TIMESTAMP() WHERE id = 5;
UPDATE handover_tasks SET access_revoked_at = UTC_TIMESTAMP() WHERE id IN (6, 7);

INSERT INTO task_share_settings (task_template_id, share_until, expiry_notified_at)
SELECT id, UTC_TIMESTAMP() + INTERVAL 1 DAY, UTC_TIMESTAMP() FROM task_templates;
UPDATE task_share_settings SET share_until = UTC_TIMESTAMP() + INTERVAL 2 DAY WHERE task_template_id = 13;
UPDATE task_share_settings SET share_until = NULL WHERE task_template_id = 15;
UPDATE task_share_settings SET share_until = UTC_TIMESTAMP() - INTERVAL 1 DAY WHERE task_template_id = 16;
