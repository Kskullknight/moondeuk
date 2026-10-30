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
        String memberId,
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
        return new WorkbenchRunResponse(run.runId(), run.memberId(), run.fileId(), run.summaryModelId(),
                run.pipelineIds(), run.slots(), run.chunkCount(), run.slotChunkCounts(), run.split(), run.label(),
                run.transcribeModelId(), run.status().name(), pipelines, run.metrics(), run.costs(), run.grades(),
                iso(run.createdAt()), iso(run.finishedAt()), run.error(), run.persistError());
    }

    // 파일(JSON 덤프)에서 읽은 응답 → 도메인. 지난 실행을 다시 열어 채점(개념 불일치 라벨)하기 위함 — from 의 역방향.
    // memberId 가 없는 옛 파일은 소유 확인이 불가능하므로 호출자가 거부한다(null 반환 대신 그대로 넘겨 호출자가 판단).
    public WorkbenchRun toRun() {
        Map<String, kr.moondeuk.api.review.workbench.domain.PipelineOutcome> outcomes = new LinkedHashMap<>();
        (pipelines == null ? Map.<String, PipelineItem>of() : pipelines).forEach((id, item) -> outcomes.put(id, item.toOutcome()));
        return new WorkbenchRun(runId, memberId, fileId, summaryModelId,
                pipelineIds == null ? List.of() : pipelineIds, slots == null ? List.of() : slots, chunkCount,
                slotChunkCounts == null ? Map.of() : slotChunkCounts, split, label, transcribeModelId,
                kr.moondeuk.api.review.workbench.domain.RunStatus.valueOf(status), outcomes,
                metrics == null ? Map.of() : metrics, costs == null ? Map.of() : costs,
                grades == null ? Map.of() : grades, parse(createdAt), parse(finishedAt), error, persistError);
    }

    private static String iso(Instant instant) {
        return instant == null ? null : instant.toString();
    }

    private static Instant parse(String iso) {
        return iso == null ? null : Instant.parse(iso);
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

        // 성공 항목만 결과를 복원한다 — 실패·진행 중은 result null (from 과 대칭)
        PipelineOutcome toOutcome() {
            kr.moondeuk.api.review.workbench.domain.PipelineStatus pipelineStatus =
                    kr.moondeuk.api.review.workbench.domain.PipelineStatus.valueOf(status);
            PipelineResult result = pipelineStatus == kr.moondeuk.api.review.workbench.domain.PipelineStatus.SUCCEEDED
                    ? new PipelineResult(
                            (quizzes == null ? List.<QuizItem>of() : quizzes).stream().map(QuizItem::toQuiz).toList(),
                            groups == null ? List.of() : groups, steps == null ? List.of() : steps,
                            meta == null ? Map.of() : meta)
                    : null;
            return new PipelineOutcome(pipelineStatus, result, error, durationMs);
        }
    }

    // conceptIndex: 개념 단위 파이프라인의 개념 번호(meta.concepts 1-base), 그 외 파이프라인은 null
    public record QuizItem(String question, String answer, List<String> choices, Provenance provenance,
                           Integer conceptIndex) {

        static QuizItem from(PipelineResult.GeneratedQuiz quiz) {
            return new QuizItem(quiz.question(), quiz.answer(), quiz.choices(), quiz.provenance(),
                    quiz.conceptIndex());
        }

        PipelineResult.GeneratedQuiz toQuiz() {
            return new PipelineResult.GeneratedQuiz(question, answer, choices == null ? List.of() : choices, provenance,
                    conceptIndex);
        }
    }
}
