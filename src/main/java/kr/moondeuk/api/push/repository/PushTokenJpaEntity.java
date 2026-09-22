package kr.moondeuk.api.push.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import kr.moondeuk.api.push.domain.PushPlatform;
import kr.moondeuk.api.push.domain.PushTokenKind;

import java.time.Instant;

/**
 * 기기 푸시 토큰(DEV-528) — 토큰 자체가 PK. 같은 토큰 재등록은 upsert 가 되고,
 * 기기 재사용(다른 계정 로그인)이면 소유자가 자연히 교체된다.
 */
@Entity
@Table(name = "push_token")
class PushTokenJpaEntity {

    @Id
    @Column(name = "token")
    String token;

    @Column(name = "member_id")
    String memberId;

    @Enumerated(EnumType.STRING)
    PushPlatform platform;

    @Enumerated(EnumType.STRING)
    PushTokenKind kind;

    @Column(name = "updated_at")
    Instant updatedAt;

    protected PushTokenJpaEntity() {
    }

    PushTokenJpaEntity(String token, String memberId, PushPlatform platform,
                       PushTokenKind kind, Instant updatedAt) {
        this.token = token;
        this.memberId = memberId;
        this.platform = platform;
        this.kind = kind;
        this.updatedAt = updatedAt;
    }
}
