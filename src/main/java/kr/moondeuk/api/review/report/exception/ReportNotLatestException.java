package kr.moondeuk.api.review.report.exception;

// 최신 완료 리포트가 아니라 재생성할 수 없다 — 409 REPORT_NOT_LATEST.
public class ReportNotLatestException extends RuntimeException {
    public ReportNotLatestException(String reportId) {
        super("가장 최근 리포트에서만 재생성할 수 있습니다: " + reportId);
    }
}
