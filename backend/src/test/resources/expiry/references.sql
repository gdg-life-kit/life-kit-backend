-- Flyway가 생성한 테이블에 인계와 업무가 참조할 가상 회원·담당자만 준비한다.
INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at)
VALUES (1, 'u_a', '회원A', 'dummy-a', 'GENERAL', NOW(), NOW()),
       (2, 'u_b', '회원B', 'dummy-b', 'GENERAL', NOW(), NOW());
INSERT INTO contacts (id, user_id, name, phone_number)
VALUES (1, 1, '담당자', 'dummy'), (2, 2, '담당자', 'dummy-b');
INSERT INTO handovers (id, public_id, owner_id, initiated_by, handover_type, situation)
VALUES (1, 'ho_a', 1, 1, 'SELF', 'OTHER');
INSERT INTO handover_recipients (id, handover_id, contact_id, recipient_name, recipient_phone_number)
VALUES (1, 1, 1, '담당자', 'dummy');
