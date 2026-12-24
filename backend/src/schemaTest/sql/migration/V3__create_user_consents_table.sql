CREATE TABLE user_consents (
                               id BIGINT NOT NULL AUTO_INCREMENT,
                               user_id BIGINT NOT NULL,
                               consent_type VARCHAR(30) NOT NULL,
                               policy_version VARCHAR(30) NOT NULL,
                               agreed BOOLEAN NOT NULL,
                               agreed_at DATETIME(6) NOT NULL,

                               PRIMARY KEY (id),

                               UNIQUE KEY uk_user_consent (
                                   user_id, consent_type, policy_version
                                   ),

                               CONSTRAINT fk_user_consents_user
                                   FOREIGN KEY (user_id) REFERENCES users(id)
);
