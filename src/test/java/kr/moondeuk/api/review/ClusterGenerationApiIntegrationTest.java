package kr.moondeuk.api.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;

import com.jayway.jsonpath.JsonPath;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfFixtures;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import kr.moondeuk.api.support.FakeLlmClient;
import kr.moondeuk.api.support.FakePdfTranscriptStore;
import kr.moondeuk.api.support.FakeS3ContentReader;

// cluster 모드 종단 검증 — 실 Bedrock·S3 없음(ApiTestConfig 페이크). 프로퍼티 오버라이드라
// 컨텍스트가 하나 더 뜬다(이 클래스에만 한정) — GenerationRouter·ClusterFileQuizGenerator·
// SlicedPdfQuizGenerator 세 빈이 컨텍스트 기동 시 정상 배선되는지도 함께 증명한다.
// @SpringBootTest 는 서브클래스 애노테이션이 부모를 완전히 대체하므로(properties 병합 없음)
// AbstractApiIntegrationTest 의 allow-bean-definition-overriding 도 여기서 다시 켜야 한다.
@SpringBootTest(properties = {
        "spring.main.allow-bean-definition-overriding=true",
        "app.review.generation.pipeline=cluster",
        "app.review.generation.pdf.max-pages-per-slice=1",
        "app.review.generation.pdf.transcribe.pages-per-chunk=2",
        "app.review.generation.pdf.transcribe.overlap-pages=1",
        // 운영 생성 모델 설정(DEV-590)이 생성·개념 추출 호출까지 전달되는지 확인 — openai: 접두사는 쓰지 않는다(FakeLlmClient 유지)
        "app.review.generation.cluster.generation-model-id=test.generation-model"
})
class ClusterGenerationApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    private kr.moondeuk.api.review.generation.application.cluster.ConceptExtractor conceptExtractor;

    @org.springframework.beans.factory.annotation.Value("${app.ai.llm.max-input-tokens}")
    private int clusterExtractDefaultMaxTokens;

    @Test
    void 개념_추출_상한은_기본적으로_공용_토큰_상한_설정값을_따른다() {
        // 2026-10 개편으로 요청 게이트는 철폐됐지만, 설정값은 cluster 추출 상한의 기본값으로 남는다
        assertThat(org.springframework.test.util.ReflectionTestUtils.getField(conceptExtractor, "maxInputTokens"))
                .isEqualTo(clusterExtractDefaultMaxTokens);
    }

    @Autowired
    ContentRepository contentRepository;

    @Autowired
    FakeS3ContentReader s3ContentReader;

    @Autowired
    FakePdfTranscriptStore transcriptStore;

    @Autowired
    @Qualifier("sdkBedrockLlmClient")
    LlmClient llmClient;

    private FakeLlmClient fake;

    @BeforeEach
    void reset() {
        fake = (FakeLlmClient) llmClient;
        fake.commands = List.of(new QuizCommand("Q", "A", List.of("A", "B", "C", "D")));
        fake.failNext = false;
        fake.error = null;
        fake.lastGeneratedMarkdown = null;
        fake.lastKeywordInstruction = null;
        fake.lastSource = null;
        fake.lastGenerationModelId = null;
        fake.lastExtractModelId = null;
        fake.transcribedUrls.clear();
        fake.transcribeUserPrompts.clear();
        fake.transcripts.clear();
        transcriptStore.clear();
    }

    private String startAndFinish(String accessToken, String fileId) throws Exception {
        String body = """
                {"folders":[{"fileIds":["%s"]}]}
                """.formatted(fileId);
        String response = mockMvc.perform(post("/api/reviews")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        String jobId = JsonPath.read(response, "$.jobs[0].jobId");
        mockMvc.perform(get("/api/reviews/jobs/" + jobId)
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"));
        return jobId;
    }

    @Test
    void md는_청킹_클러스터_경로로_생성되어_통째_호출이_없다() throws Exception {
        // given — 헤더 3개, 각 섹션 본문이 충분히 길어 청크가 min-chunks(3) 이상 나오게 한다
        // (그보다 적으면 짧은 문서 폴백으로 통째 생성된다 — DEV-422)
        String accessToken = login("sub-cluster-md");
        String memberId = subjectOf(accessToken);
        String url = "https://test-bucket.s3.us-east-1.amazonaws.com/member/" + memberId + "/notes.md";
        s3ContentReader.register(url, ("# 제목\n\n" + "본문 ".repeat(300)
                + "\n\n## 둘째\n\n" + "내용 ".repeat(300)
                + "\n\n## 셋째\n\n" + "정리 ".repeat(300)).getBytes(StandardCharsets.UTF_8));
        Content content = contentRepository.save(
                Content.create("md-cluster-1", memberId, "notes.md", FileType.MD, 1L, url));
        contentRepository.updateLlmInputTokens(content.getId(), 1_000); // 업로드 때 저장되는 토큰(DEV-645)

        // when
        startAndFinish(accessToken, content.getId());

        // then — 통째(v4) 호출 없이 클러스터 원문 호출만 있다
        assertThat(fake.lastSource).isNull();
        assertThat(fake.lastGeneratedMarkdown).isNotNull();
        assertThat(fake.lastKeywordInstruction).contains("가짜 학습 목표");
        // 설정 모델이 개념 추출·클러스터 생성 양쪽에 전달된다 (DEV-590)
        assertThat(fake.lastExtractModelId).isEqualTo("test.generation-model");
        assertThat(fake.lastGenerationModelId).isEqualTo("test.generation-model");
    }

    @Test
    void pdf는_페이지_창으로_텍스트로_변환되어_짧은_문서_폴백으로_통째_생성되고_텍스트_변환_결과는_캐시된다() throws Exception {
        // given — 3페이지 PDF, 창 2페이지·겹침 1페이지 → 창 2개(1-2, 2-3)
        // 주의: 이 3페이지 픽스처는 창이 2개뿐이라 min-chunks(3) 미만이라 짧은 문서 폴백(통째 생성)을 탄다 —
        // 텍스트 변환 결과가 실제 클러스터 분기(청킹→클러스터링)를 타는지는 md 경로 테스트가 검증한다
        String accessToken = login("sub-cluster-pdf");
        String memberId = subjectOf(accessToken);
        String url = "https://test-bucket.s3.us-east-1.amazonaws.com/member/" + memberId + "/deck.pdf";
        try (PDDocument document = PdfFixtures.documentWithPages("one", "two", "three");
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            document.save(out);
            s3ContentReader.register(url, out.toByteArray());
        }
        Content content = contentRepository.save(
                Content.create("pdf-transcribe-1", memberId, "deck.pdf", FileType.PDF, 1L, url));
        contentRepository.updateLlmInputTokens(content.getId(), 1_000); // 업로드 때 저장되는 토큰(DEV-645)

        // when — 최초 생성
        startAndFinish(accessToken, content.getId());

        // then — 통째(v4) 호출 없이 슬라이스 URL 2개가 텍스트로 변환됐고(2개 < min-chunks(3) 이라 클러스터링 대신
        // 통째 마크다운 생성으로 폴백한다), 두 번째 창은 겹친 첫 페이지를 텍스트 변환에서 제외하라는 지시를 받는다.
        // 병렬 텍스트 변환이라 완료 순서가 뒤바뀔 수 있어 순서 무관하게 "전사하지" 포함/미포함이 정확히 1개씩인지만 본다
        assertThat(fake.lastSource).isNull();
        assertThat(fake.transcribedUrls).hasSize(2)
                .allMatch(u -> u.contains("/member/" + memberId + "/chunkingfile/"));
        assertThat(fake.transcribeUserPrompts)
                .filteredOn(prompt -> prompt.contains("전사하지")).hasSize(1);
        assertThat(fake.transcribeUserPrompts)
                .filteredOn(prompt -> !prompt.contains("전사하지")).hasSize(1);
        assertThat(transcriptStore.saveCount).isEqualTo(1);

        // when — 같은 파일을 한 번 더 생성
        startAndFinish(accessToken, content.getId());

        // then — 캐시 히트라 재변환이 없다(텍스트 변환 URL 목록이 늘지 않는다)
        assertThat(fake.transcribedUrls).hasSize(2);
    }
}
