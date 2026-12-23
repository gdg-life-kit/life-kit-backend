-- #21 병합 전 문자 발송과 알림 조회가 함께 사용하는 테스트 전용 참조 데이터
CREATE TABLE delegations (id BIGINT PRIMARY KEY, public_id VARCHAR(64), owner_id BIGINT,
    delegate_id BIGINT, status VARCHAR(20));
CREATE TABLE handovers (id BIGINT PRIMARY KEY, public_id VARCHAR(64), owner_id BIGINT,
    initiated_by BIGINT, delegation_id BIGINT, status VARCHAR(20));
CREATE TABLE handover_recipients (id BIGINT PRIMARY KEY, handover_id BIGINT, recipient_phone_number VARCHAR(20));
CREATE TABLE task_templates (id BIGINT PRIMARY KEY, public_id VARCHAR(64), user_id BIGINT);
CREATE TABLE handover_tasks (id BIGINT PRIMARY KEY, handover_recipient_id BIGINT,
    task_template_id BIGINT, status VARCHAR(20), share_until DATETIME(6), access_revoked_at DATETIME(6));

INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at)
VALUES (1, 'u_owner', '소유자', 'dummy-owner', 'GENERAL', NOW(), NOW()),
       (2, 'u_delegate', '대리인', 'dummy-delegate', 'GENERAL', NOW(), NOW());
INSERT INTO delegations VALUES (3, 'dl_test', 1, 2, 'ACTIVE');
INSERT INTO handovers VALUES (4, 'ho_test', 1, 2, 3, 'ACTIVE');
INSERT INTO handover_recipients VALUES (5, 4, 'dummy-recipient');
INSERT INTO task_templates VALUES (6, 'tk_test', 1);
INSERT INTO handover_tasks VALUES (7, 5, 6, 'PENDING', UTC_TIMESTAMP(6) + INTERVAL 1 DAY, NULL);
