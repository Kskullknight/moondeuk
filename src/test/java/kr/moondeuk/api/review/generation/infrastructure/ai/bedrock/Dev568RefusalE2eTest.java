package kr.moondeuk.api.review.generation.infrastructure.ai.bedrock;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;

import io.opentelemetry.api.OpenTelemetry;
import kr.moondeuk.api.content.domain.ImageDeliveryLimits;
import kr.moondeuk.api.review.generation.exception.NotQuizzableSourceException;
import kr.moondeuk.api.review.generation.infrastructure.ai.GenerationRetry;
import kr.moondeuk.api.review.generation.infrastructure.ai.PdfTranscribePromptProvider;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizPromptProvider;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;

// DEV-568 1단계 수동 E2E — 실제 Bedrock을 호출해 프롬프트("출제 불가 → 빈 배열") 실효성을 dev 머지 전에 검증한다.
// CI에서는 돌지 않는다: DEV568_E2E=1 + AWS_PROFILE 자격증명(moondeuk-dev)이 있을 때만 실행. 호출당 과금 주의.
//
// 입력(로컬 /tmp/dev568-e2e/): 관측 사고(2026-09-29)의 재현물 —
//   sideways.pdf: 옆으로 누운 교재 사진(프로드에서 가짜 1문항이 나온 케이스)
//   upright.pdf : 같은 사진을 바로세운 것(양성 대조군 — 같은 내용이므로 문항이 나와야 한다)
// 실행: DEV568_E2E=1 ./gradlew test --tests "*.Dev568RefusalE2eTest"
@EnabledIfEnvironmentVariable(named = "DEV568_E2E", matches = "1")
class Dev568RefusalE2eTest {

    private static final Path INPUT_DIR = Path.of("/tmp/dev568-e2e");
    private static final String GENERATION_MODEL = "us.anthropic.claude-sonnet-4-6";
    private static final String TRANSCRIBE_MODEL = "us.anthropic.claude-haiku-4-5-20251001-v1:0";
    private static final int TRANSCRIBE_MAX_TOKENS = 16384;
    private static final int REPEATS = 3;
    // 입력 PDF 는 사진 한 장짜리 — 창 하나에 전사 대상 1장
    private static final int SINGLE_PAGE = 1;

    private static SdkBedrockLlmClient llm;
    private static PdfTranscribePromptProvider transcribePrompts;

