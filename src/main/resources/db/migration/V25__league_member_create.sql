-- 리그 v3 — 사용자 리그 개설(생성 잡과 함께 PREPARING 으로 시작)·초대 코드·퀴즈 가져가기.
--   * league.lifecycle: PREPARING(생성 중) | READY(날짜로 UPCOMING/RUNNING/ENDED 파생) | CANCELED.
--     PREPARING 인 채로 starts_at 이 지나면 조회 시 CANCELED 로 간주한다(지연 판정 — 저장값은 다음 쓰기 때 확정).
--   * league.folder_id: 사용자 리그는 생성이 끝나야 폴더가 생기므로 NULL 허용.
--   * quiz_folder.purpose: LEAGUE = 리그 문제집(개설자 소유지만 소유자 API·목록·복습에서 숨김, 복습 카드 없음).
--   * league_import: 회원별 가져간 폴더(멱등). 그 폴더를 지웠다면 다시 가져갈 때 folder_id 를 새 복사본으로 바꾼다.
ALTER TABLE `league`
  MODIFY COLUMN `folder_id` varchar(36) NULL,
  ADD COLUMN `lifecycle`         varchar(20) NOT NULL DEFAULT 'READY' AFTER `join_mode`,
  ADD COLUMN `generation_job_id` varchar(36) NULL AFTER `lifecycle`,     -- 사용자 리그의 생성 잡(quiz_generation_job)
  ADD COLUMN `invite_code`       varchar(6)  NULL AFTER `generation_job_id`, -- CODE 리그만. 대문자·숫자 6자리, 전역 유일
  ADD COLUMN `official`          tinyint(1)  NOT NULL DEFAULT 0 AFTER `invite_code`, -- 1 = 운영 리그(관리자 개설)
  ADD UNIQUE KEY `uk_league_invite_code` (`invite_code`),
  ADD KEY `idx_league_generation_job` (`generation_job_id`),
  ADD KEY `idx_league_creator` (`creator_member_id`);

-- 기존 리그는 전부 관리자 API 로 연 운영 리그다.
UPDATE `league` SET `official` = 1, `lifecycle` = 'READY';

ALTER TABLE `quiz_folder`
  ADD COLUMN `purpose` varchar(20) NOT NULL DEFAULT 'NORMAL';

CREATE TABLE `league_import` (
  `league_id`  varchar(36) NOT NULL,
  `member_id`  varchar(36) NOT NULL,
  `folder_id`  varchar(36) NOT NULL,                  -- 가져간 복사본(일반 폴더)
  `created_at` datetime(6) NOT NULL,
  PRIMARY KEY (`league_id`, `member_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
