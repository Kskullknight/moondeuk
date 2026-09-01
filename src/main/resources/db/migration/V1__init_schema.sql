-- 초기 스키마 (테이블 25개) — 구 V1~V28 마이그레이션 통합본 (DEV-460)
--
-- 정식 오픈 전 DB 전체 초기화와 함께, 기존 마이그레이션 28개를 이 파일 하나로 통합했다.
-- 생성 방법: 깨끗한 MySQL 8.4 에 구 V1~V28 을 순서대로 적용한 뒤 `mysqldump --no-data` 로
-- 추출한 최종 스키마 (덤프 지시문·DROP 문만 제거, 정의는 원문 그대로).
-- 구 파일들의 backfill INSERT 는 빈 DB 에서 no-op 이므로 담지 않았다.
--
-- 적용된 DB 가 생기면 이 파일은 수정 금지 — 이후 변경은 새 V<n> 마이그레이션으로 추가한다.
-- 이 파일 적용 전 기존 DB 는 반드시 DROP DATABASE 후 재생성해야 한다 (구 이력과 체크섬 불일치).

SET NAMES utf8mb4;


CREATE TABLE `credit_transaction` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `member_id` varchar(36) NOT NULL,
  `amount` int NOT NULL,
  `type` varchar(30) NOT NULL,
  `ref_id` varchar(64) DEFAULT NULL,
  `created_at` datetime(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_credit_transaction_type_ref` (`type`,`ref_id`),
  KEY `idx_credit_transaction_member` (`member_id`,`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `exam` (
  `id` varchar(36) NOT NULL,
  `owner_id` varchar(36) NOT NULL,
  `name` varchar(1024) NOT NULL,
  `status` varchar(20) NOT NULL,
  `folder_count` int NOT NULL,
  `created_at` timestamp NOT NULL,
  `last_activity_at` timestamp NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_exam_owner` (`owner_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `exam_question` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `exam_id` varchar(36) DEFAULT NULL,
  `quiz_id` varchar(36) NOT NULL,
  `question_order` int NOT NULL,
  `question` varchar(2000) NOT NULL,
  `source_ref` varchar(255) NOT NULL,
  `answer_number` int NOT NULL,
  `selected_number` int DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_exam_question_exam` (`exam_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `exam_question_choices` (
  `exam_question_id` bigint NOT NULL,
  `choice_order` int NOT NULL,
  `choice` varchar(2000) NOT NULL,
  PRIMARY KEY (`exam_question_id`,`choice_order`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `file` (
  `id` varchar(36) NOT NULL,
  `member_id` varchar(36) NOT NULL,
  `name` varchar(1024) NOT NULL,
  `file_type` varchar(20) NOT NULL,
  `file_size` bigint NOT NULL,
  `url` varchar(1024) NOT NULL,
  `created_at` timestamp NOT NULL,
  `notion_page_id` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_file_member_notion_page` (`member_id`,`notion_page_id`),
  KEY `idx_file_member` (`member_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `generation_usage` (
  `member_id` varchar(36) NOT NULL,
  `period_key` varchar(32) NOT NULL,
  `file_count` int NOT NULL DEFAULT '0',
  PRIMARY KEY (`member_id`,`period_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `invite_code` (
  `member_id` varchar(36) NOT NULL,
  `code` varchar(8) NOT NULL,
  `created_at` datetime(6) NOT NULL,
  PRIMARY KEY (`member_id`),
  UNIQUE KEY `uk_invite_code_code` (`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `invite_redemption` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `inviter_member_id` varchar(36) DEFAULT NULL,
  `invitee_member_id` varchar(36) DEFAULT NULL,
  `invitee_subject_hash` varchar(64) NOT NULL,
  `code` varchar(8) NOT NULL,
  `redeemed_at` datetime(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_invite_redemption_subject_hash` (`invitee_subject_hash`),
  UNIQUE KEY `uk_invite_redemption_invitee` (`invitee_member_id`),
  KEY `idx_invite_redemption_inviter` (`inviter_member_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `member` (
  `member_id` varchar(36) NOT NULL,
  `provider` varchar(20) NOT NULL,
  `external_subject` varchar(255) NOT NULL,
  `email` varchar(255) NOT NULL,
  `onboard_completed` tinyint(1) NOT NULL,
  `created_at` timestamp NOT NULL,
  `deleted_at` datetime(6) DEFAULT NULL,
  `terms_agreed` tinyint(1) NOT NULL DEFAULT '0',
  `terms_agreed_at` datetime(6) DEFAULT NULL,
  `terms_version` varchar(20) DEFAULT NULL,
  `apple_refresh_token` varchar(1024) DEFAULT NULL,
  PRIMARY KEY (`member_id`),
  UNIQUE KEY `uk_member_provider_subject` (`provider`,`external_subject`),
  KEY `idx_member_deleted_at` (`deleted_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `member_credit` (
  `member_id` varchar(36) NOT NULL,
  `balance` int NOT NULL DEFAULT '0',
  `updated_at` datetime(6) NOT NULL,
  PRIMARY KEY (`member_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `member_setting` (
  `member_id` varchar(36) NOT NULL,
  `lockscreen_enabled` tinyint(1) NOT NULL,
  `notification_granted` tinyint(1) NOT NULL,
  `created_at` timestamp NOT NULL,
  `updated_at` timestamp NOT NULL,
  PRIMARY KEY (`member_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `member_subscription` (
  `member_id` varchar(36) NOT NULL,
  `entitlement` varchar(50) NOT NULL,
  `store` varchar(30) DEFAULT NULL,
  `environment` varchar(20) DEFAULT NULL,
  `expires_at` timestamp NOT NULL,
  `updated_at` timestamp NOT NULL,
  PRIMARY KEY (`member_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `notion_connection` (
  `id` varchar(36) NOT NULL,
  `member_id` varchar(36) NOT NULL,
  `workspace_id` varchar(255) NOT NULL,
  `workspace_name` varchar(255) NOT NULL,
  `bot_id` varchar(255) NOT NULL,
  `access_token` varchar(255) NOT NULL,
  `sync_status` varchar(20) NOT NULL,
  `last_synced_at` timestamp NULL DEFAULT NULL,
  `created_at` timestamp NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_notion_connection` (`member_id`,`workspace_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `notion_image` (
  `id` varchar(36) NOT NULL,
  `file_id` varchar(36) NOT NULL,
  `image_order` int NOT NULL,
  `object_key` varchar(1024) NOT NULL,
  `url` varchar(1024) NOT NULL,
  `file_type` varchar(20) NOT NULL,
  `image_size` bigint NOT NULL,
  `created_at` timestamp NOT NULL,
  `downscaled` tinyint(1) NOT NULL DEFAULT '0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_notion_image_file_order` (`file_id`,`image_order`),
  CONSTRAINT `fk_notion_image_file` FOREIGN KEY (`file_id`) REFERENCES `file` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `notion_page` (
  `id` varchar(36) NOT NULL,
  `connection_id` varchar(36) NOT NULL,
  `notion_page_id` varchar(255) NOT NULL,
  `title` varchar(1024) NOT NULL,
  `created_at` timestamp NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_notion_page_connection` (`connection_id`),
  CONSTRAINT `fk_notion_page_connection` FOREIGN KEY (`connection_id`) REFERENCES `notion_connection` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `quiz` (
  `quiz_id` varchar(36) NOT NULL,
  `folder_id` varchar(36) DEFAULT NULL,
  `question` text NOT NULL,
  `active` tinyint(1) NOT NULL,
  `created_at` timestamp NOT NULL,
  `updated_at` timestamp NOT NULL,
  `is_deleted` tinyint(1) NOT NULL DEFAULT '0',
  `answer_number` int NOT NULL,
  `source_file_id` varchar(36) DEFAULT NULL,
  `source_name` varchar(1024) DEFAULT NULL,
  `source_type` varchar(20) DEFAULT NULL,
  PRIMARY KEY (`quiz_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `quiz_choices` (
  `quiz_id` varchar(36) NOT NULL,
  `choice_order` int NOT NULL,
  `choice` varchar(2000) NOT NULL,
  PRIMARY KEY (`quiz_id`,`choice_order`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `quiz_folder` (
  `folder_id` varchar(36) NOT NULL,
  `member_id` varchar(36) NOT NULL,
  `name` varchar(1024) NOT NULL,
  `active` tinyint(1) NOT NULL,
  `created_at` timestamp NOT NULL,
  `updated_at` timestamp NOT NULL,
  `is_deleted` tinyint(1) NOT NULL DEFAULT '0',
  `is_example` tinyint(1) NOT NULL DEFAULT '0',
  PRIMARY KEY (`folder_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `quiz_folder_source` (
  `folder_id` varchar(36) NOT NULL,
  `file_id` varchar(255) NOT NULL,
  `source_type` varchar(20) NOT NULL,
  PRIMARY KEY (`folder_id`,`file_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `quiz_generation_job` (
  `job_id` varchar(36) NOT NULL,
  `member_id` varchar(36) NOT NULL,
  `status` varchar(20) NOT NULL,
  `progress` int NOT NULL,
  `folder_id` varchar(36) DEFAULT NULL,
  `failure_code` varchar(40) DEFAULT NULL,
  `error_message` varchar(1024) DEFAULT NULL,
  `created_at` timestamp NOT NULL,
  `updated_at` timestamp NULL DEFAULT NULL,
  `folder_name` varchar(1024) NOT NULL,
  `charge_method` varchar(10) DEFAULT NULL,
  PRIMARY KEY (`job_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `quiz_generation_job_file` (
  `job_id` varchar(36) NOT NULL,
  `file_order` int NOT NULL,
  `file_id` varchar(255) NOT NULL,
  `file_name` varchar(1024) NOT NULL,
  `status` varchar(20) NOT NULL,
  `failure_code` varchar(40) DEFAULT NULL,
  `error_message` varchar(1024) DEFAULT NULL,
  PRIMARY KEY (`job_id`,`file_order`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `refresh_token` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `token_hash` varchar(255) NOT NULL,
  `member_id` varchar(36) NOT NULL,
  `expires_at` timestamp NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_refresh_token_hash` (`token_hash`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `revenuecat_event` (
  `event_id` varchar(64) NOT NULL,
  `received_at` timestamp NOT NULL,
  PRIMARY KEY (`event_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `review_card` (
  `quiz_id` varchar(36) NOT NULL,
  `stability` double DEFAULT NULL,
  `difficulty` double DEFAULT NULL,
  `state` varchar(20) NOT NULL,
  `due_at` timestamp NOT NULL,
  `last_reviewed_at` timestamp NULL DEFAULT NULL,
  `max_stability` double DEFAULT NULL,
  PRIMARY KEY (`quiz_id`),
  KEY `idx_review_card_due` (`due_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE `review_log` (
  `id` varchar(36) NOT NULL,
  `quiz_id` varchar(36) NOT NULL,
  `grade` varchar(20) NOT NULL,
  `overdue_days` int NOT NULL,
  `reviewed_at` timestamp NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_review_log_quiz` (`quiz_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
