package kr.moondeuk.api.review.workbench.domain.rotation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.workbench.domain.rotation.RotationRun.Probability;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationRun.Trial;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationSummary.ThresholdRow;

class RotationSummaryTest {

    private static Trial absolute(String expected, String choice, double probability, Double confidence) {
        return new Trial(RotationMethod.ABSOLUTE, 1, 0, 0, List.of(), expected, choice, expected.equals(choice),
                List.of(new Probability(choice, probability)), confidence, null, null, 300, 1000);
    }

    @Test
    void 정답률_혼동표_문턱별_커버리지를_계산한다() {
        // given — 정답 2, 오답 1(270↔90 혼동), unreadable 1, 오류 1
        List<Trial> trials = List.of(
                absolute("0", "0", 0.95, 0.9),
                absolute("270", "270", 0.51, 0.39),
                absolute("270", "90", 0.6, 0.4),
                absolute("90", "unreadable", 0.7, 0.5),
                new Trial(RotationMethod.ABSOLUTE, 2, 0, 0, List.of(), "0", null, false, List.of(), null, null,
                        "OpenAiApiException: HTTP_500", 0, 0));

        // when
        RotationSummary summary = RotationSummary.of(RotationMethod.ABSOLUTE, trials);

        // then
        assertThat(summary.total()).isEqualTo(5);
        assertThat(summary.answered()).isEqualTo(4);
        assertThat(summary.correct()).isEqualTo(2);
        assertThat(summary.accuracy()).isEqualTo(0.5);
        assertThat(summary.unreadable()).isEqualTo(1);
        assertThat(summary.errors()).isEqualTo(1);
        assertThat(summary.avgInputTokens()).isEqualTo(300.0);
        assertThat(summary.confusion().get("270")).containsEntry("270", 1).containsEntry("90", 1);
        assertThat(summary.confusion().get("90")).containsEntry("unreadable", 1);
        assertThat(summary.confusion()).containsOnlyKeys("0", "90", "180", "270");

        // 확률 문턱 0 — unreadable 을 뺀 3건 자동 회전(3/4), 그중 정답 2
        ThresholdRow all = summary.byProbability().get(0);
        assertThat(all.covered()).isEqualTo(3);
        assertThat(all.coverage()).isEqualTo(0.75);
        assertThat(all.accuracy()).isEqualTo(2.0 / 3);
        // 확률 문턱 0.7 — 0.95 한 건만 남고 정답
        ThresholdRow high = summary.byProbability().get(2);
        assertThat(high.threshold()).isEqualTo(0.7);
        assertThat(high.covered()).isEqualTo(1);
        assertThat(high.accuracy()).isEqualTo(1.0);
        // confidence 문턱 0.9 — 0.9 한 건
        assertThat(summary.byConfidence().get(3).covered()).isEqualTo(1);
    }

    @Test
    void 시험이_없으면_비율은_null() {
        RotationSummary summary = RotationSummary.of(RotationMethod.COMPARE, List.of());

        assertThat(summary.accuracy()).isNull();
        assertThat(summary.avgDurationMs()).isNull();
        assertThat(summary.byProbability()).allSatisfy(row -> assertThat(row.coverage()).isNull());
    }
}
