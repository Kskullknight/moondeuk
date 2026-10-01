-- DEV-567 — 퀴즈 생성 잡 폴더명의 출처(USER·AUTO). 생성 완료 후 AI 제목은 AUTO 잡에만 적용한다(수동 우선).
-- NULL 허용: 이 마이그레이션 이전에 생성된 잡 행은 값이 없고, 도메인이 이를 USER로 해석해 덮어쓰지 않는다(보수적).
ALTER TABLE quiz_generation_job
    ADD COLUMN name_origin VARCHAR(20) NULL;
