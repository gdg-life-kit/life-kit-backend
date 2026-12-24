-- #27의 실패 알림 조회와 외래 키에 필요한 참조만 문자 서비스 테스트에 추가한다.
INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at)
VALUES (11, 'u_owner', '소유자', 'dummy-owner', 'GENERAL', NOW(), NOW());

CREATE TABLE task_templates (id BIGINT PRIMARY KEY, public_id VARCHAR(64), user_id BIGINT);
ALTER TABLE handover_tasks ADD task_template_id BIGINT;
INSERT INTO task_templates (id, public_id, user_id)
SELECT id + 100, CONCAT('tk_', id), 11 FROM handover_tasks;
UPDATE handover_tasks SET task_template_id = id + 100;
