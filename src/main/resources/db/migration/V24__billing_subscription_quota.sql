-- RevenueCat 구독 상태 — 웹훅으로만 갱신되며, 활성 여부는 expires_at 비교로 판정한다.
-- 행이 없으면 무료 플랜. CANCELLATION(자동갱신 해지)은 만료 전까지 접근이 유지되므로 별도 상태 컬럼을 두지 않는다.
CREATE TABLE member_subscription (
    member_id   VARCHAR(36)  PRIMARY KEY,
    entitlement VARCHAR(50)  NOT NULL,
    store       VARCHAR(30),
    environment VARCHAR(20),
    expires_at  TIMESTAMP    NOT NULL,
    updated_at  TIMESTAMP    NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 웹훅 멱등 처리 — RevenueCat은 비2xx 응답·타임아웃 시 같은 이벤트를 재전송한다.
CREATE TABLE revenuecat_event (
    event_id    VARCHAR(64) PRIMARY KEY,
    received_at TIMESTAMP   NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 월별 파일(문서) 생성 사용량 — 한도(무료/구독)는 애플리케이션 설정(app.billing.quota.*)으로 관리한다.
-- usage_month는 KST 기준 'yyyy-MM' 문자열 (한도 리셋을 사용자 체감 월과 일치시키기 위함).
CREATE TABLE generation_usage (
    member_id   VARCHAR(36) NOT NULL,
    usage_month CHAR(7)     NOT NULL,
    file_count  INT         NOT NULL DEFAULT 0,
    PRIMARY KEY (member_id, usage_month)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
