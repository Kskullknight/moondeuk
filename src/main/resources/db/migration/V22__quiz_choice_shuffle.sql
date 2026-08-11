SET NAMES utf8mb4;

-- 정답 1번 몰림 소급 정정 (DEV-420) — 재작성본.
--
-- 1차 배포본은 CREATE TEMPORARY TABLE 로 정답 텍스트를 보관했는데, 앱 DB 유저(moondeuk_app —
-- moondeuk-infra/sql/bootstrap-app-user.sql)에 CREATE TEMPORARY TABLES 권한이 없어 api-dev 에서
-- 1044(Access denied)로 실패했다(로컬 테스트컨테이너는 root 라 통과). 임시 테이블 없이
-- 순수 UPDATE 만 쓴다 — 마이그레이션은 저 권한 목록 안에서만 작성한다.
--
-- 방법: 퀴즈별 고정 오프셋 k = CRC32(quiz_id) % 보기수 만큼 보기를 회전(rotation)한다.
-- 회전은 순열이므로 answer_number 도 같은 산술((기존 + k) % 보기수)로 재계산돼 정답 텍스트를
-- 따로 보관할 필요가 없다. quiz_id 가 UUID 라 k 는 퀴즈마다 사실상 균등 — 정답 위치가 0~3 에
-- 고르게 흩어진다(목표는 위치 분산이지 순서 무작위성 자체가 아니다).
-- 기존 모의고사 스냅샷(exam_question_choices)은 불변 정책 그대로 — 신규 시험부터 효과가 난다.

-- 0) 시드 "쉬웠어요" 문항 문구 정정(2등급 UI 전환 DEV-412 반영) — 예시 폴더에서 원문 그대로인
--    문항만 고친다(사용자가 질문을 수정했으면 원문 불일치로 보호된다).
UPDATE quiz q
JOIN quiz_folder f ON f.folder_id = q.folder_id AND f.is_example = TRUE
SET q.question = '복습에서 "기억났어요"를 고르면?'
WHERE q.question = '복습 채점에서 "쉬웠어요"를 고르면?';

-- 1) 보기 회전 — (quiz_id, choice_order) 복합 PK 라 자리 이동이 일시 충돌을 일으키므로
--    범위 밖 오프셋(+1000)으로 옮긴 뒤 되돌린다 (choice_order 는 0~3).
--    같은 테이블 참조는 파생 테이블(materialize)로 감싼다 — 1093 회피.
UPDATE quiz_choices qc
JOIN (SELECT quiz_id, COUNT(*) AS cnt FROM quiz_choices GROUP BY quiz_id) c
  ON c.quiz_id = qc.quiz_id
SET qc.choice_order = ((qc.choice_order + CRC32(qc.quiz_id) % c.cnt) % c.cnt) + 1000;

UPDATE quiz_choices SET choice_order = choice_order - 1000 WHERE choice_order >= 1000;

-- 2) answer_number 도 같은 오프셋으로 재계산 — 보기가 있고 번호가 유효 범위인 퀴즈만.
--    (보기 없는 레거시 퀴즈는 조인에서 빠져 그대로 둔다.)
UPDATE quiz q
JOIN (SELECT quiz_id, COUNT(*) AS cnt FROM quiz_choices GROUP BY quiz_id) c
  ON c.quiz_id = q.quiz_id
SET q.answer_number = (q.answer_number + CRC32(q.quiz_id) % c.cnt) % c.cnt
WHERE q.answer_number BETWEEN 0 AND c.cnt - 1;
