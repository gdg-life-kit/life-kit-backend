-- V11 인계와 V12 토큰을 생성하기 전에 실제 FK 대상부터 준비한다.
INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at) VALUES
(11, 'u_owner', '소유자', 'dummy-a', 'GENERAL', NOW(), NOW()),
(12, 'u_delegate', 'delegate', 'dummy-delegate', 'GENERAL', NOW(), NOW()),
(99, 'u_other', 'other', 'dummy-other', 'GENERAL', NOW(), NOW());
INSERT INTO contacts (id, user_id, name, phone_number) VALUES (1, 11, 'recipient', 'dummy');
INSERT INTO task_templates (id, public_id, user_id, contact_id, category, title) VALUES
(1, 'tk_a', 11, 1, 'HOME', 'first'), (2, 'tk_b', 11, 1, 'HOME', 'second');
INSERT INTO delegations (id, public_id, owner_id, delegate_id, delegate_name, status, created_at, updated_at)
VALUES (1, 'dg_link', 11, 12, 'delegate', 'ACTIVE', NOW(), NOW());
INSERT INTO handovers (id, public_id, owner_id, initiated_by, delegation_id, handover_type, situation)
VALUES (1, 'ho_link', 11, 12, 1, 'DELEGATE', 'EMERGENCY');
INSERT INTO handover_recipients (id, handover_id, contact_id, recipient_name, recipient_phone_number)
VALUES (1, 1, 1, 'recipient', 'dummy');
