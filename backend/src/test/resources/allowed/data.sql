DELETE FROM delegation_permissions;
DELETE FROM task_share_settings;
DELETE FROM task_templates;
DELETE FROM contacts;
DELETE FROM delegations;

INSERT INTO delegations (id, public_id, owner_id, delegate_id, status, settings_version, delegate_name, created_at, updated_at) VALUES
(10,'dl_A',1,2,'ACTIVE',3,'대리인',NOW(),NOW()), (20,'dl_B',3,2,'ACTIVE',7,'대리인',NOW(),NOW()),
(30,'dl_old',1,2,'REVOKED',2,'대리인',NOW(),NOW()), (40,'dl_C',2,4,'ACTIVE',1,'대리인',NOW(),NOW());
INSERT INTO contacts (id, user_id, name, phone_number) VALUES (1,1,'담당A','dummy-A'), (2,1,'담당B','dummy-B'), (3,3,'담당C','dummy-C');
INSERT INTO task_templates (id, public_id, user_id, contact_id, title, deleted_at, category) VALUES
(12,'tk_b',1,1,'업무B',NULL,'HOME'), (11,'tk_a',1,1,'업무A',NULL,'HOME'), (13,'tk_c',1,2,'업무C',NULL,'HOME'),
(14,'tk_other',3,3,'다른 소유자',NULL,'HOME'), (15,'tk_contact',1,3,'다른 연락처',NULL,'HOME'),
(16,'tk_missing',1,1,'설정 누락',NULL,'HOME'), (17,'tk_old',1,1,'이전 연결',NULL,'HOME'),
(18,'tk_denied',1,1,'미허용',NULL,'HOME'), (19,'tk_removed',1,1,'권한 회수',NULL,'HOME');
INSERT INTO task_share_settings (task_template_id, share_until) SELECT id,'2027-01-31 15:00:00' FROM task_templates WHERE id<>16;
INSERT INTO delegation_permissions (id, delegation_id, task_template_id, revoked_at) VALUES
(1,10,11,NULL), (2,10,12,NULL), (3,10,13,NULL), (4,10,11,NULL), (5,10,12,'2026-12-01'),
(6,20,14,NULL), (7,10,14,NULL), (8,10,15,NULL), (9,10,16,NULL), (10,30,17,NULL), (11,10,19,'2026-12-01');
