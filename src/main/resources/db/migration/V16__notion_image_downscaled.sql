-- 이관 시 규격 초과로 축소·재인코딩됐는지(원본 무변경이면 FALSE) — 관측용.
-- 원래 V14의 CREATE TABLE에 들어갔던 컬럼인데, V14가 이미 적용된 뒤 파일이 수정되어
-- Flyway 체크섬 검증이 깨졌다. V14는 적용 당시 내용으로 되돌리고 컬럼은 여기서 추가한다.
-- DEFAULT FALSE: 이 컬럼이 없던 시절에 이관된 행은 축소된 적이 없다.
ALTER TABLE notion_image ADD COLUMN downscaled BOOLEAN NOT NULL DEFAULT FALSE;
