INSERT INTO delegations (id, public_id, owner_id, delegate_id, delegate_name, status, responded_at, created_at, updated_at)
VALUES (3, 'd_first', 1, 2, 'delegate', 'ACTIVE', NOW(), NOW(), NOW()),
       (9, 'd_other', 8, 1, 'owner', 'ACTIVE', NOW(), NOW(), NOW());

INSERT INTO contacts (id, user_id, name, phone_number)
VALUES (4, 1, 'first', 'dummy-first'), (10, 1, 'second', 'dummy-second');

INSERT INTO task_templates (id, public_id, user_id, contact_id, category, title)
VALUES (5, 't_first', 1, 4, 'HOME', 'first'), (6, 't_second', 1, 4, 'OTHER', 'second');

INSERT INTO life_entries (id, public_id, owner_id, category, label_ciphertext, value_ciphertext, created_at, updated_at)
VALUES (7, 'le_first', 1, 'HOME', 'source-label', 'source-value', NOW(), NOW());

INSERT INTO delegation_permissions (delegation_id, task_template_id) VALUES (3, 5), (3, 6);
INSERT INTO task_share_settings (id, task_template_id, share_until) VALUES (11, 5, '2026-12-19 01:00:00');
INSERT INTO task_share_fields (share_setting_id, life_entry_id) VALUES (11, 7);
