CREATE TABLE life_entries (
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
