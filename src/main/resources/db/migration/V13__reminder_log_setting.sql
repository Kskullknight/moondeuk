-- 리마인더 푸시 (DEV-592) — 발송 이력(중복 방지·효과 측정) + 수신 설정(행 없음 = 수신).

CREATE TABLE `reminder_log` (
  `member_id` varchar(36) NOT NULL,
  `kind` varchar(20) NOT NULL,
  `sent_at` datetime(6) NOT NULL,
  PRIMARY KEY (`member_id`,`kind`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `reminder_setting` (
  `member_id` varchar(36) NOT NULL,
  `enabled` tinyint(1) NOT NULL DEFAULT '1',
  `updated_at` datetime(6) NOT NULL,
  PRIMARY KEY (`member_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
