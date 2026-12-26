ALTER TABLE phone_verifications
    ADD COLUMN account_user_id BIGINT NULL,
    ADD INDEX idx_verification_account (account_user_id);
