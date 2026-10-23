package kr.moondeuk.api.review.report.exception;

// 무료 체험을 이미 다른 리포트에 썼다 — 409 REPORT_FREE_TRIAL_USED.
public class ReportFreeTrialUsedException extends RuntimeException {
    public ReportFreeTrialUsedException(String reportId) {
        super("무료 체험을 이미 다른 리포트에 사용했습니다: " + reportId);
    }
}
