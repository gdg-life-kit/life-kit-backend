-- #27: 선행 테이블 병합 후 외래 키와 Flyway 버전을 확정한다.
CREATE TABLE notifications (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    public_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id BIGINT NOT NULL,
    event_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    handover_id BIGINT NULL,
    delegation_id BIGINT NULL,
    task_template_id BIGINT NULL,
    notification_type VARCHAR(30) NOT NULL,
    title VARCHAR(100) NOT NULL,
    message VARCHAR(200) NOT NULL,
    is_read BOOLEAN NOT NULL DEFAULT FALSE,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_notifications_public_id (public_id),
    UNIQUE KEY uk_notification_event (user_id, notification_type, event_key),
    CHECK (notification_type <> 'TASK_REJECTED' OR handover_id IS NOT NULL),
    CHECK (notification_type <> 'EXPIRING_SOON' OR task_template_id IS NOT NULL),
    KEY ix_inbox (user_id, created_at, id),
    KEY ix_unread (user_id, is_read),
    CHECK (notification_type NOT IN ('DELEGATION_INVITED', 'DELEGATION_ACCEPTED', 'DELEGATION_REJECTED')
           OR delegation_id IS NOT NULL),
    FOREIGN KEY (user_id) REFERENCES users (id),
    FOREIGN KEY (handover_id) REFERENCES handovers (id),
    FOREIGN KEY (delegation_id) REFERENCES delegations (id),
    FOREIGN KEY (task_template_id) REFERENCES task_templates (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
