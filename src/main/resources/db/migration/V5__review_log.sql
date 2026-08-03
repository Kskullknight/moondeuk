-- 복습 로그: 한 번의 문제풀이 완료 기록(불변 이력). quiz_id로 카드별 이력을 추적한다.
-- overdue_days = 원래 due로부터 며칠 밀려 풀었는지(분석·표시용, FSRS 입력 아님).
CREATE TABLE review_log (
    id           VARCHAR(36) PRIMARY KEY,
    quiz_id      VARCHAR(36) NOT NULL,
    grade        VARCHAR(20) NOT NULL,
    overdue_days INT         NOT NULL,
    reviewed_at  TIMESTAMP   NOT NULL,
    INDEX idx_review_log_quiz (quiz_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
