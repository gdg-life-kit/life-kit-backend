-- Flyway가 생성한 테이블에 참조 데이터만 등록한다.
INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at) VALUES
    (1, 'user_a', '소유자A', 'dummy-a', 'GENERAL', NOW(), NOW()),
    (2, 'user_b', '소유자B', 'dummy-b', 'GENERAL', NOW(), NOW()),
    (3, 'user_c', '소유자C', 'dummy-c', 'GENERAL', NOW(), NOW()),
    (4, 'user_d', '소유자D', 'dummy-d', 'GENERAL', NOW(), NOW()),
    (5, 'user_e', '소유자E', 'dummy-e', 'GENERAL', NOW(), NOW());
INSERT INTO contacts (id, user_id, name, phone_number) VALUES
    (1,1,'담당A','dummy-phone'), (2,1,'담당B','dummy-b'), (3,3,'담당C','dummy-c');
INSERT INTO task_templates (id, public_id, user_id, contact_id, category, title) VALUES
    (11,'tk_a',1,1,'HOME','업무A'), (12,'tk_b',1,1,'HOME','업무B'),
    (13,'tk_c',1,2,'HOME','업무C'), (14,'tk_d',3,3,'HOME','업무D');
