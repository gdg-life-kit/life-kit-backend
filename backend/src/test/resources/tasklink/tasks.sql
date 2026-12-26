INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at) VALUES
(11, 'u_owner', 'owner', 'dummy-owner', 'GENERAL', NOW(), NOW()),
(12, 'u_delegate', 'delegate', 'dummy-delegate', 'GENERAL', NOW(), NOW()),
(99, 'u_other', 'other', 'dummy-other', 'GENERAL', NOW(), NOW());

INSERT INTO delegations (id, public_id, owner_id, delegate_id, delegate_name, status, created_at, updated_at)
VALUES (5, 'd_link', 11, 12, 'delegate', 'ACTIVE', NOW(), NOW());

INSERT INTO contacts (id, user_id, name, phone_number) VALUES
(10, 11, 'first', 'dummy-first'), (20, 11, 'second', 'dummy-second'), (30, 99, 'other', 'dummy-other');

INSERT INTO task_templates (id, public_id, user_id, contact_id, category, title) VALUES
(1, 't_first', 11, 10, 'HOME', 'first'), (2, 't_second', 11, 10, 'HOME', 'second'),
(3, 't_third', 11, 20, 'HOME', 'third'), (4, 't_other', 99, 30, 'HOME', 'other');

INSERT INTO handovers (id, public_id, owner_id, initiated_by, delegation_id, handover_type, situation)
VALUES (1, 'ho_first', 11, 12, 5, 'DELEGATE', 'OTHER');

INSERT INTO handover_recipients (id, handover_id, contact_id, recipient_name, recipient_phone_number)
SELECT id, 1, id, name, phone_number FROM contacts WHERE user_id = 11;

-- 같은 담당자의 업무 두 건도 서로 다른 문자 링크를 사용한다.
INSERT INTO handover_tasks (id, public_id, handover_recipient_id, task_template_id, title, share_until)
SELECT id, CONCAT('ht_', id), contact_id, id, title, UTC_TIMESTAMP(6) + INTERVAL 1 DAY
FROM task_templates WHERE user_id = 11;
