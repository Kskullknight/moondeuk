package kr.moondeuk.api.review.workbench.application.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.workbench.application.concept.GroupedConceptRunner;
import kr.moondeuk.api.review.workbench.application.pipeline.ClusterConceptPipeline.KChoice;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;

// 갈래 1 — 조각 임베딩을 순서 무관하게 k 묶음으로 모아 공통 꼬리(runner)에 넘긴다
class ClusterConceptPipelineTest {

    private static final float[] X = {1f, 0f};
    private static final float[] Y = {0f, 1f};

    private final EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
    private final GroupedConceptRunner runner = mock(GroupedConceptRunner.class);
    private final ClusterConceptPipeline pipeline = new ClusterConceptPipeline(embeddingClient, runner);
    private final PipelineResult stub = new PipelineResult(List.of(), List.of(), List.of(), Map.of());

    // 단락 4개가 X Y X Y 로 번갈아 — 순서 무관 묶음이면 {0,2}·{1,3}
    private static final List<Chunk> CHUNKS = List.of(
            Chunk.of("프로세스 설명.\n\n스레드 설명."), Chunk.of("프로세스 보충.\n\n스레드 보충."));

    private static PipelineContext context(Map<String, Object> options) {
        return new PipelineContext(() -> List.of(), "s", "g", 30, options);
    }

    @Test
    @SuppressWarnings("unchecked")
    void 비슷한_조각은_문서_위치와_무관하게_같은_묶음이_되고_k_관측값이_메타에_남는다() {
        when(embeddingClient.embedAll(anyList())).thenReturn(List.of(X, Y, X, Y));
        when(runner.run(anyList(), anyList(), any(), any(), any())).thenReturn(stub);

        pipeline.run(CHUNKS, context(Map.of("minFragmentChars", 1, "kMethod", "fixed", "k", 2)));

        ArgumentCaptor<List<List<Integer>>> groups = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<Map<String, Object>> extra = ArgumentCaptor.forClass(Map.class);
        verify(runner).run(anyList(), groups.capture(), any(), any(), extra.capture());
        assertThat(groups.getValue()).containsExactly(List.of(0, 2), List.of(1, 3));
        assertThat(extra.getValue().get("k")).isEqualTo(2);
        assertThat(extra.getValue().get("kSource")).isEqualTo("fixed");
        assertThat((double[]) extra.getValue().get("mergeDistances")).hasSize(3);
    }

    @Test
    void k_는_방식별로_정하되_1_과_조각_수_마이너스_1_사이로_자른다() {
        List<Fragment> four = List.of(frag(0, 600), frag(1, 600), frag(2, 600), frag(3, 600));
        double[] distances = {0.1, 0.2, 0.9};

        // target: 2400자 / 1500 → 2
        assertThat(ClusterConceptPipeline.chooseK("target", four, distances, 3, 1500, context(Map.of())))
                .isEqualTo(new KChoice(2, "target"));
        // target 이 아주 작아도 cap(3) 을 넘지 않는다
        assertThat(ClusterConceptPipeline.chooseK("target", four, distances, 3, 10, context(Map.of())).value()).isEqualTo(3);
        // fixed 는 옵션 k, 0 이면 1 로
        assertThat(ClusterConceptPipeline.chooseK("fixed", four, distances, 3, 1500, context(Map.of("k", 0))).value()).isEqualTo(1);
        // dendrogram: 조각 3개 미만이면 1
        assertThat(ClusterConceptPipeline.chooseK("dendrogram", List.of(frag(0, 10), frag(1, 10)), new double[] {0.5}, 1,
                1500, context(Map.of())).value()).isEqualTo(1);
        assertThatThrownBy(() -> ClusterConceptPipeline.chooseK("leiden", four, distances, 3, 1500, context(Map.of())))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 파이프라인_id_는_cluster_concept() {
        assertThat(pipeline.id()).isEqualTo("cluster-concept");
    }

    private static Fragment frag(int index, int chars) {
        return new Fragment(index, 0, null, "가".repeat(chars));
    }
}
