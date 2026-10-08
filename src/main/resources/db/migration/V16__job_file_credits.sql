-- 2026-10 토큰 비례 개편 — 잡 파일별 차감 크레딧 스냅샷. 정산 환불이 측정 재실행 없이 이 값을 쓴다
-- (토큰은 재측정으로 바뀔 수 있어 환불을 측정값으로 재계산하면 차감액과 어긋난다).
-- NULL = 개편 전 행 — 종전 정책(파일당 1크레딧)으로 간주한다.
ALTER TABLE `quiz_generation_job_file` ADD COLUMN `credits` int DEFAULT NULL;
