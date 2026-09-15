package kr.moondeuk.api.review.workbench.domain;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class WorkbenchMetricsTest {

    @Test
    void 위치_십분위는_세그먼트_중간_청크_기준이다() {
        // given — 청크 10개. [0,2) 중간=0.5→십분위 0, [8,10) 중간=8.5→십분위 8
        List<Provenance> provenances = List.of(new Provenance(0, 2), new Provenance(0, 2), new Provenance(8, 10));

        // when
        int[] deciles = WorkbenchMetrics.positionDeciles(provenances, 10);

        // then
        int[] expected = new int[10];
        expected[0] = 2;
        expected[8] = 1;
        assertThat(deciles).containsExactly(expected);
    }

    @Test
    void 마지막_청크의_십분위는_9로_클램프된다() {
        // given — 청크 1개짜리 문서, [0,1) 중간=0 → 0/1*10 = 0. 청크 3개 [2,3) 중간 2 → 2/3*10=6.67→6
        int[] deciles = WorkbenchMetrics.positionDeciles(List.of(new Provenance(2, 3)), 3);

        // then
        assertThat(deciles[6]).isEqualTo(1);
        assertThat(Arrays.stream(deciles).sum()).isEqualTo(1);
    }

    @Test
    void 흩어진_출처의_십분위는_멤버_인덱스_중앙값_기준이다() {
        // given — 청크 10개. {0,9} 중앙값 4.5 → 십분위 4. {8,9} 중앙값 8.5 → 8
        List<Provenance> provenances = List.of(Provenance.scattered(List.of(0, 9)),
                Provenance.scattered(List.of(9, 8)));

        // when
        int[] deciles = WorkbenchMetrics.positionDeciles(provenances, 10);

        // then
        assertThat(deciles[4]).isEqualTo(1);
        assertThat(deciles[8]).isEqualTo(1);
        assertThat(Arrays.stream(deciles).sum()).isEqualTo(2);
    }

    @Test
    void 출처가_없으면_십분위는_null이다() {
        // given — v4처럼 출처를 모르는 문항이 하나라도 있으면 분포를 말할 수 없다
        List<Provenance> provenances = Arrays.asList(new Provenance(0, 1), null);

        // when & then
        assertThat(WorkbenchMetrics.positionDeciles(provenances, 5)).isNull();
        assertThat(WorkbenchMetrics.positionDeciles(List.of(new Provenance(0, 1)), 0)).isNull();
    }

    @Test
    void 임계값_이상_쌍만_중복으로_센다() {
        // given — a·b 동일, c 직교
        float[] a = {1f, 0f};
        float[] b = {1f, 0f};
        float[] c = {0f, 1f};

        // when
        int pairs = WorkbenchMetrics.duplicatePairs(List.of(a, b, c), 0.9);

        // then
        assertThat(pairs).isEqualTo(1);
    }

    @Test
    void 중복률은_전체_쌍_대비_비율이고_문항이_2개_미만이면_0이다() {
        // given — 3개 중 1쌍 중복 → 1/3
        float[] a = {1f, 0f};
        float[] c = {0f, 1f};

        // when & then
        assertThat(WorkbenchMetrics.duplicateRate(1, 3)).isCloseTo(1.0 / 3, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(WorkbenchMetrics.duplicateRate(0, 1)).isZero();
        assertThat(WorkbenchMetrics.duplicatePairs(List.of(a, c), 0.9)).isZero();
    }

    @Test
    void 토큰_합계는_입출력_합이다() {
        // given
        List<LlmCallRecord> calls = List.of(
                new LlmCallRecord("allocate", null, null, 100, 20, 1L),
                new LlmCallRecord("generate", 1, null, 300, 80, 1L));

        // when & then
        assertThat(WorkbenchMetrics.estimatedTokens(calls)).isEqualTo(500);
    }
}
