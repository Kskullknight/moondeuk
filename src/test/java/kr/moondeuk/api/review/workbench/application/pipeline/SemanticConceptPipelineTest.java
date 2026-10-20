package kr.moondeuk.api.review.workbench.application.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.workbench.application.concept.ConceptOptions;
import kr.moondeuk.api.review.workbench.application.concept.GroupedConceptRunner;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;

// 갈래 2 — 조각 임베딩의 경계 거리로 순서를 지키는 구간을 만들어 공통 꼬리(runner)에 넘긴다
class SemanticConceptPipelineTest {

    private static final float[] X = {1f, 0f};
    private static final float[] Y = {0f, 1f};

    private final EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
    private final GroupedConceptRunner runner = mock(GroupedConceptRunner.class);
    private final SemanticConceptPipeline pipeline = new SemanticConceptPipeline(embeddingClient, runner);
    private final PipelineResult stub = new PipelineResult(List.of(), List.of(), List.of(), Map.of());

    // 단락 4개: 앞 둘(X) 과 뒤 둘(Y) 사이에서 의미가 바뀐다
    private static final List<Chunk> CHUNKS = List.of(
            Chunk.of("프로세스 설명 하나.\n\n프로세스 설명 둘."), Chunk.of("스레드 설명 하나.\n\n스레드 설명 둘."));

    @Test
    @SuppressWarnings("unchecked")
    void 의미가_바뀌는_경계에서_끊은_연속_구간을_조각_번호로_넘기고_경계_관측값을_메타에_남긴다() {
        when(embeddingClient.embedAll(anyList())).thenReturn(List.of(X, X, Y, Y));
        when(runner.run(anyList(), anyList(), any(), any(), any())).thenReturn(stub);

        // targetChars 를 작게 → k = 2 세그먼트, minChars 1 로 병합 없음
        pipeline.run(CHUNKS, new PipelineContext(() -> List.of(), "s", "g", 30,
                Map.of("minFragmentChars", 1, "targetChars", 20, "maxChars", 1000, "minChars", 1)));

        ArgumentCaptor<List<Fragment>> fragments = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<List<List<Integer>>> groups = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<Map<String, Object>> extra = ArgumentCaptor.forClass(Map.class);
        verify(runner).run(fragments.capture(), groups.capture(), any(ConceptOptions.class), any(PipelineContext.class),
                extra.capture());
        assertThat(fragments.getValue()).extracting(Fragment::chunkIndex).containsExactly(0, 0, 1, 1);
        assertThat(groups.getValue()).containsExactly(List.of(0, 1), List.of(2, 3));
        assertThat(extra.getValue().get("finalCuts")).isEqualTo(List.of(1));
        assertThat(extra.getValue().get("window")).isEqualTo(1);
        assertThat(((double[]) extra.getValue().get("distances"))[1]).isEqualTo(1.0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void 창_옵션은_1_미만을_1로_올리고_메타에_기록한다() {
        when(embeddingClient.embedAll(anyList())).thenReturn(List.of(X, X, Y, Y));
        when(runner.run(anyList(), anyList(), any(), any(), any())).thenReturn(stub);

        pipeline.run(CHUNKS, new PipelineContext(() -> List.of(), "s", "g", 30,
                Map.of("minFragmentChars", 1, "window", 0)));

        ArgumentCaptor<Map<String, Object>> extra = ArgumentCaptor.forClass(Map.class);
        verify(runner).run(anyList(), anyList(), any(), any(), extra.capture());
        assertThat(extra.getValue().get("window")).isEqualTo(1);
        assertThat(extra.getValue().get("targetChars")).isEqualTo(SemanticConceptPipeline.DEFAULT_TARGET_CHARS);
    }

    @Test
    void 파이프라인_id_는_semantic_concept() {
        assertThat(pipeline.id()).isEqualTo("semantic-concept");
    }
}
