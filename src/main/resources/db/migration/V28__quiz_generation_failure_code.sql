-- 퀴즈 생성 잡 실패 사유 코드(클라이언트 분기용 안정 식별자). errorMessage 는 사람용 문장이라
-- 문구가 바뀌면 클라이언트 키워드 매칭이 조용히 깨졌다(Android 정합성 점검 2026-08-28).
-- 기존 실패 행은 NULL 로 두고 클라이언트가 UNKNOWN 으로 취급한다.
ALTER TABLE quiz_generation_job ADD COLUMN failure_code VARCHAR(40) NULL AFTER folder_id;
ALTER TABLE quiz_generation_job_file ADD COLUMN failure_code VARCHAR(40) NULL AFTER status;
