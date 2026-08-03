-- content 업로드 서브시스템(file 테이블) + 퀴즈 생성의 소스 전환(file 기반)
--
-- 배경: 업로드 책임을 content 도메인으로 분리. 노션 페이지·업로드 파일 모두 S3에 저장하고 file 로 추적한다.
--       review 는 file 을 소비해 퀴즈를 생성하므로, quiz_generation_job/quiz_folder 의 소스 참조를 file 로 바꾼다.
-- 주의: spring.jpa.hibernate.ddl-auto=validate 이므로 아래 스키마는 JPA 엔티티 매핑과 정확히 일치해야 한다.

SET NAMES utf8mb4;

-- S3 저장 콘텐츠(노션 마크다운·업로드 파일 공통)
CREATE TABLE file (
    id         VARCHAR(36)   PRIMARY KEY,
    member_id  VARCHAR(36)   NOT NULL,
    name       VARCHAR(1024) NOT NULL,
    file_type  VARCHAR(20)   NOT NULL,
    file_size  BIGINT        NOT NULL,
    url        VARCHAR(1024) NOT NULL,
    created_at TIMESTAMP     NOT NULL,
    INDEX idx_file_member (member_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 잡: 노션 연동 참조(connection_id) 제거, 소스 타입 추가. source_reference 는 이제 file id.
ALTER TABLE quiz_generation_job
    DROP COLUMN connection_id,
    ADD COLUMN source_type VARCHAR(20) NOT NULL DEFAULT 'FILE',
    ADD COLUMN updated_at  TIMESTAMP   NULL;

-- 폴더: 소유자 컬럼명 정리(owner_id -> member_id), 생성 원본 참조(source_id -> file_id), 소프트 삭제 플래그 추가.
ALTER TABLE quiz_folder
    CHANGE COLUMN owner_id  member_id VARCHAR(36) NOT NULL,
    CHANGE COLUMN source_id file_id   VARCHAR(36) NOT NULL,
    ADD COLUMN is_deleted BOOLEAN NOT NULL DEFAULT FALSE;
