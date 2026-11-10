package kr.moondeuk.api.review.generation.domain.sentence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.sentence.StreamingChunkingState.Params;
import kr.moondeuk.api.review.generation.domain.sentence.StreamingChunkingState.Pending;

// 증분 청킹 상태(DEV-694) — 큐의 청킹 워커가 창마다 DB(generation_chunking.state_json)에 저장했다가 다음 창에서 이어 쓴다.
// 재시작 뒤 다른 인스턴스가 읽어도 판정이 같으려면 거리·임베딩까지 손실 없이 왕복해야 한다.
class StreamingChunkingStateTest {

    private static final Params PARAMS = new Params(5000, 500, 0.0, 5000, 1);

    @Nested
    class 초기_상태 {

        @Test
        void 첫_창을_기다리고_받은_문장이_없으며_청크_번호는_1부터다() {
            // given & when
            StreamingChunkingState state = StreamingChunkingState.initial(PARAMS);

            // then
            assertThat(state.params()).isEqualTo(PARAMS);
            assertThat(state.nextWindow()).isZero();
            assertThat(state.received()).isZero();
            assertThat(state.stepped()).isZero();
            assertThat(state.sentences()).isEmpty();
            assertThat(state.pending()).isNull();
            assertThat(state.nextSeq()).isEqualTo(1);
            assertThat(state.finished()).isFalse();
        }
    }

    @Nested
    class JSON_왕복 {

        @Test
        void 문장_거리_임베딩_보류_구간까지_손실_없이_되살린다() {
            // given — 거리·임베딩은 이진 표현이 그대로 돌아와야 다음 창의 판정이 배치와 같다
            StreamingChunkingState state = new StreamingChunkingState(
                    new Params(3000, 300, 0.42, 4500, 2), 3, 7, 6, 4, 812,
                    2, List.of(new Fragment(2, 0, "p1", "세포는 생명의 기본 단위다."),
                            new Fragment(3, 1, null, "핵은 유전 물질을 담는다.")),
                    4, List.of(0.1 + 0.2, 1.0 / 3.0),
                    5, List.of(new float[] {0.1f, -0.30000001f, 1e-7f}, new float[] {Float.MIN_VALUE, 2f / 3f, -0f}),
                    new Pending(2, 4, 1), 5, 1, 2, 3, false);

            // when
            StreamingChunkingState restored = StreamingChunkingState.fromJson(state.toJson());

            // then
            assertThat(restored).usingRecursiveComparison().isEqualTo(state);
        }

        @Test
        void 깨진_JSON_은_상태로_읽지_않는다() {
            // when & then
            assertThatThrownBy(() -> StreamingChunkingState.fromJson("{not json"))
                    .isInstanceOf(IllegalStateException.class);
        }
    }
}
