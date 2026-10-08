package kr.moondeuk.api.review;

import com.jayway.jsonpath.JsonPath;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCardState;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;
import kr.moondeuk.api.review.generation.exception.NotQuizzableSourceException;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import kr.moondeuk.api.support.FakeLlmClient;
import kr.moondeuk.api.support.FakeS3ContentReader;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 실 AWS 호출 금지 — LlmClient는 페이크 빈으로 교체하고, 퀴즈 생성은 동기 실행한다.
// review는 이미 저장된 file(콘텐츠)만 소비하므로 file은 ContentRepository로 직접 시드한다.
class ReviewApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    ContentRepository contentRepository;

    @Autowired
    QuizFolderRepository quizFolderRepository;

    @Autowired
    ReviewCardRepository reviewCardRepository;

    @Autowired
    FakeS3ContentReader s3ContentReader;

    @Autowired
    @Qualifier("sdkBedrockLlmClient")
    LlmClient llmClient;

    @BeforeEach
    void reset() {
        FakeLlmClient fake = (FakeLlmClient) llmClient;
        fake.commands = List.of(new QuizCommand("DDD란?", "도메인 주도 설계",
                List.of("도메인 주도 설계", "데이터 주도 설계", "절차 지향 설계", "관점 지향 설계")));
        fake.failNext = false;
        fake.error = null;
        fake.lastWholeFileModelId = null;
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
            String f3 = seedFile(memberId, "혼자 노트.md");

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
            // env 미설정이면 통째 생성도 지금과 같은 Bedrock 기본 모델(app.ai.bedrock.sdk.model-id)을 명시해 넘긴다 (DEV-596)
            assertThat(((FakeLlmClient) llmClient).lastWholeFileModelId)
                    .isEqualTo("us.anthropic.claude-sonnet-4-5-20250929-v1:0");
        }

        @Test
        void 이름을_생략하면_여러_파일은_외_N개로_자동_명명된다() throws Exception {
            // given
            String accessToken = login("sub-gen-autoname");
            String memberId = subjectOf(accessToken);
            String f1 = seedFile(memberId, "공부 노트.pdf");
            String f2 = seedFile(memberId, "복습 노트.md");

            // when — "공부 노트 외 1개"
            MvcResult result = mockMvc.perform(post("/api/reviews")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"folders": [ {"fileIds": ["%s", "%s"]} ]}
                                    """.formatted(f1, f2)))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.jobs[0].folderName").value("공부 노트 외 1개"))
                    .andReturn();

            // then — 자동 명명된 이름이 잡→폴더→응답까지 그대로 전파된다
            String jobId = JsonPath.read(result.getResponse().getContentAsString(), "$.jobs[0].jobId");
            mockMvc.perform(get("/api/reviews/jobs/" + jobId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                    .andExpect(jsonPath("$.progress").value(100))
                    .andExpect(jsonPath("$.folderId").isNotEmpty())
                    .andExpect(jsonPath("$.folderName").value("공부 노트 외 1개"))
                    .andExpect(jsonPath("$.failedFiles.length()").value(0));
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
        void 빈_원본_자료로_실패하면_잡_응답에_파일별_실패_사유가_담긴다() throws Exception {
            // given
            String accessToken = login("sub-review-empty-source");
            String fileId = seedFile(subjectOf(accessToken), "빈 노트");
            ((FakeLlmClient) llmClient).error = new EmptyQuizSourceException();

            // when
            MvcResult result = mockMvc.perform(post("/api/reviews")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"folders": [{"fileIds": ["%s"]}]}
                                    """.formatted(fileId)))
                    .andExpect(status().isAccepted())
                    .andReturn();

            // then — 파일별 실패 상세와 단일 원인 전파된 최상위 errorMessage
            String jobId = JsonPath.read(result.getResponse().getContentAsString(), "$.jobs[0].jobId");
            mockMvc.perform(get("/api/reviews/jobs/" + jobId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("FAILED"))
                    .andExpect(jsonPath("$.errorMessage").value("원본 자료에 콘텐츠가 없어 문제를 생성할 수 없습니다."))
                    .andExpect(jsonPath("$.failedFileDetails.length()").value(1))
                    .andExpect(jsonPath("$.failedFileDetails[0].fileName").value("빈 노트"))
                    .andExpect(jsonPath("$.failedFileDetails[0].errorMessage")
                            .value("원본 자료에 콘텐츠가 없어 문제를 생성할 수 없습니다."));
        }

        @Test
        void 생성_모델이_출제를_거절하면_잡_응답에_NOT_QUIZZABLE_SOURCE_코드가_담긴다() throws Exception {
            // given — 입력은 있으나 모델이 빈 배열·거절만 돌려준 경우 EMPTY_CONTENT 와 구분된다 (DEV-598)
            String accessToken = login("sub-review-not-quizzable");
            String fileId = seedFile(subjectOf(accessToken), "손글씨 노트");
            ((FakeLlmClient) llmClient).error = new NotQuizzableSourceException();

            // when
            MvcResult result = mockMvc.perform(post("/api/reviews")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"folders": [{"fileIds": ["%s"]}]}
                                    """.formatted(fileId)))
                    .andExpect(status().isAccepted())
                    .andReturn();

            // then
            String jobId = JsonPath.read(result.getResponse().getContentAsString(), "$.jobs[0].jobId");
            mockMvc.perform(get("/api/reviews/jobs/" + jobId)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("FAILED"))
                    .andExpect(jsonPath("$.failureCode").value("NOT_QUIZZABLE_SOURCE"))
                    .andExpect(jsonPath("$.failedFileDetails.length()").value(1))
                    .andExpect(jsonPath("$.failedFileDetails[0].failureCode").value("NOT_QUIZZABLE_SOURCE"))
                    .andExpect(jsonPath("$.failedFileDetails[0].errorMessage")
                            .value("자료에서 문제로 만들 만한 내용을 찾지 못했습니다."));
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
        void 토큰이_큰_파일은_상한_거절_대신_토큰_비례_크레딧이_차감되고_잔액_부족이면_403이다() throws Exception {
            // given — 2026-10 개편: 토큰 상한 거절(LLM_INPUT_TOKEN_EXCEEDED) 철폐, 잔액이 곧 상한.
            // 테스트 프로파일은 local(JTokkit) 계산: 한글은 자당 1토큰 이상이라 40만 자 파일은 40크레딧을 훌쩍 넘긴다
            // — 가입 보너스(30)로는 부족해 403 INSUFFICIENT_CREDIT, 잡 없음.
            String accessToken = login("sub-review-token-limit");
            String memberId = subjectOf(accessToken);
            String small = seedFile(memberId, "작은 노트");
            String huge = seedFile(memberId, "거대 노트",
                    "가나다라마바사 ".repeat(40_000).getBytes(StandardCharsets.UTF_8));

            // when & then — 거대 파일이어도 400 거절이 아니라 크레딧 부족(403)으로 떨어진다
            mockMvc.perform(post("/api/reviews")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"folders": [{"fileIds": ["%s", "%s"]}]}
                                    """.formatted(small, huge)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("INSUFFICIENT_CREDIT"))
                    .andExpect(jsonPath("$.requested", org.hamcrest.Matchers.greaterThan(30)));
        }

        @Test
        void 생성을_시작하면_파일에_LLM_입력_토큰_수가_기록된다() throws Exception {
            // given
            String accessToken = login("sub-review-token-record");
            String memberId = subjectOf(accessToken);
            String file = seedFile(memberId, "토큰 노트");

            // when
            mockMvc.perform(post("/api/reviews")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"folders": [{"fileIds": ["%s"]}]}
                                    """.formatted(file)))
                    .andExpect(status().isAccepted());

            // then
            assertThat(contentRepository.findById(file).orElseThrow().getLlmInputTokens()).isPositive();
        }

        @Test
        void 크레딧_부족으로_거부돼도_LLM_입력_토큰_수는_커밋된다() throws Exception {
            // given — 측정은 과금보다 먼저다. 요청 경로에 트랜잭션이 없어도 기록이 거부 예외와 함께 롤백되지 않는지 본다
            String accessToken = login("sub-review-token-record-reject");
            String memberId = subjectOf(accessToken);
            String huge = seedFile(memberId, "거대 노트",
                    "가나다라마바사 ".repeat(40_000).getBytes(StandardCharsets.UTF_8));

            // when
            mockMvc.perform(post("/api/reviews")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"folders": [{"fileIds": ["%s"]}]}
                                    """.formatted(huge)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("INSUFFICIENT_CREDIT"));

            // then
            assertThat(contentRepository.findById(huge).orElseThrow().getLlmInputTokens()).isGreaterThan(100_000);
        }

        @Test
        void 읽을_수_없는_파일이_있으면_400과_SOURCE_PARSE_FAILED_파일_정보를_반환한다() throws Exception {
            // given — 토큰 계산기(local)가 strict UTF-8로 해석하는 텍스트 문서에 잘못된 바이트를 심는다
            String accessToken = login("sub-review-parse");
            String memberId = subjectOf(accessToken);
            String broken = seedFile(memberId, "깨진 노트", new byte[]{(byte) 0xFF, (byte) 0xFE, (byte) 0xC3, 0x28});

            // when & then — 잡 생성 전 거부
            mockMvc.perform(post("/api/reviews")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"folders": [{"fileIds": ["%s"]}]}
                                    """.formatted(broken)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("SOURCE_PARSE_FAILED"))
                    .andExpect(jsonPath("$.fileId").value(broken))
                    .andExpect(jsonPath("$.fileName").value("깨진 노트"));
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

        // DEV-253: due가 미래인 카드 = 이미 채점돼 다음 주기 대기 중 — 재채점은 FSRS 기록을 오염시키므로 거부
        @Test
        void 이미_채점돼_due가_미래인_카드는_409를_반환하고_기록을_보존한다() throws Exception {
            // given — 첫 채점으로 due가 미래로 이동
            String token = login("sub-complete-dup");
            String quizId = seedCard(subjectOf(token));
            mockMvc.perform(post("/api/reviews/cards/" + quizId + "/complete")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"grade\":\"GOOD\"}"))
                    .andExpect(status().isNoContent());
            ReviewCard afterFirst = reviewCardRepository.findByQuizId(quizId).orElseThrow();

            // when & then — 재채점 거부
            mockMvc.perform(post("/api/reviews/cards/" + quizId + "/complete")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"grade\":\"AGAIN\"}"))
                    .andExpect(status().isConflict());

            // 첫 채점 결과 그대로 — 두 번째 채점이 반영되지 않음
            ReviewCard afterSecond = reviewCardRepository.findByQuizId(quizId).orElseThrow();
            assertThat(afterSecond.getDueAt()).isEqualTo(afterFirst.getDueAt());
            assertThat(afterSecond.getStability()).isEqualTo(afterFirst.getStability());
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

        // DEV-254: 어제 이전 due였던 연체 카드도 오늘의 복습에 실려야 잠금화면에 뜬다
        @Test
        void 연체_카드도_포함되고_due가_오래된_순으로_앞에_온다() throws Exception {
            // given
            String token = login("sub-today-overdue");
            String memberId = subjectOf(token);
            String overdueQuiz = seedCardDue(memberId, Instant.now().minus(3, ChronoUnit.DAYS));
            String todayQuiz = seedCardDue(memberId, Instant.now());

            // when & then
            mockMvc.perform(get("/api/reviews/today")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.quizzes.length()").value(2))
                    .andExpect(jsonPath("$.quizzes[0].quizId").value(overdueQuiz))
                    .andExpect(jsonPath("$.quizzes[1].quizId").value(todayQuiz));
        }
    }

    @Nested
    class 반복_모드_연습_큐 {

        @Test
        void due_가_미래인_카드까지_전부_주고_today_와_같은_필드를_싣는다() throws Exception {
            // given — 오늘 due 1건 + 30일 뒤 due 1건 (today 는 후자를 제외한다)
            String token = login("sub-practice");
            String memberId = subjectOf(token);
            String dueNow = seedCardDue(memberId, Instant.now());
            String farFuture = seedCardDue(memberId, Instant.now().plus(30, ChronoUnit.DAYS));

            // when & then — 2건 전부, 순서는 무작위라 집합으로 비교
            mockMvc.perform(get("/api/reviews/practice")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.quizzes.length()").value(2))
                    .andExpect(jsonPath("$.quizzes[*].quizId").value(
                            org.hamcrest.Matchers.containsInAnyOrder(dueNow, farFuture)))
                    .andExpect(jsonPath("$.quizzes[0].question").isNotEmpty())
                    .andExpect(jsonPath("$.quizzes[0].answer").isNotEmpty())
                    .andExpect(jsonPath("$.quizzes[0].dueAt").isNotEmpty())
                    .andExpect(jsonPath("$.quizzes[0].choices.length()").value(4))
                    .andExpect(jsonPath("$.quizzes[0].gradedCount").value(0))
                    .andExpect(jsonPath("$.quizzes[0].example").value(false))
                    // seedCardDue 는 QuizCommand 를 출처 태깅(withSource) 없이 만들어 sourceName·sourceType 이
                    // null 이다(실제 생성 파이프라인만 QuizGenerationService 에서 태깅). 매핑이 깨지지 않는지
                    // (필드 자체는 존재)만 확인한다.
                    .andExpect(jsonPath("$.quizzes[0].sourceType").value(org.hamcrest.Matchers.nullValue()))
                    .andExpect(jsonPath("$.quizzes[0].sourceName").value(org.hamcrest.Matchers.nullValue()));
        }

        @Test
        void 카드가_많아도_전부_준다() throws Exception {
            // given — due 가 제각각(연체/오늘/미래)인 카드 5건 — 상한 없이 전부 돌려받는지 확인
            String token = login("sub-practice-many");
            String memberId = subjectOf(token);
            seedCardDue(memberId, Instant.now().minus(1, ChronoUnit.DAYS));
            seedCardDue(memberId, Instant.now());
            seedCardDue(memberId, Instant.now().plus(1, ChronoUnit.DAYS));
            seedCardDue(memberId, Instant.now().plus(10, ChronoUnit.DAYS));
            seedCardDue(memberId, Instant.now().plus(30, ChronoUnit.DAYS));

            mockMvc.perform(get("/api/reviews/practice")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.quizzes.length()").value(5));
        }

        @Test
        void 인증_없이는_401() throws Exception {
            mockMvc.perform(get("/api/reviews/practice"))
                    .andExpect(status().isUnauthorized());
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
                List.of(new QuizCommand("q", "a", java.util.List.of("a", "a-b2", "a-b3", "a-b4")))).folder();
        quizFolderRepository.save(folder);
        String quizId = folder.getQuizzes().get(0).getId();
        reviewCardRepository.save(ReviewCard.reconstitute(quizId, null, null,
                ReviewCardState.LEARNING, dueAt, null));
        return quizId;
    }

    // due를 지정해 활성 폴더+퀴즈+카드를 시드하고 folderId·quizId를 함께 돌려준다.
    SeededCard seedFolderCard(String memberId, Instant dueAt) {
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", "폴더",
                List.of(new QuizCommand("q", "a", java.util.List.of("a", "a-b2", "a-b3", "a-b4")))).folder();
        quizFolderRepository.save(folder);
        String quizId = folder.getQuizzes().get(0).getId();
        reviewCardRepository.save(ReviewCard.reconstitute(quizId, null, null,
                ReviewCardState.LEARNING, dueAt, null));
        return new SeededCard(folder.getId(), quizId);
    }

    // 비활성 폴더+퀴즈+카드를 시드한다.
    SeededCard seedFolderCardDeactivated(String memberId, Instant dueAt) {
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", "폴더",
                List.of(new QuizCommand("q", "a", java.util.List.of("a", "a-b2", "a-b3", "a-b4")))).folder();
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
                List.of(new QuizCommand("q", "a", java.util.List.of("a", "a-b2", "a-b3", "a-b4")))).folder();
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
        return seedFile(memberId, name, "# 노트\n\n내용".getBytes(StandardCharsets.UTF_8));
    }

    String seedFile(String memberId, String name, byte[] bytes) {
        String url = "https://test-bucket.s3.us-east-1.amazonaws.com/notion/" + memberId + "/"
                + UUID.randomUUID() + ".md";
        s3ContentReader.register(url, bytes);
        Content content = contentRepository.save(Content.create(
                UUID.randomUUID().toString(), memberId, name, FileType.MD, bytes.length, url));
        return content.getId();
    }

}
