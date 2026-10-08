-- 2026-10 토큰 비례 크레딧 개편 전환 (1크레딧 = 1만 토큰 = 30원, 기존 파일당 1크레딧 = 300원의 ×10 등가 전환).
--   1) 영구 잔액(PURCHASED) ×10 — 원장에 +9배 POLICY_CONVERSION 행을 남기고 잔액을 10배로 올린다.
--      음수 잔액(팩 환불 미회수 부채)은 전환하지 않는다 — 부채를 10배로 불리면 회원 손해다.
--   2) 구독 잔액(SUBSCRIPTION)은 영구로 이관 — 프리미엄이 무제한(무차감)이 되면서 구독 크레딧 개념이 사라진다.
--      "이월 없는 크레딧을 ×10 영구로" — 소멸이 아니라 선물(2026-10-08 사용자 확정, 구독자 민원 0 목표).
--   전환 내역은 원장이 자체 설명한다 — 클라이언트 크레딧 내역에 "크레딧 개편 +N"으로 노출된다.

-- 1) 영구 잔액 ×10 전환 행 (ref_id = member_id 가 멱등 키 — 재실행돼도 이중 지급 없음)
INSERT INTO `credit_transaction` (`member_id`, `amount`, `type`, `bucket`, `ref_id`, `created_at`)
SELECT c.`member_id`, c.`balance` * 9, 'POLICY_CONVERSION', 'PURCHASED', c.`member_id`, NOW(6)
FROM `member_credit` c
WHERE c.`balance` > 0
  AND NOT EXISTS (
      SELECT 1 FROM `credit_transaction` t
      WHERE t.`type` = 'POLICY_CONVERSION' AND t.`ref_id` = c.`member_id` AND t.`bucket` = 'PURCHASED');

-- 2-a) 구독 잔액 소멸 행 (원장 정합 — 구독 버킷에서 나간 기록)
INSERT INTO `credit_transaction` (`member_id`, `amount`, `type`, `bucket`, `ref_id`, `created_at`)
SELECT c.`member_id`, -c.`subscription_balance`, 'SUBSCRIPTION_EXPIRE', 'SUBSCRIPTION',
       CONCAT('policy-v15:', c.`member_id`), NOW(6)
FROM `member_credit` c
WHERE c.`subscription_balance` > 0
  AND NOT EXISTS (
      SELECT 1 FROM `credit_transaction` t
      WHERE t.`type` = 'SUBSCRIPTION_EXPIRE' AND t.`ref_id` = CONCAT('policy-v15:', c.`member_id`)
        AND t.`bucket` = 'SUBSCRIPTION');

-- 2-b) 구독 잔액 ×10 영구 이관 행 (ref_id 에 'sub:' 접두 — 1)의 행과 멱등 키가 겹치지 않게)
INSERT INTO `credit_transaction` (`member_id`, `amount`, `type`, `bucket`, `ref_id`, `created_at`)
SELECT c.`member_id`, c.`subscription_balance` * 10, 'POLICY_CONVERSION', 'PURCHASED',
       CONCAT('sub:', c.`member_id`), NOW(6)
FROM `member_credit` c
WHERE c.`subscription_balance` > 0
  AND NOT EXISTS (
      SELECT 1 FROM `credit_transaction` t
      WHERE t.`type` = 'POLICY_CONVERSION' AND t.`ref_id` = CONCAT('sub:', c.`member_id`)
        AND t.`bucket` = 'PURCHASED');

-- 3) 잔액 반영 — 양수 영구 잔액 ×10 + 구독 잔액 ×10 이관, 구독 잔액은 0으로.
--    1)~2)의 NOT EXISTS 멱등 가드와 달리 이 UPDATE 는 재실행 멱등이 아니다 — Flyway 가 1회 실행을 보장한다.
UPDATE `member_credit`
SET `balance` = (CASE WHEN `balance` > 0 THEN `balance` * 10 ELSE `balance` END)
              + (CASE WHEN `subscription_balance` > 0 THEN `subscription_balance` * 10 ELSE 0 END),
    `subscription_balance` = 0;
