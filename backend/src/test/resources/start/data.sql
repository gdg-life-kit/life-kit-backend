DELETE FROM test_keys;
DELETE FROM test_sms;
DELETE FROM handover_task_fields;
DELETE FROM handover_tasks;
DELETE FROM handover_recipients;
DELETE FROM handovers;
DELETE FROM task_share_fields;
DELETE FROM task_share_settings;
DELETE FROM life_entries;
DELETE FROM delegation_permissions;
DELETE FROM task_templates;
DELETE FROM contacts;
DELETE FROM delegations;

INSERT INTO delegations VALUES (10, 'dl_A', 1, 2, 'ACTIVE', 3), (11, 'dl_B', 1, 3, 'ACTIVE', 3);
INSERT INTO contacts VALUES (20, 1, 'nameA', 'dummyA'), (21, 1, 'nameB', 'dummyB');
INSERT INTO task_templates VALUES
    (31, 'tk_31', 1, 20, 'one', 'internal', NULL),
    (32, 'tk_32', 1, 20, 'two', NULL, NULL),
    (33, 'tk_33', 1, 21, 'three', NULL, NULL);
INSERT INTO delegation_permissions VALUES (10,31,NULL), (10,32,NULL), (10,33,NULL), (11,31,NULL);
INSERT INTO task_share_settings VALUES
    (41,31,'2027-01-01 15:00:00'), (42,32,'2027-01-02 15:00:00'), (43,33,'2027-01-03 15:00:00');
INSERT INTO life_entries VALUES (51,1,'le_A','sourceLabel','sourceValue'), (52,1,'le_B','unused','unused');
INSERT INTO task_share_fields VALUES (41,51), (42,51);
