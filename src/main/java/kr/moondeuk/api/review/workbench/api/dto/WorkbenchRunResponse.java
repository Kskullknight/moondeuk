package kr.moondeuk.api.review.workbench.api.dto;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.workbench.domain.PipelineCost;
import kr.moondeuk.api.review.workbench.domain.PipelineMetrics;
import kr.moondeuk.api.review.workbench.domain.PipelineOutcome;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.workbench.domain.Provenance;
import kr.moondeuk.api.review.workbench.domain.RunSlot;
import kr.moondeuk.api.review.workbench.domain.SplitOptions;
import kr.moondeuk.api.review.workbench.domain.WorkbenchRun;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// 실행 전체 응답 — API 조회와 JSON 파일 덤프가 같은 형태를 쓴다 (리포트 스크립트 입력이 하나).
// 시각은 ISO-8601 문자열 (Jackson 2 기본 매퍼로 직렬화 가능하게 java.time을 쓰지 않는다).
public record WorkbenchRunResponse(
        String runId,
        String fileId,
        String summaryModelId,
        List<String> pipelineIds,
        List<RunSlot> slots,
        int chunkCount,
        Map<String, Integer> slotChunkCounts,
        SplitOptions split,
        String label,
        String transcribeModelId,
        String status,
        Map<String, PipelineItem> pipelines,
        Map<String, PipelineMetrics> metrics,
        Map<String, PipelineCost> costs,
        Map<String, Map<String, String>> grades,
        String createdAt,
        String finishedAt,
        String error,
        String persistError
) {

    public static WorkbenchRunResponse from(WorkbenchRun run) {
        Map<String, PipelineItem> pipelines = new LinkedHashMap<>();
        run.outcomes().forEach((id, outcome) -> pipelines.put(id, PipelineItem.from(outcome)));
        return new WorkbenchRunResponse(run.runId(), run.fileId(), run.summaryModelId(), run.pipelineIds(),
                run.slots(), run.chunkCount(), run.slotChunkCounts(), run.split(), run.label(), run.transcribeModelId(), run.status().name(), pipelines, run.metrics(), run.costs(), run.grades(),
                iso(run.createdAt()), iso(run.finishedAt()), run.error(), run.persistError());
    }

    private static String iso(Instant instant) {
        return instant == null ? null : instant.toString();
    }

    public record PipelineItem(
            String status,
            String error,
            long durationMs,
            List<QuizItem> quizzes,
            List<PipelineResult.Group> groups,
            List<LlmCallRecord> steps,
            Map<String, Object> meta
    ) {

        static PipelineItem from(PipelineOutcome outcome) {
            PipelineResult result = outcome.result();
            return new PipelineItem(outcome.status().name(), outcome.error(), outcome.durationMs(),
                    result == null ? List.of() : result.quizzes().stream().map(QuizItem::from).toList(),
                    result == null ? List.of() : result.groups(),
                    result == null ? List.of() : result.steps(),
                    result == null ? Map.of() : result.meta());
        }
    }

    public record QuizItem(String question, String answer, List<String> choices, Provenance provenance) {

        static QuizItem from(PipelineResult.GeneratedQuiz quiz) {
            return new QuizItem(quiz.question(), quiz.answer(), quiz.choices(), quiz.provenance());
        }
    }
}
