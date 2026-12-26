CREATE TABLE phone_verifications (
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
