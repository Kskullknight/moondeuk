-- DEV-518 (수축 단계): V9 확장 단계에서 구버전 공존을 위해 남겨 둔 월쿼터 구조를 제거한다.
-- V9 코드(구독 크레딧 원장)가 배포된 뒤에만 적용해야 한다 — 그 코드는 아래 셋을 읽거나 쓰지 않으므로
-- 블루/그린 창에서 blue 가 깨지지 않는다. V9 와 같은 릴리스에 실어서는 안 된다.
-- balance 컬럼은 유효기간 없는(PURCHASED) 크레딧 컬럼으로 그대로 쓴다(개명하지 않음 — 개명은 릴리스 3회가 더 든다).

-- 구독분 월쿼터 카운터 — V9 가 잔여분을 구독 크레딧으로 옮겼고, 이후 아무 코드도 읽지 않는다.
DROP TABLE `generation_usage`;

-- 잡 시작 시점의 과금 방식 스냅샷(QUOTA/CREDIT) — 버킷별 GENERATION_SPEND 행(ref_id = job:{id})이 대신한다.
ALTER TABLE `quiz_generation_job` DROP COLUMN `charge_method`;

-- V9 배포 창에서 bucket 없이 INSERT 하던 구버전을 위한 기본값 — 이제 모든 INSERT 가 bucket 을 명시한다.
ALTER TABLE `credit_transaction` ALTER COLUMN `bucket` DROP DEFAULT;
