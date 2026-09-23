-- DEV-518 (확장 단계): 구독 크레딧을 크레딧 원장으로 통합한다. 추가만 하고 아무것도 지우지 않는다 —
-- 블루/그린 배포에서 이 마이그레이션이 도는 동안 구버전(blue)이 트래픽을 받고 있으므로, 구버전이 읽고 쓰는
-- balance 컬럼·generation_usage 테이블·charge_method 컬럼은 그대로 둔다(수축 단계 마이그레이션에서 제거).
--   member_credit.balance              = 유효기간 없는 크레딧(PURCHASED 버킷) — 이름 유지
--   member_credit.subscription_balance = 구독 크레딧(SUBSCRIPTION 버킷, 이월 없음) — 신규

ALTER TABLE `member_credit`
  ADD COLUMN `subscription_balance` int NOT NULL DEFAULT '0' AFTER `member_id`;

-- 기존 원장 행은 전부 유효기간 없는 크레딧. DEFAULT 는 구버전이 bucket 없이 INSERT 하는 배포 창을 위한 것.
ALTER TABLE `credit_transaction`
  ADD COLUMN `bucket` varchar(20) NOT NULL DEFAULT 'PURCHASED' AFTER `type`;

-- 한 잡의 차감·환불이 버킷별로 2행이 될 수 있어 멱등 키에 bucket 을 포함한다.
ALTER TABLE `credit_transaction`
  DROP INDEX `uk_credit_transaction_type_ref`,
  ADD UNIQUE KEY `uk_credit_transaction_type_ref_bucket` (`type`, `ref_id`, `bucket`);

-- 1) 미완료 잡 선정리. 배포 재기동으로 어차피 중단되는 잡이고, 새 코드는 잡별 차감 행(job:{id})이 없는
--    잡을 환불하지 못하므로 여기서 종전 규칙대로 전량 되돌린다(재기동 복구가 하던 일).
--    CREDIT 잡: 파일 수만큼 유효기간 없는 크레딧으로 환불. 환불 키는 새 코드와 같아 재정산돼도 이중 환불이 없다.
--    잔액을 먼저 올리고 원장 행을 남긴다 — 두 문장이 같은 조건(아직 환불 행이 없는 잡)을 보게 하기 위해서다.
UPDATE `member_credit` c
JOIN (
  SELECT j.`member_id`, COUNT(*) AS refunded
  FROM `quiz_generation_job` j
  JOIN `quiz_generation_job_file` f ON f.`job_id` = j.`job_id`
  WHERE j.`status` IN ('PENDING', 'RUNNING') AND j.`charge_method` = 'CREDIT'
    AND NOT EXISTS (
      SELECT 1 FROM `credit_transaction` t
      WHERE t.`type` = 'GENERATION_REFUND' AND t.`ref_id` = CONCAT('job:', j.`job_id`))
  GROUP BY j.`member_id`
) r ON r.`member_id` = c.`member_id`
SET c.`balance` = c.`balance` + r.refunded, c.`updated_at` = NOW(6);

INSERT INTO `credit_transaction` (`member_id`, `amount`, `type`, `bucket`, `ref_id`, `created_at`)
SELECT j.`member_id`, COUNT(*), 'GENERATION_REFUND', 'PURCHASED', CONCAT('job:', j.`job_id`), NOW(6)
FROM `quiz_generation_job` j
JOIN `quiz_generation_job_file` f ON f.`job_id` = j.`job_id`
WHERE j.`status` IN ('PENDING', 'RUNNING') AND j.`charge_method` = 'CREDIT'
  AND NOT EXISTS (
    SELECT 1 FROM (SELECT `ref_id` FROM `credit_transaction` WHERE `type` = 'GENERATION_REFUND') t
    WHERE t.`ref_id` = CONCAT('job:', j.`job_id`))
GROUP BY j.`job_id`, j.`member_id`;

--    QUOTA 잡: 현재 결제 주기 사용량에서 예약분을 해제해 아래 지급량 계산에 반영한다. 기간 키는 구독 만료 시각의
--    epoch millis 문자열(QuotaService.currentPeriodKey). 앱은 JDBC serverTimezone=UTC 로 expires_at 의 벽시계 값을
--    UTC 로 읽으므로, DB 세션 시간대와 무관하게 같은 값이 나오도록 UNIX_TIMESTAMP 가 아닌 벽시계 기준 초 차이로
--    계산한다(세션이 UTC 면 둘은 같다). expires_at 은 초 단위 timestamp 라 밀리초는 항상 000 이다.
UPDATE `generation_usage` u
JOIN `member_subscription` s
  ON s.`member_id` = u.`member_id`
 AND u.`period_key` = CAST(TIMESTAMPDIFF(SECOND, '1970-01-01 00:00:00', s.`expires_at`) * 1000 AS CHAR)
JOIN (
  SELECT j.`member_id`, COUNT(*) AS reserved
  FROM `quiz_generation_job` j
  JOIN `quiz_generation_job_file` f ON f.`job_id` = j.`job_id`
  WHERE j.`status` IN ('PENDING', 'RUNNING') AND j.`charge_method` = 'QUOTA'
  GROUP BY j.`member_id`
) q ON q.`member_id` = u.`member_id`
SET u.`file_count` = GREATEST(u.`file_count` - q.reserved, 0);

-- 2) 활성 구독자에게 이번 결제 주기의 잔여 한도(10 - 사용량)를 구독 크레딧으로 1회 지급한다.
--    10 은 배포 시점의 app.billing.quota.premium-monthly-files 기본값(인프라에서 재정의한 적 없음 — 2026-09-21 확인).
--    ref_id 가 멱등 키라 같은 회원에게 두 번 지급되지 않는다.
INSERT INTO `credit_transaction` (`member_id`, `amount`, `type`, `bucket`, `ref_id`, `created_at`)
SELECT s.`member_id`, GREATEST(10 - COALESCE(u.`file_count`, 0), 0), 'SUBSCRIPTION_GRANT', 'SUBSCRIPTION',
       CONCAT('migration:v9:', s.`member_id`), NOW(6)
FROM `member_subscription` s
LEFT JOIN `generation_usage` u
  ON u.`member_id` = s.`member_id`
 AND u.`period_key` = CAST(TIMESTAMPDIFF(SECOND, '1970-01-01 00:00:00', s.`expires_at`) * 1000 AS CHAR)
WHERE s.`expires_at` > UTC_TIMESTAMP() AND GREATEST(10 - COALESCE(u.`file_count`, 0), 0) > 0;

INSERT INTO `member_credit` (`member_id`, `subscription_balance`, `balance`, `updated_at`)
SELECT t.`member_id`, t.`amount`, 0, NOW(6)
FROM `credit_transaction` t
WHERE t.`type` = 'SUBSCRIPTION_GRANT' AND t.`ref_id` = CONCAT('migration:v9:', t.`member_id`)
ON DUPLICATE KEY UPDATE `subscription_balance` = `subscription_balance` + t.`amount`, `updated_at` = NOW(6);
