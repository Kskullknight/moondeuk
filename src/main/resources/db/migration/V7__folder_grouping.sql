-- DEV-248 파트 A: 폴더 다중 소스 — quiz_folder.file_id/source_type → quiz_folder_source
CREATE TABLE quiz_folder_source (
    folder_id   VARCHAR(36)  NOT NULL,
    file_id     VARCHAR(255) NOT NULL,
    source_type VARCHAR(20)  NOT NULL,
    PRIMARY KEY (folder_id, file_id)
);

INSERT INTO quiz_folder_source (folder_id, file_id, source_type)
SELECT folder_id, file_id, source_type FROM quiz_folder;

ALTER TABLE quiz_folder DROP COLUMN file_id;
ALTER TABLE quiz_folder DROP COLUMN source_type;

-- DEV-248 파트 B: 잡 폴더 단위 전환 — 파일 목록 자식 테이블 + 확정 폴더명
CREATE TABLE quiz_generation_job_file (
    job_id        VARCHAR(36)   NOT NULL,
    file_order    INT           NOT NULL,
    file_id       VARCHAR(255)  NOT NULL,
    file_name     VARCHAR(1024) NOT NULL,
    status        VARCHAR(20)   NOT NULL,
    error_message VARCHAR(1024) NULL,
    PRIMARY KEY (job_id, file_order)
);

-- 기존 잡(파일 1개) 이관: 파일명은 file 테이블에서, 없으면 fileId 그대로
INSERT INTO quiz_generation_job_file (job_id, file_order, file_id, file_name, status, error_message)
SELECT j.job_id, 0, j.source_reference, COALESCE(f.name, j.source_reference),
       CASE WHEN j.status = 'SUCCEEDED' THEN 'SUCCEEDED'
            WHEN j.status = 'FAILED' THEN 'FAILED'
            ELSE 'PENDING' END,
       j.error_message
FROM quiz_generation_job j
         LEFT JOIN file f ON f.id = j.source_reference;

ALTER TABLE quiz_generation_job ADD COLUMN folder_name VARCHAR(1024) NULL;
UPDATE quiz_generation_job j
    LEFT JOIN quiz_folder qf ON qf.folder_id = j.folder_id
SET j.folder_name = COALESCE(qf.name, '(이전 생성 작업)');
ALTER TABLE quiz_generation_job MODIFY folder_name VARCHAR(1024) NOT NULL;
ALTER TABLE quiz_generation_job DROP COLUMN source_reference;
ALTER TABLE quiz_generation_job DROP COLUMN source_type;
