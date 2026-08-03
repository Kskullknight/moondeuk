-- 노션 페이지 재업로드를 "덮어쓰기 갱신"으로 만들기 위한 식별 컬럼.
-- 같은 (member_id, notion_page_id)는 file 1건만 허용해 S3 객체·레코드 중복 누적을 막는다.
-- 기존 노션 유래 행은 원본 page id를 알 수 없어 NULL로 남는다(과거 중복·S3 고아 객체 정리는 운영 후속).
-- 파일 직접 업로드(presigned) 행은 항상 NULL — MySQL 유니크 인덱스는 NULL 중복을 허용하므로 공존 가능.
ALTER TABLE file
    ADD COLUMN notion_page_id VARCHAR(255) NULL,
    ADD CONSTRAINT uk_file_member_notion_page UNIQUE (member_id, notion_page_id);
