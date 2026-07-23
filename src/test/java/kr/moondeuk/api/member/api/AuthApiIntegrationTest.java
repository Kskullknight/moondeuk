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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import kr.moondeuk.api.support.AbstractIntegrationTest;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class AuthApiIntegrationTest extends AbstractIntegrationTest {

    static final String CLIENT_ID = "test-client-id.apps.googleusercontent.com";
    static final RSAKey GOOGLE_KEY = generateGoogleKey();
    static final HttpServer JWKS_SERVER = startJwksServer();

    @DynamicPropertySource
    static void googleJwks(DynamicPropertyRegistry registry) {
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
    class 구글_로그인 {

        @Test
        void 유효한_ID_토큰이면_토큰_쌍과_온보딩_상태를_반환한다() throws Exception {
            // given
            String idToken = googleIdToken("sub-login-1", "login1@example.com");

            // when & then
            mockMvc.perform(post("/api/auth/google")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idToken\":\"" + idToken + "\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.accessToken").isNotEmpty())
                    .andExpect(jsonPath("$.refreshToken").isNotEmpty())
                    .andExpect(jsonPath("$.onboardCompleted").value(false));
        }

        @Test
        void 위조된_ID_토큰이면_401을_반환한다() throws Exception {
            // when & then
            mockMvc.perform(post("/api/auth/google")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idToken\":\"forged-token\"}"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    class 보호_자원_접근 {

        @Test
        void 토큰_없이_접근하면_401을_반환한다() throws Exception {
            // when & then
            mockMvc.perform(get("/api/some-protected-resource"))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void 발급받은_액세스_토큰으로는_인증을_통과한다() throws Exception {
            // given
            LoginTokens tokens = login("sub-access-1", "access1@example.com");

            // when & then - 핸들러가 없는 경로라 404지만, 인증 자체는 통과(401 아님)
            mockMvc.perform(get("/api/some-protected-resource")
                            .header("Authorization", "Bearer " + tokens.accessToken()))
                    .andExpect(status().isNotFound());
        }
    }

    @Nested
    class 토큰_재발급 {

        @Test
        void 리프레시_토큰으로_새_토큰_쌍을_받는다() throws Exception {
            // given
            LoginTokens tokens = login("sub-refresh-1", "refresh1@example.com");
            String refreshToken = tokens.refreshToken();

            // when & then
            mockMvc.perform(post("/api/auth/refresh")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.accessToken").isNotEmpty())
                    .andExpect(jsonPath("$.refreshToken").isNotEmpty());
        }

        @Test
        void 한번_쓴_리프레시_토큰을_재사용하면_401을_반환한다() throws Exception {
            // given
            LoginTokens tokens = login("sub-refresh-2", "refresh2@example.com");
            String refreshToken = tokens.refreshToken();
            mockMvc.perform(post("/api/auth/refresh")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                    .andExpect(status().isOk());

            // when & then
            mockMvc.perform(post("/api/auth/refresh")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    class 로그아웃 {

        @Test
        void 로그아웃하면_리프레시_토큰이_폐기된다() throws Exception {
            // given
            LoginTokens tokens = login("sub-logout-1", "logout1@example.com");
            String refreshToken = tokens.refreshToken();

            // when
            mockMvc.perform(post("/api/auth/logout")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                    .andExpect(status().isNoContent());

            // then
            mockMvc.perform(post("/api/auth/refresh")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void 존재하지_않는_토큰으로_로그아웃해도_성공한다() throws Exception {
            // when & then
            mockMvc.perform(post("/api/auth/logout")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"refreshToken\":\"unknown\"}"))
                    .andExpect(status().isNoContent());
        }
    }

    LoginTokens login(String subject, String email) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/google")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"idToken\":\"" + googleIdToken(subject, email) + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String body = result.getResponse().getContentAsString();
        LoginTokens tokens = new LoginTokens(
                JsonPath.read(body, "$.accessToken"), JsonPath.read(body, "$.refreshToken"));
        assertThat(tokens.accessToken()).isNotBlank();
        return tokens;
    }

    record LoginTokens(String accessToken, String refreshToken) {
    }

    static String googleIdToken(String subject, String email) {
        try {
            Instant now = Instant.now();
            SignedJWT jwt = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(GOOGLE_KEY.getKeyID()).build(),
                    new JWTClaimsSet.Builder()
                            .issuer("https://accounts.google.com")
                            .audience(CLIENT_ID)
                            .subject(subject)
                            .claim("email", email)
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
