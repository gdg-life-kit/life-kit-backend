-- #21 및 대리인 연결 테이블이 병합되기 전 일회용 MySQL에서만 사용하는 참조 데이터
CREATE TABLE delegations (id BIGINT PRIMARY KEY, owner_id BIGINT, delegate_id BIGINT, status VARCHAR(20));
CREATE TABLE handovers (id BIGINT PRIMARY KEY, owner_id BIGINT, initiated_by BIGINT,
    delegation_id BIGINT, status VARCHAR(20));
CREATE TABLE handover_recipients (id BIGINT PRIMARY KEY, handover_id BIGINT, recipient_phone_number VARCHAR(20));
CREATE TABLE handover_tasks (id BIGINT PRIMARY KEY, handover_recipient_id BIGINT,
    status VARCHAR(20), share_until DATETIME(6), access_revoked_at DATETIME(6));
INSERT INTO delegations VALUES (1, 11, 12, 'ACTIVE');
INSERT INTO handovers VALUES (1, 11, 12, 1, 'ACTIVE');
INSERT INTO handover_recipients VALUES (1, 1, 'dummy-a'), (3, 1, 'dummy-b'), (4, 1, 'dummy-c'),
    (5, 1, 'dummy-d'), (6, 1, 'dummy-e'), (7, 1, 'dummy-f'), (8, 1, 'dummy-test');
INSERT INTO handover_tasks (id, handover_recipient_id) VALUES
    (1, 1), (2, 1), (3, 3), (4, 4), (5, 5), (6, 6), (7, 7), (8, 8);
