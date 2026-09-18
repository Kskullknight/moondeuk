-- 부하테스트(2026-09-18, 60 VU)에서 확인된 풀스캔 제거.
--
-- quiz.folder_id: 폴더별 퀴즈 조회·개수 집계가 조회당 퀴즈 전체를 스캔했다
--   (EXPLAIN type=ALL, 시드 9,000행 기준 호출당 ~8,800행 examined).
--   폴더 목록 API p95 553ms의 주 원인.
-- quiz_folder.member_id: 멤버별 폴더 목록이 테이블 전체를 스캔한다.
--   현재는 행이 적어 체감 없지만 사용자 수에 비례해 악화되는 구조.
CREATE INDEX idx_quiz_folder_id ON quiz (folder_id);
CREATE INDEX idx_quiz_folder_member ON quiz_folder (member_id);
