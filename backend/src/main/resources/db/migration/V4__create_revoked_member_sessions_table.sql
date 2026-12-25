CREATE TABLE revoked_member_sessions (
                                         token_id VARCHAR(64) NOT NULL,
                                         expires_at DATETIME(6) NOT NULL,
                                         revoked_at DATETIME(6) NOT NULL,

                                         PRIMARY KEY (token_id),
                                         INDEX idx_revoked_sessions_expires_at (expires_at)
);
