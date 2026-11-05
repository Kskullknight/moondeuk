package kr.moondeuk.api.review.generation.application.rotation;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.SyncTaskExecutor;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.ChoiceDecision;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.ImagePart;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.InputPart;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.Probability;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.TextPart;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PageImageRenderer;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PageImageRenderer.PageImage;

class PageRotationDetectorTest {

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final List<List<InputPart>> inputs = new ArrayList<>();

    // 쪽 번호별로 응답을 정하는 판정 페이크 — 호출 입력을 기록한다
    private PageRotationDetector detector(Function<Integer, ChoiceDecision> byCall) {
        DecisionClient client = (modelId, input, detail, question) -> {
            inputs.add(input);
            return byCall.apply(inputs.size());
        };
        return new PageRotationDetector(client, new LlmConcurrencyLimiter(8), new SyncTaskExecutor(),
                new PdfRotationProperties(true, 0.7, null, null, null, null), meters);
    }

    private static ChoiceDecision decision(String choice, double probability) {
        return new ChoiceDecision(choice, List.of(new Probability(choice, probability)), probability, null, 3164, 900);
    }

    private static List<PageImage> pages(int count) throws IOException {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (int i = 0; i < count; i++) {
                document.addPage(new PDPage());
            }
            return new PageImageRenderer().render(document, 1, count, 128);
        }
    }

    @Test
    void 고른_칸의_각도가_보정각이고_문턱_이상일_때만_돌린다() throws IOException {
        // given — 원본 칸은 page % 4: 1쪽 B, 2쪽 C, 3쪽 D, 4쪽 A. 그 뒤 칸마다 +90
        // 1쪽 C(=90) 0.9 → 돌림 / 2쪽 A(=180) 0.5 → 문턱 미달 / 3쪽 D(=0) → 정방향 / 4쪽 unreadable → 판단 불가
        Map<Integer, ChoiceDecision> answers = Map.of(
                1, decision("C", 0.9), 2, decision("A", 0.5), 3, decision("D", 0.95), 4, decision("unreadable", 0.8));
        PageRotationDetector detector = detector(answers::get);

        // when
        List<PageRotation> result = detector.detect("c1", pages(4));

        // then
        assertThat(result).extracting(PageRotation::page).containsExactly(1, 2, 3, 4);
        assertThat(result).extracting(PageRotation::angle).containsExactly(90, 180, 0, null);
        assertThat(result).extracting(PageRotation::applied).containsExactly(true, false, false, false);
        assertThat(result).extracting(PageRotation::outcome)
                .containsExactly("rotated", "below_threshold", "upright", "undecided");
        assertThat(PageRotationDetector.rotatedPages(result)).containsExactly(Map.entry(1, 90));

        assertThat(meters.counter("pdf.rotation.pages", "outcome", "rotated").count()).isEqualTo(1);
        assertThat(meters.counter("pdf.rotation.pages", "outcome", "upright").count()).isEqualTo(1);
        assertThat(meters.summary("pdf.rotation.input_tokens").totalAmount()).isEqualTo(4 * 3164);
        assertThat(meters.timer("pdf.rotation.duration").count()).isEqualTo(1);
    }

    @Test
    void 입력은_문구_다음_라벨과_이미지_4쌍이고_원본은_쪽마다_다른_칸에_들어간다() throws IOException {
        // given
        PageRotationDetector detector = detector(call -> decision("A", 0.9));
        List<PageImage> pages = pages(2);

        // when
        detector.detect("c1", pages);

        // then — 1쪽 원본(0°) 바이트는 B 칸(라벨 다음 이미지 = 인덱스 4), 2쪽은 C 칸(인덱스 6)
        assertThat(inputs).hasSize(2);
        List<InputPart> first = inputs.get(0);
        assertThat(first).hasSize(9);
        assertThat(((TextPart) first.get(0)).text()).isEqualTo(PageRotationDetector.DEFAULT_PROMPT);
        assertThat(((TextPart) first.get(3)).text()).isEqualTo("Image B:");
        assertThat(((ImagePart) first.get(4)).bytes()).isSameAs(pages.get(0).jpeg());
        assertThat(((ImagePart) inputs.get(1).get(6)).bytes()).isSameAs(pages.get(1).jpeg());
    }

    @Test
    void 호출이_실패한_쪽은_원본_그대로_두고_나머지는_판정한다() throws IOException {
        // given — 두 번째 호출만 실패
        PageRotationDetector detector = detector(call -> {
            if (call == 2) {
                throw new IllegalStateException("Decisions 장애");
            }
            return decision("C", 0.9);
        });

        // when
        List<PageRotation> result = detector.detect("c1", pages(2));

        // then
        assertThat(result.get(0).applied()).isTrue();
        assertThat(result.get(1).applied()).isFalse();
        assertThat(result.get(1).error()).contains("Decisions 장애");
        assertThat(result.get(1).outcome()).isEqualTo("error");
        assertThat(meters.counter("pdf.rotation.pages", "outcome", "error").count()).isEqualTo(1);
    }

    @Test
    void 칸_배치는_원본_칸부터_시계_90도씩() {
        assertThat(PageRotationDetector.cellRotations(0)).containsExactly(0, 90, 180, 270);
        assertThat(PageRotationDetector.cellRotations(1)).containsExactly(270, 0, 90, 180);
        assertThat(PageRotationDetector.cellRotations(3)).containsExactly(90, 180, 270, 0);
    }
}
