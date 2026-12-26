DELETE FROM test_keys;
DELETE FROM test_links;
DELETE FROM test_sms;
DELETE FROM handover_tasks;
DELETE FROM handover_recipients;
DELETE FROM handovers;
DELETE FROM task_share_settings;
DELETE FROM task_templates;
DELETE FROM contacts;
DELETE FROM delegations;
DELETE FROM users;

INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at) VALUES
(1,'user_a','소유자','dummy-a','GENERAL',NOW(),NOW()),
(2,'user_b','대리인','dummy-b','GENERAL',NOW(),NOW()),
(3,'user_c','회원','dummy-c','GENERAL',NOW(),NOW()),
(4,'user_d','다른 회원','dummy-d','GENERAL',NOW(),NOW());
INSERT INTO delegations (id, public_id, owner_id, delegate_id, delegate_name, status, created_at, updated_at)
VALUES (5,'dl_5',1,2,'대리인','ACTIVE',NOW(),NOW());
INSERT INTO contacts (id,user_id,name,phone_number) VALUES (1,1,'A','dummy1'),(2,1,'B','dummy2'),(3,3,'C','dummy3');
INSERT INTO task_templates (id,user_id,public_id,contact_id,title,category) VALUES
(11,1,'tk_a',1,'A','HOME'), (12,1,'tk_b',1,'B','HOME'), (13,1,'tk_changed',2,'C','HOME'),
(14,1,'tk_done',2,'D','HOME'), (15,1,'tk_empty',2,'E','HOME'), (16,1,'tk_expired',2,'F','HOME'),
(17,3,'tk_other',3,'G','HOME'), (18,3,'tk_b2',3,'H','HOME'), (19,1,'tk_unused',1,'I','HOME');
INSERT INTO handovers (id,public_id,owner_id,initiated_by,delegation_id,status,handover_type,situation)
VALUES (1,'ho_A',1,2,5,'ACTIVE','DELEGATE','EMERGENCY'), (2,'ho_B',3,3,NULL,'ACTIVE','SELF','EMERGENCY');
INSERT INTO handover_recipients (id,handover_id,contact_id,recipient_name,recipient_phone_number)
VALUES (1,1,1,'A','dummy1'), (2,1,2,'B','dummy2'), (3,2,3,'C','dummy3');
INSERT INTO handover_tasks (id,handover_recipient_id,task_template_id,status,share_until,public_id,title) VALUES
(1,1,11,'PENDING','2027-01-03','rq_1','업무1'), (2,1,12,'ACCEPTED','2027-01-03','rq_2','업무2'),
(3,2,13,'IN_PROGRESS','2027-01-03','rq_3','업무3'), (4,2,14,'COMPLETED','2027-01-03','rq_4','업무4'),
(5,2,15,'REJECTED','2027-01-03','rq_5','업무5'), (6,2,16,'EXPIRED','2026-12-20','rq_6','업무6'),
(7,2,17,'REVOKED','2027-01-03','rq_7','업무7'), (8,3,18,'PENDING','2027-01-03','rq_8','업무8');
UPDATE handover_tasks SET completed_at='2026-12-25' WHERE id=4;
UPDATE handover_tasks SET rejected_at='2026-12-25' WHERE id=5;
UPDATE handover_tasks SET access_revoked_at='2026-12-27' WHERE id IN (6,7);
INSERT INTO task_share_settings (task_template_id,share_until,expiry_notified_at,updated_at)
SELECT id,'2027-01-03','2026-12-29','2026-12-29' FROM task_templates;
UPDATE task_share_settings SET share_until='2027-01-07' WHERE task_template_id=13;
UPDATE task_share_settings SET share_until=NULL WHERE task_template_id=15;
UPDATE task_share_settings SET share_until='2026-12-20' WHERE task_template_id=16;
INSERT INTO test_links SELECT id,access_revoked_at FROM handover_tasks;
INSERT INTO test_sms SELECT id,CASE WHEN id=1 THEN 'QUEUED' WHEN id=2 THEN 'FAILED' ELSE 'SENT' END,NULL
FROM handover_tasks;
