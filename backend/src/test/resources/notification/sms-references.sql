INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at)
VALUES (1, 'u_owner', '소유자', 'dummy-owner', 'GENERAL', NOW(), NOW()),
       (2, 'u_delegate', '대리인', 'dummy-delegate', 'GENERAL', NOW(), NOW());
INSERT INTO delegations (id, public_id, owner_id, delegate_id, delegate_name, status, created_at, updated_at)
VALUES (3, 'dl_test', 1, 2, 'delegate', 'ACTIVE', NOW(), NOW());
INSERT INTO handovers (id, public_id, owner_id, initiated_by, delegation_id, handover_type, situation)
VALUES (4, 'ho_test', 1, 2, 3, 'DELEGATE', 'EMERGENCY');
INSERT INTO contacts (id, user_id, name, phone_number) VALUES (1, 1, '담당자', 'dummy-recipient');
INSERT INTO handover_recipients (id, handover_id, contact_id, recipient_name, recipient_phone_number)
VALUES (5, 4, 1, '담당자', 'dummy-recipient');
INSERT INTO task_templates (id, public_id, user_id, contact_id, category, title)
VALUES (6, 'tk_test', 1, 1, 'HOME', '업무');
INSERT INTO handover_tasks (id, public_id, handover_recipient_id, task_template_id, title, status, share_until)
VALUES (7, 'ht_test', 5, 6, '업무', 'PENDING', UTC_TIMESTAMP(6) + INTERVAL 1 DAY);
