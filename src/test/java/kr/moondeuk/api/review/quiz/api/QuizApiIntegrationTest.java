package kr.moondeuk.api.review.quiz.api;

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
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import kr.moondeuk.api.support.AbstractIntegrationTest;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 퀴즈 CRUD API 통합 테스트 — 폴더는 리포지토리로 직접 시드한다 (노션 연동 불필요)
@SpringBootTest
@AutoConfigureMockMvc
class QuizApiIntegrationTest extends AbstractIntegrationTest {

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

    @Autowired
    QuizFolderRepository folderRepository;

    @Autowired
    ReviewCardRepository cardRepository;

    @Nested
    class 퀴즈_목록_조회 {

        @Test
        void 폴더_정보와_퀴즈_목록을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-quiz-list");
            QuizFolder folder = seedFolder(memberIdOf(accessToken));

            // when & then
            mockMvc.perform(get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.folderId").value(folder.getId()))
                    .andExpect(jsonPath("$.name").value("스프링 노트"))
                    .andExpect(jsonPath("$.quizzes.length()").value(2))
                    .andExpect(jsonPath("$.quizzes[0].quizId").isNotEmpty())
                    // 목록 순서는 DB 구현에 의존하므로(운영 쿼리에 ORDER BY 없음) 순서 무관하게 검증한다
                    .andExpect(jsonPath("$.quizzes[*].question", containsInAnyOrder("DDD란?", "TDD란?")))
                    .andExpect(jsonPath("$.quizzes[*].answer", containsInAnyOrder("도메인 주도 설계", "테스트 주도 개발")))
                    .andExpect(jsonPath("$.quizzes[0].active").value(true));
        }

        @Test
        void 없는_폴더면_404를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-quiz-nofolder");

            // when & then
            mockMvc.perform(get("/api/quiz-folders/no-such-folder/quizzes")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 타인의_폴더면_403을_반환한다() throws Exception {
            // given
            String ownerToken = login("sub-quiz-owner");
            QuizFolder folder = seedFolder(memberIdOf(ownerToken));
            String strangerToken = login("sub-quiz-stranger");

            // when & then
            mockMvc.perform(get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + strangerToken))
                    .andExpect(status().isForbidden());
        }

