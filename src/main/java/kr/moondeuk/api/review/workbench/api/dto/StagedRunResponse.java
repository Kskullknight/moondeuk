package kr.moondeuk.api.review.workbench.api.dto;

import java.time.Instant;
import java.util.List;

import kr.moondeuk.api.review.generation.domain.staged.StagedTranscription;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun.StagedStatus;

// 단계 파이프라인 실행 응답 — API 조회와 JSON 파일 덤프가 같은 형태를 쓴다. 레코드 전체(설정·전사·청킹·청크 결과)에
// 파생값 quizzes(통과 문항)·summary 를 덧붙인다. 시각은 ISO-8601 문자열 — WorkbenchRunResponse 와 같은 이유(Jackson 2 기본 매퍼).
public record StagedRunResponse(
        String runId,
        String memberId,
        String fileId,
        String label,
        StagedRun.Settings settings,
        String status,
        StagedTranscription transcription,
        StagedRun.Chunking chunking,
        List<ChunkOutcome> chunks,
        List<StagedRun.FinalQuiz> quizzes,
        StagedRun.Summary summary,
        String createdAt,
        String finishedAt,
        String error,
        String persistError
) {

    public static StagedRunResponse from(StagedRun run) {
        return new StagedRunResponse(run.runId(), run.memberId(), run.fileId(), run.label(), run.settings(),
                run.status().name(), run.transcription(), run.chunking(), run.chunks(), run.quizzes(), run.summary(),
                iso(run.createdAt()), iso(run.finishedAt()), run.error(), run.persistError());
    }

    // 파일(JSON 덤프)에서 읽은 응답 → 도메인. quizzes·summary 는 파생값이라 버리고 다시 계산한다
    public StagedRun toRun() {
        return new StagedRun(runId, memberId, fileId, label, settings, StagedStatus.valueOf(status), transcription,
                chunking, chunks == null ? List.of() : chunks, parse(createdAt), parse(finishedAt), error,
                persistError);
    }

    private static String iso(Instant instant) {
        return instant == null ? null : instant.toString();
    }

    private static Instant parse(String iso) {
        return iso == null ? null : Instant.parse(iso);
    }
}
