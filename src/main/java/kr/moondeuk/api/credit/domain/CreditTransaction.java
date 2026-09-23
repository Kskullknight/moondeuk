package kr.moondeuk.api.credit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

// 크레딧 원장 — amount는 부호 있음(적립 +, 차감 -).
// (type, refId, bucket) UNIQUE가 멱등 키 — 한 잡의 차감·환불은 버킷별로 1행씩 남는다.
@Entity
@Table(name = "credit_transaction")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CreditTransaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "member_id", nullable = false)
    private String memberId;

    @Column(nullable = false)
    private int amount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private CreditTransactionType type;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private CreditBucket bucket;

    @Column(name = "ref_id", length = 64)
    private String refId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public static CreditTransaction of(String memberId, int amount, CreditTransactionType type,
                                       CreditBucket bucket, String refId) {
        CreditTransaction transaction = new CreditTransaction();
        transaction.memberId = memberId;
        transaction.amount = amount;
        transaction.type = type;
        transaction.bucket = bucket;
        transaction.refId = refId;
        transaction.createdAt = Instant.now();
        return transaction;
    }
}
