-- 예시 콘텐츠 디바이스 제공 전환(DEV-511·512·513) — 가입 시드 예시 데이터 일괄 삭제.
-- 시더(ExampleQuizFolderSeeder)는 이 버전에서 제거되어 재생성되지 않는다.
-- 클라이언트 릴리스보다 먼저 배포한다 — 구버전 앱은 예시 공백, 신버전은 로컬 합성.

-- 시드 예시 모의고사 식별:
--  1) 문항이 예시 폴더(is_example=1) 퀴즈를 스냅샷한 시험 — 폴더·퀴즈는 소프트 삭제라 조인으로 잡힌다.
--  2) 퀴즈가 하드 삭제돼 조인이 끊긴 고아 시험 — 시드 이름 + 유효 문항 0건 조건.
--     이름이 같아도 실제 퀴즈를 참조하는 시험(사용자가 만든 동명 폴더의 시험)은 2)에서 제외된다.
-- 삭제 대상 ID 목록은 일반 작업용 테이블에 담는다 — 앱 계정에 CREATE TEMPORARY TABLES 권한이 없어
-- 임시 테이블은 1044 로 실패한다(2026-09-10 dev). 실패 후 재실행에 대비해 시작 시 남은 테이블을 먼저 지운다.
DROP TABLE IF EXISTS `migration_v5_example_exam`;
CREATE TABLE `migration_v5_example_exam` (
  `id` varchar(36) NOT NULL,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO `migration_v5_example_exam` (`id`)
SELECT DISTINCT `eq`.`exam_id` AS `id`
  FROM `exam_question` `eq`
  JOIN `quiz` `q` ON `q`.`quiz_id` = `eq`.`quiz_id`
  JOIN `quiz_folder` `f` ON `f`.`folder_id` = `q`.`folder_id`
 WHERE `f`.`is_example` = 1
   AND `eq`.`exam_id` IS NOT NULL
UNION
SELECT `e`.`id`
  FROM `exam` `e`
 WHERE `e`.`name` = '문득 사용법 모의고사'
   AND NOT EXISTS (SELECT 1
                     FROM `exam_question` `eq2`
                     JOIN `quiz` `q2` ON `q2`.`quiz_id` = `eq2`.`quiz_id`
                    WHERE `eq2`.`exam_id` = `e`.`id`);

DELETE `eqc`
  FROM `exam_question_choices` `eqc`
  JOIN `exam_question` `eq` ON `eq`.`id` = `eqc`.`exam_question_id`
  JOIN `migration_v5_example_exam` `t` ON `t`.`id` = `eq`.`exam_id`;

DELETE `eq`
  FROM `exam_question` `eq`
  JOIN `migration_v5_example_exam` `t` ON `t`.`id` = `eq`.`exam_id`;

DELETE `e`
  FROM `exam` `e`
  JOIN `migration_v5_example_exam` `t` ON `t`.`id` = `e`.`id`;

DROP TABLE `migration_v5_example_exam`;

-- 예시 폴더 하위 데이터 — 자식부터 삭제 (review_log → review_card → quiz_choices → quiz → 폴더)
DELETE `rl`
  FROM `review_log` `rl`
  JOIN `quiz` `q` ON `q`.`quiz_id` = `rl`.`quiz_id`
  JOIN `quiz_folder` `f` ON `f`.`folder_id` = `q`.`folder_id`
 WHERE `f`.`is_example` = 1;

DELETE `rc`
  FROM `review_card` `rc`
  JOIN `quiz` `q` ON `q`.`quiz_id` = `rc`.`quiz_id`
  JOIN `quiz_folder` `f` ON `f`.`folder_id` = `q`.`folder_id`
 WHERE `f`.`is_example` = 1;

DELETE `qc`
  FROM `quiz_choices` `qc`
  JOIN `quiz` `q` ON `q`.`quiz_id` = `qc`.`quiz_id`
  JOIN `quiz_folder` `f` ON `f`.`folder_id` = `q`.`folder_id`
 WHERE `f`.`is_example` = 1;

DELETE `q`
  FROM `quiz` `q`
  JOIN `quiz_folder` `f` ON `f`.`folder_id` = `q`.`folder_id`
 WHERE `f`.`is_example` = 1;

DELETE `qfs`
  FROM `quiz_folder_source` `qfs`
  JOIN `quiz_folder` `f` ON `f`.`folder_id` = `qfs`.`folder_id`
 WHERE `f`.`is_example` = 1;

DELETE FROM `quiz_folder` WHERE `is_example` = 1;
