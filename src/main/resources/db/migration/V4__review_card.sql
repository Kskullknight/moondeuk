-- FSRS 복습 카드: Quiz와 1:1(quiz_id를 그대로 식별자로 사용). 첫 복습 전까지 stability/difficulty는 NULL.
-- due_at 인덱스는 "오늘/내일 풀 문제" 조회(피처 3)를 위한 것.
-- NOTE: feature/presigned-file-upload 브랜치도 별도의 V3(content_and_quiz_source)를 갖고 있어
--       두 브랜치가 develop에 병합될 때 버전 번호 충돌이 난다. 나중에 병합하는 쪽이 재번호를 매긴다.
CREATE TABLE review_card (
    quiz_id          VARCHAR(36) PRIMARY KEY,
    stability        DOUBLE      NULL,
    difficulty       DOUBLE      NULL,
    state            VARCHAR(20) NOT NULL,
    due_at           TIMESTAMP   NOT NULL,
    last_reviewed_at TIMESTAMP   NULL,
    INDEX idx_review_card_due (due_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
