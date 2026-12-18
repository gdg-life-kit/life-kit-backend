-- #21: 외부 참조 테이블 병합 후 버전을 배정하여 Flyway db/migration으로 이동한다.
-- 선행 테이블: users, delegations, contacts, task_templates, life_entries
CREATE TABLE `handovers` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    public_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    owner_id BIGINT NOT NULL,
    initiated_by BIGINT NOT NULL,
    delegation_id BIGINT NULL,
    handover_type VARCHAR(20) NOT NULL,
    situation VARCHAR(30) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    -- HAND-02의 동시 요청에도 소유자별 진행 중인 인계를 한 건으로 제한한다.
    active_owner_id BIGINT GENERATED ALWAYS AS (CASE WHEN status = 'ACTIVE' THEN owner_id END) STORED,
    reason VARCHAR(255) NULL,
    scheduled_at DATETIME(6) NULL,
    started_at DATETIME(6) NULL,
    expected_end_at DATETIME(6) NULL,
    ended_at DATETIME(6) NULL,
    ended_by BIGINT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_handovers_public_id (public_id),
    UNIQUE KEY uk_handovers_active_owner (active_owner_id),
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
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    FOREIGN KEY (handover_id) REFERENCES handovers (id),
    FOREIGN KEY (contact_id) REFERENCES contacts (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE `handover_tasks` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    version BIGINT NOT NULL DEFAULT 0,
    public_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    handover_recipient_id BIGINT NOT NULL,
    task_template_id BIGINT NOT NULL,
    title VARCHAR(100) NOT NULL,
    description TEXT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    accepted_at DATETIME(6) NULL,
    rejected_at DATETIME(6) NULL,
    completed_at DATETIME(6) NULL,
    rejection_reason VARCHAR(255) NULL,
    share_until DATETIME(6) NOT NULL,
    access_revoked_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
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
    previous_status VARCHAR(20) NOT NULL,
    changed_status VARCHAR(20) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    KEY ix_records (handover_task_id, created_at, id),
    CHECK (record_type = 'COMPLETE' OR (record_type = 'NOTE' AND content IS NOT NULL AND CHAR_LENGTH(TRIM(content)) > 0)),
    FOREIGN KEY (handover_task_id) REFERENCES handover_tasks (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
