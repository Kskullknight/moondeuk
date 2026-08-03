package kr.moondeuk.api.member.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "refresh_token")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class RefreshToken {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "token_hash", nullable = false, unique = true)
    private String tokenHash;

    @Column(name = "member_id", nullable = false)
    private String memberId;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    public static RefreshToken issue(String tokenHash, String memberId, Instant expiresAt) {
        RefreshToken token = new RefreshToken();
        token.tokenHash = tokenHash;
        token.memberId = memberId;
        token.expiresAt = expiresAt;
        return token;
    }

    public boolean isExpired() {
        return expiresAt.isBefore(Instant.now());
    }
}
