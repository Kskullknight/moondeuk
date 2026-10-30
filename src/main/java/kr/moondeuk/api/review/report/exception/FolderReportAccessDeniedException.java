package kr.moondeuk.api.review.report.exception;

public class FolderReportAccessDeniedException extends RuntimeException {
    public FolderReportAccessDeniedException(String reportId) {
        super("해당 리포트에 접근할 권한이 없습니다: " + reportId);
    }
}
