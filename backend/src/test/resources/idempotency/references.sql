-- #21, #29 병합 전 Testcontainers 전용 참조 테이블
CREATE TABLE delegations (id BIGINT PRIMARY KEY, public_id VARCHAR(64), owner_id BIGINT,
    delegate_id BIGINT, status VARCHAR(20));
CREATE TABLE handovers (id BIGINT PRIMARY KEY, public_id VARCHAR(64), owner_id BIGINT, initiated_by BIGINT,
    delegation_id BIGINT, status VARCHAR(20), ended_by BIGINT);
CREATE TABLE handover_recipients (id BIGINT PRIMARY KEY, handover_id BIGINT);
CREATE TABLE handover_tasks (id BIGINT PRIMARY KEY, handover_recipient_id BIGINT, status VARCHAR(20),
    share_until DATETIME(6), access_revoked_at DATETIME(6));
CREATE TABLE task_access_tokens (id BIGINT PRIMARY KEY, handover_task_id BIGINT,
    expires_at DATETIME(6), revoked_at DATETIME(6));
CREATE TABLE task_progress_logs (id BIGINT PRIMARY KEY, handover_task_id BIGINT);
CREATE TABLE test_reservations (id BIGINT PRIMARY KEY);
INSERT INTO delegations VALUES (1, 'dl_a', 10, 1, 'ACTIVE');
INSERT INTO handovers VALUES (1, 'ho_a', 10, 1, 1, 'ENDED', 1),
    (2, 'ho_b', 10, 1, 1, 'ACTIVE', NULL), (3, 'ho_c', 20, 20, NULL, 'ACTIVE', NULL);
INSERT INTO handover_recipients VALUES (1, 2), (2, 3);
INSERT INTO handover_tasks VALUES (1, 1, 'ACCEPTED', '2099-01-01', NULL), (2, 2, 'ACCEPTED', '2099-01-01', NULL);
INSERT INTO task_access_tokens VALUES (1, 1, '2099-01-01', NULL), (2, 2, '2099-01-01', NULL);
INSERT INTO task_progress_logs VALUES (4, 1), (5, 2);
