package kr.moondeuk.api.review;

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
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCardState;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import kr.moondeuk.api.support.AbstractIntegrationTest;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 실 AWS 호출 금지 — LlmClient는 페이크 빈으로 교체하고, 퀴즈 생성은 동기 실행한다.
// review는 이미 저장된 file(콘텐츠)만 소비하므로 file은 ContentRepository로 직접 시드한다.
@SpringBootTest(properties = "spring.main.allow-bean-definition-overriding=true")
@AutoConfigureMockMvc
@Import(ReviewApiIntegrationTest.ReviewTestConfig.class)
class ReviewApiIntegrationTest extends AbstractIntegrationTest {

    static final String CLIENT_ID = "test-client-id.apps.googleusercontent.com";
    static final RSAKey GOOGLE_KEY = generateGoogleKey();
    static final HttpServer JWKS_SERVER = startJwksServer();

    @DynamicPropertySource
    static void endpoints(DynamicPropertyRegistry registry) {
        registry.add("app.auth.google.jwk-set-uri",
                () -> "http://localhost:" + JWKS_SERVER.getAddress().getPort() + "/jwks");
    }

    @TestConfiguration
    static class ReviewTestConfig {

        @Bean
        public AsyncConfigurer syncAsyncConfigurer() {
            return new AsyncConfigurer() {
                @Override
                public Executor getAsyncExecutor() {
                    return new SyncTaskExecutor();
                }
            };
        }

        @Bean("sdkBedrockLlmClient")
        public LlmClient sdkBedrockLlmClient() {
            return new FakeLlmClient();
        }
    }

    static class FakeLlmClient implements LlmClient {

        List<QuizCommand> commands = List.of(new QuizCommand("DDD란?", "도메인 주도 설계",
                List.of("도메인 주도 설계", "데이터 주도 설계", "절차 지향 설계", "관점 지향 설계")));
        boolean failNext;

        @Override
        public List<QuizCommand> generateQuizCommands(String documentUrl, String query) {
            if (failNext) {
                failNext = false;
                throw new RuntimeException("LLM 호출 실패");
            }
            return commands;
        }
    }

    @AfterAll
    static void tearDown() {
        JWKS_SERVER.stop(0);
    }

    @Autowired
    MockMvc mockMvc;

    @Autowired
    ContentRepository contentRepository;

    @Autowired
    QuizFolderRepository quizFolderRepository;

    @Autowired
    ReviewCardRepository reviewCardRepository;

    @Autowired
    @Qualifier("sdkBedrockLlmClient")
    LlmClient llmClient;

    @BeforeEach
    void reset() {
        FakeLlmClient fake = (FakeLlmClient) llmClient;
        fake.commands = List.of(new QuizCommand("DDD란?", "도메인 주도 설계",
                List.of("도메인 주도 설계", "데이터 주도 설계", "절차 지향 설계", "관점 지향 설계")));
        fake.failNext = false;
    }

    @Nested
    class 복습_생성 {

