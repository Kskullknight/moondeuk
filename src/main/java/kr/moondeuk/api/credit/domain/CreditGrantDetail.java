package kr.moondeuk.api.credit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

// 관리자 증정 메타 — credit_transaction(ADMIN_GRANT 행)과 1:1(PK 공유). 일반 원장 행엔 없다.
@Entity
@Table(name = "credit_grant_detail")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CreditGrantDetail {

    @Id
    @Column(name = "credit_transaction_id")
    private Long creditTransactionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "reason_code", nullable = false, length = 30)
    private ReasonCode reasonCode;

    @Column(length = 255)
    private String memo;

    @Column(name = "granted_by", nullable = false, length = 36)
    private String grantedBy;

    @Column(name = "display_message", length = 255)
    private String displayMessage;

    @Column(name = "acknowledged_at")
    private Instant acknowledgedAt;

    public static CreditGrantDetail of(Long creditTransactionId, ReasonCode reasonCode,
                                       String memo, String grantedBy, String displayMessage) {
        CreditGrantDetail d = new CreditGrantDetail();
        d.creditTransactionId = creditTransactionId;
        d.reasonCode = reasonCode;
        d.memo = memo;
        d.grantedBy = grantedBy;
        d.displayMessage = displayMessage;
        return d;
    }
}
