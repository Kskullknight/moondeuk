package kr.moondeuk.api.review.workbench.exception;

public class WorkbenchRunAccessDeniedException extends RuntimeException {

    public WorkbenchRunAccessDeniedException() {
        super("해당 워크벤치 실행에 접근할 권한이 없습니다.");
    }
}
