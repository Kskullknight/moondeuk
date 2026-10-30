package kr.moondeuk.api.member.infrastructure;

import com.sun.net.httpserver.HttpServer;
import kr.moondeuk.api.shared.auth.AuthProperties;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class RestClientAppleAuthClientTest {

    static HttpServer appleServer;
    static String baseUrl;
    static AtomicReference<String> tokenRequestBody = new AtomicReference<>();
    static AtomicReference<String> revokeRequestBody = new AtomicReference<>();
    static AtomicReference<Integer> tokenStatus = new AtomicReference<>(200);

    RestClientAppleAuthClient client;

    @BeforeAll
    static void startServer() throws Exception {
        appleServer = HttpServer.create(new InetSocketAddress(0), 0);
        appleServer.createContext("/auth/token", exchange -> {
            tokenRequestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = "{\"refresh_token\":\"apple-refresh-token\"}".getBytes(StandardCharsets.UTF_8);
            respond(exchange, tokenStatus.get(), body);
        });
        appleServer.createContext("/auth/revoke", exchange -> {
            revokeRequestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, 200, new byte[0]);
        });
        appleServer.start();
        baseUrl = "http://localhost:" + appleServer.getAddress().getPort();
    }

    static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        }
        exchange.close();
    }

    @AfterAll
    static void stopServer() {
        appleServer.stop(0);
    }

    @BeforeEach
    void setUp() throws Exception {
        tokenStatus.set(200);
        client = new RestClientAppleAuthClient(
                new AppleClientSecretGenerator(properties(configuredRevoke())), properties(configuredRevoke()), baseUrl);
    }

    @Test
    void authorization_code를_refresh_token으로_교환한다() {
        Optional<String> token = client.exchangeRefreshToken("auth-code-123", null);

        assertThat(token).contains("apple-refresh-token");
        assertThat(tokenRequestBody.get())
                .contains("grant_type=authorization_code")
                .contains("code=auth-code-123")
                .contains("client_id=kr.moondeuk.app")
                .contains("client_secret=");
    }

    @Test
    void 교환_실패시_빈값을_반환하고_예외를_던지지_않는다() {
        tokenStatus.set(400);

        assertThat(client.exchangeRefreshToken("bad-code", null)).isEmpty();
    }

    @Test
    void refresh_token을_revoke한다() {
        client.revoke("stored-refresh-token", null);

        assertThat(revokeRequestBody.get())
                .contains("token=stored-refresh-token")
                .contains("token_type_hint=refresh_token")
                .contains("client_id=kr.moondeuk.app");
    }

    @Test
    void 웹_서비스_ID로_발급된_코드는_서비스_ID로_교환한다() {
        // 애플은 code 를 발급한 client_id 로만 교환을 받는다 — 웹 로그인 코드를 번들 ID 로 보내면 invalid_client (DEV-677)
        client.exchangeRefreshToken("web-code", "kr.moondeuk.signin");

        assertThat(tokenRequestBody.get()).contains("client_id=kr.moondeuk.signin");
    }

    @Test
    void 웹_서비스_ID로_보관된_토큰은_서비스_ID로_revoke한다() {
        client.revoke("web-refresh-token", "kr.moondeuk.signin");

        assertThat(revokeRequestBody.get()).contains("client_id=kr.moondeuk.signin");
    }

    @Test
    void 키_미설정이면_교환은_빈값_revoke는_무동작이다() {
        RestClientAppleAuthClient unconfigured = new RestClientAppleAuthClient(
                new AppleClientSecretGenerator(properties(null)), properties(null), baseUrl);

        revokeRequestBody.set(null);
        assertThat(unconfigured.exchangeRefreshToken("auth-code", null)).isEmpty();
        unconfigured.revoke("token", null);
        assertThat(revokeRequestBody.get()).isNull();
    }

    static AuthProperties properties(AuthProperties.AppleRevokeProperties revoke) {
        return new AuthProperties(
                null,
                new AuthProperties.AppleProperties(List.of("kr.moondeuk.app"), null, null, revoke),
                null, null, null);
    }

    static AuthProperties.AppleRevokeProperties configuredRevoke() throws Exception {
        KeyPairGenerator keyGen = KeyPairGenerator.getInstance("EC");
        keyGen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair keyPair = keyGen.generateKeyPair();
        String pem = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(keyPair.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----";
        return new AuthProperties.AppleRevokeProperties("TEAM123456", "KEY1234567", pem);
    }
}
