package kr.moondeuk.api.member.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

// 탈퇴 시 애플 연결 해제(revoke)용 refresh token 보관 — 애플 로그인 때 authorization code 를 교환해 저장 (DEV-448)
@Entity
@Table(name = "apple_credential")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AppleCredential {

    @Id
    @Column(name = "member_id")
    private String memberId;

    @Column(name = "refresh_token", nullable = false, length = 1024)
    private String refreshToken;

    // refresh token 을 발급한 client_id (DEV-677) — null 은 이 칼럼 도입 전 행으로, 대표 번들 ID(iOS) 로 간주한다
    @Column(name = "client_id")
    private String clientId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public static AppleCredential archive(String memberId, String refreshToken, String clientId) {
        AppleCredential credential = new AppleCredential();
        credential.memberId = memberId;
        credential.refreshToken = refreshToken;
        credential.clientId = clientId;
        credential.createdAt = Instant.now();
        return credential;
    }
}