        @Test
        void 폴더마다_잡_하나를_만들고_지정한_이름으로_폴더가_생성된다() throws Exception {
            // given — 폴더 2개: 이름 지정 1개(파일 2), 자동 명명 1개(파일 1)
            String accessToken = login("sub-gen-group");
            String memberId = subjectOf(accessToken);
            String f1 = seedFile(memberId, "CS 노트");
            String f2 = seedFile(memberId, "네트워크 노트");
            String f3 = seedFile(memberId, "혼자 노트");

            // when — 202, 폴더당 잡 1개
            MvcResult result = mockMvc.perform(post("/api/reviews")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"folders": [
                                      {"name": "CS 정리", "fileIds": ["%s", "%s"]},
                                      {"fileIds": ["%s"]}
                                    ]}
                                    """.formatted(f1, f2, f3)))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.jobs.length()").value(2))
                    .andExpect(jsonPath("$.jobs[0].folderName").value("CS 정리"))
                    .andExpect(jsonPath("$.jobs[1].folderName").value("혼자 노트"))
                    .andExpect(jsonPath("$.jobs[0].status").value("PENDING"))
                    .andReturn();

            // then — 동기 실행이라 즉시 SUCCEEDED, 폴더명·failedFiles 확인
            String jobId = JsonPath.read(result.getResponse().getContentAsString(), "$.jobs[0].jobId");
            mockMvc.perform(get("/api/reviews/jobs/" + jobId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                    .andExpect(jsonPath("$.progress").value(100))
                    .andExpect(jsonPath("$.folderId").isNotEmpty())
                    .andExpect(jsonPath("$.folderName").value("CS 정리"))
                    .andExpect(jsonPath("$.failedFiles.length()").value(0));
        }

        @Test
        void 이름을_생략하면_여러_파일은_외_N개로_자동_명명된다() throws Exception {
            // given
            String accessToken = login("sub-gen-autoname");
            String memberId = subjectOf(accessToken);
            String f1 = seedFile(memberId, "공부 노트");
            String f2 = seedFile(memberId, "복습 노트");

            // when & then — "공부 노트 외 1개"
            mockMvc.perform(post("/api/reviews")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"folders": [ {"fileIds": ["%s", "%s"]} ]}
                                    """.formatted(f1, f2)))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.jobs[0].folderName").value("공부 노트 외 1개"));
        }

        @Test
        void 생성_파이프라인이_실패하면_잡이_FAILED와_에러_메시지를_준다() throws Exception {
            // given
            String accessToken = login("sub-review-fail");
            String fileId = seedFile(subjectOf(accessToken), "노트");
            ((FakeLlmClient) llmClient).failNext = true;

            // when
            MvcResult result = mockMvc.perform(post("/api/reviews")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"folders": [{"fileIds": ["%s"]}]}
                                    """.formatted(fileId)))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.jobs[0].status").value("PENDING"))
                    .andReturn();

            // then
            String jobId = JsonPath.read(result.getResponse().getContentAsString(), "$.jobs[0].jobId");
            mockMvc.perform(get("/api/reviews/jobs/" + jobId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.status").value("FAILED"))
                    .andExpect(jsonPath("$.errorMessage").isNotEmpty());
        }

        @Test
        void folders가_비면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-review-empty1");

            // when & then
            mockMvc.perform(post("/api/reviews")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"folders": []}
                                    """))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 폴더의_fileIds가_비면_400을_반환한다() throws Exception {
            // given
            String accessToken = login("sub-review-empty2");

            // when & then
            mockMvc.perform(post("/api/reviews")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"folders": [{"fileIds": []}]}
                                    """))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 없는_파일이면_404를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-review-nofile");

            // when & then
            mockMvc.perform(post("/api/reviews")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"folders": [{"fileIds": ["ghost-file"]}]}
                                    """))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 타인의_파일이면_403을_반환한다() throws Exception {
            // given
            String ownerToken = login("sub-review-owner");
            String fileId = seedFile(subjectOf(ownerToken), "노트");
            String strangerToken = login("sub-review-stranger");

            // when & then
            mockMvc.perform(post("/api/reviews")
                            .header("Authorization", "Bearer " + strangerToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"folders": [{"fileIds": ["%s"]}]}
                                    """.formatted(fileId)))
                    .andExpect(status().isForbidden());
        }

        @Test
        void 일부_파일이_실패하면_성공분만으로_폴더를_만들고_failedFiles를_준다() throws Exception {
            // given — 파일 2개, 첫 LLM 호출만 실패
            String accessToken = login("sub-gen-partial");
            String memberId = subjectOf(accessToken);
            String f1 = seedFile(memberId, "실패할 노트");
            String f2 = seedFile(memberId, "성공할 노트");
            ((FakeLlmClient) llmClient).failNext = true;

            // when
            MvcResult result = mockMvc.perform(post("/api/reviews")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"folders": [ {"name": "반쪽 폴더", "fileIds": ["%s", "%s"]} ]}
                                    """.formatted(f1, f2)))
                    .andExpect(status().isAccepted())
                    .andReturn();

            // then — SUCCEEDED + 실패 파일명 목록 + 폴더 생성됨
            String jobId = JsonPath.read(result.getResponse().getContentAsString(), "$.jobs[0].jobId");
            mockMvc.perform(get("/api/reviews/jobs/" + jobId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                    .andExpect(jsonPath("$.progress").value(100))
                    .andExpect(jsonPath("$.folderId").isNotEmpty())
                    .andExpect(jsonPath("$.failedFiles.length()").value(1))
                    .andExpect(jsonPath("$.failedFiles[0]").value("실패할 노트"));
        }

        @Test
        void 모든_파일이_실패하면_잡이_FAILED이고_폴더가_없다() throws Exception {
            // given — 파일 1개, LLM 실패
            String accessToken = login("sub-gen-allfail");
            String fileId = seedFile(subjectOf(accessToken), "노트");
            ((FakeLlmClient) llmClient).failNext = true;

            // when
            MvcResult result = mockMvc.perform(post("/api/reviews")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"folders": [ {"fileIds": ["%s"]} ]}
                                    """.formatted(fileId)))
                    .andExpect(status().isAccepted())
                    .andReturn();

            // then
            String jobId = JsonPath.read(result.getResponse().getContentAsString(), "$.jobs[0].jobId");
            mockMvc.perform(get("/api/reviews/jobs/" + jobId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(jsonPath("$.status").value("FAILED"))
                    .andExpect(jsonPath("$.errorMessage").isNotEmpty())
                    .andExpect(jsonPath("$.folderId").doesNotExist())
                    .andExpect(jsonPath("$.failedFiles.length()").value(1));
        }

        @Test
        void 같은_파일을_여러_폴더에_넣을_수_있다() throws Exception {
            // given — 한 파일을 두 폴더에
            String accessToken = login("sub-gen-samefile");
            String fileId = seedFile(subjectOf(accessToken), "공용 노트");

            // when & then — 잡 2개 모두 성공
            MvcResult result = mockMvc.perform(post("/api/reviews")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"folders": [
                                      {"name": "폴더 A", "fileIds": ["%s"]},
                                      {"name": "폴더 B", "fileIds": ["%s"]}
                                    ]}
                                    """.formatted(fileId, fileId)))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.jobs.length()").value(2))
                    .andReturn();

            for (int i = 0; i < 2; i++) {
                String jobId = JsonPath.read(result.getResponse().getContentAsString(),
                        "$.jobs[" + i + "].jobId");
                mockMvc.perform(get("/api/reviews/jobs/" + jobId)
                                .header("Authorization", "Bearer " + accessToken))
                        .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                        .andExpect(jsonPath("$.folderId").isNotEmpty());
            }
        }
    }

    @Nested
    class 잡_폴링 {

        @Test
        void 없는_잡이면_404를_반환한다() throws Exception {
            // given
            String accessToken = login("sub-review-nojob");

            // when & then
            mockMvc.perform(get("/api/reviews/jobs/unknown-job")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 타인의_잡이면_403을_반환한다() throws Exception {
            // given
            String ownerToken = login("sub-review-jobowner");
            String fileId = seedFile(subjectOf(ownerToken), "노트");
            MvcResult result = mockMvc.perform(post("/api/reviews")
                            .header("Authorization", "Bearer " + ownerToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"folders": [{"fileIds": ["%s"]}]}
                                    """.formatted(fileId)))
                    .andExpect(status().isAccepted())
                    .andReturn();
            String jobId = JsonPath.read(result.getResponse().getContentAsString(), "$.jobs[0].jobId");
            String strangerToken = login("sub-review-jobstranger");

            // when & then
            mockMvc.perform(get("/api/reviews/jobs/" + jobId)
                            .header("Authorization", "Bearer " + strangerToken))
                    .andExpect(status().isForbidden());
        }
    }

    @Nested
    class 문제풀이_완료 {

        @Test
        void 채점하면_204를_반환하고_카드가_FSRS로_갱신된다() throws Exception {
            // given
            String token = login("sub-complete-ok");
            String quizId = seedCard(subjectOf(token));

            // when
            mockMvc.perform(post("/api/reviews/cards/" + quizId + "/complete")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"grade\":\"GOOD\"}"))
                    .andExpect(status().isNoContent());

            // then — 카드가 실제로 갱신됨(복습시각 기록·다음 due 미래)
            ReviewCard updated = reviewCardRepository.findByQuizId(quizId).orElseThrow();
            assertThat(updated.getLastReviewedAt()).isNotNull();
            assertThat(updated.getState()).isEqualTo(ReviewCardState.REVIEW);
            assertThat(updated.getDueAt()).isAfter(CARD_CREATED);
        }

        @Test
        void 없는_카드면_404를_반환한다() throws Exception {
            // given
            String token = login("sub-complete-404");

            // when & then
            mockMvc.perform(post("/api/reviews/cards/ghost-quiz/complete")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"grade\":\"GOOD\"}"))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 타인의_카드면_403을_반환한다() throws Exception {
            // given
            String ownerToken = login("sub-complete-owner");
            String quizId = seedCard(subjectOf(ownerToken));
            String strangerToken = login("sub-complete-stranger");

            // when & then
            mockMvc.perform(post("/api/reviews/cards/" + quizId + "/complete")
                            .header("Authorization", "Bearer " + strangerToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"grade\":\"GOOD\"}"))
                    .andExpect(status().isForbidden());
        }
    }

    @Nested
    class 오늘_복습_셋 {

        @Test
        void 오늘_due인_카드만_평면_리스트로_준다() throws Exception {
            // given
            String token = login("sub-today");
            String memberId = subjectOf(token);
            String todayQuiz = seedCardDue(memberId, Instant.now());              // 오늘 창 안
            seedCardDue(memberId, Instant.now().plus(5, ChronoUnit.DAYS));         // 창 밖(모레 이후)

            // when & then — 오늘 카드 1건, 질문·정답 포함
            mockMvc.perform(get("/api/reviews/today")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.quizzes.length()").value(1))
                    .andExpect(jsonPath("$.quizzes[0].quizId").value(todayQuiz))
                    .andExpect(jsonPath("$.quizzes[0].question").isNotEmpty())
                    .andExpect(jsonPath("$.quizzes[0].answer").isNotEmpty());
        }
    }

    @Nested
    class 폴더_복습 {

        @Test
        void 선택_폴더의_due_도래_카드만_due_오름차순으로_준다() throws Exception {
            // given — 연체·방금 도래·미도래 카드 각 1건
            String token = login("sub-folder-review");
            String memberId = subjectOf(token);
            SeededCard overdue = seedFolderCard(memberId, Instant.now().minus(2, ChronoUnit.DAYS));
            SeededCard dueNow = seedFolderCard(memberId, Instant.now().minus(1, ChronoUnit.MINUTES));
            SeededCard notDue = seedFolderCard(memberId, Instant.now().plus(5, ChronoUnit.DAYS));

            // when & then — 미도래 제외, 연체 오래된 것 먼저
            mockMvc.perform(get("/api/reviews/cards")
                            .param("folderIds", overdue.folderId() + "," + dueNow.folderId() + "," + notDue.folderId())
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.quizzes.length()").value(2))
                    .andExpect(jsonPath("$.quizzes[0].quizId").value(overdue.quizId()))
                    .andExpect(jsonPath("$.quizzes[1].quizId").value(dueNow.quizId()))
                    .andExpect(jsonPath("$.quizzes[0].question").isNotEmpty())
                    .andExpect(jsonPath("$.quizzes[0].answer").isNotEmpty());
        }

        @Test
        void 요청한_폴더의_카드만_준다() throws Exception {
            // given — 폴더 2개 중 1개만 요청
            String token = login("sub-folder-scope");
            String memberId = subjectOf(token);
            SeededCard wanted = seedFolderCard(memberId, Instant.now().minus(1, ChronoUnit.HOURS));
            seedFolderCard(memberId, Instant.now().minus(1, ChronoUnit.HOURS)); // 요청 안 한 폴더

            // when & then
            mockMvc.perform(get("/api/reviews/cards")
                            .param("folderIds", wanted.folderId())
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.quizzes.length()").value(1))
                    .andExpect(jsonPath("$.quizzes[0].quizId").value(wanted.quizId()));
        }

        @Test
        void 비활성_폴더와_삭제된_폴더의_카드는_제외된다() throws Exception {
            // given — 활성 1, 비활성 1, 삭제 1
            String token = login("sub-folder-filter");
            String memberId = subjectOf(token);
            SeededCard alive = seedFolderCard(memberId, Instant.now().minus(1, ChronoUnit.HOURS));
            SeededCard deactivated = seedFolderCardDeactivated(memberId, Instant.now().minus(1, ChronoUnit.HOURS));
            SeededCard deleted = seedFolderCardThenDelete(memberId, Instant.now().minus(1, ChronoUnit.HOURS));

            // when & then — 활성 폴더 카드만
            mockMvc.perform(get("/api/reviews/cards")
                            .param("folderIds", alive.folderId() + "," + deactivated.folderId() + "," + deleted.folderId())
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.quizzes.length()").value(1))
                    .andExpect(jsonPath("$.quizzes[0].quizId").value(alive.quizId()));
        }

        @Test
        void 남의_폴더와_없는_폴더_id는_조용히_걸러진다() throws Exception {
            // given
            String ownerToken = login("sub-folder-owner");
            SeededCard others = seedFolderCard(subjectOf(ownerToken), Instant.now().minus(1, ChronoUnit.HOURS));
            String token = login("sub-folder-stranger");
            SeededCard mine = seedFolderCard(subjectOf(token), Instant.now().minus(1, ChronoUnit.HOURS));

            // when & then — 내 것만, 404 아님
            mockMvc.perform(get("/api/reviews/cards")
                            .param("folderIds", mine.folderId() + "," + others.folderId() + ",ghost-folder")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.quizzes.length()").value(1))
                    .andExpect(jsonPath("$.quizzes[0].quizId").value(mine.quizId()));
        }

        @Test
        void due_카드가_없으면_빈_배열을_준다() throws Exception {
            // given — 미도래 카드뿐인 폴더
            String token = login("sub-folder-empty");
            SeededCard notDue = seedFolderCard(subjectOf(token), Instant.now().plus(3, ChronoUnit.DAYS));

            // when & then
            mockMvc.perform(get("/api/reviews/cards")
                            .param("folderIds", notDue.folderId())
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.quizzes.length()").value(0));
        }

        @Test
        void folderIds_파라미터가_없으면_400을_반환한다() throws Exception {
            // given
            String token = login("sub-folder-noparam");

            // when & then
            mockMvc.perform(get("/api/reviews/cards")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 채점하면_FSRS_주기가_갱신되어_폴더_복습_목록에서_사라진다() throws Exception {
            // given — due 도래 카드 1건
            String token = login("sub-folder-complete");
            SeededCard card = seedFolderCard(subjectOf(token), Instant.now().minus(1, ChronoUnit.HOURS));

            mockMvc.perform(get("/api/reviews/cards")
                            .param("folderIds", card.folderId())
                            .header("Authorization", "Bearer " + token))
                    .andExpect(jsonPath("$.quizzes.length()").value(1));

            // when — 기존 complete 재사용 (FSRS 갱신)
            mockMvc.perform(post("/api/reviews/cards/" + card.quizId() + "/complete")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"grade\":\"GOOD\"}"))
                    .andExpect(status().isNoContent());

            // then — 다음 due가 미래로 밀려 목록에서 사라짐
            mockMvc.perform(get("/api/reviews/cards")
                            .param("folderIds", card.folderId())
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.quizzes.length()").value(0));
        }
    }

    // --- 헬퍼 ---

    record SeededCard(String folderId, String quizId) {
    }

    static final Instant CARD_CREATED = Instant.parse("2026-07-20T00:00:00Z");

    // 활성 폴더+퀴즈와 그에 붙은 복습 카드를 직접 시드하고 quizId를 돌려준다.
    String seedCard(String memberId) {
        return seedCardDue(memberId, CARD_CREATED);
    }

    // due를 지정해 활성 폴더+퀴즈+카드를 시드한다.
    String seedCardDue(String memberId, Instant dueAt) {
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", "폴더",
                List.of(new QuizCommand("q", "a"))).folder();
        quizFolderRepository.save(folder);
        String quizId = folder.getQuizzes().get(0).getId();
        reviewCardRepository.save(ReviewCard.reconstitute(quizId, null, null,
                ReviewCardState.LEARNING, dueAt, null));
        return quizId;
    }

    // due를 지정해 활성 폴더+퀴즈+카드를 시드하고 folderId·quizId를 함께 돌려준다.
    SeededCard seedFolderCard(String memberId, Instant dueAt) {
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", "폴더",
                List.of(new QuizCommand("q", "a"))).folder();
        quizFolderRepository.save(folder);
        String quizId = folder.getQuizzes().get(0).getId();
        reviewCardRepository.save(ReviewCard.reconstitute(quizId, null, null,
                ReviewCardState.LEARNING, dueAt, null));
        return new SeededCard(folder.getId(), quizId);
    }

    // 비활성 폴더+퀴즈+카드를 시드한다.
    SeededCard seedFolderCardDeactivated(String memberId, Instant dueAt) {
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", "폴더",
                List.of(new QuizCommand("q", "a"))).folder();
        folder.deactivate();
        quizFolderRepository.save(folder);
        String quizId = folder.getQuizzes().get(0).getId();
        reviewCardRepository.save(ReviewCard.reconstitute(quizId, null, null,
                ReviewCardState.LEARNING, dueAt, null));
        return new SeededCard(folder.getId(), quizId);
    }

    // 폴더+퀴즈+카드를 시드한 후 폴더를 soft-delete한다.
    SeededCard seedFolderCardThenDelete(String memberId, Instant dueAt) {
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", "폴더",
                List.of(new QuizCommand("q", "a"))).folder();
        quizFolderRepository.save(folder);
        String quizId = folder.getQuizzes().get(0).getId();
        reviewCardRepository.save(ReviewCard.reconstitute(quizId, null, null,
                ReviewCardState.LEARNING, dueAt, null));
        SeededCard card = new SeededCard(folder.getId(), quizId);
        // 폴더를 soft-delete
        quizFolderRepository.delete(folder);
        return card;
    }

    String seedFile(String memberId, String name) {
        Content content = contentRepository.save(Content.create(
                UUID.randomUUID().toString(), memberId, name, FileType.MD, 42L,
                "https://test-bucket.s3.us-east-1.amazonaws.com/notion/" + memberId + "/seed.md"));
        return content.getId();
    }

    String login(String subject) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/google")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"idToken\":\"" + googleIdToken(subject) + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.accessToken");
    }

    static String subjectOf(String accessToken) {
        try {
            return SignedJWT.parse(accessToken).getJWTClaimsSet().getSubject();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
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
