-- 평탄 목록 전환(DEV-345, PR #85)으로 코드 참조가 제거된 parent_id의 2단계 정리.
-- 전제: PR #85 코드 배포 완료·구 인스턴스 종료 (2026-08-02 확인).
ALTER TABLE notion_page DROP INDEX idx_notion_page_parent;
ALTER TABLE notion_page DROP COLUMN parent_id;
