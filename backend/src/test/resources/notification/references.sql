-- 이벤트 테스트는 실제 커밋을 검증하므로 격리된 MySQL에서 자식 행부터 정리한다.
DELETE FROM notifications;
DELETE FROM notification_settings;
DELETE FROM sms_messages;
DELETE FROM handover_tasks;
DELETE FROM handover_recipients;
DELETE FROM handovers;
DELETE FROM task_share_settings;
DELETE FROM task_templates;
DELETE FROM contacts;
DELETE FROM delegations;
DELETE FROM users;

INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at)
VALUES (1, 'u_a', '회원A', 'dummy-a', 'GENERAL', NOW(), NOW()),
       (2, 'u_b', '회원B', 'dummy-b', 'GENERAL', NOW(), NOW());
INSERT INTO delegations (id, public_id, owner_id, delegate_id, delegate_name, status, created_at, updated_at)
VALUES (3, 'dl_example', 1, 2, 'delegate', 'PENDING', NOW(), NOW());
INSERT INTO handovers (id, public_id, owner_id, initiated_by, handover_type, situation)
VALUES (4, 'ho_example', 1, 1, 'SELF', 'EMERGENCY');
INSERT INTO contacts (id, user_id, name, phone_number) VALUES (1, 1, '담당자', 'dummy-recipient');
INSERT INTO task_templates (id, public_id, user_id, contact_id, category, title)
VALUES (5, 'tk_example', 1, 1, 'HOME', '업무1'), (10, 'tk_second', 1, 1, 'HOME', '업무2');
INSERT INTO handover_recipients (id, handover_id, contact_id, recipient_name, recipient_phone_number)
VALUES (6, 4, 1, '담당자', 'dummy-recipient');
INSERT INTO handover_tasks (id, public_id, handover_recipient_id, task_template_id, title, status, share_until)
VALUES (7, 'ht_first', 6, 5, '업무1', 'REJECTED', UTC_TIMESTAMP(6) + INTERVAL 1 DAY),
       (8, 'ht_second', 6, 10, '업무2', 'PENDING', UTC_TIMESTAMP(6) + INTERVAL 1 DAY);
INSERT INTO sms_messages (id, handover_task_id, message_type, recipient_phone_number, status, failure_code)
VALUES (9, 8, 'TASK_REQUEST', 'dummy-recipient', 'FAILED', 'PERMANENT');
