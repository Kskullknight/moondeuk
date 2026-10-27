package kr.moondeuk.api.review.report.exception;

// 이 리포트 이후 이미 재생성했다 — 409 REPORT_ALREADY_REGENERATED.
public class ReportAlreadyRegeneratedException extends RuntimeException {
    public ReportAlreadyRegeneratedException(String reportId) {
        super("이미 재생성한 리포트입니다: " + reportId);
    }
}
