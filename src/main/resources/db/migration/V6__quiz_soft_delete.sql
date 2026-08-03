-- 퀴즈 soft-delete (FR-QUIZ-11): 복습 이력(review_log) 보존을 위해 행을 지우지 않는다
ALTER TABLE quiz ADD COLUMN is_deleted BOOLEAN NOT NULL DEFAULT FALSE;
