package kr.moondeuk.api.review.workbench.exception;

public class WorkbenchRunNotFoundException extends RuntimeException {

    public WorkbenchRunNotFoundException(String runId) {
        super("워크벤치 실행을 찾을 수 없습니다: " + runId);
    }
}
