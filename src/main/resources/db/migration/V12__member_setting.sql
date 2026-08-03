CREATE TABLE member_setting (
    member_id           VARCHAR(36) PRIMARY KEY,
    lockscreen_enabled  BOOLEAN     NOT NULL,
    notification_granted BOOLEAN    NOT NULL,
    created_at          TIMESTAMP   NOT NULL,
    updated_at          TIMESTAMP   NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO member_setting (member_id, lockscreen_enabled, notification_granted, created_at, updated_at)
SELECT member_id, FALSE, FALSE, NOW(), NOW() FROM member;
