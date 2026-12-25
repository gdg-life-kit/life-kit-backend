-- #44: #21 업무와 #29 토큰 마이그레이션 적용 후 Flyway 버전을 배정한다.
CREATE TABLE access_logs (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    handover_task_id BIGINT NOT NULL,
    access_token_id BIGINT NULL,
    actor_user_id BIGINT NULL,
    action VARCHAR(30) NOT NULL,
    success BOOLEAN NOT NULL,
    accessed_at DATETIME(6) NOT NULL,
    KEY ix_access_history (handover_task_id, accessed_at, id),
    -- LINK-03은 회원 세션이 아니라 해당 업무의 문자 토큰으로만 열람한다.
    CHECK (action <> 'READ_SHARED_INFO' OR (access_token_id IS NOT NULL AND actor_user_id IS NULL)),
    FOREIGN KEY (access_token_id, handover_task_id) REFERENCES task_access_tokens (id, handover_task_id),
    FOREIGN KEY (handover_task_id) REFERENCES handover_tasks (id),
    FOREIGN KEY (actor_user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
