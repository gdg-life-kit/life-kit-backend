CREATE TABLE users (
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
