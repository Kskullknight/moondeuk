-- 범용 인앱 공지 (DEV-619) — 크레딧 개편·프리미엄 출시 고지.
-- audience: ALL(전원) | PREMIUM(구독 활성 회원만 노출).
-- 확인(ack)은 회원별 기록 — PK(announcement_id, member_id)로 재확인이 멱등이다 (reminder_log 패턴).
CREATE TABLE `announcement` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `audience` varchar(20) NOT NULL,
  `title` varchar(255) NOT NULL,
  `body` text NOT NULL,
  `created_at` datetime(6) NOT NULL,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `announcement_ack` (
  `announcement_id` bigint NOT NULL,
  `member_id` varchar(36) NOT NULL,
  `acked_at` datetime(6) NOT NULL,
  PRIMARY KEY (`announcement_id`, `member_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
