-- DEV-671 후속 — 무료 회원의 리포트 1회 체험 기록. 회원당 1행(PK member_id)이라 두 번 쓸 수 없다.
-- 사용자가 잠긴 리포트에서 "무료로 1회 체험하기"를 눌러 고른 리포트가 report_id 다(가장 먼저 완주한 리포트 자동 공개 규칙을 대체).
-- 폴더를 지워도 행은 남는다(체험을 다시 얻는 우회 방지). 탈퇴 파기는 MemberPurgeService 가 member_id 로 지운다. FK 없음(현재 DB 관례).
CREATE TABLE `report_free_trial` (
  `member_id`  varchar(36) NOT NULL,
  `report_id`  varchar(36) NOT NULL,
  `created_at` timestamp   NOT NULL,
  PRIMARY KEY (`member_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
