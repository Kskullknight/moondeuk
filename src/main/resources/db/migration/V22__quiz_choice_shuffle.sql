SET NAMES utf8mb4;

-- 정답 1번 몰림 소급 정정 (DEV-420)
--
-- 생성 경로가 보기 순서를 셔플하지 않아(LLM 의 정답-첫번째 편향 + 시드 하드코딩) 기존 퀴즈의
-- 정답이 사실상 전부 1번 보기에 있다. 모의고사는 저장 순서를 그대로 복사하므로 "1번만 찍으면
-- 만점"이 된다. 저장된 보기 순서를 셔플하고 answer_number 를 재계산한다.
-- 기존 모의고사 스냅샷(exam_question_choices)은 불변 정책 그대로 — 신규 시험부터 효과가 난다.

-- 0) 시드 "쉬웠어요" 문항 문구 정정(2등급 UI 전환 DEV-412 반영) — 예시 폴더에서 원문 그대로인
--    문항만 고친다(사용자가 질문을 수정했으면 원문 불일치로 보호된다).
UPDATE quiz q
JOIN quiz_folder f ON f.folder_id = q.folder_id AND f.is_example = TRUE
SET q.question = '복습에서 "기억났어요"를 고르면?'
WHERE q.question = '복습 채점에서 "쉬웠어요"를 고르면?';

-- 1) 셔플 전에 각 퀴즈의 정답 텍스트를 보관한다 (answer_number 는 순서가 바뀌면 무효).
CREATE TEMPORARY TABLE tmp_quiz_answer AS
SELECT q.quiz_id, qc.choice AS answer_text
FROM quiz q
JOIN quiz_choices qc ON qc.quiz_id = q.quiz_id AND qc.choice_order = q.answer_number;

-- 2) 퀴즈별 무작위 재배열 순번을 만든다.
CREATE TEMPORARY TABLE tmp_new_order AS
SELECT quiz_id, choice_order AS old_order,
       ROW_NUMBER() OVER (PARTITION BY quiz_id ORDER BY RAND()) - 1 AS new_order
FROM quiz_choices;

-- 3) 순서 교체 — (quiz_id, choice_order) 복합 PK 라 자리 맞바꿈이 일시 충돌을 일으키므로
--    범위 밖 오프셋(+1000)으로 옮긴 뒤 되돌린다 (choice_order 는 0~3).
UPDATE quiz_choices qc
JOIN tmp_new_order t ON t.quiz_id = qc.quiz_id AND t.old_order = qc.choice_order
SET qc.choice_order = t.new_order + 1000;

UPDATE quiz_choices SET choice_order = choice_order - 1000 WHERE choice_order >= 1000;

-- 4) 보관해 둔 정답 텍스트로 answer_number 를 재계산한다 (보기 중복은 생성 검증이 금지한다).
UPDATE quiz q
JOIN tmp_quiz_answer a ON a.quiz_id = q.quiz_id
JOIN quiz_choices qc ON qc.quiz_id = q.quiz_id AND qc.choice = a.answer_text
SET q.answer_number = qc.choice_order;

DROP TEMPORARY TABLE tmp_quiz_answer;
DROP TEMPORARY TABLE tmp_new_order;
