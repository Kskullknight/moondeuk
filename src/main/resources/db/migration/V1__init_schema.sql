-- 초기 스키마 (테이블 8개)
--
-- 이 파일은 Flyway 기본 경로(classpath:db/migration) + 기본 네이밍(V<버전>__<설명>.sql)을 따른다.
-- 지금은 docker-compose 의 MySQL initdb(/docker-entrypoint-initdb.d) 가 최초 기동 시 실행하고,
-- 나중에 Flyway 를 도입하면 별도 이동/수정 없이 이 파일이 V1 마이그레이션으로 그대로 인식된다.
--
-- 출처:
--   - notion 계열 6개: docs/changes/2026-07-21-notion-connection.md 의 CREATE TABLE 원문
--   - member / refresh_token: member/domain 의 엔티티에서 도출

SET NAMES utf8mb4;

CREATE TABLE member (
    member_id        VARCHAR(36)  PRIMARY KEY,
    provider         VARCHAR(20)  NOT NULL,
    external_subject VARCHAR(255) NOT NULL,
    email            VARCHAR(255) NOT NULL,
    onboard_completed BOOLEAN     NOT NULL,
    created_at       TIMESTAMP    NOT NULL,
    CONSTRAINT uk_member_provider_subject UNIQUE (provider, external_subject)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE refresh_token (
    id         BIGINT       PRIMARY KEY AUTO_INCREMENT,
    token_hash VARCHAR(255) NOT NULL,
    member_id  VARCHAR(36)  NOT NULL,
    expires_at TIMESTAMP    NOT NULL,
    CONSTRAINT uk_refresh_token_hash UNIQUE (token_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE notion_connection (
    connection_id  VARCHAR(36) PRIMARY KEY,
    member_id      VARCHAR(36)  NOT NULL,
    workspace_id   VARCHAR(255) NOT NULL,
    workspace_name VARCHAR(255) NOT NULL,
    bot_id         VARCHAR(255) NOT NULL,
    access_token   VARCHAR(255) NOT NULL,
    status         VARCHAR(20)  NOT NULL,
    sync_status    VARCHAR(20)  NOT NULL,
    last_synced_at TIMESTAMP    NULL,
    created_at     TIMESTAMP    NOT NULL,
    CONSTRAINT uk_notion_connection UNIQUE (member_id, workspace_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE notion_page (
    notion_page_row_id VARCHAR(36)   PRIMARY KEY,
    connection_id      VARCHAR(36)   NOT NULL,
    notion_page_id     VARCHAR(255)  NOT NULL,
    parent_id          VARCHAR(255)  NULL,
    object_type        VARCHAR(20)   NOT NULL,
    title              VARCHAR(1024) NOT NULL,
    created_at         TIMESTAMP     NOT NULL,
    INDEX idx_notion_page_connection (connection_id),
    INDEX idx_notion_page_parent (connection_id, parent_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE notion_oauth_state (
    state      VARCHAR(36) PRIMARY KEY,
    member_id  VARCHAR(36) NOT NULL,
    expires_at TIMESTAMP   NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE quiz_folder (
    folder_id   VARCHAR(36)   PRIMARY KEY,
    owner_id    VARCHAR(36)   NOT NULL,
    source_type VARCHAR(20)   NOT NULL,
    source_id   VARCHAR(255)  NOT NULL,
    name        VARCHAR(1024) NOT NULL,
    active      BOOLEAN       NOT NULL,
    created_at  TIMESTAMP     NOT NULL,
    updated_at  TIMESTAMP     NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE quiz (
    quiz_id    VARCHAR(36) PRIMARY KEY,
    folder_id  VARCHAR(36) NULL,
    question   TEXT        NOT NULL,
    answer     TEXT        NOT NULL,
    active     BOOLEAN     NOT NULL,
    created_at TIMESTAMP   NOT NULL,
    updated_at TIMESTAMP   NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE quiz_generation_job (
    job_id           VARCHAR(36)   PRIMARY KEY,
    member_id        VARCHAR(36)   NOT NULL,
    connection_id    VARCHAR(36)   NOT NULL,
    source_reference VARCHAR(255)  NOT NULL,
    status           VARCHAR(20)   NOT NULL,
    progress         INT           NOT NULL,
    folder_id        VARCHAR(36)   NULL,
    error_message    VARCHAR(1024) NULL,
    created_at       TIMESTAMP     NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
