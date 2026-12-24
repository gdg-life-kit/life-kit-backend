DELETE FROM test_keys;
DELETE FROM test_links;
DELETE FROM test_sms;
DELETE FROM task_share_settings;
DELETE FROM task_templates;
DELETE FROM handover_tasks;
DELETE FROM handover_recipients;
DELETE FROM handovers;
DELETE FROM delegations;

INSERT INTO delegations VALUES (5,1,2,'ACTIVE');
INSERT INTO handovers (id,public_id,owner_id,initiated_by,delegation_id,status)
VALUES (1,'ho_A',1,2,5,'ACTIVE'), (2,'ho_B',3,3,NULL,'ACTIVE');
INSERT INTO handover_recipients VALUES (1,1), (2,1), (3,2);
INSERT INTO handover_tasks (id,handover_recipient_id,task_template_id,status,share_until) VALUES
(1,1,11,'PENDING','2027-01-03'), (2,1,12,'ACCEPTED','2027-01-03'),
(3,2,13,'IN_PROGRESS','2027-01-03'), (4,2,14,'COMPLETED','2027-01-03'),
(5,2,15,'REJECTED','2027-01-03'), (6,2,16,'EXPIRED','2026-12-20'),
(7,2,17,'REVOKED','2027-01-03'), (8,3,18,'PENDING','2027-01-03');
UPDATE handover_tasks SET completed_at='2026-12-25' WHERE id=4;
UPDATE handover_tasks SET rejected_at='2026-12-25' WHERE id=5;
UPDATE handover_tasks SET access_revoked_at='2026-12-27' WHERE id IN (6,7);
INSERT INTO task_templates VALUES (11,1,'tk_a'), (12,1,'tk_b'), (13,1,'tk_changed'),
(14,1,'tk_done'), (15,1,'tk_empty'), (16,1,'tk_expired'), (17,3,'tk_other'),
(18,3,'tk_b2'), (19,1,'tk_unused');
INSERT INTO task_share_settings (task_template_id,share_until,expiry_notified_at)
SELECT id,'2027-01-03','2026-12-29' FROM task_templates;
UPDATE task_share_settings SET share_until='2027-01-07' WHERE task_template_id=13;
UPDATE task_share_settings SET share_until=NULL WHERE task_template_id=15;
UPDATE task_share_settings SET share_until='2026-12-20' WHERE task_template_id=16;
INSERT INTO test_links SELECT id,access_revoked_at FROM handover_tasks;
INSERT INTO test_sms SELECT id,CASE WHEN id=1 THEN 'QUEUED' WHEN id=2 THEN 'FAILED' ELSE 'SENT' END,NULL
FROM handover_tasks;
