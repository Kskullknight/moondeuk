package kr.moondeuk.api.review.generation.domain.sentence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.sentence.IncrementalBoundaryDetector.Step;

// 증분 streaming 판정(DEV-694) — 전사 창이 하나씩 도착할 때마다 그 창의 문장·임베딩만 받아 경계를 판정하고, 확정된 청크를 바로 내보낸다.
// 기준(oracle)은 문서 전체를 한 번에 판정하는 StreamingBoundaryDetector — 창을 어떻게 나눠 넣든, 창 사이에 상태를 JSON 으로
// 저장했다 되살리든 청크 경계·방출 창·착수 창이 같아야 한다.
class IncrementalBoundaryDetectorTest {

    private static final float[] X = {1f, 0f};
    private static final float[] Y = {0f, 1f};

    private static Fragment sentence(int chars) {
        return new Fragment(0, 0, null, "가".repeat(chars));
    }

    private static List<Fragment> sentences(int... chars) {
        List<Fragment> result = new ArrayList<>();
        for (int c : chars) {
            result.add(sentence(c));
        }
        return result;
    }

    @Nested
    class 입력_검증 {

        private final IncrementalBoundaryDetector detector = new IncrementalBoundaryDetector(100, 10, 0, 100, 1);

        @Test
        void 다른_설정으로_만든_상태는_이어_쓰지_않는다() {
            // given
            StreamingChunkingState other = new IncrementalBoundaryDetector(200, 10, 0, 200, 1).initialState();

            // when & then
            assertThatThrownBy(() -> detector.accept(other, 0, sentences(5), List.of(X)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("설정");
        }

        @Test
        void 기다리는_창이_아닌_창은_받지_않는다() {
            // given
            StreamingChunkingState state = detector.initialState();

            // when & then
            assertThatThrownBy(() -> detector.accept(state, 1, sentences(5), List.of(X)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("0");
        }

        @Test
        void 문장_수와_임베딩_수가_다르면_받지_않는다() {
            // when & then
            assertThatThrownBy(() -> detector.accept(detector.initialState(), 0, sentences(5, 5), List.of(X)))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 끝낸_상태에는_창을_더_받지_않는다() {
            // given
            StreamingChunkingState finished = detector.finish(detector.initialState()).state();

            // when & then
            assertThatThrownBy(() -> detector.accept(finished, 0, sentences(5), List.of(X)))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> detector.finish(finished)).isInstanceOf(IllegalStateException.class);
        }
    }

    @Nested
    class 증분_방출 {

        @Test
        void 문장이_하나도_없으면_끝내도_청크가_없다() {
            // given
            IncrementalBoundaryDetector detector = new IncrementalBoundaryDetector(100, 10, 0, 100, 1);
            StreamingChunkingState state = detector.accept(detector.initialState(), 0, List.of(), List.of()).state();

            // when
            Step finished = detector.finish(state);

            // then
            assertThat(finished.emitted()).isEmpty();
            assertThat(finished.state().finished()).isTrue();
        }

        @Test
        void 열린_구간이_max_를_넘으면_자르지만_다음_조각이_나올_때까지_하나를_보류한다() {
            // given — max 10: 6+6 이 넘쳐 경계(유일한 거리 1.0)에서 자른다. 앞 조각은 보류(min 병합 대비), 뒷 조각은 열린 채
            IncrementalBoundaryDetector detector = new IncrementalBoundaryDetector(10, 1, 0, 10, 1);

            // when
            Step first = detector.accept(detector.initialState(), 0, sentences(6, 6), List.of(X, Y));

            // then
            assertThat(first.emitted()).isEmpty();
            assertThat(first.state().pending()).isNotNull();
            assertThat(first.state().nextWindow()).isEqualTo(1);
        }

        @Test
        void 다음_창에서_조각이_또_나오면_보류분을_내보내고_끝낼_때_나머지를_내보낸다() {
            // given
            IncrementalBoundaryDetector detector = new IncrementalBoundaryDetector(10, 1, 0, 10, 1);
            StreamingChunkingState state = detector.accept(detector.initialState(), 0, sentences(6, 6), List.of(X, Y))
                    .state();

            // when
            Step second = detector.accept(state, 1, sentences(6), List.of(X));
            Step finished = detector.finish(second.state());

            // then — 창 1 의 문장이 넘쳐 [1,2) 를 내보낼 때 보류분 [0,1) 이 착수 가능해진다
            assertThat(second.emitted()).singleElement().satisfies(segment -> {
                assertThat(segment.seq()).isEqualTo(1);
                assertThat(segment.start()).isZero();
                assertThat(segment.end()).isEqualTo(1);
                assertThat(segment.emittedAt()).isZero();
                assertThat(segment.availableAt()).isEqualTo(1);
            });
            assertThat(finished.emitted()).extracting(EmittedSegment::seq).containsExactly(2, 3);
            assertThat(finished.emitted()).extracting(EmittedSegment::start).containsExactly(1, 2);
        }

        @Test
        void 내보낸_청크의_문장은_문서_전역_번호와_도착_창_번호를_단다() {
            // given
            IncrementalBoundaryDetector detector = new IncrementalBoundaryDetector(100, 1, 0, 100, 1);
            StreamingChunkingState state = detector.accept(detector.initialState(), 0,
                    List.of(new Fragment(0, 0, "p1", "가나다")), List.of(X)).state();
            state = detector.accept(state, 1, List.of(), List.of()).state();
            state = detector.accept(state, 2, List.of(new Fragment(0, 0, "p11", "라마")), List.of(X)).state();

            // when
            Step finished = detector.finish(state);

            // then
            assertThat(finished.emitted()).singleElement().satisfies(segment -> {
                assertThat(segment.sentences()).containsExactly(
                        new Fragment(0, 0, "p1", "가나다"), new Fragment(1, 2, "p11", "라마"));
                assertThat(segment.chars()).isEqualTo(5);
            });
        }
    }

    @Nested
    class 배치_판정과_동등 {

        @Test
        void 무작위_문서를_창으로_나눠_넣고_창마다_상태를_JSON_으로_왕복해도_배치와_같다() {
            int[] covered = new int[5];
            for (int seed = 0; seed < 200; seed++) {
                StreamingChunkingState end = assertEquivalent(new Random(seed), seed);
                covered[0] += end.tauCuts() > 0 ? 1 : 0;
                covered[1] += end.maxCuts() > 0 ? 1 : 0;
                covered[2] += end.mergedCuts() > 0 ? 1 : 0;
                covered[3] += end.params().window() == 2 && end.nextSeq() > 2 ? 1 : 0;
                covered[4] += end.params().window() == 3 && end.nextSeq() > 2 ? 1 : 0;
            }
            // 무작위 표본이 tau 컷·max 컷·min 병합·창 2·3 의 다중 청크를 실제로 거쳤는지 — 동등성이 빈 사례로만 통과하지 않게
            String[] cases = {"tau 컷", "max 컷", "min 병합", "창 2 다중 청크", "창 3 다중 청크"};
            for (int k = 0; k < cases.length; k++) {
                assertThat(covered[k]).as(cases[k]).isPositive();
            }
        }

        private StreamingChunkingState assertEquivalent(Random random, int seed) {
            int window = 1 + random.nextInt(3);
            int maxChars = 500 + random.nextInt(4500);
            int minChars = 1 + random.nextInt(maxChars);
            int decideChars = maxChars + random.nextInt(maxChars + 1);
            double tau = random.nextBoolean() ? 0 : 0.3 + random.nextDouble() * 0.7;
            int n = random.nextInt(61);
            int windows = 1 + random.nextInt(8);

            List<Integer> chars = new ArrayList<>();
            List<Integer> arrivals = new ArrayList<>();
            List<float[]> embeddings = new ArrayList<>();
            List<List<Fragment>> byWindow = new ArrayList<>();
            List<List<float[]>> embeddingsByWindow = new ArrayList<>();
            for (int w = 0; w < windows; w++) {
                byWindow.add(new ArrayList<>());
                embeddingsByWindow.add(new ArrayList<>());
            }
            // 절반은 벡터 3개 중에서 골라 같은 거리(동률)를 만든다 — 같은 문장이 되풀이되는 실제 문서처럼. 동률은 앞 경계를 고른다
            boolean ties = random.nextBoolean();
            float[][] palette = {{1f, 0f, 0f}, {0f, 1f, 0f}, {0.6f, 0.8f, 0f}};
            int arrival = 0;
            for (int i = 0; i < n; i++) {
                arrival = Math.min(windows - 1, arrival + (random.nextInt(4) == 0 ? 1 : 0));
                int c = 5 + random.nextInt(2996);
                float[] v;
                if (ties) {
                    v = palette[random.nextInt(palette.length)];
                } else {
                    v = new float[8];
                    for (int d = 0; d < v.length; d++) {
                        v[d] = (float) random.nextGaussian();
                    }
                }
                chars.add(c);
                arrivals.add(arrival);
                embeddings.add(v);
                byWindow.get(arrival).add(new Fragment(byWindow.get(arrival).size(), 0, null, "가".repeat(c)));
                embeddingsByWindow.get(arrival).add(v);
            }

            StreamingPlan batch = new StreamingBoundaryDetector(maxChars, minChars, tau, decideChars)
                    .detect(chars, WindowDistances.compute(embeddings, window), arrivals);

            IncrementalBoundaryDetector detector =
                    new IncrementalBoundaryDetector(maxChars, minChars, tau, decideChars, window);
            StreamingChunkingState state = detector.initialState();
            List<EmittedSegment> emitted = new ArrayList<>();
            for (int w = 0; w < windows; w++) {
                Step step = detector.accept(StreamingChunkingState.fromJson(state.toJson()), w,
                        byWindow.get(w), embeddingsByWindow.get(w));
                emitted.addAll(step.emitted());
                state = step.state();
            }
            Step finished = detector.finish(StreamingChunkingState.fromJson(state.toJson()));
            emitted.addAll(finished.emitted());

            String context = "seed=" + seed + " n=" + n + " window=" + window + " max=" + maxChars + " min=" + minChars
                    + " decide=" + decideChars + " tau=" + tau;
            assertThat(emitted).as(context).extracting(segment -> List.of(segment.start(), segment.end()))
                    .containsExactlyElementsOf(batch.segments().stream().map(s -> List.of(s[0], s[1])).toList());
            assertThat(emitted).as(context).extracting(EmittedSegment::emittedAt)
                    .containsExactlyElementsOf(batch.emittedAt());
            assertThat(emitted).as(context).extracting(EmittedSegment::availableAt)
                    .containsExactlyElementsOf(batch.availableAt());
            assertThat(emitted).as(context).extracting(EmittedSegment::seq)
                    .containsExactlyElementsOf(java.util.stream.IntStream.rangeClosed(1, emitted.size()).boxed().toList());
            StreamingChunkingState end = finished.state();
            assertThat(end.tauCuts()).as(context).isEqualTo(batch.tauCuts().size());
            assertThat(end.maxCuts()).as(context).isEqualTo(batch.maxCuts().size());
            assertThat(end.mergedCuts()).as(context).isEqualTo(batch.mergedCuts().size());
            return end;
        }
    }
}
