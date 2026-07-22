-- 모의고사 (테이블 3개)
--
-- exam/repository 의 JPA 엔티티(ExamJpaEntity, ExamQuestionJpaEntity)에서 도출.
-- exam_question.exam_id 는 단방향 @OneToMany + @JoinColumn 매핑이라 Hibernate 가
-- insert 후 update 로 FK 를 채우므로 NULL 허용이어야 한다.
-- V1 과 동일하게 FK 제약 없이 인덱스만 둔다.

CREATE TABLE exam (
    id               VARCHAR(36)   PRIMARY KEY,
    owner_id         VARCHAR(36)   NOT NULL,
    name             VARCHAR(1024) NOT NULL,
    status           VARCHAR(20)   NOT NULL,
    folder_count     INT           NOT NULL,
    created_at       TIMESTAMP     NOT NULL,
    last_activity_at TIMESTAMP     NOT NULL,
    INDEX idx_exam_owner (owner_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE exam_question (
    id              BIGINT        PRIMARY KEY AUTO_INCREMENT,
    exam_id         VARCHAR(36)   NULL,
    quiz_id         VARCHAR(36)   NOT NULL,
    question_order  INT           NOT NULL,
    question        VARCHAR(2000) NOT NULL,
    answer          VARCHAR(2000) NOT NULL,
    selected_choice VARCHAR(2000) NULL,
    source_ref      VARCHAR(255)  NOT NULL,
    INDEX idx_exam_question_exam (exam_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE exam_question_choices (
    exam_question_id BIGINT        NOT NULL,
    choice_order     INT           NOT NULL,
    choice           VARCHAR(2000) NOT NULL,
    PRIMARY KEY (exam_question_id, choice_order)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
