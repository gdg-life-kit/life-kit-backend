-- V1~V18은 Flyway로 구성하며 롤백 검증에 필요한 대역만 만든다.
CREATE TABLE test_keys (
    actor BIGINT, resource VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin, request_key CHAR(36),
    result_id BIGINT, PRIMARY KEY (actor,resource,request_key)
);
CREATE TABLE test_links (task_id BIGINT PRIMARY KEY, revoked_at DATETIME(6));
CREATE TABLE test_sms (task_id BIGINT PRIMARY KEY, status VARCHAR(20), stopped_at DATETIME(6));
