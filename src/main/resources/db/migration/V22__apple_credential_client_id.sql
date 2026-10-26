-- 애플 웹 로그인(Android, DEV-677) — refresh token 을 발급한 client_id(앱 번들 ID 또는 웹 서비스 ID)를 함께 보관한다.
-- 애플은 교환·revoke 를 발급한 client_id 로만 받는다. 기존 행은 NULL = 대표 번들 ID(iOS) 로 간주한다.

ALTER TABLE `apple_credential` ADD COLUMN `client_id` varchar(255) NULL AFTER `refresh_token`;
