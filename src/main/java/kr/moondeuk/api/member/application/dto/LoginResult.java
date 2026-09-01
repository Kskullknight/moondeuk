package kr.moondeuk.api.member.application.dto;

public record LoginResult(String accessToken, String refreshToken, boolean onboardCompleted, boolean deleted,
                          boolean termsAgreed) {
}
