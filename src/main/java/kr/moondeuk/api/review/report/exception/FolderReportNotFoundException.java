package kr.moondeuk.api.review.report.exception;

public class FolderReportNotFoundException extends RuntimeException {
    public FolderReportNotFoundException(String reportId) {
        super("리포트를 찾을 수 없습니다: " + reportId);
    }
}
