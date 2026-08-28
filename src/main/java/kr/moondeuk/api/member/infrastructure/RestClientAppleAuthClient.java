package kr.moondeuk.api.member.infrastructure;

import kr.moondeuk.api.member.application.AppleAuthClient;
import kr.moondeuk.api.shared.auth.AuthProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import java.util.Optional;

// 실패해도 로그인·탈퇴 본 흐름을 막지 않는 베스트에포트 클라이언트.
// 키(app.auth.apple.revoke.*) 미설정 환경(dev 등)에서는 조용히 무동작한다.
@Slf4j
@Component
public class RestClientAppleAuthClient implements AppleAuthClient {

    private static final String DEFAULT_BASE_URL = "https://appleid.apple.com";

    private final AppleClientSecretGenerator clientSecretGenerator;
    private final AuthProperties.AppleProperties apple;
    private final RestClient restClient;

    @Autowired
    public RestClientAppleAuthClient(AppleClientSecretGenerator clientSecretGenerator, AuthProperties properties) {
        this(clientSecretGenerator, properties, DEFAULT_BASE_URL);
    }

    RestClientAppleAuthClient(AppleClientSecretGenerator clientSecretGenerator,
                              AuthProperties properties, String baseUrl) {
        this.clientSecretGenerator = clientSecretGenerator;
        this.apple = properties.apple();
        this.restClient = RestClient.builder().baseUrl(baseUrl).build();
    }

    @Override
    public Optional<String> exchangeRefreshToken(String authorizationCode) {
        if (!isConfigured()) {
            return Optional.empty();
        }
        try {
            MultiValueMap<String, String> form = baseForm();
            form.add("grant_type", "authorization_code");
            form.add("code", authorizationCode);
            JsonNode body = restClient.post()
                    .uri("/auth/token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(JsonNode.class);
            return Optional.ofNullable(body)
                    .map(node -> node.path("refresh_token").asString(null));
        } catch (Exception e) {
            log.warn("애플 refresh token 교환 실패 — 탈퇴 시 revoke 불가 상태로 남는다", e);
            return Optional.empty();
        }
    }

    @Override
    public void revoke(String refreshToken) {
        if (!isConfigured()) {
            return;
        }
        try {
            MultiValueMap<String, String> form = baseForm();
            form.add("token", refreshToken);
            form.add("token_type_hint", "refresh_token");
            restClient.post()
                    .uri("/auth/revoke")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception e) {
            log.warn("애플 토큰 revoke 실패 — 사용자 Apple ID의 앱 연결이 남을 수 있다", e);
        }
    }

    private boolean isConfigured() {
        return apple.revoke() != null && apple.revoke().isConfigured();
    }

    private MultiValueMap<String, String> baseForm() {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("client_id", apple.primaryClientId());
        form.add("client_secret", clientSecretGenerator.generate());
        return form;
    }
}
