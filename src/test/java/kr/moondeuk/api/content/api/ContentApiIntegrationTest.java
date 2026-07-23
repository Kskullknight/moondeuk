package kr.moondeuk.api.content.api;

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
import kr.moondeuk.api.content.exception.FileNotUploadedException;
import kr.moondeuk.api.content.infrastructure.S3.S3ContentWriter;
import kr.moondeuk.api.content.infrastructure.S3.S3UploadUrlIssuer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import kr.moondeuk.api.support.AbstractIntegrationTest;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 실 S3 호출 금지 — S3ContentWriter/S3UploadUrlIssuer는 페이크 빈으로 교체한다.
// presign→S3 PUT(외부)→complete 2단계 흐름을 컨트롤러 경계에서 검증한다.
@SpringBootTest(properties = "spring.main.allow-bean-definition-overriding=true")
@AutoConfigureMockMvc
@Import(ContentApiIntegrationTest.ContentTestConfig.class)
class ContentApiIntegrationTest extends AbstractIntegrationTest {

    static final String CLIENT_ID = "test-client-id.apps.googleusercontent.com";
    static final RSAKey GOOGLE_KEY = generateGoogleKey();
    static final HttpServer JWKS_SERVER = startJwksServer();
    static final FakeS3UploadUrlIssuer FAKE_ISSUER = new FakeS3UploadUrlIssuer();

    @DynamicPropertySource
    static void endpoints(DynamicPropertyRegistry registry) {
        registry.add("app.auth.google.jwk-set-uri",
                () -> "http://localhost:" + JWKS_SERVER.getAddress().getPort() + "/jwks");
    }

    @TestConfiguration
    static class ContentTestConfig {

        @Bean
        @Primary
        public S3ContentWriter fakeS3ContentWriter() {
            return new FakeS3ContentWriter();
        }

        @Bean
        @Primary
        public S3UploadUrlIssuer fakeS3UploadUrlIssuer() {
            return FAKE_ISSUER;
        }
    }

    static class FakeS3ContentWriter implements S3ContentWriter {

        @Override
        public String upload(String key, String content, String contentType) {
            return "https://test-bucket.s3.us-east-1.amazonaws.com/" + key;
        }
    }

    static class FakeS3UploadUrlIssuer implements S3UploadUrlIssuer {

        volatile boolean objectPresent = true;

        @Override
        public String presignPut(String key, String contentType, Duration expiry) {
            return "https://test-bucket.s3.us-east-1.amazonaws.com/" + key + "?sig=fake";
        }

        @Override
        public UploadedObject verifyUploaded(String key) {
            if (!objectPresent) {
                throw new FileNotUploadedException(key);
            }
            return new UploadedObject(1024L, "https://test-bucket.s3.us-east-1.amazonaws.com/" + key);
        }
    }

    @AfterAll
    static void tearDown() {
        JWKS_SERVER.stop(0);
    }

    @Autowired
    MockMvc mockMvc;

    @BeforeEach
    void resetIssuer() {
        FAKE_ISSUER.objectPresent = true;
    }

    @Nested
    class 파일_업로드_프리사인드 {

        @Test
        void presign은_201과_contentId_uploadUrl을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-presign");

            // when & then
            mockMvc.perform(post("/api/content/files/presign")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"note.md\",\"contentType\":\"text/markdown\"}"))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.contentId").isNotEmpty())
                    .andExpect(jsonPath("$.uploadUrl").isNotEmpty())
                    .andExpect(jsonPath("$.expiresInSeconds").value(300));
        }

        @Test
        void presign은_지원하지_않는_확장자면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-presign-bad");

            // when & then
            mockMvc.perform(post("/api/content/files/presign")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"note.txt\",\"contentType\":\"text/plain\"}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void complete는_업로드된_객체가_있으면_201과_콘텐츠를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-complete");
            String contentId = JsonPath.read(presign(accessToken, "doc.pdf", "application/pdf"), "$.contentId");

            // when & then
            mockMvc.perform(post("/api/content/files/" + contentId + "/complete")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"doc.pdf\"}"))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.fileId").value(contentId))
                    .andExpect(jsonPath("$.name").value("doc.pdf"))
                    .andExpect(jsonPath("$.fileType").value("PDF"))
                    .andExpect(jsonPath("$.url").isNotEmpty());
        }

        @Test
        void complete는_업로드된_객체가_없으면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-complete-missing");
            String contentId = JsonPath.read(presign(accessToken, "doc.pdf", "application/pdf"), "$.contentId");
            FAKE_ISSUER.objectPresent = false;

            // when & then
            mockMvc.perform(post("/api/content/files/" + contentId + "/complete")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"doc.pdf\"}"))
                    .andExpect(status().isBadRequest());
        }

        private String presign(String accessToken, String fileName, String contentType) throws Exception {
            return mockMvc.perform(post("/api/content/files/presign")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileName\":\"" + fileName + "\",\"contentType\":\"" + contentType + "\"}"))
                    .andExpect(status().isCreated())
                    .andReturn().getResponse().getContentAsString();
        }
    }

    // --- 헬퍼 ---

    String login(String subject) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/google")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"idToken\":\"" + googleIdToken(subject) + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.accessToken");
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
