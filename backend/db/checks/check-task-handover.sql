-- Run with the application account against the target schema after #21 migrations.
-- Fail the deployment on SQL errors. No handover data is required or returned.
SELECT ht.id
FROM handover_tasks ht
JOIN handover_recipients hr ON ht.handover_recipient_id = hr.id
JOIN handovers h ON hr.handover_id = h.id
WHERE ht.task_template_id = 0 AND h.status = 'ACTIVE'
LIMIT 0 FOR UPDATE;
