-- 노션 페이지 본문에 있던 그림을 우리 저장소로 옮긴 기록.
-- 노션이 주는 이미지 URL은 1시간 만료 서명 URL이라 본문에 그대로 두면 곧 깨진다.
-- image_order: 본문 등장 순서 = 모델 전달 순서 = S3 키 결정성의 근거.
-- object_key: 재업로드 시 "이전 키 집합 - 새 키 집합" 차집합으로 고아 객체를 정리하기 위해 저장한다.
--             (개수 비교로 정리하면 확장자 변경·중간 삭제·순서 변경 때 정상 객체를 지우거나 고아를 남긴다)
-- 주의: spring.jpa.hibernate.ddl-auto=validate 이므로 아래 스키마는 JPA 엔티티 매핑과 정확히 일치해야 한다.

SET NAMES utf8mb4;

CREATE TABLE notion_image (
    id          VARCHAR(36)   PRIMARY KEY,
    file_id     VARCHAR(36)   NOT NULL,
    image_order INT           NOT NULL,
    object_key  VARCHAR(1024) NOT NULL,
    url         VARCHAR(1024) NOT NULL,
    file_type   VARCHAR(20)   NOT NULL,
    image_size  BIGINT        NOT NULL,
    -- 이관 시 규격 초과로 축소·재인코딩됐는지(원본 무변경이면 FALSE) — 관측용
    downscaled  BOOLEAN       NOT NULL,
    created_at  TIMESTAMP     NOT NULL,
    CONSTRAINT uk_notion_image_file_order UNIQUE (file_id, image_order),
    -- 이미지 행은 file의 부속 기록이므로 file이 지워지면 함께 지운다 (V9의 notion_page 선례와 동일)
    CONSTRAINT fk_notion_image_file FOREIGN KEY (file_id) REFERENCES file (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
