package kr.moondeuk.api.support;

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
import kr.moondeuk.api.member.domain.Email;
import kr.moondeuk.api.member.domain.LoginProvider;
import kr.moondeuk.api.member.domain.Member;
import kr.moondeuk.api.member.domain.repository.MemberRepository;
import kr.moondeuk.api.shared.auth.TokenService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * API 통합 테스트 공용 베이스.
 *
 * <p>컨텍스트 캐시 키를 결정하는 요소(@SpringBootTest properties, @AutoConfigureMockMvc,
 * @Import, @DynamicPropertySource)를 전부 이 클래스에 모아, 상속하는 테스트 클래스들이
 * <b>하나의 컨텍스트를 재사용</b>하게 한다. 서브클래스에는 클래스 레벨 컨텍스트 설정을 추가하지 말 것 —
 * 무엇이든 추가하는 순간 캐시 키가 갈라져 컨텍스트가 하나 더 부팅된다.
 *
 * <p>JWKS 서버·FakeNotionServer는 static 싱글턴으로 전체 테스트에서 1회만 기동하며
 * JVM 종료 시 정리된다(개별 클래스에서 stop 금지 — 이후 클래스가 깨진다).
 */
@SpringBootTest(properties = "spring.main.allow-bean-definition-overriding=true")
@AutoConfigureMockMvc
@Import(ApiTestConfig.class)
public abstract class AbstractApiIntegrationTest extends AbstractIntegrationTest {

    protected static final String CLIENT_ID = "test-client-id.apps.googleusercontent.com";
    protected static final String APPLE_BUNDLE_ID = "com.moondeuk.app";
    protected static final RSAKey GOOGLE_KEY = generateKey("google-kid");
    protected static final RSAKey APPLE_KEY = generateKey("apple-kid");
    protected static final HttpServer JWKS_SERVER = startJwksServer();
    protected static final FakeNotionServer NOTION = new FakeNotionServer();

    @DynamicPropertySource
    static void apiProperties(DynamicPropertyRegistry registry) {
        String jwksUri = "http://localhost:" + JWKS_SERVER.getAddress().getPort() + "/jwks";
        registry.add("app.auth.google.jwk-set-uri", () -> jwksUri);
        registry.add("app.auth.apple.jwk-set-uri", () -> jwksUri);
        registry.add("app.connection.notion.base-url", NOTION::baseUrl);
    }

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected MemberRepository memberRepository;

    @Autowired
    protected TokenService tokenService;

    @org.springframework.beans.factory.annotation.Value("${app.terms.current-version}")
    protected String currentTermsVersion;

    // --- 공용 헬퍼 ---

    protected String login(String subject) throws Exception {
        String token = loginKeepingSeed(subject);
        deleteSeededExampleData(token);
        return token;
    }

    /**
     * 가입 시드(DEV-394 예시 폴더)를 유지한 채 로그인한다 — 시드 자체를 검증하는 테스트 전용.
     * 나머지 테스트는 클린 슬레이트 가정이라 [login]이 시드 폴더를 지우고 시작한다.
     *
     * <p>미동의·미탈퇴 회원이면 약관 동의까지 마친다(DEV-383) — 미동의 상태로는 MemberAccessFilter가
     * 일반 API를 403으로 막는다. 탈퇴 회원 재로그인(deleted=true)은 동의 API도 401이라 건너뛴다.
     */
    protected String loginKeepingSeed(String subject) throws Exception {
        String body = rawLogin(subject);
        String token = JsonPath.read(body, "$.accessToken");
        boolean termsAgreed = JsonPath.read(body, "$.termsAgreed");
        boolean deleted = JsonPath.read(body, "$.deleted");
        if (!termsAgreed && !deleted) {
            agreeToCurrentTerms(token);
        }
        return token;
    }

    /**
     * 약관 미동의 상태가 필요한 테스트 전용(약관 API·차단 필터·로그인 분기 검증).
     * 가입 시 약관 동의가 필수가 되어(QA 2026-09-02) 로그인 API로는 미동의 회원을 만들 수 없다 —
     * 정책 이전에 가입한 기존 회원 상태를 저장소로 직접 재현하고 토큰만 발급한다.
     * 미동의 상태로는 폴더 API가 403이므로 시드 정리도 하지 않는다.
     */
    protected String loginWithoutTermsAgreement(String subject) {
        Member member = memberRepository
                .findByProviderAndExternalSubject(LoginProvider.GOOGLE, subject)
                .orElseGet(() -> memberRepository.save(Member.register(
                        LoginProvider.GOOGLE, subject, new Email(subject + "@example.com"))));
        return tokenService.issueAccessToken(member.getMemberId());
    }

    protected void agreeToCurrentTerms(String accessToken) throws Exception {
        mockMvc.perform(post("/api/members/me/terms/agree")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"termsVersion\":\"" + currentTermsVersion + "\"}"))
                .andExpect(status().isOk());
    }

    private String rawLogin(String subject) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/google")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"idToken\":\"" + googleIdToken(subject) + "\","
                                + "\"agreedTermsVersion\":\"" + currentTermsVersion + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return result.getResponse().getContentAsString();
    }

    // 가입 시드(예시 폴더 DEV-394 + 예시 모의고사 DEV-397)를 지운다 — login() 의 클린 슬레이트 계약.
    // 시험은 이 시점(로그인 직후)에 시드분만 존재하므로 전량 삭제해도 안전하다.
    private void deleteSeededExampleData(String token) throws Exception {
        MvcResult folders = mockMvc.perform(get("/api/quiz-folders")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        List<String> exampleIds = JsonPath.read(folders.getResponse().getContentAsString(),
                "$.folders[?(@.example == true)].folderId");
        for (String folderId : exampleIds) {
            mockMvc.perform(delete("/api/quiz-folders/" + folderId)
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isNoContent());
        }

        MvcResult exams = mockMvc.perform(get("/api/exams")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        List<String> examIds = JsonPath.read(exams.getResponse().getContentAsString(), "$[*].id");
        for (String examId : examIds) {
            mockMvc.perform(delete("/api/exams/" + examId)
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isNoContent());
        }
    }

    protected static String subjectOf(String accessToken) {
        try {
            return SignedJWT.parse(accessToken).getJWTClaimsSet().getSubject();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    protected static String googleIdToken(String subject) {
        return googleIdToken(subject, subject + "@example.com");
    }

    protected static String googleIdToken(String subject, String email) {
        return signedIdToken(GOOGLE_KEY, "https://accounts.google.com", CLIENT_ID, subject, email);
    }

    protected static String appleIdToken(String subject, String email) {
        return signedIdToken(APPLE_KEY, "https://appleid.apple.com", APPLE_BUNDLE_ID, subject, email);
    }

    private static String signedIdToken(RSAKey key, String issuer, String audience,
                                        String subject, String email) {
        try {
            Instant now = Instant.now();
            SignedJWT jwt = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(),
                    new JWTClaimsSet.Builder()
                            .issuer(issuer)
                            .audience(audience)
                            .subject(subject)
                            .claim("email", email)
                            .claim("email_verified", true)
                            .issueTime(Date.from(now))
                            .expirationTime(Date.from(now.plusSeconds(3600)))
                            .build());
            jwt.sign(new RSASSASigner(key));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static RSAKey generateKey(String keyId) {
        try {
            return new RSAKeyGenerator(2048).keyID(keyId).generate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static HttpServer startJwksServer() {
        try {
            byte[] jwks = new JWKSet(List.of(GOOGLE_KEY.toPublicJWK(), APPLE_KEY.toPublicJWK()))
                    .toString().getBytes(StandardCharsets.UTF_8);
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
