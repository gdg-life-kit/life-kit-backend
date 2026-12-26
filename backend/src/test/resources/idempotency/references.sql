-- Flyway V1~V18의 실제 외래 키를 따라 두 소유자의 인계와 업무를 분리한다.
INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at) VALUES
(1, 'u_delegate', 'delegate', 'dummy-d', 'GENERAL', NOW(), NOW()),
(10, 'u_owner', 'owner', 'dummy-a', 'GENERAL', NOW(), NOW()),
(20, 'u_other', 'other', 'dummy-b', 'GENERAL', NOW(), NOW());
INSERT INTO delegations (id, public_id, owner_id, delegate_id, delegate_name, status, created_at, updated_at)
VALUES (1, 'dl_a', 10, 1, 'delegate', 'ACTIVE', NOW(), NOW());
INSERT INTO contacts (id, user_id, name, phone_number) VALUES
(1, 10, 'first', 'dummy-first'), (2, 20, 'second', 'dummy-second');
INSERT INTO task_templates (id, public_id, user_id, contact_id, category, title) VALUES
(1, 'tk_a', 10, 1, 'HOME', 'first'), (2, 'tk_b', 20, 2, 'HOME', 'second');
INSERT INTO handovers (id, public_id, owner_id, initiated_by, delegation_id, handover_type, situation, status, ended_by) VALUES
(1, 'ho_a', 10, 1, 1, 'DELEGATE', 'OTHER', 'ENDED', 1),
(2, 'ho_b', 10, 1, 1, 'DELEGATE', 'OTHER', 'ACTIVE', NULL),
(3, 'ho_c', 20, 20, NULL, 'SELF', 'OTHER', 'ACTIVE', NULL);
INSERT INTO handover_recipients (id, handover_id, contact_id, recipient_name, recipient_phone_number) VALUES
(1, 2, 1, 'first', 'dummy-first'), (2, 3, 2, 'second', 'dummy-second');
INSERT INTO handover_tasks (id, public_id, handover_recipient_id, task_template_id, title, status, share_until) VALUES
(1, 'ht_a', 1, 1, 'first', 'ACCEPTED', '2099-01-01'), (2, 'ht_b', 2, 2, 'second', 'ACCEPTED', '2099-01-01');
-- 보존 기간 경계 테스트에서 만료 시각을 변경해도 생성 시각보다 늦어야 한다.
INSERT INTO task_access_tokens (id, handover_task_id, token_hash, created_at, expires_at) VALUES
(1, 1, SHA2(UUID(), 256), '2026-01-01', '2099-01-01'), (2, 2, SHA2(UUID(), 256), '2026-01-01', '2099-01-01');
INSERT INTO task_progress_logs (id, handover_task_id, record_type, content, previous_status, changed_status) VALUES
(4, 1, 'NOTE', 'first', 'ACCEPTED', 'IN_PROGRESS'), (5, 2, 'NOTE', 'second', 'ACCEPTED', 'IN_PROGRESS');
