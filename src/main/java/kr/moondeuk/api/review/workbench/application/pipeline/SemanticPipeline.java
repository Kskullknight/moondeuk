package kr.moondeuk.api.review.workbench.application.pipeline;

import kr.moondeuk.api.review.generation.application.SegmentQuizGenerator;
import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.application.dto.SegmentGeneration;
import kr.moondeuk.api.review.generation.application.dto.SegmentSpec;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.workbench.application.SegmentSummarizer;
import kr.moondeuk.api.review.workbench.application.SegmentSummarizer.SummaryBatch;
import kr.moondeuk.api.review.generation.domain.sentence.BoundaryPlan;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.generation.domain.sentence.SegmentBoundaryDetector;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

// AB의 C 조건 — 원문 인접 임베딩 거리로 경계를 정한다 (DEV-442, 멘토 권고안). 경계 판정에 LLM 호출 0회.
// 이후는 세그먼트별 독립 요약 → 전역 배분 → 세그먼트 원문 생성 꼬리(적층 미리보기와 공유).
// 요청 options.semantic.{targetChars,maxChars,minChars}로 세그먼트 크기 기본값을 덮어쓸 수 있다 (골든셋 튜닝용).
@Component
public class SemanticPipeline implements QuizPipeline {

    private final SegmentSummarizer summarizer;
    private final SegmentQuizGenerator generator;
    private final int defaultTargetChars;
    private final int defaultMaxChars;
    private final int defaultMinChars;

    public SemanticPipeline(SegmentSummarizer summarizer,
                            SegmentQuizGenerator generator,
                            @Value("${stacked.segment.target-chars:10000}") int defaultTargetChars,
                            @Value("${stacked.segment.max-chars:20000}") int defaultMaxChars,
                            @Value("${stacked.segment.min-chars:2000}") int defaultMinChars) {
        this.summarizer = summarizer;
        this.generator = generator;
        this.defaultTargetChars = defaultTargetChars;
        this.defaultMaxChars = defaultMaxChars;
        this.defaultMinChars = defaultMinChars;
    }

    @Override
    public String id() {
        return "semantic";
    }

    @Override
    public PipelineResult run(List<Chunk> chunks, PipelineContext context) {
        int targetChars = context.intOption("targetChars", defaultTargetChars);
        int maxChars = context.intOption("maxChars", defaultMaxChars);
        int minChars = context.intOption("minChars", defaultMinChars);

        List<Integer> chunkChars = chunks.stream().map(chunk -> chunk.getText().length()).toList();
        BoundaryPlan plan = new SegmentBoundaryDetector(targetChars, maxChars, minChars)
                .detect(chunkChars, context.chunkEmbeddings().get());

        SummaryBatch summaries = summarizer.summarizeAll(chunks, plan.segments(), context.summaryModel());
        List<SegmentSpec> specs = IntStream.range(0, plan.segments().size())
                .mapToObj(i -> new SegmentSpec(plan.segments().get(i)[0], plan.segments().get(i)[1],
                        summaries.summaries().get(i)))
                .toList();
        SegmentGeneration generation = generator.generate(chunks, specs, context.totalBudget(),
                context.generationModel(), context.importanceModel());

        List<LlmCallRecord> steps = new ArrayList<>(summaries.calls());
        steps.addAll(generation.calls());

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("distances", plan.distances());
        meta.put("initialCuts", plan.initialCuts());
        meta.put("finalCuts", plan.finalCuts());
        meta.put("median", plan.median());
        meta.put("mad", plan.mad());
        meta.put("oversizedSegments", plan.oversizedSegments());
        meta.put("targetChars", targetChars);
        meta.put("maxChars", maxChars);
        meta.put("minChars", minChars);
        return new PipelineResult(SegmentResults.quizzes(generation), SegmentResults.groups(generation), steps, meta);
    }
}
