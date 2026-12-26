-- 실제 테이블은 Flyway로 만들고, 롤백 검증용 발송·멱등성 대역만 생성한다.
CREATE TABLE test_sms (
    task_id BIGINT PRIMARY KEY, destination VARCHAR(20), status VARCHAR(20),
    FOREIGN KEY (task_id) REFERENCES handover_tasks(id)
);
CREATE TABLE test_keys (
    actor BIGINT, resource_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin, request_key CHAR(36),
    body TEXT, result_id BIGINT, PRIMARY KEY (actor, resource_id, request_key)
);
