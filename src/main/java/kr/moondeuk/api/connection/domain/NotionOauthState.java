package kr.moondeuk.api.connection.domain;

import lombok.Getter;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

// 일회용 OAuth state. JwtEncoder로 서명하면 액세스 토큰으로 오용될 수 있어 DB 행으로 관리한다.
@Getter
public class NotionOauthState {

    private String state;
    private String memberId;
    private Instant expiresAt;

    private NotionOauthState() {
    }

    public static NotionOauthState issue(String memberId, Duration ttl) {
        NotionOauthState oauthState = new NotionOauthState();
        oauthState.state = UUID.randomUUID().toString();
        oauthState.memberId = memberId;
        oauthState.expiresAt = Instant.now().plus(ttl);
        return oauthState;
    }

    // 저장소가 보관된 상태 그대로 되살린다.
    public static NotionOauthState reconstitute(String state, String memberId, Instant expiresAt) {
        NotionOauthState oauthState = new NotionOauthState();
        oauthState.state = state;
        oauthState.memberId = memberId;
        oauthState.expiresAt = expiresAt;
        return oauthState;
    }

    public boolean isExpired() {
        return expiresAt.isBefore(Instant.now());
    }
}
