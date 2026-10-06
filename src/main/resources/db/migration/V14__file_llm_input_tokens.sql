-- DEV-606 — 파일별 LLM 입력 토큰 수(system 프롬프트 + 문서 + 이미지, 상한 판정 값). 퀴즈 생성 요청 때 측정해 덮어쓴다.
-- NULL 허용: 아직 측정 전이거나(이 마이그레이션 이전 행 포함, backfill 없음) 노션 재가져오기로 내용이 바뀐 행.
ALTER TABLE file
    ADD COLUMN llm_input_tokens INT NULL;
