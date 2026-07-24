SET NAMES utf8mb4;

-- 퀴즈 객관식 보기 (DEV-245)
--
-- 생성 시점에 만든 객관식 보기를 영속화해 모의고사·복습에서 그대로 재사용한다(매번 재생성 금지).
-- exam_question_choices 와 동일한 @ElementCollection(List<String>) 패턴 — quiz(review.quiz) 소유,
-- @OrderColumn(choice_order) 로 보기 순서를 보존한다. 정답은 quiz.answer 텍스트와 일치하는 보기.
-- V1 과 동일하게 FK 제약 없이 (quiz_id, choice_order) 복합 PK 만 둔다(관계는 JPA 가 관리).
CREATE TABLE quiz_choices (
    quiz_id      VARCHAR(36)   NOT NULL,
    choice_order INT           NOT NULL,
    choice       VARCHAR(2000) NOT NULL,
    PRIMARY KEY (quiz_id, choice_order)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
