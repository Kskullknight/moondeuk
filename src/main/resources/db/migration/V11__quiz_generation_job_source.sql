-- DEV-571 — 퀴즈 생성 잡의 클라이언트 선언 업로드 출처(FILE·IMAGE). PostHog source_type 계측에 쓴다.
-- 이미지(촬영·앨범)는 클라에서 스캔 PDF로 변환돼 업로드되므로 서버는 파일과 구분하지 못한다 — 클라만 아는 값.
-- NULL 허용: 이 마이그레이션 이전에 생성된 잡 행은 값이 없고, 도메인이 이를 FILE로 해석한다.
ALTER TABLE quiz_generation_job
    ADD COLUMN source VARCHAR(20) NULL;
