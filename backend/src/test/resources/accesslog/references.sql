-- V11 인계와 V12 토큰을 생성하기 전에 실제 FK 대상부터 준비한다.
INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at) VALUES
(11, 'u_owner', 'owner', 'dummy-owner', 'GENERAL', NOW(), NOW()),
(12, 'u_delegate', 'delegate', 'dummy-delegate', 'GENERAL', NOW(), NOW()),
(99, 'u_other', 'other', 'dummy-other', 'GENERAL', NOW(), NOW());
INSERT INTO contacts (id, user_id, name, phone_number) VALUES (1, 11, 'recipient', 'dummy');
INSERT INTO task_templates (id, public_id, user_id, contact_id, category, title) VALUES
(1, 'tk_a', 11, 1, 'HOME', 'first'), (2, 'tk_b', 11, 1, 'HOME', 'second');
