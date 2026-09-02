-- 애플 refresh token 을 member 테이블에서 전용 테이블로 분리 (iOS 출시 전 QA 2026-09-02)

CREATE TABLE `apple_credential` (
  `member_id` varchar(36) NOT NULL,
  `refresh_token` varchar(1024) NOT NULL,
  `created_at` datetime(6) NOT NULL,
  PRIMARY KEY (`member_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO `apple_credential` (`member_id`, `refresh_token`, `created_at`)
SELECT `member_id`, `apple_refresh_token`, NOW(6)
FROM `member`
WHERE `apple_refresh_token` IS NOT NULL;

ALTER TABLE `member` DROP COLUMN `apple_refresh_token`;
