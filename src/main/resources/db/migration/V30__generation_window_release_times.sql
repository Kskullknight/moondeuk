-- 전사 창 번갈아 내보내기. 큰 문서 하나가 창을 전부 transcribe-window 큐에 먼저 세우면 뒤에 온 퀴즈 생성 작업의 창이 그 뒤에서
-- 기다린다(11/11 운영: 166창 뒤 24쪽 문서 첫 문항 27분). 창 행은 지금처럼 자르는 대로 넣되, 큐에는 퀴즈 생성 작업마다
-- 정해진 수(기본 1)만 세우고 워커가 창을 꺼낼 때 다음 창을 세운다.
--   published_at  큐에 세운 시각. NULL 이면 아직 큐 밖에서 기다리는 창
--   started_at    워커가 처음 꺼낸 시각. published_at 은 있고 started_at 이 NULL 이면 큐에서 기다리는 창
-- NULL 컬럼만 끝에 추가한다(배포 창의 구버전 INSERT 호환) — 구버전이 넣은 창은 published_at 이 NULL 이지만 메시지는 이미 큐에 있다.
-- 워커가 꺼낼 때 두 시각을 함께 채우므로 다시 세우지 않는다.
ALTER TABLE `generation_window`
  ADD COLUMN `published_at` timestamp(3) NULL,
  ADD COLUMN `started_at`   timestamp(3) NULL;
