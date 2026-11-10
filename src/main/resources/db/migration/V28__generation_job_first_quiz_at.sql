-- 큐 잡의 첫 문항 공개 시각(DEV-695). ⑤ 필터가 문항을 처음 붙이는 트랜잭션에서 NULL 일 때만 채운다 — 이긴 묶음 하나만
-- quiz.generation.first_quiz 타이머를 남기고, 지표 보존 기간(15일)이 지나도 created_at 과의 차로 다시 셀 수 있게 남긴다.
-- 기존 @Async 경로의 잡은 문항을 한꺼번에 저장하므로 NULL 로 둔다.
ALTER TABLE `quiz_generation_job`
  ADD COLUMN `first_quiz_at` timestamp(3) NULL;
