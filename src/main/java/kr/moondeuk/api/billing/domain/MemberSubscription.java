package kr.moondeuk.api.billing.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

// 회원당 최대 1행 — RevenueCat 웹훅이 유일한 쓰기 경로다.
// 만료가 지난 행은 지우지 않고 남긴다(비활성 판정은 isActiveAt).
@Entity
@Table(name = "member_subscription")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MemberSubscription {

    @Id
    @Column(name = "member_id")
    private String memberId;

    @Column(nullable = false)
    private String entitlement;

    private String store;

    // SANDBOX 구매도 저장한다 — 운영 데이터와 구분할 수 있도록 환경을 함께 남긴다.
    private String environment;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public static MemberSubscription of(String memberId, String entitlement,
                                        String store, String environment, Instant expiresAt) {
        MemberSubscription subscription = new MemberSubscription();
        subscription.memberId = memberId;
        subscription.entitlement = entitlement;
        subscription.store = store;
        subscription.environment = environment;
        subscription.expiresAt = expiresAt;
        subscription.updatedAt = Instant.now();
        return subscription;
    }

    public void update(String entitlement, String store, String environment, Instant expiresAt) {
        this.entitlement = entitlement;
        this.store = store;
        this.environment = environment;
        this.expiresAt = expiresAt;
        this.updatedAt = Instant.now();
    }

    public boolean isActiveAt(Instant now) {
        return expiresAt.isAfter(now);
    }
}
