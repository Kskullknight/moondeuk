-- DEV-373: 퀴즈별 생성 원본 소스 스냅샷 — 출처 표시가 실제 생성 소스와 일치하도록.
-- 스냅샷 방식: 소스(file 행)가 삭제/변경돼도 표시가 유지된다.

ALTER TABLE quiz
    ADD COLUMN source_file_id VARCHAR(36)   NULL,
    ADD COLUMN source_name    VARCHAR(1024) NULL,
    ADD COLUMN source_type    VARCHAR(20)   NULL;

-- 백필 1: 단일 소스 폴더의 퀴즈는 그 소스로 귀속할 수 있다.
-- 복수 소스 폴더는 퀴즈-소스 매핑 기록이 없어 소급 불가 — NULL 유지(클라가 "출처 없음" 처리).
-- source_type 은 quiz_folder_source.source_type 이 아니라 file.notion_page_id 로 판정한다 —
-- 생성 서비스가 노션 유래도 FILE 로 저장해 온 버그로 기존 값이 부정확하다.
UPDATE quiz q
    JOIN quiz_folder qf ON qf.folder_id = q.folder_id
    JOIN (SELECT folder_id, MIN(file_id) AS file_id
          FROM quiz_folder_source
          GROUP BY folder_id
          HAVING COUNT(*) = 1) s ON s.folder_id = qf.folder_id
    JOIN file f ON f.id = s.file_id
SET q.source_file_id = s.file_id,
    q.source_name    = f.name,
    q.source_type    = CASE WHEN f.notion_page_id IS NULL THEN 'FILE' ELSE 'NOTION' END;

-- 백필 2: 폴더 소스의 잘못된 타입 교정 — 노션 유래(file.notion_page_id 있음)인데 FILE 로 저장된 행.
UPDATE quiz_folder_source s
    JOIN file f ON f.id = s.file_id
SET s.source_type = 'NOTION'
WHERE f.notion_page_id IS NOT NULL
  AND s.source_type = 'FILE';
