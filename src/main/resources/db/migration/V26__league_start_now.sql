-- 리그 v3.1 — 사용자 리그 바로 시작.
--   * league.start_now: 1 = 시작 시각을 정하지 않고 생성 잡이 성공한 순간 시작하는 리그.
--     PREPARING 동안 starts_at 은 임시값(개설 시각)이고 응답에선 null 로 내린다. 성공 시 starts_at = 성공 시각으로 확정(READY).
--     종료 1시간 전(ends_at − 1h)까지 준비 중이면 CANCELED 로 본다(지연 판정).
--   * 기존 리그(운영·예약 시작 사용자 리그)는 전부 0.
ALTER TABLE `league`
  ADD COLUMN `start_now` tinyint(1) NOT NULL DEFAULT 0 AFTER `official`;
