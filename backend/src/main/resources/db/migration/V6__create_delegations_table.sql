CREATE TABLE delegations (
                             id BIGINT NOT NULL AUTO_INCREMENT,
                             public_id VARCHAR(64) NOT NULL,
                             owner_id BIGINT NOT NULL,
                             delegate_id BIGINT NOT NULL,
                             status VARCHAR(20) NOT NULL,
                             settings_version BIGINT NOT NULL DEFAULT 1,
                             created_at DATETIME(6) NOT NULL,
                             updated_at DATETIME(6) NOT NULL,

                             active_owner_id BIGINT GENERATED ALWAYS AS (
                                 CASE
                                     WHEN status IN ('PENDING', 'ACTIVE')
                                         THEN owner_id
                                     ELSE NULL
                                     END
                                 ) STORED,

                             PRIMARY KEY (id),

                             UNIQUE KEY uk_delegations_public_id (public_id),

                             UNIQUE KEY uk_delegations_active_owner (active_owner_id),

                             INDEX idx_delegations_owner (owner_id),

                             INDEX idx_delegations_delegate (delegate_id),

                             CONSTRAINT fk_delegations_owner
                                 FOREIGN KEY (owner_id) REFERENCES users(id),

                             CONSTRAINT fk_delegations_delegate
                                 FOREIGN KEY (delegate_id) REFERENCES users(id),

                             CONSTRAINT chk_delegations_distinct_users
                                 CHECK (owner_id <> delegate_id),

                             CONSTRAINT chk_delegations_status
                                 CHECK (status IN ('PENDING', 'ACTIVE', 'REJECTED', 'REVOKED'))
);
