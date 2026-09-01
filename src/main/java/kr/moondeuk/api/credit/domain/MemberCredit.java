package kr.moondeuk.api.credit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

// 회원당 1행. 증감은 리포지토리의 원자적 upsert·조건부 차감으로만 수행한다 —
// 읽고-더하고-쓰는 방식은 동시 요청에서 갱신 유실·음수 잔액이 난다.
@Entity
@Table(name = "member_credit")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MemberCredit {

    @Id
    @Column(name = "member_id")
    private String memberId;

    @Column(nullable = false)
    private int balance;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
