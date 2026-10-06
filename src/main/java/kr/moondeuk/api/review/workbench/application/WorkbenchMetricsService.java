package kr.moondeuk.api.review.workbench.application;

import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import kr.moondeuk.api.review.workbench.domain.PipelineMetrics;
import kr.moondeuk.api.review.workbench.domain.PipelineOutcome;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.GeneratedQuiz;
import kr.moondeuk.api.review.workbench.domain.Provenance;
import kr.moondeuk.api.review.workbench.domain.WorkbenchMetrics;
import kr.moondeuk.api.review.workbench.domain.WorkbenchRun;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// 성공한 파이프라인마다 공통 지표를 계산한다. 중복 판정에 질문 임베딩이 필요해 임베딩 포트를 쓴다.
@Service
public class WorkbenchMetricsService {

    private final EmbeddingClient embeddingClient;
    private final double duplicateThreshold;

    public WorkbenchMetricsService(EmbeddingClient embeddingClient,
                                   @Value("${app.workbench.duplicate-threshold:0.9}") double duplicateThreshold) {
        this.embeddingClient = embeddingClient;
        this.duplicateThreshold = duplicateThreshold;
    }

    public Map<String, PipelineMetrics> compute(WorkbenchRun run) {
        Map<String, PipelineMetrics> metrics = new LinkedHashMap<>();
        run.outcomes().forEach((pipelineId, outcome) -> {
            if (outcome.isSucceeded()) {
                metrics.put(pipelineId, compute(outcome, run.chunkCountOf(pipelineId)));
            }
        });
        return metrics;
    }

    private PipelineMetrics compute(PipelineOutcome outcome, int chunkCount) {
        PipelineResult result = outcome.result();
        List<GeneratedQuiz> quizzes = result.quizzes();
        List<Provenance> provenances = quizzes.stream().map(GeneratedQuiz::provenance).toList();
        int duplicatePairs = 0;
        if (quizzes.size() >= 2) {
            List<float[]> embeddings = embeddingClient.embedAll(quizzes.stream().map(GeneratedQuiz::question).toList());
            duplicatePairs = WorkbenchMetrics.duplicatePairs(embeddings, duplicateThreshold);
        }
        return new PipelineMetrics(
                quizzes.size(),
                WorkbenchMetrics.positionDeciles(provenances, chunkCount),
                duplicatePairs,
                WorkbenchMetrics.duplicateRate(duplicatePairs, quizzes.size()),
                WorkbenchMetrics.estimatedTokens(result.steps()),
                outcome.durationMs());
    }
}
