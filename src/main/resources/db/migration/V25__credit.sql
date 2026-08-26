-- 크레딧 잔액 — 무료 회원의 생성 재화(리셋 없음). 구독 회원은 월쿼터(V24)를 쓰고 잔액은 보존된다.
CREATE TABLE member_credit (
    member_id  VARCHAR(36) NOT NULL,
    balance    INT         NOT NULL DEFAULT 0,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (member_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 크레딧 원장 — 적립·차감 전 내역. 적립(가입·초대·환불)은 (type, ref_id) UNIQUE로 멱등을 보장한다.
-- 차감(GENERATION_SPEND)은 요청 트랜잭션 안에서 1회만 일어나므로 ref_id 없이 기록한다(MySQL은 UNIQUE에서 NULL 중복 허용).
CREATE TABLE credit_transaction (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    member_id  VARCHAR(36) NOT NULL,
    amount     INT         NOT NULL,
    type       VARCHAR(30) NOT NULL,
    ref_id     VARCHAR(64) NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_credit_transaction_type_ref UNIQUE (type, ref_id),
    INDEX idx_credit_transaction_member (member_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 생성 잡의 과금 방식 스냅샷(QUOTA/CREDIT) — 완료 시점 정산이 시작 시점 과금과 일치해야 한다.
-- NULL은 이 배포 이전에 시작된 잡 — 종전 동작(쿼터 적립)으로 정산한다.
ALTER TABLE quiz_generation_job ADD COLUMN charge_method VARCHAR(10) NULL;

-- ── 소급 지급(런칭 백필) ──
-- 멱등 키 형식은 런타임 리스너(CreditGrantListener)와 동일 — UNIQUE(type, ref_id)가 이중 지급을 막는다.
-- 수치 5/상한 10은 런칭 시점 정책 고정값(app.credit.* 기본값과 일치).

-- 기존 전 회원 가입 보너스 +5 (무료 5건/월 → 잔액 전환으로 기존 무료 유저가 0에서 시작하는 회귀 방지)
INSERT INTO credit_transaction (member_id, amount, type, ref_id, created_at)
SELECT member_id, 5, 'SIGNUP', member_id, NOW(6) FROM member;

-- 기존 초대 귀속 소급 — 피초대자 +5 (purge로 익명화된 기록 제외)
INSERT INTO credit_transaction (member_id, amount, type, ref_id, created_at)
SELECT invitee_member_id, 5, 'INVITE_INVITEE', CONCAT('redemption:', id), NOW(6)
FROM invite_redemption
WHERE invitee_member_id IS NOT NULL;

-- 기존 초대 귀속 소급 — 초대자 +5, 선착 10명 상한(귀속 순서 = id 순)
INSERT INTO credit_transaction (member_id, amount, type, ref_id, created_at)
SELECT inviter_member_id, 5, 'INVITE_INVITER', CONCAT('redemption:', id), NOW(6)
FROM (
    SELECT id, inviter_member_id,
           ROW_NUMBER() OVER (PARTITION BY inviter_member_id ORDER BY id) AS rn
    FROM invite_redemption
    WHERE inviter_member_id IS NOT NULL
) ranked
WHERE rn <= 10;

-- 원장 합계로 잔액 초기화
INSERT INTO member_credit (member_id, balance, updated_at)
SELECT member_id, SUM(amount), NOW(6) FROM credit_transaction GROUP BY member_id;
