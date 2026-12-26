-- 동일 담당자의 업무 1, 2는 연락처만 공유하며 토큰과 발송 이력은 독립적이다.
INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at) VALUES
(11, 'u_owner', '소유자', 'dummy-owner', 'GENERAL', NOW(), NOW()),
(12, 'u_delegate', 'delegate', 'dummy-delegate', 'GENERAL', NOW(), NOW());

INSERT INTO delegations (id, public_id, owner_id, delegate_id, delegate_name, status, created_at, updated_at)
VALUES (1, 'dl_A', 11, 12, 'delegate', 'ACTIVE', NOW(), NOW());

INSERT INTO handovers (id, public_id, owner_id, initiated_by, delegation_id, handover_type, situation)
VALUES (1, 'ho_A', 11, 12, 1, 'DELEGATE', 'EMERGENCY');

INSERT INTO contacts (id, user_id, name, phone_number) VALUES
(1, 11, 'a', 'dummy-a'), (3, 11, 'b', 'dummy-b'), (4, 11, 'c', 'dummy-c'),
(5, 11, 'd', 'dummy-d'), (6, 11, 'e', 'dummy-e'), (7, 11, 'f', 'dummy-f'), (8, 11, 'test', 'dummy-test');

INSERT INTO handover_recipients (id, handover_id, contact_id, recipient_name, recipient_phone_number)
SELECT id, 1, id, name, phone_number FROM contacts WHERE user_id = 11;

INSERT INTO task_templates (id, public_id, user_id, contact_id, category, title)
SELECT 100 + id, CONCAT('tk_', id), 11, id, 'HOME', CONCAT('업무', id) FROM contacts WHERE user_id = 11;
INSERT INTO task_templates (id, public_id, user_id, contact_id, category, title)
VALUES (102, 'tk_2', 11, 1, 'HOME', '업무2');

INSERT INTO handover_tasks (id, public_id, handover_recipient_id, task_template_id, title, share_until)
SELECT id - 100, CONCAT('rq_', id - 100), contact_id, id, title, '2026-12-21 00:00:00'
FROM task_templates WHERE user_id = 11;
