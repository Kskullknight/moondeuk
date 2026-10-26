package kr.moondeuk.api.member.application.dto;

// clientId: 토큰이 발급된 우리 쪽 client_id(aud) — 애플은 교환·revoke 를 같은 client_id 로 해야 한다 (DEV-677)
public record VerifiedIdToken(String subject, String email, String clientId) {

    public VerifiedIdToken(String subject, String email) {
        this(subject, email, null);
    }
}
