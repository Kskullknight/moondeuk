-- 번갈아 내보내기를 모든 큐 단계로 — V30 은 전사 창(transcribe-window)만 다뤘다. 파일 준비·개념·생성·필터 큐도 큐가 하나라
-- 큰 문서가 단위를 한꺼번에 세우면 뒤에 온 퀴즈 생성 작업이 그 뒤에서 기다린다. 단계마다 같은 두 시각을 둔다.
--   published_at  그 단계 큐에 세운 시각. NULL 이면 큐 밖에서 차례를 기다리는 단위
--   started_at    워커가 처음 꺼낸 시각
-- 묶음(generation_batch)은 생성(PENDING)과 필터(GENERATED) 두 단계를 거치므로 필터용 시각을 따로 둔다.
-- NULL 컬럼만 끝에 추가한다(배포 창의 구버전 INSERT 호환). 구버전이 넣은 단위는 워커가 꺼낼 때 두 시각을 함께 채운다.
ALTER TABLE `generation_chunking`
  ADD COLUMN `published_at` timestamp(3) NULL,
  ADD COLUMN `started_at`   timestamp(3) NULL;

ALTER TABLE `generation_chunk`
  ADD COLUMN `published_at` timestamp(3) NULL,
  ADD COLUMN `started_at`   timestamp(3) NULL;

ALTER TABLE `generation_batch`
  ADD COLUMN `published_at`        timestamp(3) NULL,
  ADD COLUMN `started_at`          timestamp(3) NULL,
  ADD COLUMN `filter_published_at` timestamp(3) NULL,
  ADD COLUMN `filter_started_at`   timestamp(3) NULL;
