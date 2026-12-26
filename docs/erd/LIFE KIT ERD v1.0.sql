CREATE TABLE `phone_verifications` (
	`id`	BIGINT	NOT NULL,
	`phone_number`	VARCHAR(20)	NOT NULL,
	`code_hash`	VARCHAR(255)	NOT NULL,
	`purpose`	VARCHAR(30)	NOT NULL,
	`attempt_count`	INT	NOT NULL	DEFAULT 0,
	`expires_at`	DATETIME	NOT NULL,
	`verified_at`	DATETIME	NULL,
	`consumed_at`	DATETIME	NULL,
	`created_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE `handover_tasks` (
	`id`	BIGINT	NOT NULL,
	`handover_recipient_id`	BIGINT	NOT NULL,
	`task_template_id`	BIGINT	NOT NULL,
	`title`	VARCHAR(100)	NOT NULL,
	`description`	TEXT	NULL,
	`status`	VARCHAR(20)	NOT NULL	DEFAULT 'PENDING',
	`accepted_at`	DATETIME	NULL,
	`rejected_at`	DATETIME	NULL,
	`completed_at`	DATETIME	NULL,
	`rejection_reason`	VARCHAR(255)	NULL,
	`share_until`	DATETIME	NOT NULL,
	`access_revoked_at`	DATETIME	NULL,
	`created_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP,
	`updated_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE `task_progress_logs` (
	`id`	BIGINT	NOT NULL,
	`handover_task_id`	BIGINT	NOT NULL,
	`content`	TEXT	NULL,
	`previous_status`	VARCHAR(20)	NULL,
	`changed_status`	VARCHAR(20)	NULL,
	`created_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE `contacts` (
	`id`	BIGINT	NOT NULL,
	`user_id`	BIGINT	NOT NULL,
	`name`	VARCHAR(50)	NOT NULL,
	`phone_number`	VARCHAR(20)	NOT NULL,
	`relationship`	VARCHAR(50)	NULL,
	`created_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP,
	`updated_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE `notification_settings` (
	`id`	BIGINT	NOT NULL,
	`user_id`	BIGINT	NOT NULL,
	`handover_enabled`	BOOLEAN	NOT NULL	DEFAULT TRUE,
	`expiry_enabled`	BOOLEAN	NOT NULL	DEFAULT TRUE,
	`updated_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE `user_consents` (
	`id`	BIGINT	NOT NULL,
	`user_id`	BIGINT	NOT NULL,
	`consent_type`	VARCHAR(30)	NOT NULL,
	`version`	VARCHAR(20)	NOT NULL,
	`agreed`	BOOLEAN	NOT NULL,
	`created_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE `handovers` (
	`id`	BIGINT	NOT NULL,
	`owner_id`	BIGINT	NOT NULL,
	`initiated_by`	BIGINT	NOT NULL,
	`delegation_id`	BIGINT	NULL,
	`handover_type`	VARCHAR(20)	NOT NULL,
	`situation`	VARCHAR(30)	NOT NULL,
	`status`	VARCHAR(20)	NOT NULL	DEFAULT 'PENDING',
	`reason`	VARCHAR(255)	NULL,
	`scheduled_at`	DATETIME	NULL,
	`started_at`	DATETIME	NULL,
	`expected_end_at`	DATETIME	NULL,
	`ended_at`	DATETIME	NULL,
	`ended_by`	BIGINT	NULL,
	`created_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE `task_share_settings` (
	`id`	BIGINT	NOT NULL,
	`task_template_id`	BIGINT	NOT NULL,
	`share_until`	DATETIME	NULL,
	`expiry_notified_at`	DATETIME	NULL,
	`updated_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE `sms_messages` (
	`id`	BIGINT	NOT NULL,
	`handover_recipient_id`	BIGINT	NOT NULL,
	`message_type`	VARCHAR(30)	NOT NULL,
	`recipient_phone_number`	VARCHAR(20)	NOT NULL,
	`status`	VARCHAR(20)	NOT NULL	DEFAULT 'PENDING',
	`provider_message_id`	VARCHAR(100)	NULL,
	`retry_count`	INT	NOT NULL	DEFAULT 0,
	`sent_at`	DATETIME	NULL,
	`created_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE `task_templates` (
	`id`	BIGINT	NOT NULL,
	`user_id`	BIGINT	NOT NULL,
	`contact_id`	BIGINT	NOT NULL,
	`category`	VARCHAR(30)	NOT NULL,
	`title`	VARCHAR(100)	NOT NULL,
	`description`	TEXT	NULL,
	`created_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP,
	`updated_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP,
	`deleted_at`	DATETIME	NULL
);

CREATE TABLE `life_information_fields` (
	`id`	BIGINT	NOT NULL,
	`life_information_id`	BIGINT	NOT NULL,
	`field_key`	VARCHAR(50)	NOT NULL,
	`field_label`	VARCHAR(100)	NOT NULL,
	`encrypted_value`	TEXT	NULL,
	`created_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP,
	`updated_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE `task_access_tokens` (
	`id`	BIGINT	NOT NULL,
	`handover_recipient_id`	BIGINT	NOT NULL,
	`token_hash`	VARCHAR(255)	NOT NULL,
	`expires_at`	DATETIME	NOT NULL,
	`revoked_at`	DATETIME	NULL,
	`created_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE `notifications` (
	`id`	BIGINT	NOT NULL,
	`user_id`	BIGINT	NOT NULL,
	`handover_id`	BIGINT	NULL,
	`notification_type`	VARCHAR(30)	NOT NULL,
	`title`	VARCHAR(100)	NOT NULL,
	`message`	VARCHAR(500)	NOT NULL,
	`is_read`	BOOLEAN	NOT NULL	DEFAULT FALSE,
	`created_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE `handover_task_fields` (
	`id`	BIGINT	NOT NULL,
	`handover_task_id`	BIGINT	NOT NULL,
	`information_field_id`	BIGINT	NOT NULL,
	`field_label`	VARCHAR(100)	NOT NULL,
	`encrypted_value`	TEXT	NULL
);

CREATE TABLE `life_information` (
	`id`	BIGINT	NOT NULL,
	`user_id`	BIGINT	NOT NULL,
	`category`	VARCHAR(30)	NOT NULL,
	`title`	VARCHAR(100)	NOT NULL,
	`created_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP,
	`updated_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP,
	`deleted_at`	DATETIME	NULL
);

CREATE TABLE `delegation_permissions` (
	`id`	BIGINT	NOT NULL,
	`delegation_id`	BIGINT	NOT NULL,
	`task_template_id`	BIGINT	NOT NULL,
	`created_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP,
	`revoked_at`	DATETIME	NULL
);

CREATE TABLE `refresh_tokens` (
	`id`	BIGINT	NOT NULL,
	`user_id`	BIGINT	NOT NULL,
	`token_hash`	VARCHAR(255)	NOT NULL,
	`expires_at`	DATETIME	NOT NULL,
	`revoked_at`	DATETIME	NULL,
	`created_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE `users` (
	`id`	BIGINT	NOT NULL,
	`name`	VARCHAR(50)	NOT NULL,
	`phone_number`	VARCHAR(20)	NOT NULL,
	`password_hash`	VARCHAR(255)	NULL,
	`account_type`	VARCHAR(20)	NOT NULL	DEFAULT 'GENERAL',
	`status`	VARCHAR(20)	NOT NULL	DEFAULT 'ACTIVE',
	`phone_verified_at`	DATETIME	NULL,
	`created_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP,
	`updated_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE `task_share_fields` (
	`id`	BIGINT	NOT NULL,
	`share_setting_id`	BIGINT	NOT NULL,
	`information_field_id`	BIGINT	NOT NULL
);

CREATE TABLE `handover_recipients` (
	`id`	BIGINT	NOT NULL,
	`handover_id`	BIGINT	NOT NULL,
	`contact_id`	BIGINT	NOT NULL,
	`recipient_name`	VARCHAR(50)	NOT NULL,
	`recipient_phone_number`	VARCHAR(20)	NOT NULL,
	`created_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE `delegations` (
	`id`	BIGINT	NOT NULL,
	`owner_id`	BIGINT	NOT NULL,
	`delegate_id`	BIGINT	NULL,
	`invited_phone_number`	VARCHAR(20)	NOT NULL,
	`status`	VARCHAR(20)	NOT NULL	DEFAULT 'PENDING',
	`requested_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP,
	`accepted_at`	DATETIME	NULL,
	`revoked_at`	DATETIME	NULL
);

CREATE TABLE `access_logs` (
	`id`	BIGINT	NOT NULL,
	`handover_task_id`	BIGINT	NOT NULL,
	`access_token_id`	BIGINT	NULL,
	`actor_user_id`	BIGINT	NULL,
	`action`	VARCHAR(30)	NOT NULL,
	`success`	BOOLEAN	NOT NULL,
	`accessed_at`	DATETIME	NOT NULL	DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE `phone_verifications` ADD CONSTRAINT `PK_PHONE_VERIFICATIONS` PRIMARY KEY (
	`id`
);

ALTER TABLE `handover_tasks` ADD CONSTRAINT `PK_HANDOVER_TASKS` PRIMARY KEY (
	`id`
);

ALTER TABLE `task_progress_logs` ADD CONSTRAINT `PK_TASK_PROGRESS_LOGS` PRIMARY KEY (
	`id`
);

ALTER TABLE `contacts` ADD CONSTRAINT `PK_CONTACTS` PRIMARY KEY (
	`id`
);

ALTER TABLE `notification_settings` ADD CONSTRAINT `PK_NOTIFICATION_SETTINGS` PRIMARY KEY (
	`id`
);

ALTER TABLE `user_consents` ADD CONSTRAINT `PK_USER_CONSENTS` PRIMARY KEY (
	`id`
);

ALTER TABLE `handovers` ADD CONSTRAINT `PK_HANDOVERS` PRIMARY KEY (
	`id`
);

ALTER TABLE `task_share_settings` ADD CONSTRAINT `PK_TASK_SHARE_SETTINGS` PRIMARY KEY (
	`id`
);

ALTER TABLE `sms_messages` ADD CONSTRAINT `PK_SMS_MESSAGES` PRIMARY KEY (
	`id`
);

ALTER TABLE `task_templates` ADD CONSTRAINT `PK_TASK_TEMPLATES` PRIMARY KEY (
	`id`
);

ALTER TABLE `life_information_fields` ADD CONSTRAINT `PK_LIFE_INFORMATION_FIELDS` PRIMARY KEY (
	`id`
);

ALTER TABLE `task_access_tokens` ADD CONSTRAINT `PK_TASK_ACCESS_TOKENS` PRIMARY KEY (
	`id`
);

ALTER TABLE `notifications` ADD CONSTRAINT `PK_NOTIFICATIONS` PRIMARY KEY (
	`id`
);

ALTER TABLE `handover_task_fields` ADD CONSTRAINT `PK_HANDOVER_TASK_FIELDS` PRIMARY KEY (
	`id`
);

ALTER TABLE `life_information` ADD CONSTRAINT `PK_LIFE_INFORMATION` PRIMARY KEY (
	`id`
);

ALTER TABLE `delegation_permissions` ADD CONSTRAINT `PK_DELEGATION_PERMISSIONS` PRIMARY KEY (
	`id`
);

ALTER TABLE `refresh_tokens` ADD CONSTRAINT `PK_REFRESH_TOKENS` PRIMARY KEY (
	`id`
);

ALTER TABLE `users` ADD CONSTRAINT `PK_USERS` PRIMARY KEY (
	`id`
);

ALTER TABLE `task_share_fields` ADD CONSTRAINT `PK_TASK_SHARE_FIELDS` PRIMARY KEY (
	`id`
);

ALTER TABLE `handover_recipients` ADD CONSTRAINT `PK_HANDOVER_RECIPIENTS` PRIMARY KEY (
	`id`
);

ALTER TABLE `delegations` ADD CONSTRAINT `PK_DELEGATIONS` PRIMARY KEY (
	`id`
);

ALTER TABLE `access_logs` ADD CONSTRAINT `PK_ACCESS_LOGS` PRIMARY KEY (
	`id`
);

