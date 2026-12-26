-- 정식 Flyway 스키마에서 링크별 요청을 검증할 가상 인계 데이터만 준비한다.
INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at)
VALUES (11, 'user_a', '소유자', 'dummy-a', 'GENERAL', NOW(), NOW()),
       (12, 'user_b', '대리인', 'dummy-b', 'GENERAL', NOW(), NOW());
INSERT INTO delegations (id, public_id, owner_id, delegate_id, delegate_name, status, created_at, updated_at)
VALUES (1, 'dl_a', 11, 12, '대리인', 'ACTIVE', NOW(), NOW());
INSERT INTO contacts (id, user_id, name, phone_number) VALUES (1, 11, '담당자', 'dummy');
INSERT INTO handovers (id, public_id, owner_id, initiated_by, delegation_id, handover_type, situation)
VALUES (1, 'ho_a', 11, 12, 1, 'DELEGATE', 'OTHER');
INSERT INTO handover_recipients (id, handover_id, contact_id, recipient_name, recipient_phone_number)
VALUES (1, 1, 1, '담당자', 'dummy');
