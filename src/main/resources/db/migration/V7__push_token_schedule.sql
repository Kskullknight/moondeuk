-- 복습 due 푸시 (DEV-528) — 기기 푸시 토큰 + 유저별 다음 발사 예약.
-- 앱 사본은 "오늘 큐"만 알아 내일 이후 due 를 모른다 — 서버가 다음 due 시각에 깨운다
-- (iOS: APNs push-to-start Live Activity / AOS: FCM 데이터 메시지).

CREATE TABLE `push_token` (
  `token` varchar(512) NOT NULL,
  `member_id` varchar(36) NOT NULL,
  `platform` varchar(10) NOT NULL,
  `kind` varchar(16) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  PRIMARY KEY (`token`),
  KEY `idx_push_token_member` (`member_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 유저당 발사 예약 1건 — 채점·생성 때마다 다음 due(min dueAt > now)로 upsert 된다.
CREATE TABLE `push_schedule` (
  `member_id` varchar(36) NOT NULL,
  `next_due_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  PRIMARY KEY (`member_id`),
  KEY `idx_push_schedule_due` (`next_due_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
