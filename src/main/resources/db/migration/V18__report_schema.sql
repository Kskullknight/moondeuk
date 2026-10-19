-- DEV-626 — 2.0 리포트용 스키마(ERD v8). 신규 테이블 3개 + quiz/review_log 에 nullable 컬럼 5개.
-- 추가만 하고 아무것도 지우거나 바꾸지 않는다.
--   * FK 는 선언하지 않는다 — 현재 DB 관례(quiz·review_log 등 모두 논리 참조). 삭제 순서는 MemberPurgeService 가 책임진다.
--   * 새 컬럼은 전부 NULL 허용 — 블루/그린 배포 창에서 구버전(blue)이 구 컬럼 목록으로 INSERT 하기 때문.
--     backfill 은 없다(기존 퀴즈는 topic_id NULL 로 남고, 도메인이 "리포트 대상 아님"으로 해석).
--   * MySQL 은 DDL 을 트랜잭션으로 묶지 못하므로 문장 하나가 원자성의 단위다. 중간 실패 시
--     flyway_schema_history 의 version=18, success=0 행과 남은 객체를 확인한다(docs/changes/2026-10-19-report-schema.md).

-- 신규 1. 청크 = 주제. 청크 원문을 저장해 재생성 때 전사·청킹을 다시 하지 않는다.
CREATE TABLE `topic` (
  `topic_id`       varchar(36)  NOT NULL,
  `folder_id`      varchar(36)  NOT NULL,
  `file_id`        varchar(255) NOT NULL,   -- quiz_folder_source.file_id 와 같은 타입
  `seq`            int          NOT NULL,   -- 문서 안 순서
  `title`          varchar(100) NOT NULL,
  `source_text`    mediumtext   NOT NULL,   -- <<<PAGE n>>> 구분자 포함
  `knowledge_type` varchar(20)  NOT NULL,   -- enum KnowledgeType: FACT | PROCESS | RULE | QUANTITATIVE | SCENARIO
  `created_at`     timestamp    NOT NULL,
  PRIMARY KEY (`topic_id`),
  KEY `idx_topic_folder_file` (`folder_id`, `file_id`, `seq`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 신규 2. 청크 안 개념(팩트형 주제면 용어 하나가 개념 하나).
CREATE TABLE `concept` (
  `concept_id` varchar(36)  NOT NULL,
  `topic_id`   varchar(36)  NOT NULL,
  `name`       varchar(255) NOT NULL,       -- 개념명 또는 앞면
  `definition` text         NOT NULL,       -- 한 줄 정의 또는 뒷면
  `created_at` timestamp    NOT NULL,
  PRIMARY KEY (`concept_id`),
  KEY `idx_concept_topic` (`topic_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 신규 3. 획독(폴더의 활성 퀴즈가 있는 주제를 모두 1회 이상 푸는 단위) 기록.
-- 리포트 내용은 저장하지 않고 열 때 period_start ~ completed_at 기간으로 계산한다.
CREATE TABLE `folder_report` (
  `report_id`    varchar(36) NOT NULL,
  `folder_id`    varchar(36) NOT NULL,
  `cycle_no`     int         NOT NULL,      -- 몇 번째 획독인지
  `period_start` timestamp   NOT NULL,      -- 획독 시작 시각
  `completed_at` timestamp   NULL DEFAULT NULL, -- 획독 완료 시각. NULL = 진행 중(폴더당 하나)
  `read_at`      timestamp   NULL DEFAULT NULL, -- 읽은 시각. NULL = 닫힌 봉투
  PRIMARY KEY (`report_id`),
  UNIQUE KEY `uk_folder_report_cycle` (`folder_id`, `cycle_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 추가 1. 퀴즈가 어느 주제·개념에서 나왔고 근거가 원문 어디인지.
-- 끝에 NULL 컬럼 추가 = INSTANT(메타데이터만). 명시해 두어 INSTANT 불가 시 조용히 테이블 복사로 떨어지지 않게 한다.
ALTER TABLE `quiz`
  ADD COLUMN `topic_id`          varchar(36) NULL,   -- 나온 주제
  ADD COLUMN `concept_id`        varchar(36) NULL,   -- 묻는 개념(범위 밖이면 NULL)
  ADD COLUMN `evidence_sentence` text        NULL,   -- 청크 원문에서 찾은 근거 문장
  ALGORITHM=INSTANT;

-- 추가 1-b. 인덱스는 INSTANT 불가 → 온라인 빌드(행 수에 비례). 별도 문장으로 분리.
ALTER TABLE `quiz`
  ADD INDEX `idx_quiz_topic`   (`topic_id`),
  ADD INDEX `idx_quiz_concept` (`concept_id`),
  ALGORITHM=INPLACE, LOCK=NONE;

-- 추가 2. 풀이 기록은 review_log 를 그대로 쓴다. 정답 여부는 기존 grade 로 판단(GOOD 만 정답 집계).
ALTER TABLE `review_log`
  ADD COLUMN `selected_choice` varchar(2000) NULL,   -- 고른 보기 원문(quiz_choices.choice 와 같은 길이). NULL = 모르겠어요 또는 기존 행
  ADD COLUMN `source`          varchar(20)   NULL,   -- enum ReviewSource: LOCKSCREEN | APP
  ALGORITHM=INSTANT;
