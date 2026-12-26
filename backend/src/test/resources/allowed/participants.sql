-- Flyway가 생성한 테이블에 FK 대상 회원만 먼저 등록한다.
INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at) VALUES
    (1, 'user_a', '소유자A', 'dummy-a', 'GENERAL', NOW(), NOW()),
    (2, 'user_b', '소유자B', 'dummy-b', 'GENERAL', NOW(), NOW()),
    (3, 'user_c', '소유자C', 'dummy-c', 'GENERAL', NOW(), NOW()),
    (4, 'user_d', '소유자D', 'dummy-d', 'GENERAL', NOW(), NOW()),
    (5, 'user_e', '소유자E', 'dummy-e', 'GENERAL', NOW(), NOW());
