INSERT INTO delegations (id, public_id, owner_id, delegate_id, delegate_name, status, created_at, updated_at)
VALUES (1, 'dg_work', 11, 12, 'delegate', 'ACTIVE', NOW(), NOW());
INSERT INTO handovers (id, public_id, owner_id, initiated_by, delegation_id, handover_type, situation)
VALUES (1, 'ho_work', 11, 12, 1, 'DELEGATE', 'EMERGENCY');
INSERT INTO handover_recipients (id, handover_id, contact_id, recipient_name, recipient_phone_number)
VALUES (1, 1, 1, 'recipient', 'dummy');
