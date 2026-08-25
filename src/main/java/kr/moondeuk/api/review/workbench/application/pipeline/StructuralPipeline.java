package kr.moondeuk.api.review.workbench.application.pipeline;

import kr.moondeuk.api.review.generation.application.SegmentQuizGenerator;
import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.application.dto.SegmentGeneration;
import kr.moondeuk.api.review.generation.application.dto.SegmentSpec;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.workbench.application.SegmentSummarizer;
import kr.moondeuk.api.review.workbench.application.SegmentSummarizer.SummaryBatch;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

// AB의 B 조건 "구조 분할만" — 의미 경계 판정 없이 헤더 분할 청크 하나를 세그먼트 하나로 쓴다.
// 이 조건이 semantic과 차이가 없다면 경계 판정 단계 자체가 불필요하다는 뜻 (Qu et al. 2024 — 결정 C).
@Component
public class StructuralPipeline implements QuizPipeline {

    private final SegmentSummarizer summarizer;
    private final SegmentQuizGenerator generator;

    public StructuralPipeline(SegmentSummarizer summarizer, SegmentQuizGenerator generator) {
        this.summarizer = summarizer;
        this.generator = generator;
    }

    @Override
    public String id() {
        return "structural";
    }

    @Override
    public PipelineResult run(List<Chunk> chunks, PipelineContext context) {
        List<int[]> segments = IntStream.range(0, chunks.size()).mapToObj(i -> new int[]{i, i + 1}).toList();
        SummaryBatch summaries = summarizer.summarizeAll(chunks, segments, context.summaryModelId());
        List<SegmentSpec> specs = IntStream.range(0, segments.size())
                .mapToObj(i -> new SegmentSpec(segments.get(i)[0], segments.get(i)[1], summaries.summaries().get(i)))
                .toList();
        SegmentGeneration generation = generator.generate(chunks, specs, context.totalBudget());

        List<LlmCallRecord> steps = new ArrayList<>(summaries.calls());
        steps.addAll(generation.calls());
        return new PipelineResult(SegmentResults.quizzes(generation), SegmentResults.groups(generation), steps,
                Map.of("segmentCount", segments.size()));
    }
}
