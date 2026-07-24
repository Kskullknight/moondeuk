-- PK 컬럼명을 관례대로 id로 통일하고, 쓰이지 않는 컬럼(status, object_type)을 제거한다
ALTER TABLE notion_connection RENAME COLUMN connection_id TO id;
ALTER TABLE notion_connection DROP COLUMN status;
ALTER TABLE notion_page RENAME COLUMN notion_page_row_id TO id;
ALTER TABLE notion_page DROP COLUMN object_type;

-- 페이지는 커넥션의 캐시이므로 커넥션이 삭제되면 함께 삭제한다
ALTER TABLE notion_page
    ADD CONSTRAINT fk_notion_page_connection
    FOREIGN KEY (connection_id) REFERENCES notion_connection (id)
    ON DELETE CASCADE;
