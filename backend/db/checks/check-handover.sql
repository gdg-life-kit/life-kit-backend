-- Run with the application DB user on the deployment target after migrations.
-- A missing table or join column must fail the deployment step.
SELECT f.id, f.life_entry_id, h.status
FROM handover_task_fields f
JOIN handover_tasks t ON t.id = f.handover_task_id
JOIN handover_recipients r ON r.id = t.handover_recipient_id
JOIN handovers h ON h.id = r.handover_id
LIMIT 0;
