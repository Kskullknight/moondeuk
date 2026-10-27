-- DEV-634 — 약점 기반 후속 퀴즈 재생성. 끝에 NULL/DEFAULT 컬럼만 추가(INSTANT). FK 없음(현재 DB 관례, V18 과 동일).
--   quiz_folder.regenerated_at      마지막 재생성 성공 시각 — 다음 회독 창의 하한·"이 리포트 뒤에 재생성됨" 판정 기준
--   quiz_folder.regeneration_job_id 재생성 선점 락(폴더 단위). 잠근 잡이 끝나면(SUCCEEDED/FAILED) 다음 선점이 덮어쓴다
--   report_free_trial.regenerated_at 무료 1회 재생성 소진 시각(성공 시에만 기록)
--   folder_report.regenerated_at    이 회독이 시작될 때 폴더의 regenerated_at 스냅샷 — 창 하한. NULL = 재생성 전 시작한 회독
--   quiz_generation_job.mode/target_folder_id/source_report_id  REGENERATE 잡 식별(파일 0건·크레딧 0)
ALTER TABLE `quiz_folder`
  ADD COLUMN `regenerated_at` timestamp NULL,
  ADD COLUMN `regeneration_job_id` varchar(36) NULL;
ALTER TABLE `report_free_trial`
  ADD COLUMN `regenerated_at` timestamp NULL;
ALTER TABLE `quiz_generation_job`
  ADD COLUMN `mode` varchar(16) NOT NULL DEFAULT 'GENERATE',
  ADD COLUMN `target_folder_id` varchar(36) NULL,
  ADD COLUMN `source_report_id` varchar(36) NULL;
ALTER TABLE `folder_report`
  ADD COLUMN `regenerated_at` timestamp NULL;
