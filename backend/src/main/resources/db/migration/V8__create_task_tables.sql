CREATE TABLE contacts (
                          id BIGINT NOT NULL AUTO_INCREMENT,
                          user_id BIGINT NOT NULL,
                          name VARCHAR(50) NOT NULL,
                          phone_number VARCHAR(20) NOT NULL,
                          relationship VARCHAR(50) NULL,
                          created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
                          updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),

                          PRIMARY KEY (id),

                          INDEX idx_contacts_user_id (user_id),

                          CONSTRAINT fk_contacts_user
                              FOREIGN KEY (user_id) REFERENCES users(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;


CREATE TABLE task_templates (
                                id BIGINT NOT NULL AUTO_INCREMENT,
                                public_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
                                user_id BIGINT NOT NULL,
                                contact_id BIGINT NOT NULL,
                                category VARCHAR(30) NOT NULL,
                                title VARCHAR(100) NOT NULL,
                                description TEXT NULL,
                                created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
                                updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
                                deleted_at DATETIME(6) NULL,

                                PRIMARY KEY (id),

                                UNIQUE KEY uk_task_templates_public_id (public_id),

                                INDEX idx_task_templates_user_deleted (user_id, deleted_at),

                                CONSTRAINT fk_task_templates_user
                                    FOREIGN KEY (user_id) REFERENCES users(id),

                                CONSTRAINT fk_task_templates_contact
                                    FOREIGN KEY (contact_id) REFERENCES contacts(id),

                                CONSTRAINT chk_task_templates_category
                                    CHECK (category IN ('PET', 'HOME', 'BILL', 'OTHER'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;


CREATE TABLE task_share_settings (
                                     id BIGINT NOT NULL AUTO_INCREMENT,
                                     task_template_id BIGINT NOT NULL,
                                     share_until DATETIME(6) NULL,
                                     expiry_notified_at DATETIME(6) NULL,
                                     updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),

                                     PRIMARY KEY (id),

                                     UNIQUE KEY uk_settings_task (task_template_id),

                                     INDEX ix_expiry (share_until, expiry_notified_at),

                                     CONSTRAINT fk_task_share_settings_template
                                         FOREIGN KEY (task_template_id) REFERENCES task_templates(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;


CREATE TABLE task_share_fields (
                                   id BIGINT NOT NULL AUTO_INCREMENT,
                                   share_setting_id BIGINT NOT NULL,
                                   life_entry_id BIGINT NOT NULL,

                                   PRIMARY KEY (id),

                                   UNIQUE KEY uk_shared_field (share_setting_id, life_entry_id),

                                   CONSTRAINT fk_task_share_fields_setting
                                       FOREIGN KEY (share_setting_id)
                                           REFERENCES task_share_settings(id),

                                   CONSTRAINT fk_task_share_fields_entry
                                       FOREIGN KEY (life_entry_id)
                                           REFERENCES life_entries(id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;


CREATE TABLE delegation_permissions (
                                        id BIGINT NOT NULL AUTO_INCREMENT,
                                        delegation_id BIGINT NOT NULL,
                                        task_template_id BIGINT NOT NULL,
                                        created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
                                        revoked_at DATETIME(6) NULL,

                                        PRIMARY KEY (id),

                                        INDEX ix_allowed (
        delegation_id,
        revoked_at,
        task_template_id
    ),

                                        CONSTRAINT fk_delegation_permissions_delegation
                                            FOREIGN KEY (delegation_id) REFERENCES delegations(id),

                                        CONSTRAINT fk_delegation_permissions_template
                                            FOREIGN KEY (task_template_id) REFERENCES task_templates(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
