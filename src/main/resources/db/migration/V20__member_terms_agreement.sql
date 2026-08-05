-- DEV-383: 약관 동의를 계정 단위로 저장 — 재로그인 시 동의 화면 재노출 방지.
-- 버전은 약관 시행일(날짜) 문자열이며 완전 일치로 비교한다.
-- 기존 회원은 초기 약관(2026-08-05 시행판)에 동의한 것으로 백필한다(탈퇴 회원 포함 — 동의는 계정 단위, 복구 후에도 유지).
-- terms_agreed_at 은 실제 동의 시각을 알 수 없어 NULL 로 남긴다(백필 표식).
ALTER TABLE member ADD COLUMN terms_agreed BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE member ADD COLUMN terms_agreed_at DATETIME(6) NULL;
ALTER TABLE member ADD COLUMN terms_version VARCHAR(20) NULL;
UPDATE member SET terms_agreed = TRUE, terms_version = '2026-08-05';