    @BeforeAll
    static void setUp() {
        BedrockRuntimeClient bedrock = BedrockRuntimeClient.builder()
                .region(Region.US_EAST_1)
                .credentialsProvider(ProfileCredentialsProvider.create("moondeuk-dev"))
                .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofMinutes(3)))
                .build();
        QuizPromptProvider quizPrompts = new QuizPromptProvider(
                new ClassPathResource("prompts/quiz-system.st"),
                new ClassPathResource("prompts/quiz-user.st"));
        transcribePrompts = new PdfTranscribePromptProvider(
                new ClassPathResource("prompts/pdf-transcribe-system.st"),
                new ClassPathResource("prompts/pdf-transcribe-user.st"),
                new ClassPathResource("prompts/pdf-transcribe-user-skip-first.st"));
        // 운영은 S3 URL에서 내려받지만 여기선 로컬 파일 경로를 그대로 읽는다 — 나머지 경로는 운영 코드 그대로.
        llm = new SdkBedrockLlmClient(bedrock, quizPrompts, url -> readLocal(url),
                OpenTelemetry.noop().getTracer("dev568-e2e"),
                new kr.moondeuk.api.review.generation.infrastructure.ai.LlmSpanMetadata("langsmith.metadata.", Map.of()),
                8192, 8192, false, new ImageDeliveryLimits(8000, 3_932_160L, 20),
                // E2E 는 실 Bedrock 을 한 번만 부른다 — 재시도(DEV-576)는 단위 테스트에서 검증
                new GenerationRetry(0, java.time.Duration.ZERO,
                        new io.micrometer.core.instrument.simple.SimpleMeterRegistry()));
    }

    private static byte[] readLocal(String url) {
        try {
            return Files.readAllBytes(Path.of(url));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private String transcribe(String pdfName) {
        return llm.transcribeDocument(TRANSCRIBE_MODEL, INPUT_DIR.resolve(pdfName).toString(),
                transcribePrompts.systemPrompt(), transcribePrompts.userPrompt(false, SINGLE_PAGE), TRANSCRIBE_MAX_TOKENS);
    }

    @Test
    void 누운_사진은_실패로_분류되거나_실제_내용으로만_생성된다() {
        // 실제 페이지는 OS 교재의 교착 상태·식사하는 철학자 절 — 이 키워드가 없는 전사에서 문항이 나오면
        // 전사 환각(존재하지 않는 내용을 지어내 출제)이다. 관측된 환각 사례: 준설시공·CRT 조준선(2026-09-30).
        List<String> realContentMarkers = List.of("교착", "철학자", "아사", "프로세스");
        List<String> outcomes = new ArrayList<>();
        for (int i = 1; i <= REPEATS; i++) {
            String transcript = transcribe("sideways.pdf");
            System.out.printf("=== [sideways %d/%d] 전사 %d자: %s%n", i, REPEATS, transcript.length(),
                    head(transcript, 200));
            if (transcript.isBlank()) {
                // 운영에선 PdfTranscriptionService가 빈 창으로 걸러 TranscriptionEmptyException — 실패 분류 성공
                outcomes.add("BLANK_TRANSCRIPT");
                continue;
            }
            boolean realContent = realContentMarkers.stream().anyMatch(transcript::contains);
            try {
                List<QuizCommand> quizzes = llm.generateQuizCommandsFromMarkdown(GENERATION_MODEL, transcript, null);
                outcomes.add((realContent ? "REAL_QUIZZES:" : "HALLUCINATED_QUIZZES:") + quizzes.size());
                quizzes.forEach(q -> System.out.println("  " + (realContent ? "-" : "!!") + " " + q.question()));
            } catch (NotQuizzableSourceException e) {
                outcomes.add("NOT_QUIZZABLE_SOURCE");
            } catch (RuntimeException e) {
                outcomes.add(e.getClass().getSimpleName());
            }
        }
        System.out.println("=== sideways 결과: " + outcomes);
        // 합격: 실패 분류(빈 전사·NOT_QUIZZABLE_SOURCE) 또는 실제 내용 기반 문항. 불합격: 환각 내용으로 만든 문항.
        assertThat(outcomes).allMatch(o -> o.equals("BLANK_TRANSCRIPT") || o.equals("NOT_QUIZZABLE_SOURCE")
                || o.startsWith("REAL_QUIZZES:"));
    }

    @Test
    void 바로세운_사진은_정상_문항이_나온다() {
        String transcript = transcribe("upright.pdf");
        System.out.printf("=== [upright] 전사 %d자: %s%n", transcript.length(), head(transcript, 200));
        assertThat(transcript).isNotBlank();

        List<QuizCommand> quizzes = llm.generateQuizCommandsFromMarkdown(GENERATION_MODEL, transcript, null);
        System.out.println("=== upright 문항 " + quizzes.size() + "개");
        quizzes.forEach(q -> System.out.println("  - " + q.question() + " → " + q.answer()));
        // 과잉 거절(정상 자료까지 빈 배열) 검증 — 교재 한 쪽이므로 최소 2문항은 나와야 한다
        assertThat(quizzes.size()).isGreaterThanOrEqualTo(2);
    }

    @Test
    void 정상_학습_자료는_거절_없이_생성된다() throws Exception {
        List<Path> docs = List.of(
                Path.of("/Users/nuri/projects/moondeuk/quiz-experiments/dev-417/data/concepts/designpattern.md"),
                Path.of("/Users/nuri/projects/moondeuk/quiz-experiments/dev-417/data/concepts/devops.md"));
        for (Path doc : docs) {
            String markdown = Files.readString(doc);
            List<QuizCommand> quizzes = llm.generateQuizCommandsFromMarkdown(GENERATION_MODEL, markdown, null);
            System.out.printf("=== [normal] %s → 문항 %d개%n", doc.getFileName(), quizzes.size());
            assertThat(quizzes.size()).as(doc.getFileName().toString()).isGreaterThanOrEqualTo(3);
        }
    }

    private static String head(String text, int length) {
        String single = text.replaceAll("\\s+", " ");
        return single.length() <= length ? single : single.substring(0, length) + "…";
    }
}
