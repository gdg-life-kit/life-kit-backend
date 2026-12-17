-- LIFE KIT ERD v1.1 | MySQL 8.0.16+ | OpenAPI v0.2.0 검토안
-- 빈 스키마 기준의 설계 문서. 기존 DB에 적용하는 Flyway 변경 스크립트가 아님.
-- A 영역의 공개 ID와 설정 버전은 공동 검토 대상. 상세 기준은 ERD-v1.1.md 참조.

-- PR #19 (742f711)의 Flyway V1~V5 기준. 이후 테이블은 공동 검토안.

-- V1
CREATE TABLE `users` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    public_id VARCHAR(64) NOT NULL,
    name VARCHAR(50) NOT NULL,
    phone_number VARCHAR(20) NOT NULL,
    password_hash VARCHAR(255),
    account_type VARCHAR(20) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    phone_verified_at DATETIME(6),
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_users_public_id (public_id),
    UNIQUE KEY uk_users_phone_number (phone_number)
);

-- V2
CREATE TABLE `phone_verifications` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    challenge_id VARCHAR(64) NOT NULL,
    phone_number VARCHAR(20) NOT NULL,
    purpose VARCHAR(20) NOT NULL,
    code_hash VARCHAR(255),
    attempt_count INT NOT NULL DEFAULT 0,
    send_count INT NOT NULL DEFAULT 1,
    send_window_started_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    verified_at DATETIME(6),
    proof_token_hash VARCHAR(255),
    proof_expires_at DATETIME(6),
    consumed_at DATETIME(6),
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_challenge_id (challenge_id),
    UNIQUE KEY uk_phone_purpose (phone_number, purpose),
    UNIQUE KEY uk_proof_token_hash (proof_token_hash)
);

-- V3
CREATE TABLE `user_consents` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    consent_type VARCHAR(30) NOT NULL,
    policy_version VARCHAR(30) NOT NULL,
    agreed BOOLEAN NOT NULL,
    agreed_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_consent (user_id, consent_type, policy_version),
    CONSTRAINT fk_user_consents_user
        FOREIGN KEY (user_id) REFERENCES users(id)
);

-- V4
CREATE TABLE `revoked_member_sessions` (
    token_id VARCHAR(64) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    revoked_at DATETIME(6) NOT NULL,
    PRIMARY KEY (token_id),
    INDEX idx_revoked_sessions_expires_at (expires_at)
);

-- V5
CREATE TABLE `life_entries` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    public_id VARCHAR(64) NOT NULL,
    owner_id BIGINT NOT NULL,
    category VARCHAR(20) NOT NULL,
    label_ciphertext VARCHAR(512) NOT NULL,
    value_ciphertext TEXT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_life_entries_public_id (public_id),
    INDEX idx_life_entries_owner_id (owner_id),
    CONSTRAINT fk_life_entries_owner
        FOREIGN KEY (owner_id) REFERENCES users(id)
);

-- 연락처와 업무 설정

