-- #46의 공용 링크 테스트 스키마에 #27 알림과 #50 공유 사본 조회용 참조만 추가한다.
ALTER TABLE delegations ADD public_id VARCHAR(64) DEFAULT 'dl_example';
ALTER TABLE handovers ADD public_id VARCHAR(64) DEFAULT 'ho_example';
CREATE TABLE task_templates (id BIGINT PRIMARY KEY, public_id VARCHAR(64) NOT NULL);
INSERT INTO task_templates VALUES (1, 'tk_1'), (2, 'tk_2');
ALTER TABLE handover_tasks ADD task_template_id BIGINT NOT NULL;
CREATE TABLE handover_task_fields (
    id BIGINT PRIMARY KEY, handover_task_id BIGINT NOT NULL, snapshot_uid CHAR(36) UNIQUE,
    label_ciphertext VARCHAR(512), value_ciphertext TEXT
);
