package kr.moondeuk.api.review.workbench.application;

import org.slf4j.MDC;

// 실행 중인 워크벤치 run·파이프라인을 스레드에 심는다 (MDC — 가상 스레드 실행기의 데코레이터가 전파).
// Bedrock 클라이언트가 스팬 메타데이터(langsmith.metadata.*)로 태깅해, LangSmith에서 실행별 비용을 골라낼 수 있게 한다.
public final class WorkbenchTraceContext {

    public static final String RUN_ID = "workbench_run_id";
    public static final String PIPELINE = "workbench_pipeline";

    private WorkbenchTraceContext() {
    }

    public static void enter(String runId, String pipelineId) {
        MDC.put(RUN_ID, runId);
        MDC.put(PIPELINE, pipelineId);
    }

    public static void exit() {
        MDC.remove(RUN_ID);
        MDC.remove(PIPELINE);
    }

    public static String runId() {
        return MDC.get(RUN_ID);
    }

    public static String pipeline() {
        return MDC.get(PIPELINE);
    }
}
