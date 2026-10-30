package kr.moondeuk.api.review.workbench.api.dto;

import java.time.Instant;
import java.util.List;

import kr.moondeuk.api.review.workbench.domain.rotation.RotationRun;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationRun.CorrectionSummary;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationRun.PageCorrection;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationRun.PageInfo;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationRun.RotationStatus;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationRun.Settings;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationRun.Trial;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationSummary;

// 회전 판정 실행 조회 응답 — 파일 덤프(RotationRunFileStore)도 같은 모양. 시각은 ISO 문자열(파일 쪽 Jackson 2 에 시간 모듈이 없다).
// summary 는 조회 때 계산해 싣고, toRun 은 버린다
public record RotationRunResponse(
        String runId,
        String fileId,
        String memberId,
        String label,
        String status,
        Settings settings,
        Integer pageCount,
        List<PageInfo> pages,
        int plannedTrials,
        int doneTrials,
        List<Trial> trials,
        List<PageCorrection> corrections,
        List<RotationSummary> summary,
        CorrectionSummary correctionSummary,
        String createdAt,
        String finishedAt,
        String error,
        String persistError
) {

    public static RotationRunResponse from(RotationRun run) {
        return new RotationRunResponse(run.runId(), run.fileId(), run.memberId(), run.label(), run.status().name(),
                run.settings(), run.pageCount(), run.pages(), run.plannedTrials(), run.doneTrials(), run.trials(),
                run.corrections(), run.summary(), run.correctionSummary(), iso(run.createdAt()), iso(run.finishedAt()), run.error(), run.persistError());
    }

    public RotationRun toRun() {
        return new RotationRun(runId, memberId, fileId, label, settings, RotationStatus.valueOf(status), pageCount,
                pages, plannedTrials, trials, corrections, parse(createdAt), parse(finishedAt), error, persistError);
    }

    private static String iso(Instant instant) {
        return instant == null ? null : instant.toString();
    }

    private static Instant parse(String iso) {
        return iso == null ? null : Instant.parse(iso);
    }
}
