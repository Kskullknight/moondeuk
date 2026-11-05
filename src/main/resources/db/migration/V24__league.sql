-- DEV-668 — 리그(v2): 운영진이 운영 계정 폴더 하나로 개설하고, 시작과 함께 폴더의 전체 문제가 열려 종료 전까지 언제든 이어서 푼다.
--   * 하루 배정 없음. 기간 경계는 KST 자정 — starts_at = 시작일 00:00, ends_at = (종료일+1) 00:00(배타). 상태 컬럼 없음(파생).
--   * 점수·순위는 저장하지 않고 league_attempt 를 조회 시 집계한다. FK 는 기존 스키마 관례대로 두지 않는다.
--   * 리그 풀이는 review_card·review_log 와 완전히 분리된다(FSRS·리포트 불변).
CREATE TABLE `league` (
  `league_id`         varchar(36)  NOT NULL,
  `title`             varchar(200) NOT NULL,
  `folder_id`         varchar(36)  NOT NULL,          -- 운영 계정 폴더(quiz_folder). 읽기 전용 참조
  `creator_member_id` varchar(36)  NOT NULL,          -- 1단계 Admin 회원. 2단계 사용자 개설 대비
  `join_mode`         varchar(20)  NOT NULL,          -- 1단계 PUBLIC 고정. 2단계 CODE
  `starts_at`         timestamp    NOT NULL,          -- 시작일 00:00 KST
  `ends_at`           timestamp    NOT NULL,          -- (종료일+1) 00:00 KST, 배타
  `created_at`        datetime(6)  NOT NULL,          -- 목록 최신순 정렬 키 — 초 단위 timestamp 는 같은 초 개설이 묶여 순서가 흔들린다
  PRIMARY KEY (`league_id`),
  KEY `idx_league_ends_at` (`ends_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `league_participant` (
  `league_id` varchar(36) NOT NULL,
  `member_id` varchar(36) NOT NULL,
  `nickname`  varchar(30) NOT NULL,                   -- 리그 내 유일(collation 이 대소문자 무시)
  `joined_at` datetime(6) NOT NULL,                   -- 순위 동점 3차 기준(참가순)
  PRIMARY KEY (`league_id`, `member_id`),
  UNIQUE KEY `uk_league_participant_nickname` (`league_id`, `nickname`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 풀이 기록. 한 문항은 리그당 회원마다 한 번 — PK 가 막고 INSERT IGNORE 로 기록한다(동시 2건도 하나만).
-- 미풀이 행은 없다(안 푼 문제 = 오답은 집계 시 전체 문제 수를 분모로 써서 반영). (league_id, member_id) 조회는 PK 왼쪽 접두로 충분하다.
CREATE TABLE `league_attempt` (
  `league_id`       varchar(36)   NOT NULL,
  `member_id`       varchar(36)   NOT NULL,
  `quiz_id`         varchar(36)   NOT NULL,
  `selected_choice` varchar(2000) NULL DEFAULT NULL,  -- 고른 보기 원문(quiz_choices.choice 와 같은 길이). NULL = 모르겠어요
  `correct`         tinyint(1)    NOT NULL,           -- 서버 채점 결과
  `elapsed_ms`      int           NOT NULL,           -- 앱이 측정한 풀이 시간(ms). 서버가 120000 초과를 120000 으로 클램프
  `answered_at`     datetime(6)   NOT NULL,
  PRIMARY KEY (`league_id`, `member_id`, `quiz_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
