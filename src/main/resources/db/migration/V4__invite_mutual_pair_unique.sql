-- 맞초대(상호 초대) 이중 보상 차단 (DEV-476 QA 2026-09-03)
-- A가 B의 코드를 쓰고 B가 다시 A의 코드를 쓰면 양쪽 모두 초대자·피초대자 보상을 이중으로 받는다.
-- 순서 무관 (inviter, invitee) 쌍 키를 두고 UNIQUE로 역방향 귀속을 DB 레벨에서 차단한다.
-- pair_key 는 애플리케이션이 기록 시 계산한다(min(id):max(id), 사전순) — 익명화(purge) 시 null.

ALTER TABLE `invite_redemption`
  ADD COLUMN `pair_key` varchar(73) DEFAULT NULL;

UPDATE `invite_redemption`
SET `pair_key` = CONCAT(
      LEAST(`inviter_member_id`, `invitee_member_id`), ':',
      GREATEST(`inviter_member_id`, `invitee_member_id`))
WHERE `inviter_member_id` IS NOT NULL
  AND `invitee_member_id` IS NOT NULL;

-- 이미 발생한 맞초대 쌍(V4 이전 데이터)은 뒤 row의 pair_key를 비워 UNIQUE 생성 실패를 막는다.
-- 이미 지급된 보상은 소급 회수하지 않는다는 결정 — row 자체는 이력으로 남긴다.
UPDATE `invite_redemption` `later`
JOIN `invite_redemption` `earlier`
  ON `earlier`.`pair_key` = `later`.`pair_key`
 AND `earlier`.`id` < `later`.`id`
SET `later`.`pair_key` = NULL;

ALTER TABLE `invite_redemption`
  ADD UNIQUE KEY `uk_invite_redemption_pair` (`pair_key`);
