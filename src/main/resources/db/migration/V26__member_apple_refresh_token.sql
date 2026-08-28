-- 탈퇴 시 Sign in with Apple 연결 해제(revoke)용 — 애플 로그인 때 교환한 refresh token 보관 (DEV-448)
ALTER TABLE member ADD COLUMN apple_refresh_token VARCHAR(1024);
