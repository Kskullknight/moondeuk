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
import java.util.Base64;
import java.util.Date;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 퀴즈 폴더 수정·삭제 API 통합 테스트 — 폴더는 리포지토리로 직접 시드한다
@SpringBootTest
@AutoConfigureMockMvc
class QuizFolderApiIntegrationTest extends AbstractIntegrationTest {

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

    @Nested
    class 폴더_목록_조회 {

        @Test
        void 내_폴더_목록을_퀴즈_수와_함께_반환한다() throws Exception {
            // given
            String accessToken = login("sub-folder-list");
            QuizFolder folder = seedFolder(memberIdOf(accessToken));
            String strangerToken = login("sub-folder-listother");
            seedFolder(memberIdOf(strangerToken));

            // when & then — 내 폴더 1개만, 퀴즈 2개
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/quiz-folders")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.folders.length()").value(1))
                    .andExpect(jsonPath("$.folders[0].folderId").value(folder.getId()))
                    .andExpect(jsonPath("$.folders[0].name").value("원래 이름"))
                    .andExpect(jsonPath("$.folders[0].active").value(true))
                    .andExpect(jsonPath("$.folders[0].quizCount").value(2))
                    .andExpect(jsonPath("$.folders[0].progress").value(0));
        }

        @Test
        void 마지막_채점이_EASY인_퀴즈_비율이_진척도로_반환된다() throws Exception {
            // given — 시드 퀴즈 2개(카드 없음) + 수동 추가 1개(카드 생성됨)
            String accessToken = login("sub-folder-progress");
            QuizFolder folder = seedFolder(memberIdOf(accessToken));
            MvcResult added = mockMvc.perform(post("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"question\": \"OOP란?\", \"answer\": \"객체 지향\"}"))
                    .andExpect(status().isCreated())
                    .andReturn();
            String quizId = com.jayway.jsonpath.JsonPath.read(
                    added.getResponse().getContentAsString(), "$.quizId");

            // when — 추가한 퀴즈를 EASY로 채점
            mockMvc.perform(post("/api/reviews/cards/" + quizId + "/complete")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"grade\": \"EASY\"}"))
                    .andExpect(status().isNoContent());

            // then — 퀴즈 3개 중 1개 EASY → 33%
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/quiz-folders")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.folders[0].quizCount").value(3))
                    .andExpect(jsonPath("$.folders[0].progress").value(33));
        }

        @Test
        void 삭제한_폴더는_목록에서_빠진다() throws Exception {
            // given
            String accessToken = login("sub-folder-listdel");
            QuizFolder folder = seedFolder(memberIdOf(accessToken));
            mockMvc.perform(delete("/api/quiz-folders/" + folder.getId())
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNoContent());

            // when & then
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/quiz-folders")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.folders.length()").value(0));
        }
    }

    @Nested
    class 폴더_이름_수정 {

        @Test
        void 이름을_수정하면_200과_수정된_폴더를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-folder-rename");
            QuizFolder folder = seedFolder(memberIdOf(accessToken));

            // when & then
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId())
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\": \"새 이름\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.folderId").value(folder.getId()))
                    .andExpect(jsonPath("$.name").value("새 이름"));

            // 재조회에도 반영 (퀴즈 목록 API의 폴더 이름)
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.name").value("새 이름"));
        }

        @Test
        void 빈_이름이면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-folder-blank");
            QuizFolder folder = seedFolder(memberIdOf(accessToken));

            // when & then
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId())
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\": \"  \"}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 없는_폴더면_404를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-folder-ghost");

            // when & then
            mockMvc.perform(patch("/api/quiz-folders/no-such-folder")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\": \"이름\"}"))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 타인의_폴더면_403을_반환한다() throws Exception {
            // given
            String ownerToken = login("sub-folder-owner");
            QuizFolder folder = seedFolder(memberIdOf(ownerToken));
            String strangerToken = login("sub-folder-stranger");

            // when & then
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId())
                            .header("Authorization", "Bearer " + strangerToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\": \"이름\"}"))
                    .andExpect(status().isForbidden());
        }
    }

    @Nested
    class 폴더_활성_비활성 {

        @Test
        void 비활성화하면_200과_active_false를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-folder-deactivate");
            QuizFolder folder = seedFolder(memberIdOf(accessToken));

            // when & then
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId())
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"active\": false}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.active").value(false));

            // 재조회 — 하위 퀴즈에도 전파
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.quizzes[0].active").value(false))
                    .andExpect(jsonPath("$.quizzes[1].active").value(false));
        }

        @Test
        void 다시_활성화하면_하위_퀴즈도_활성화된다() throws Exception {
            // given
            String accessToken = login("sub-folder-reactivate");
            QuizFolder folder = seedFolder(memberIdOf(accessToken));
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId())
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"active\": false}"))
                    .andExpect(status().isOk());

            // when & then
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId())
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"active\": true}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.active").value(true));

            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.quizzes[0].active").value(true));
        }

        @Test
        void 빈_본문이면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-folder-emptybody");
            QuizFolder folder = seedFolder(memberIdOf(accessToken));

            // when & then
            mockMvc.perform(patch("/api/quiz-folders/" + folder.getId())
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isBadRequest());
        }
    }

    @Nested
    class 폴더_삭제 {

        @Test
        void 삭제하면_204를_반환하고_이후_조회는_404다() throws Exception {
            // given
            String accessToken = login("sub-folder-delete");
            QuizFolder folder = seedFolder(memberIdOf(accessToken));

            // when
            mockMvc.perform(delete("/api/quiz-folders/" + folder.getId())
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNoContent());

            // then - 폴더 하위 퀴즈 목록 조회도 404
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 없는_폴더면_404를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-folder-delghost");

            // when & then
            mockMvc.perform(delete("/api/quiz-folders/no-such-folder")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 타인의_폴더면_403을_반환하고_삭제되지_않는다() throws Exception {
            // given
            String ownerToken = login("sub-folder-delowner");
            QuizFolder folder = seedFolder(memberIdOf(ownerToken));
            String strangerToken = login("sub-folder-delstranger");

            // when
            mockMvc.perform(delete("/api/quiz-folders/" + folder.getId())
                            .header("Authorization", "Bearer " + strangerToken))
                    .andExpect(status().isForbidden());

            // then
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .get("/api/quiz-folders/" + folder.getId() + "/quizzes")
                            .header("Authorization", "Bearer " + ownerToken))
                    .andExpect(status().isOk());
        }
    }

    // --- 헬퍼 ---

    QuizFolder seedFolder(String memberId) {
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1",
                "원래 이름", List.of(
                        new QuizCommand("DDD란?", "도메인 주도 설계"),
                        new QuizCommand("TDD란?", "테스트 주도 개발"))).folder();
        return folderRepository.save(folder);
    }

    String login(String subject) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/google")
                        .contentType(MediaType.APPLICATION_JSON)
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
