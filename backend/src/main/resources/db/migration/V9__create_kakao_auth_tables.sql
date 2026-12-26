CREATE TABLE kakao_accounts (
                                id BIGINT NOT NULL AUTO_INCREMENT,
                                user_id BIGINT NOT NULL,
                                kakao_user_id BIGINT NOT NULL,
                                created_at DATETIME(6) NOT NULL,

                                PRIMARY KEY (id),

                                UNIQUE KEY uk_kakao_accounts_user (user_id),

                                UNIQUE KEY uk_kakao_accounts_kakao_user (kakao_user_id),

                                CONSTRAINT fk_kakao_accounts_user
                                    FOREIGN KEY (user_id) REFERENCES users(id)
);


CREATE TABLE kakao_auth_flows (
                                  id BIGINT NOT NULL AUTO_INCREMENT,
                                  cookie_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
                                  state_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
                                  created_at DATETIME(6) NOT NULL,
                                  expires_at DATETIME(6) NOT NULL,
                                  consumed_at DATETIME(6) NULL,

                                  PRIMARY KEY (id),

                                  UNIQUE KEY uk_kakao_auth_flows_cookie (cookie_hash),

                                  UNIQUE KEY uk_kakao_auth_flows_state (state_hash),

                                  INDEX idx_kakao_auth_flows_expires (expires_at),

                                  CONSTRAINT chk_kakao_auth_flows_expiry
                                      CHECK (expires_at > created_at)
);


CREATE TABLE kakao_signup_tokens (
                                     id BIGINT NOT NULL AUTO_INCREMENT,
                                     token_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
                                     kakao_user_id BIGINT NOT NULL,
                                     created_at DATETIME(6) NOT NULL,
                                     expires_at DATETIME(6) NOT NULL,
                                     consumed_at DATETIME(6) NULL,

                                     PRIMARY KEY (id),

                                     UNIQUE KEY uk_kakao_signup_tokens_hash (token_hash),

                                     INDEX idx_kakao_signup_tokens_expires (expires_at),

                                     CONSTRAINT chk_kakao_signup_tokens_expiry
                                         CHECK (expires_at > created_at)
);
