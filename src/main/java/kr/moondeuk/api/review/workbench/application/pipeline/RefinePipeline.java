package kr.moondeuk.api.review.workbench.application.pipeline;

import kr.moondeuk.api.review.generation.application.StackedQuizGenerationService;
import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult;
import kr.moondeuk.api.review.generation.application.dto.StackedOverrides;
import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult.SegmentPlan;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.GeneratedQuiz;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.Group;
import kr.moondeuk.api.review.workbench.domain.Provenance;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// AB의 D 조건 — 기존 적층(Refine, DEV-415) 서비스에 그대로 위임한다. 코드 이동 없이 어댑터만 둔다.
// 문항 예산은 요청 totalBudget, 경계 파라미터(boundaryAlpha·minSegmentChunks)는 옵션으로 덮어쓴다 (없으면 서비스 프로퍼티).
@Component
public class RefinePipeline implements QuizPipeline {

    private final StackedQuizGenerationService stackedService;

    public RefinePipeline(StackedQuizGenerationService stackedService) {
        this.stackedService = stackedService;
    }

    @Override
    public String id() {
        return "refine";
    }

    @Override
    public PipelineResult run(List<Chunk> chunks, PipelineContext context) {
        Double boundaryAlpha = context.doubleOptionOrNull("boundaryAlpha");
        Integer minSegmentChunks = context.intOptionOrNull("minSegmentChunks");
        StackedGenerationResult result = stackedService.generateFromChunks(chunks, context.summaryModelId(),
                context.generationModelId(),
                new StackedOverrides(context.totalBudget(), boundaryAlpha, minSegmentChunks));

        // 청크 1개면 서비스가 통째 생성하고 세그먼트 계획을 비운다 — 출처는 전체 범위
        List<SegmentPlan> plans = result.segments().isEmpty()
                ? List.of(new SegmentPlan(1, 0, chunks.size(), 0, null, result.quizzes().size(), result.quizzes().size()))
                : result.segments();

        // 문항은 세그먼트 순서대로 이어 붙어 있으므로 계획의 생성 수로 잘라 출처를 복원한다
        List<GeneratedQuiz> quizzes = new ArrayList<>();
        int cursor = 0;
        for (SegmentPlan plan : plans) {
            Provenance provenance = new Provenance(plan.chunkStart(), plan.chunkEnd());
            for (QuizCommand quiz : result.quizzes().subList(cursor, cursor + plan.quizCount())) {
                quizzes.add(new GeneratedQuiz(quiz.question(), quiz.answer(), quiz.choices(), provenance));
            }
            cursor += plan.quizCount();
        }

        List<LlmCallRecord> steps = new ArrayList<>();
        result.steps().forEach(step -> steps.add(new LlmCallRecord("summary", step.segment(), step.modelId(),
                step.inputTokens(), step.outputTokens(), step.durationMs())));
        steps.addAll(result.calls());

        return new PipelineResult(quizzes,
                plans.stream().map(p -> new Group(p.segment(), p.chunkStart(), p.chunkEnd(), p.weight(), p.reason(),
                        p.allocated(), p.quizCount())).toList(),
                steps,
                meta(result, boundaryAlpha, minSegmentChunks));
    }

    private static Map<String, Object> meta(StackedGenerationResult result, Double boundaryAlpha,
                                            Integer minSegmentChunks) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("boundaries", result.boundaries());
        meta.put("budgetSource", "request");
        meta.put("boundaryAlpha", boundaryAlpha == null ? "default" : boundaryAlpha);
        meta.put("minSegmentChunks", minSegmentChunks == null ? "default" : minSegmentChunks);
        return meta;
    }
}
