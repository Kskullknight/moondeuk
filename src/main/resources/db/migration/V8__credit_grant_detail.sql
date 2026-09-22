CREATE TABLE credit_grant_detail (
    credit_transaction_id BIGINT       NOT NULL PRIMARY KEY,
    reason_code           VARCHAR(30)  NOT NULL,
    memo                  VARCHAR(255) NULL,
    granted_by            VARCHAR(36)  NOT NULL,
    display_message       VARCHAR(255) NULL,
    acknowledged_at       DATETIME(6)  NULL,
    CONSTRAINT fk_credit_grant_detail_tx
        FOREIGN KEY (credit_transaction_id) REFERENCES credit_transaction (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;
