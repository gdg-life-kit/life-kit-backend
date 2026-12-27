-- Life Kit | MySQL 8.4 | Flyway V1-V18 | OpenAPI v0.4.0
-- Reference snapshot for an EMPTY schema only. Do not run against application databases.
-- Source: backend/src/main/resources/db/migration. Flyway metadata and all data are excluded.
-- Generated from SHOW CREATE TABLE, ordered by first migration, without AUTO_INCREMENT counters.

CREATE TABLE `users` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `public_id` varchar(64) NOT NULL,
  `name` varchar(50) NOT NULL,
  `phone_number` varchar(20) NOT NULL,
  `password_hash` varchar(255) DEFAULT NULL,
  `account_type` varchar(20) NOT NULL,
  `status` varchar(20) NOT NULL DEFAULT 'ACTIVE',
  `phone_verified_at` datetime(6) DEFAULT NULL,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_users_public_id` (`public_id`),
  UNIQUE KEY `uk_users_phone_number` (`phone_number`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `phone_verifications` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `challenge_id` varchar(64) NOT NULL,
  `phone_number` varchar(20) NOT NULL,
  `purpose` varchar(20) NOT NULL,
  `code_hash` varchar(255) DEFAULT NULL,
  `attempt_count` int NOT NULL DEFAULT '0',
  `send_count` int NOT NULL DEFAULT '1',
  `send_window_started_at` datetime(6) NOT NULL,
  `expires_at` datetime(6) NOT NULL,
  `verified_at` datetime(6) DEFAULT NULL,
  `proof_token_hash` varchar(255) DEFAULT NULL,
  `proof_expires_at` datetime(6) DEFAULT NULL,
  `consumed_at` datetime(6) DEFAULT NULL,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `bound_user_id` bigint DEFAULT NULL,
  `bound_delegation_id` bigint DEFAULT NULL,
  `account_user_id` bigint DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_challenge_id` (`challenge_id`),
  UNIQUE KEY `uk_phone_purpose` (`phone_number`,`purpose`),
  UNIQUE KEY `uk_proof_token_hash` (`proof_token_hash`),
  KEY `idx_verification_account` (`account_user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `user_consents` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `consent_type` varchar(30) NOT NULL,
  `policy_version` varchar(30) NOT NULL,
  `agreed` tinyint(1) NOT NULL,
  `agreed_at` datetime(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_consent` (`user_id`,`consent_type`,`policy_version`),
  CONSTRAINT `fk_user_consents_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `revoked_member_sessions` (
  `token_id` varchar(64) NOT NULL,
  `expires_at` datetime(6) NOT NULL,
  `revoked_at` datetime(6) NOT NULL,
  PRIMARY KEY (`token_id`),
  KEY `idx_revoked_sessions_expires_at` (`expires_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `life_entries` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `public_id` varchar(64) NOT NULL,
  `owner_id` bigint NOT NULL,
  `category` varchar(20) NOT NULL,
  `label_ciphertext` varchar(512) NOT NULL,
  `value_ciphertext` text NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_life_entries_public_id` (`public_id`),
  KEY `idx_life_entries_owner_id` (`owner_id`),
  CONSTRAINT `fk_life_entries_owner` FOREIGN KEY (`owner_id`) REFERENCES `users` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `delegations` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `public_id` varchar(64) NOT NULL,
  `owner_id` bigint NOT NULL,
  `delegate_id` bigint NOT NULL,
  `status` varchar(20) NOT NULL,
  `settings_version` bigint NOT NULL DEFAULT '1',
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `active_owner_id` bigint GENERATED ALWAYS AS ((case when (`status` in (_utf8mb4'PENDING',_utf8mb4'PENDING_VERIFICATION',_utf8mb4'ACTIVE')) then `owner_id` else NULL end)) STORED,
  `delegate_name` varchar(50) NOT NULL,
  `relationship` varchar(20) DEFAULT NULL,
  `responded_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_delegations_public_id` (`public_id`),
  UNIQUE KEY `uk_delegations_active_owner` (`active_owner_id`),
  KEY `idx_delegations_owner` (`owner_id`),
  KEY `idx_delegations_delegate` (`delegate_id`),
  CONSTRAINT `fk_delegations_delegate` FOREIGN KEY (`delegate_id`) REFERENCES `users` (`id`),
  CONSTRAINT `fk_delegations_owner` FOREIGN KEY (`owner_id`) REFERENCES `users` (`id`),
  CONSTRAINT `chk_delegations_distinct_users` CHECK ((`owner_id` <> `delegate_id`)),
  CONSTRAINT `chk_delegations_relationship` CHECK (((`relationship` is null) or (`relationship` in (_utf8mb4'FAMILY',_utf8mb4'FRIEND',_utf8mb4'NEIGHBOR',_utf8mb4'ACQUAINTANCE',_utf8mb4'OTHER')))),
  CONSTRAINT `chk_delegations_status_v10` CHECK ((`status` in (_utf8mb4'PENDING',_utf8mb4'PENDING_VERIFICATION',_utf8mb4'ACTIVE',_utf8mb4'REJECTED',_utf8mb4'REVOKED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `contacts` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `name` varchar(50) NOT NULL,
  `phone_number` varchar(20) NOT NULL,
  `relationship` varchar(50) DEFAULT NULL,
  `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  `updated_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`id`),
  KEY `idx_contacts_user_id` (`user_id`),
  CONSTRAINT `fk_contacts_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `task_templates` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `public_id` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `user_id` bigint NOT NULL,
  `contact_id` bigint NOT NULL,
  `category` varchar(30) NOT NULL,
  `title` varchar(100) NOT NULL,
  `description` text,
  `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  `updated_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  `deleted_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_task_templates_public_id` (`public_id`),
  KEY `idx_task_templates_user_deleted` (`user_id`,`deleted_at`),
  KEY `fk_task_templates_contact` (`contact_id`),
  CONSTRAINT `fk_task_templates_contact` FOREIGN KEY (`contact_id`) REFERENCES `contacts` (`id`),
  CONSTRAINT `fk_task_templates_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`),
  CONSTRAINT `chk_task_templates_category` CHECK ((`category` in (_utf8mb4'PET',_utf8mb4'HOME',_utf8mb4'BILL',_utf8mb4'OTHER')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `task_share_settings` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `task_template_id` bigint NOT NULL,
  `share_until` datetime(6) DEFAULT NULL,
  `expiry_notified_at` datetime(6) DEFAULT NULL,
  `updated_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_settings_task` (`task_template_id`),
  KEY `ix_expiry` (`share_until`,`expiry_notified_at`),
  CONSTRAINT `fk_task_share_settings_template` FOREIGN KEY (`task_template_id`) REFERENCES `task_templates` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `task_share_fields` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `share_setting_id` bigint NOT NULL,
  `life_entry_id` bigint NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_shared_field` (`share_setting_id`,`life_entry_id`),
  KEY `fk_task_share_fields_entry` (`life_entry_id`),
  CONSTRAINT `fk_task_share_fields_entry` FOREIGN KEY (`life_entry_id`) REFERENCES `life_entries` (`id`) ON DELETE RESTRICT,
  CONSTRAINT `fk_task_share_fields_setting` FOREIGN KEY (`share_setting_id`) REFERENCES `task_share_settings` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `delegation_permissions` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `delegation_id` bigint NOT NULL,
  `task_template_id` bigint NOT NULL,
  `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  `revoked_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `ix_allowed` (`delegation_id`,`revoked_at`,`task_template_id`),
  KEY `fk_delegation_permissions_template` (`task_template_id`),
  CONSTRAINT `fk_delegation_permissions_delegation` FOREIGN KEY (`delegation_id`) REFERENCES `delegations` (`id`),
  CONSTRAINT `fk_delegation_permissions_template` FOREIGN KEY (`task_template_id`) REFERENCES `task_templates` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `kakao_accounts` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `kakao_user_id` bigint NOT NULL,
  `created_at` datetime(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_kakao_accounts_user` (`user_id`),
  UNIQUE KEY `uk_kakao_accounts_kakao_user` (`kakao_user_id`),
  CONSTRAINT `fk_kakao_accounts_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `kakao_auth_flows` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `cookie_hash` char(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `state_hash` char(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `expires_at` datetime(6) NOT NULL,
  `consumed_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_kakao_auth_flows_cookie` (`cookie_hash`),
  UNIQUE KEY `uk_kakao_auth_flows_state` (`state_hash`),
  KEY `idx_kakao_auth_flows_expires` (`expires_at`),
  CONSTRAINT `chk_kakao_auth_flows_expiry` CHECK ((`expires_at` > `created_at`))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `kakao_signup_tokens` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `token_hash` char(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `kakao_user_id` bigint NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `expires_at` datetime(6) NOT NULL,
  `consumed_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_kakao_signup_tokens_hash` (`token_hash`),
  KEY `idx_kakao_signup_tokens_expires` (`expires_at`),
  CONSTRAINT `chk_kakao_signup_tokens_expiry` CHECK ((`expires_at` > `created_at`))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `handovers` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `public_id` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `owner_id` bigint NOT NULL,
  `initiated_by` bigint NOT NULL,
  `delegation_id` bigint DEFAULT NULL,
  `handover_type` varchar(20) NOT NULL,
  `situation` varchar(30) NOT NULL,
  `status` varchar(20) NOT NULL DEFAULT 'ACTIVE',
  `active_owner_id` bigint GENERATED ALWAYS AS ((case when (`status` = _utf8mb4'ACTIVE') then `owner_id` end)) STORED,
  `reason` varchar(255) DEFAULT NULL,
  `scheduled_at` datetime(6) DEFAULT NULL,
  `started_at` datetime(6) DEFAULT NULL,
  `expected_end_at` datetime(6) DEFAULT NULL,
  `ended_at` datetime(6) DEFAULT NULL,
  `ended_by` bigint DEFAULT NULL,
  `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_handovers_public_id` (`public_id`),
  UNIQUE KEY `uk_handovers_active_owner` (`active_owner_id`),
  KEY `ix_owner_history` (`owner_id`,`status`,`started_at`),
  KEY `ix_initiator_history` (`initiated_by`,`status`,`started_at`),
  KEY `delegation_id` (`delegation_id`),
  KEY `ended_by` (`ended_by`),
  CONSTRAINT `handovers_ibfk_1` FOREIGN KEY (`owner_id`) REFERENCES `users` (`id`),
  CONSTRAINT `handovers_ibfk_2` FOREIGN KEY (`initiated_by`) REFERENCES `users` (`id`),
  CONSTRAINT `handovers_ibfk_3` FOREIGN KEY (`delegation_id`) REFERENCES `delegations` (`id`),
  CONSTRAINT `handovers_ibfk_4` FOREIGN KEY (`ended_by`) REFERENCES `users` (`id`),
  CONSTRAINT `handovers_chk_1` CHECK ((`status` in (_utf8mb4'ACTIVE',_utf8mb4'ENDED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `handover_recipients` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `handover_id` bigint NOT NULL,
  `contact_id` bigint NOT NULL,
  `recipient_name` varchar(50) NOT NULL,
  `recipient_phone_number` varchar(20) NOT NULL,
  `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`id`),
  KEY `handover_id` (`handover_id`),
  KEY `contact_id` (`contact_id`),
  CONSTRAINT `handover_recipients_ibfk_1` FOREIGN KEY (`handover_id`) REFERENCES `handovers` (`id`),
  CONSTRAINT `handover_recipients_ibfk_2` FOREIGN KEY (`contact_id`) REFERENCES `contacts` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `handover_tasks` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `version` bigint NOT NULL DEFAULT '0',
  `public_id` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `handover_recipient_id` bigint NOT NULL,
  `task_template_id` bigint NOT NULL,
  `title` varchar(100) NOT NULL,
  `description` text,
  `status` varchar(20) NOT NULL DEFAULT 'PENDING',
  `accepted_at` datetime(6) DEFAULT NULL,
  `rejected_at` datetime(6) DEFAULT NULL,
  `completed_at` datetime(6) DEFAULT NULL,
  `rejection_reason` varchar(255) DEFAULT NULL,
  `share_until` datetime(6) NOT NULL,
  `access_revoked_at` datetime(6) DEFAULT NULL,
  `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  `updated_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_handover_tasks_public_id` (`public_id`),
  UNIQUE KEY `uk_assigned_task` (`handover_recipient_id`,`task_template_id`),
  KEY `ix_task_expiry` (`status`,`share_until`),
  KEY `task_template_id` (`task_template_id`),
  CONSTRAINT `handover_tasks_ibfk_1` FOREIGN KEY (`handover_recipient_id`) REFERENCES `handover_recipients` (`id`),
  CONSTRAINT `handover_tasks_ibfk_2` FOREIGN KEY (`task_template_id`) REFERENCES `task_templates` (`id`),
  CONSTRAINT `handover_tasks_chk_1` CHECK ((`status` in (_utf8mb4'PENDING',_utf8mb4'ACCEPTED',_utf8mb4'REJECTED',_utf8mb4'IN_PROGRESS',_utf8mb4'COMPLETED',_utf8mb4'EXPIRED',_utf8mb4'REVOKED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `handover_task_fields` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `handover_task_id` bigint NOT NULL,
  `life_entry_id` bigint DEFAULT NULL,
  `snapshot_uid` char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `label_ciphertext` varchar(512) NOT NULL,
  `value_ciphertext` text NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_snapshot_uid` (`snapshot_uid`),
  UNIQUE KEY `uk_snapshot_entry` (`handover_task_id`,`life_entry_id`),
  KEY `life_entry_id` (`life_entry_id`),
  CONSTRAINT `handover_task_fields_ibfk_1` FOREIGN KEY (`handover_task_id`) REFERENCES `handover_tasks` (`id`),
  CONSTRAINT `handover_task_fields_ibfk_2` FOREIGN KEY (`life_entry_id`) REFERENCES `life_entries` (`id`) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `task_progress_logs` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `handover_task_id` bigint NOT NULL,
  `record_type` varchar(16) NOT NULL,
  `content` text,
  `previous_status` varchar(20) NOT NULL,
  `changed_status` varchar(20) NOT NULL,
  `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`id`),
  KEY `ix_records` (`handover_task_id`,`created_at`,`id`),
  CONSTRAINT `task_progress_logs_ibfk_1` FOREIGN KEY (`handover_task_id`) REFERENCES `handover_tasks` (`id`),
  CONSTRAINT `task_progress_logs_chk_1` CHECK (((`record_type` = _utf8mb4'COMPLETE') or ((`record_type` = _utf8mb4'NOTE') and (`content` is not null) and (char_length(trim(`content`)) > 0))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `task_access_tokens` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `handover_task_id` bigint NOT NULL,
  `token_hash` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `expires_at` datetime(6) NOT NULL,
  `revoked_at` datetime(6) DEFAULT NULL,
  `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_task_access_tokens_token_hash` (`token_hash`),
  UNIQUE KEY `uk_token_task` (`id`,`handover_task_id`),
  KEY `ix_token_expiry` (`expires_at`,`revoked_at`),
  KEY `ix_token_task_revocation` (`handover_task_id`,`revoked_at`),
  CONSTRAINT `task_access_tokens_ibfk_1` FOREIGN KEY (`handover_task_id`) REFERENCES `handover_tasks` (`id`),
  CONSTRAINT `task_access_tokens_chk_1` CHECK ((`expires_at` > `created_at`))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `sms_messages` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `handover_task_id` bigint NOT NULL,
  `access_token_id` bigint DEFAULT NULL,
  `message_type` varchar(30) NOT NULL,
  `recipient_phone_number` varchar(20) NOT NULL,
  `status` varchar(20) NOT NULL DEFAULT 'QUEUED',
  `provider_message_id` varchar(100) DEFAULT NULL,
  `retry_count` int NOT NULL DEFAULT '0',
  `next_retry_at` datetime(6) DEFAULT NULL,
  `last_attempt_at` datetime(6) DEFAULT NULL,
  `next_confirmation_at` datetime(6) DEFAULT NULL,
  `failure_code` varchar(30) DEFAULT NULL,
  `stop_reason` varchar(30) DEFAULT NULL,
  `sent_at` datetime(6) DEFAULT NULL,
  `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  `version` bigint NOT NULL DEFAULT '0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_sms_task_type` (`handover_task_id`,`message_type`),
  KEY `ix_delivery_queue` (`status`,`next_retry_at`,`id`),
  KEY `ix_sms_recovery` (`status`,`next_retry_at`,`next_confirmation_at`,`id`),
  KEY `access_token_id` (`access_token_id`,`handover_task_id`),
  CONSTRAINT `sms_messages_ibfk_1` FOREIGN KEY (`access_token_id`, `handover_task_id`) REFERENCES `task_access_tokens` (`id`, `handover_task_id`),
  CONSTRAINT `sms_messages_ibfk_2` FOREIGN KEY (`handover_task_id`) REFERENCES `handover_tasks` (`id`),
  CONSTRAINT `sms_messages_chk_1` CHECK ((`status` in (_utf8mb4'QUEUED',_utf8mb4'SENT',_utf8mb4'FAILED'))),
  CONSTRAINT `sms_messages_chk_2` CHECK (((`next_confirmation_at` is null) or ((`status` = _utf8mb4'QUEUED') and (`next_retry_at` is null) and (`last_attempt_at` is not null)))),
  CONSTRAINT `sms_messages_chk_3` CHECK ((`retry_count` >= 0)),
  CONSTRAINT `sms_messages_chk_4` CHECK (((`stop_reason` is null) or ((`status` = _utf8mb4'FAILED') and (`failure_code` is null) and (`next_retry_at` is null))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `idempotency_keys` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `actor_type` varchar(16) NOT NULL,
  `actor_id` bigint NOT NULL,
  `request_path` varchar(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `idempotency_key` char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `request_hash` binary(32) NOT NULL,
  `result_handover_id` bigint DEFAULT NULL,
  `result_progress_log_id` bigint DEFAULT NULL,
  `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_request` (`actor_type`,`actor_id`,`request_path`,`idempotency_key`),
  KEY `ix_idempotency_retention` (`actor_type`,`created_at`,`id`),
  KEY `result_handover_id` (`result_handover_id`),
  KEY `result_progress_log_id` (`result_progress_log_id`),
  CONSTRAINT `idempotency_keys_ibfk_1` FOREIGN KEY (`result_handover_id`) REFERENCES `handovers` (`id`),
  CONSTRAINT `idempotency_keys_ibfk_2` FOREIGN KEY (`result_progress_log_id`) REFERENCES `task_progress_logs` (`id`),
  CONSTRAINT `idempotency_keys_chk_1` CHECK ((`actor_id` > 0)),
  CONSTRAINT `idempotency_keys_chk_2` CHECK ((((`actor_type` = _utf8mb4'MEMBER') and (`result_progress_log_id` is null)) or ((`actor_type` = _utf8mb4'TASK_LINK') and (`result_handover_id` is null))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `notification_settings` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `handover_enabled` tinyint(1) NOT NULL DEFAULT '1',
  `expiry_enabled` tinyint(1) NOT NULL DEFAULT '1',
  `updated_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_notification_settings_user` (`user_id`),
  CONSTRAINT `notification_settings_ibfk_1` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `notifications` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `public_id` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `user_id` bigint NOT NULL,
  `event_key` varchar(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `handover_id` bigint DEFAULT NULL,
  `delegation_id` bigint DEFAULT NULL,
  `task_template_id` bigint DEFAULT NULL,
  `notification_type` varchar(30) NOT NULL,
  `title` varchar(100) NOT NULL,
  `message` varchar(200) NOT NULL,
  `is_read` tinyint(1) NOT NULL DEFAULT '0',
  `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_notifications_public_id` (`public_id`),
  UNIQUE KEY `uk_notification_event` (`user_id`,`notification_type`,`event_key`),
  KEY `ix_inbox` (`user_id`,`created_at`,`id`),
  KEY `ix_unread` (`user_id`,`is_read`),
  KEY `handover_id` (`handover_id`),
  KEY `delegation_id` (`delegation_id`),
  KEY `task_template_id` (`task_template_id`),
  CONSTRAINT `notifications_ibfk_1` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`),
  CONSTRAINT `notifications_ibfk_2` FOREIGN KEY (`handover_id`) REFERENCES `handovers` (`id`),
  CONSTRAINT `notifications_ibfk_3` FOREIGN KEY (`delegation_id`) REFERENCES `delegations` (`id`),
  CONSTRAINT `notifications_ibfk_4` FOREIGN KEY (`task_template_id`) REFERENCES `task_templates` (`id`),
  CONSTRAINT `notifications_chk_1` CHECK (((`notification_type` <> _utf8mb4'TASK_REJECTED') or (`handover_id` is not null))),
  CONSTRAINT `notifications_chk_2` CHECK (((`notification_type` <> _utf8mb4'EXPIRING_SOON') or (`task_template_id` is not null))),
  CONSTRAINT `notifications_chk_3` CHECK (((`notification_type` not in (_utf8mb4'DELEGATION_INVITED',_utf8mb4'DELEGATION_ACCEPTED',_utf8mb4'DELEGATION_REJECTED')) or (`delegation_id` is not null)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `access_logs` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `handover_task_id` bigint NOT NULL,
  `access_token_id` bigint DEFAULT NULL,
  `actor_user_id` bigint DEFAULT NULL,
  `action` varchar(30) NOT NULL,
  `success` tinyint(1) NOT NULL,
  `accessed_at` datetime(6) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `ix_access_history` (`handover_task_id`,`accessed_at`,`id`),
  KEY `access_token_id` (`access_token_id`,`handover_task_id`),
  KEY `actor_user_id` (`actor_user_id`),
  CONSTRAINT `access_logs_ibfk_1` FOREIGN KEY (`access_token_id`, `handover_task_id`) REFERENCES `task_access_tokens` (`id`, `handover_task_id`),
  CONSTRAINT `access_logs_ibfk_2` FOREIGN KEY (`handover_task_id`) REFERENCES `handover_tasks` (`id`),
  CONSTRAINT `access_logs_ibfk_3` FOREIGN KEY (`actor_user_id`) REFERENCES `users` (`id`),
  CONSTRAINT `access_logs_chk_1` CHECK (((`action` <> _utf8mb4'READ_SHARED_INFO') or ((`access_token_id` is not null) and (`actor_user_id` is null))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
