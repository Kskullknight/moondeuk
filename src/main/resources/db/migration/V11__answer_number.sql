SET NAMES utf8mb4;

-- 정답을 텍스트 대신 "정답 보기 번호(choice_order, 0-based)"로 저장한다.
-- 정답 텍스트가 항상 보기 중 하나이므로 중복이던 answer(text)를 제거하고 보기 번호로 정규화.
-- 표시용 텍스트는 조회 시 choices[answer_number] 로 해석한다.

-- quiz: answer(text) → answer_number(int). 기존 answer 를 quiz_choices 에서 번호로 환산.
ALTER TABLE quiz ADD COLUMN answer_number INT NULL;
UPDATE quiz q
    JOIN quiz_choices qc ON qc.quiz_id = q.quiz_id AND qc.choice = q.answer
    SET q.answer_number = qc.choice_order;
-- 보기가 없던 레거시 퀴즈 방어(정답 부정확할 수 있으나 어차피 객관식 출제 불가)
UPDATE quiz SET answer_number = 0 WHERE answer_number IS NULL;
ALTER TABLE quiz MODIFY COLUMN answer_number INT NOT NULL;
ALTER TABLE quiz DROP COLUMN answer;

-- exam_question: answer(text)·selected_choice(text) → answer_number(int)·selected_number(int, nullable)
ALTER TABLE exam_question ADD COLUMN answer_number INT NULL;
ALTER TABLE exam_question ADD COLUMN selected_number INT NULL;
UPDATE exam_question eq
    JOIN exam_question_choices eqc ON eqc.exam_question_id = eq.id AND eqc.choice = eq.answer
    SET eq.answer_number = eqc.choice_order;
UPDATE exam_question SET answer_number = 0 WHERE answer_number IS NULL;
UPDATE exam_question eq
    JOIN exam_question_choices eqc ON eqc.exam_question_id = eq.id AND eqc.choice = eq.selected_choice
    SET eq.selected_number = eqc.choice_order;
ALTER TABLE exam_question MODIFY COLUMN answer_number INT NOT NULL;
ALTER TABLE exam_question DROP COLUMN answer;
ALTER TABLE exam_question DROP COLUMN selected_choice;
