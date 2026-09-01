package kr.moondeuk.api.member.api;

import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import kr.moondeuk.api.support.AbstractIntegrationTest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 회원 설정 조회·수정 API 통합 테스트
@SpringBootTest
@AutoConfigureMockMvc
class MemberSettingApiIntegrationTest extends AbstractIntegrationTest {

    static final String CLIENT_ID = "test-client-id.apps.googleusercontent.com";
    static final RSAKey GOOGLE_KEY = generateGoogleKey();
    static final HttpServer JWKS_SERVER = startJwksServer();

    @DynamicPropertySource
    static void endpoints(DynamicPropertyRegistry registry) {
        registry.add("app.auth.google.jwk-set-uri",
                () -> "http://localhost:" + JWKS_SERVER.getAddress().getPort() + "/jwks");
    }

    @AfterAll
    static void tearDown() {
        JWKS_SERVER.stop(0);
    }

    @Autowired
    MockMvc mockMvc;

    @Nested
    class 설정_조회 {

        @Test
        void 저장된_설정이_없으면_기본값을_200으로_반환한다() throws Exception {
            // given
            String accessToken = login("sub-setting-defaults");

            // when & then
            mockMvc.perform(get("/api/members/me/settings")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.lockscreenEnabled").value(false))
                    .andExpect(jsonPath("$.notificationGranted").value(false));
        }

        @Test
        void 토큰_없이_접근하면_401을_반환한다() throws Exception {
            // when & then
            mockMvc.perform(get("/api/members/me/settings"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    class 설정_수정 {

        @Test
        void 설정을_수정하면_200과_수정된_값을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-setting-update");

            // when & then
            mockMvc.perform(patch("/api/members/me/settings")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"lockscreenEnabled\": true, \"notificationGranted\": true}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.lockscreenEnabled").value(true))
                    .andExpect(jsonPath("$.notificationGranted").value(true));

            // 재조회에도 반영
            mockMvc.perform(get("/api/members/me/settings")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.lockscreenEnabled").value(true))
                    .andExpect(jsonPath("$.notificationGranted").value(true));
        }

        @Test
        void 빈_본문이면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-setting-emptybody");

            // when & then
            mockMvc.perform(patch("/api/members/me/settings")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 토큰_없이_수정하면_401을_반환한다() throws Exception {
            // when & then
            mockMvc.perform(patch("/api/members/me/settings")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"lockscreenEnabled\": true}"))
                    .andExpect(status().isUnauthorized());
        }
    }

    // --- 헬퍼 ---

    String login(String subject) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/google")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"idToken\":\"" + googleIdToken(subject) + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String accessToken = JsonPath.read(result.getResponse().getContentAsString(), "$.accessToken");
        // 설정 API는 MemberAccessFilter의 약관 검사 대상이라 동의까지 마친다(DEV-383)
        mockMvc.perform(post("/api/members/me/terms/agree")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"termsVersion\":\"2026-08-05\"}"))
                .andExpect(status().isOk());
        return accessToken;
    }

    static String googleIdToken(String subject) {
        try {
            Instant now = Instant.now();
            SignedJWT jwt = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(GOOGLE_KEY.getKeyID()).build(),
                    new JWTClaimsSet.Builder()
                            .issuer("https://accounts.google.com")
                            .audience(CLIENT_ID)
                            .subject(subject)
                            .claim("email", subject + "@example.com")
                            .claim("email_verified", true)
                            .issueTime(Date.from(now))
                            .expirationTime(Date.from(now.plusSeconds(3600)))
                            .build());
            jwt.sign(new RSASSASigner(GOOGLE_KEY));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static RSAKey generateGoogleKey() {
        try {
            return new RSAKeyGenerator(2048).keyID("google-kid").generate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static HttpServer startJwksServer() {
        try {
            byte[] jwks = new JWKSet(GOOGLE_KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
            HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
            server.createContext("/jwks", exchange -> {
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, jwks.length);
                exchange.getResponseBody().write(jwks);
                exchange.close();
            });
            server.start();
            return server;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