CREATE TABLE `contacts` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    name VARCHAR(50) NOT NULL,
    phone_number VARCHAR(20) NOT NULL,
    relationship VARCHAR(50) NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE `task_templates` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    public_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id BIGINT NOT NULL,
    contact_id BIGINT NOT NULL,
    category VARCHAR(30) NOT NULL,
    title VARCHAR(100) NOT NULL,
    description TEXT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted_at DATETIME NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_task_templates_public_id (public_id),
    FOREIGN KEY (user_id) REFERENCES users (id),
    FOREIGN KEY (contact_id) REFERENCES contacts (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE `task_share_settings` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    task_template_id BIGINT NOT NULL,
    share_until DATETIME NULL,
    expiry_notified_at DATETIME NULL,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_settings_task (task_template_id),
    KEY ix_expiry (share_until, expiry_notified_at),
    FOREIGN KEY (task_template_id) REFERENCES task_templates (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE `task_share_fields` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    share_setting_id BIGINT NOT NULL,
    life_entry_id BIGINT NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_shared_field (share_setting_id, life_entry_id),
    FOREIGN KEY (share_setting_id) REFERENCES task_share_settings (id),
    FOREIGN KEY (life_entry_id) REFERENCES life_entries (id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE `delegations` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    public_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    owner_id BIGINT NOT NULL,
    delegate_id BIGINT NULL,
    settings_version BIGINT NOT NULL DEFAULT 1,
    invited_phone_number VARCHAR(20) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    requested_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    accepted_at DATETIME NULL,
    revoked_at DATETIME NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_delegations_public_id (public_id),
    KEY ix_delegate_status (delegate_id, status),
    CHECK (settings_version >= 1),
    FOREIGN KEY (owner_id) REFERENCES users (id),
    FOREIGN KEY (delegate_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE `delegation_permissions` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    delegation_id BIGINT NOT NULL,
    task_template_id BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    revoked_at DATETIME NULL,
    PRIMARY KEY (id),
    KEY ix_allowed (delegation_id, revoked_at, task_template_id),
    FOREIGN KEY (delegation_id) REFERENCES delegations (id),
    FOREIGN KEY (task_template_id) REFERENCES task_templates (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 비상 인계와 업무별 공개 항목

CREATE TABLE `handovers` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    public_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    owner_id BIGINT NOT NULL,
    initiated_by BIGINT NOT NULL,
    delegation_id BIGINT NULL,
    handover_type VARCHAR(20) NOT NULL,
    situation VARCHAR(30) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    reason VARCHAR(255) NULL,
    scheduled_at DATETIME NULL,
    started_at DATETIME NULL,
    expected_end_at DATETIME NULL,
    ended_at DATETIME NULL,
    ended_by BIGINT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_handovers_public_id (public_id),
    KEY ix_owner_history (owner_id, status, started_at),
    KEY ix_initiator_history (initiated_by, status, started_at),
    CHECK (status IN ('ACTIVE', 'ENDED')),
    FOREIGN KEY (owner_id) REFERENCES users (id),
    FOREIGN KEY (initiated_by) REFERENCES users (id),
    FOREIGN KEY (delegation_id) REFERENCES delegations (id),
    FOREIGN KEY (ended_by) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE `handover_recipients` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    handover_id BIGINT NOT NULL,
    contact_id BIGINT NOT NULL,
    recipient_name VARCHAR(50) NOT NULL,
    recipient_phone_number VARCHAR(20) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    FOREIGN KEY (handover_id) REFERENCES handovers (id),
    FOREIGN KEY (contact_id) REFERENCES contacts (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE `handover_tasks` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    public_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    handover_recipient_id BIGINT NOT NULL,
    task_template_id BIGINT NOT NULL,
    title VARCHAR(100) NOT NULL,
    description TEXT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    accepted_at DATETIME NULL,
    rejected_at DATETIME NULL,
    completed_at DATETIME NULL,
    rejection_reason VARCHAR(255) NULL,
    share_until DATETIME NOT NULL,
    access_revoked_at DATETIME NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_handover_tasks_public_id (public_id),
    UNIQUE KEY uk_assigned_task (handover_recipient_id, task_template_id),
    KEY ix_task_expiry (status, share_until),
    CHECK (status IN ('PENDING', 'ACCEPTED', 'REJECTED', 'IN_PROGRESS', 'COMPLETED', 'EXPIRED', 'REVOKED')),
    FOREIGN KEY (handover_recipient_id) REFERENCES handover_recipients (id),
    FOREIGN KEY (task_template_id) REFERENCES task_templates (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 원본 삭제 후에도 유지되는 snapshot_uid를 암호화 문맥에 사용한다.
CREATE TABLE `handover_task_fields` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    handover_task_id BIGINT NOT NULL,
    life_entry_id BIGINT NULL,
    snapshot_uid CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    label_ciphertext VARCHAR(512) NOT NULL,
    value_ciphertext TEXT NOT NULL,
    UNIQUE KEY uk_snapshot_uid (snapshot_uid),
    UNIQUE KEY uk_snapshot_entry (handover_task_id, life_entry_id),
    PRIMARY KEY (id),
    FOREIGN KEY (handover_task_id) REFERENCES handover_tasks (id),
    FOREIGN KEY (life_entry_id) REFERENCES life_entries (id) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE `task_progress_logs` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    handover_task_id BIGINT NOT NULL,
    record_type VARCHAR(16) NOT NULL,
    content TEXT NULL,
    previous_status VARCHAR(20) NULL,
    changed_status VARCHAR(20) NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY ix_records (handover_task_id, created_at, id),
    CHECK (record_type = 'COMPLETE' OR (record_type = 'NOTE' AND content IS NOT NULL AND CHAR_LENGTH(TRIM(content)) > 0)),
    FOREIGN KEY (handover_task_id) REFERENCES handover_tasks (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 문자 발송과 접근 기록

CREATE TABLE `task_access_tokens` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    handover_task_id BIGINT NOT NULL,
    token_hash VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    expires_at DATETIME NOT NULL,
    revoked_at DATETIME NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_task_access_tokens_token_hash (token_hash),
    KEY ix_token_expiry (expires_at, revoked_at),
    UNIQUE KEY uk_token_task (id, handover_task_id),
    FOREIGN KEY (handover_task_id) REFERENCES handover_tasks (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE `sms_messages` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    handover_task_id BIGINT NOT NULL,
    message_type VARCHAR(30) NOT NULL,
    recipient_phone_number VARCHAR(20) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'QUEUED',
    provider_message_id VARCHAR(100) NULL,
    retry_count INT NOT NULL DEFAULT 0,
    sent_at DATETIME NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY ix_delivery_queue (status, created_at),
    KEY ix_task_delivery (handover_task_id, id),
    CHECK (status IN ('QUEUED', 'SENT', 'FAILED')),
    FOREIGN KEY (handover_task_id) REFERENCES handover_tasks (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE `access_logs` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    handover_task_id BIGINT NOT NULL,
    access_token_id BIGINT NULL,
    actor_user_id BIGINT NULL,
    action VARCHAR(30) NOT NULL,
    success BOOLEAN NOT NULL,
    accessed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY ix_access_history (handover_task_id, accessed_at),
    FOREIGN KEY (access_token_id, handover_task_id) REFERENCES task_access_tokens (id, handover_task_id),
    FOREIGN KEY (handover_task_id) REFERENCES handover_tasks (id),
    FOREIGN KEY (actor_user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 알림

CREATE TABLE `notification_settings` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    handover_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    expiry_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE `notifications` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    public_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id BIGINT NOT NULL,
    handover_id BIGINT NULL,
    delegation_id BIGINT NULL,
    task_template_id BIGINT NULL,
    notification_type VARCHAR(30) NOT NULL,
    title VARCHAR(100) NOT NULL,
    message VARCHAR(500) NOT NULL,
    is_read BOOLEAN NOT NULL DEFAULT FALSE,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_notifications_public_id (public_id),
    KEY ix_inbox (user_id, created_at, id),
    KEY ix_unread (user_id, is_read),
    FOREIGN KEY (user_id) REFERENCES users (id),
    FOREIGN KEY (handover_id) REFERENCES handovers (id),
    FOREIGN KEY (delegation_id) REFERENCES delegations (id),
    FOREIGN KEY (task_template_id) REFERENCES task_templates (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 멱등성 처리

-- actor_id는 MEMBER의 users.id 또는 TASK_LINK의 task_access_tokens.id.
-- 같은 트랜잭션에서 키를 선점하고 성공 결과 참조를 채운 뒤 커밋한다.
CREATE TABLE `idempotency_keys` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    actor_type VARCHAR(16) NOT NULL,
    actor_id BIGINT NOT NULL,
    request_path VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    idempotency_key CHAR(36) CHARACTER SET ascii NOT NULL,
    request_hash BINARY(32) NOT NULL,
    result_handover_id BIGINT NULL,
    result_progress_log_id BIGINT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_request (actor_type, actor_id, request_path, idempotency_key),
    CHECK (actor_type IN ('MEMBER', 'TASK_LINK')),
    CHECK ((actor_type = 'MEMBER' AND result_progress_log_id IS NULL) OR (actor_type = 'TASK_LINK' AND result_handover_id IS NULL)),
    FOREIGN KEY (result_handover_id) REFERENCES handovers (id),
    FOREIGN KEY (result_progress_log_id) REFERENCES task_progress_logs (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
