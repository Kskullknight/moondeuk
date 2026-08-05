-- DEV-394: 가입 시 시드되는 예시 폴더 구분 — 클라이언트가 잠금화면 큐에서만 제외한다.
ALTER TABLE quiz_folder ADD COLUMN is_example BOOLEAN NOT NULL DEFAULT FALSE;
