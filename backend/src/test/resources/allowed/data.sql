DELETE FROM delegation_permissions;
DELETE FROM task_share_settings;
DELETE FROM task_templates;
DELETE FROM contacts;
DELETE FROM delegations;

INSERT INTO delegations VALUES
(10,'dl_A',1,2,'ACTIVE',3), (20,'dl_B',3,2,'ACTIVE',7),
(30,'dl_old',1,2,'REVOKED',2), (40,'dl_C',2,4,'ACTIVE',1);
INSERT INTO contacts VALUES (1,1,'담당A'), (2,1,'담당B'), (3,3,'담당C');
INSERT INTO task_templates VALUES
(12,'tk_b',1,1,'업무B',NULL), (11,'tk_a',1,1,'업무A',NULL), (13,'tk_c',1,2,'업무C',NULL),
(14,'tk_other',3,3,'다른 소유자',NULL), (15,'tk_contact',1,3,'다른 연락처',NULL),
(16,'tk_missing',1,1,'설정 누락',NULL), (17,'tk_old',1,1,'이전 연결',NULL),
(18,'tk_denied',1,1,'미허용',NULL), (19,'tk_removed',1,1,'권한 회수',NULL);
INSERT INTO task_share_settings SELECT id,'2027-01-31 15:00:00' FROM task_templates WHERE id<>16;
INSERT INTO delegation_permissions VALUES
(1,10,11,NULL), (2,10,12,NULL), (3,10,13,NULL), (4,10,11,NULL), (5,10,12,'2026-12-01'),
(6,20,14,NULL), (7,10,14,NULL), (8,10,15,NULL), (9,10,16,NULL), (10,30,17,NULL), (11,10,19,'2026-12-01');
