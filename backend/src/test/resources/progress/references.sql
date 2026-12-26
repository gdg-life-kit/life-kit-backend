CREATE TABLE test_keys (
    token_id BIGINT NOT NULL, request_key CHAR(36) NOT NULL, body_hash BINARY(32) NOT NULL,
    record_id BIGINT, PRIMARY KEY (token_id, request_key)
);
