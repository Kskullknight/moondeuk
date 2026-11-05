-- DEV-694 — 생성 파이프라인 큐 경로(SQS 6단계 워커). 큐 메시지는 단위 ID 만 싣고 입력·결과·상태는 여기 둔다.
--   * FK 는 선언하지 않는다(현재 DB 관례). 정리는 잡 단위 — job_id 인덱스로 지운다.
--   * 기존 테이블에는 NULL/DEFAULT 컬럼만 끝에 추가한다(블루/그린 배포 창의 구버전 INSERT 호환, INSTANT).
--   * 상태 전이는 전부 `WHERE status = 기대값` 조건부 UPDATE 로 한다 — 재전달·중복 수신을 행 상태로 흡수.
--   * republish_count/updated_at 은 정체 감시(QueueJobSweeper)가 "커밋됐지만 발행이 유실된" 단위를 다시 발행하는 데 쓴다.
--   * V24~V26 은 리그(PR #324)가 쓴다 — 리그가 먼저 머지돼야 한다(Flyway out-of-order 꺼짐).

-- ⓪·① 전사 창 하나. md·txt 는 원문 전체를 창 0 하나로(처음부터 DONE).
CREATE TABLE `generation_window` (
  `window_id`       varchar(36)  NOT NULL,
  `job_id`          varchar(36)  NOT NULL,
  `file_id`         varchar(255) NOT NULL,
  `window_index`    int          NOT NULL,   -- 파일 안 0-base 창 번호 = 청킹 도착 순서
  `page_start`      int          NULL,       -- PDF 계열만
  `page_end`        int          NULL,
  `s3_key`          varchar(1024) NULL,      -- 창 PDF(PdfSliceArtifact.s3Key), md·txt 는 NULL
  `status`          varchar(16)  NOT NULL,   -- PENDING | DONE | FAILED(빈 창으로 취급)
  `text`            mediumtext   NULL,       -- 전사 본문(<<<PAGE n>>> 포함)
  `chars`           int          NULL,
  `duration_ms`     bigint       NULL,
  `error_message`   varchar(1000) NULL,
  `republish_count` int          NOT NULL DEFAULT 0,
  `created_at`      timestamp(3) NOT NULL,
  `updated_at`      timestamp(3) NOT NULL,
  PRIMARY KEY (`window_id`),
  UNIQUE KEY `uk_generation_window` (`job_id`, `file_id`, `window_index`),
  KEY `idx_generation_window_status` (`status`, `updated_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ② 파일 하나의 청킹 커서·자투리·카운터. 청킹 워커가 FOR UPDATE 로 잠그고 next_window 부터 연속으로 끝난 창을 이어서 처리한다.
CREATE TABLE `generation_chunking` (
  `chunking_id`       varchar(36)  NOT NULL,
  `job_id`            varchar(36)  NOT NULL,
  `file_id`           varchar(255) NOT NULL,
  `status`            varchar(20)  NOT NULL,  -- PREPARING | TRANSCRIBING | CHUNKING | CHUNKED | ALL_CHUNKS_DONE | FINALIZING | FINALIZED | FAILED
  `windows_total`     int          NULL,      -- 슬라이싱 뒤 확정
  `windows_done`      int          NOT NULL DEFAULT 0,
  `windows_failed`    int          NOT NULL DEFAULT 0,
  `next_window`       int          NOT NULL DEFAULT 0,
  `sentences_total`   int          NOT NULL DEFAULT 0,
  `chunks_total`      int          NOT NULL DEFAULT 0,   -- 청킹이 끝나야(CHUNKED) 확정 — 그 전엔 지금까지 만든 수
  `chunks_done`       int          NOT NULL DEFAULT 0,   -- COMPLETED·SKIPPED·FAILED 로 끝난 청크 수
  `state_json`        mediumtext   NULL,      -- StreamingChunkingState(열린 구간·보류 세그먼트·꼬리 임베딩)
  `chunking_attempts` int          NOT NULL DEFAULT 0,   -- 청킹 연속 실패 수(독 파일 차단)
  `failure_code`      varchar(40)  NULL,
  `error_message`     varchar(1000) NULL,
  `republish_count`   int          NOT NULL DEFAULT 0,
  `finalized_at`      timestamp(3) NULL,
  `created_at`        timestamp(3) NOT NULL,
  `updated_at`        timestamp(3) NOT NULL,
  PRIMARY KEY (`chunking_id`),
  UNIQUE KEY `uk_generation_chunking` (`job_id`, `file_id`),
  KEY `idx_generation_chunking_status` (`status`, `updated_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ③ 청크 하나 = 주제 하나(chunk_id = topic.topic_id). 문장 목록은 근거 위치 찾기(EvidenceLocator)·주제 원문에 쓴다.
CREATE TABLE `generation_chunk` (
  `chunk_id`        varchar(36)  NOT NULL,
  `job_id`          varchar(36)  NOT NULL,
  `file_id`         varchar(255) NOT NULL,
  `seq`             int          NOT NULL,   -- 파일 안 1-base 청크 번호
  `status`          varchar(16)  NOT NULL,   -- PENDING | CONCEPTED | COMPLETED | SKIPPED | FAILED
  `text`            mediumtext   NOT NULL,
  `sentences_json`  mediumtext   NOT NULL,
  `knowledge_type`  varchar(20)  NULL,
  `route_reason`    varchar(1000) NULL,
  `title`           varchar(100) NULL,
  `learning_goal`   varchar(1000) NULL,
  `vocab_json`      mediumtext   NULL,       -- 단어장 청크의 단어 항목(파일 마무리에서 100개 선별)
  `batches_total`   int          NOT NULL DEFAULT 0,
  `batches_done`    int          NOT NULL DEFAULT 0,  -- DONE·FAILED 로 끝난 묶음 수
  `batches_failed`  int          NOT NULL DEFAULT 0,
  `stage`           varchar(16)  NULL,       -- 실패한 단계(concept/generate/filter)
  `error_message`   varchar(1000) NULL,
  `republish_count` int          NOT NULL DEFAULT 0,
  `created_at`      timestamp(3) NOT NULL,
  `updated_at`      timestamp(3) NOT NULL,
  PRIMARY KEY (`chunk_id`),
  UNIQUE KEY `uk_generation_chunk` (`job_id`, `file_id`, `seq`),
  KEY `idx_generation_chunk_status` (`status`, `updated_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ④·⑤ 개념 10개 묶음 하나. 생성 결과·필터 판정을 남겨 재전달 시 같은 결과로 이어 간다.
CREATE TABLE `generation_batch` (
  `batch_id`        varchar(36)  NOT NULL,
  `chunk_id`        varchar(36)  NOT NULL,
  `job_id`          varchar(36)  NOT NULL,
  `file_id`         varchar(255) NOT NULL,
  `batch_index`     int          NOT NULL,
  `status`          varchar(16)  NOT NULL,   -- PENDING | GENERATED | DONE | FAILED
  `concepts_json`   mediumtext   NOT NULL,   -- [{conceptId, index, name, definition}]
  `generated_json`  mediumtext   NULL,
  `dropped`         int          NOT NULL DEFAULT 0,
  `verdicts_json`   mediumtext   NULL,
  `kept`            int          NOT NULL DEFAULT 0,
  `error_message`   varchar(1000) NULL,
  `republish_count` int          NOT NULL DEFAULT 0,
  `created_at`      timestamp(3) NOT NULL,
  `updated_at`      timestamp(3) NOT NULL,
  PRIMARY KEY (`batch_id`),
  UNIQUE KEY `uk_generation_batch` (`chunk_id`, `batch_index`),
  KEY `idx_generation_batch_job` (`job_id`, `file_id`),
  KEY `idx_generation_batch_status` (`status`, `updated_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 생성 중 폴더 표식 — 잡 시작 시 폴더를 먼저 만들고(문항은 묶음마다 추가), 잡이 끝나면 NULL. NULL 이 아닌 동안 사용자 편집 차단.
ALTER TABLE `quiz_folder`
  ADD COLUMN `generating_job_id` varchar(36) NULL;

-- 잡 실행 경로 — ASYNC(기존 @Async 체인) | QUEUE(큐 워커). 재기동 복구가 QUEUE 잡은 실패 처리하지 않는다.
ALTER TABLE `quiz_generation_job`
  ADD COLUMN `pipeline` varchar(8) NOT NULL DEFAULT 'ASYNC';