        @Test
        void 토큰이_없으면_401을_반환한다() throws Exception {
            mockMvc.perform(get("/api/quiz-folders/any/quizzes"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    class 퀴즈_수동_추가 {

        @Test
        void 추가하면_201과_생성된_퀴즈를_반환하고_복습_카드가_생성된다() throws Exception {
            // given
            String accessToken = login("sub-quiz-add");
            QuizFolder folder = seedFolder(memberIdOf(accessToken));

            // when
            MvcResult result = mockMvc.perform(post("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content("{\"question\": \"OOP란?\", \"answer\": \"객체 지향 프로그래밍\"}"))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.quizId").isNotEmpty())
                    .andExpect(jsonPath("$.question").value("OOP란?"))
                    .andExpect(jsonPath("$.answer").value("객체 지향 프로그래밍"))
                    .andExpect(jsonPath("$.active").value(true))
                    .andReturn();

            // then — 목록 반영 + 복습 카드 생성
            mockMvc.perform(get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.quizzes.length()").value(3));

            String quizId = com.jayway.jsonpath.JsonPath.read(
                    result.getResponse().getContentAsString(), "$.quizId");
            org.assertj.core.api.Assertions.assertThat(cardRepository.findByQuizId(quizId)).isPresent();
        }

        @Test
        void 빈_질문이면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-quiz-addblank");
            QuizFolder folder = seedFolder(memberIdOf(accessToken));

            // when & then
            mockMvc.perform(post("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content("{\"question\": \"  \", \"answer\": \"정답\"}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 타인의_폴더면_403을_반환한다() throws Exception {
            // given
            String ownerToken = login("sub-quiz-addowner");
            QuizFolder folder = seedFolder(memberIdOf(ownerToken));
            String strangerToken = login("sub-quiz-addstranger");

            // when & then
            mockMvc.perform(post("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + strangerToken)
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content("{\"question\": \"질문\", \"answer\": \"정답\"}"))
                    .andExpect(status().isForbidden());
        }
    }

    @Nested
    class 퀴즈_수정 {

        @Test
        void 질문만_수정하면_정답은_유지된다() throws Exception {
            // given
            String accessToken = login("sub-quiz-edit");
            QuizFolder folder = seedFolder(memberIdOf(accessToken));
            String quizId = folder.getQuizzes().get(0).getId();

            // when & then
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId() + "/quizzes/" + quizId)
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content("{\"question\": \"OOP란?\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.quizId").value(quizId))
                    .andExpect(jsonPath("$.question").value("OOP란?"))
                    .andExpect(jsonPath("$.answer").value("도메인 주도 설계"));

            // 재조회에도 반영 (목록 순서는 DB 구현에 의존하므로 quizId로 특정해 검증)
            mockMvc.perform(get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.quizzes[?(@.quizId == '" + quizId + "')].question", hasItem("OOP란?")));
        }

        @Test
        void 빈_본문이면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-quiz-editempty");
            QuizFolder folder = seedFolder(memberIdOf(accessToken));
            String quizId = folder.getQuizzes().get(0).getId();

            // when & then
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId() + "/quizzes/" + quizId)
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 공백_질문이면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-quiz-editblank");
            QuizFolder folder = seedFolder(memberIdOf(accessToken));
            String quizId = folder.getQuizzes().get(0).getId();

            // when & then
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId() + "/quizzes/" + quizId)
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content("{\"question\": \"   \"}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 없는_퀴즈면_404를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-quiz-editghost");
            QuizFolder folder = seedFolder(memberIdOf(accessToken));

            // when & then
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId() + "/quizzes/no-such-quiz")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content("{\"question\": \"질문\"}"))
                    .andExpect(status().isNotFound());
        }
    }

    @Nested
    class 퀴즈_삭제 {

        @Test
        void 삭제하면_204를_반환하고_목록에서_사라진다() throws Exception {
            // given
            String accessToken = login("sub-quiz-delete");
            QuizFolder folder = seedFolder(memberIdOf(accessToken));
            String quizId = folder.getQuizzes().get(0).getId();

            // when
            mockMvc.perform(delete("/api/quiz-folders/" + folder.getId() + "/quizzes/" + quizId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNoContent());

            // then
            mockMvc.perform(get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.quizzes.length()").value(1));
        }

        @Test
        void 없는_퀴즈면_404를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-quiz-delghost");
            QuizFolder folder = seedFolder(memberIdOf(accessToken));

            // when & then
            mockMvc.perform(delete("/api/quiz-folders/" + folder.getId() + "/quizzes/no-such-quiz")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 타인의_폴더면_403을_반환하고_삭제되지_않는다() throws Exception {
            // given
            String ownerToken = login("sub-quiz-delowner");
            QuizFolder folder = seedFolder(memberIdOf(ownerToken));
            String quizId = folder.getQuizzes().get(0).getId();
            String strangerToken = login("sub-quiz-delstranger");

            // when
            mockMvc.perform(delete("/api/quiz-folders/" + folder.getId() + "/quizzes/" + quizId)
                            .header("Authorization", "Bearer " + strangerToken))
                    .andExpect(status().isForbidden());

            // then
            mockMvc.perform(get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + ownerToken))
                    .andExpect(jsonPath("$.quizzes.length()").value(2));
        }
    }

    // --- 헬퍼 ---

    QuizFolder seedFolder(String memberId) {
        QuizFolder folder = QuizFolder.create(memberId, SourceType.NOTION, "notion-page-1",
                "스프링 노트", List.of(
                        new QuizCommand("DDD란?", "도메인 주도 설계"),
                        new QuizCommand("TDD란?", "테스트 주도 개발"))).folder();
        return folderRepository.save(folder);
    }

    String login(String subject) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/google")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"idToken\":\"" + googleIdToken(subject) + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.accessToken");
    }

    // 액세스 토큰(JWT)의 sub 클레임 = memberId
    static String memberIdOf(String accessToken) {
        String payload = new String(Base64.getUrlDecoder().decode(accessToken.split("\\.")[1]),
                StandardCharsets.UTF_8);
        return JsonPath.read(payload, "$.sub");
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
