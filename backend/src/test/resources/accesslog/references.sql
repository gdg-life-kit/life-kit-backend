-- #21, #29가 합쳐지기 전 테스트 전용 최소 참조 스키마. users는 실제 V1을 사용한다.
CREATE TABLE delegations (
    id BIGINT PRIMARY KEY, owner_id BIGINT NOT NULL, delegate_id BIGINT NOT NULL, status VARCHAR(20) NOT NULL
);
CREATE TABLE handovers (
    id BIGINT PRIMARY KEY, status VARCHAR(20) NOT NULL, owner_id BIGINT NOT NULL,
    initiated_by BIGINT NOT NULL, delegation_id BIGINT
);
CREATE TABLE handover_recipients (id BIGINT PRIMARY KEY, handover_id BIGINT NOT NULL);
CREATE TABLE handover_tasks (
    id BIGINT PRIMARY KEY,
    handover_recipient_id BIGINT NOT NULL,
    status VARCHAR(20) NOT NULL,
    share_until DATETIME(6) NOT NULL,
    access_revoked_at DATETIME(6)
);
CREATE TABLE task_access_tokens (
    id BIGINT PRIMARY KEY,
    handover_task_id BIGINT NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    revoked_at DATETIME(6),
    UNIQUE KEY uk_token_task (id, handover_task_id)
);
