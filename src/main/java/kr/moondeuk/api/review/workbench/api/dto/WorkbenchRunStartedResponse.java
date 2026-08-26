package kr.moondeuk.api.review.workbench.api.dto;

import kr.moondeuk.api.review.workbench.domain.WorkbenchRun;

import java.util.List;

public record WorkbenchRunStartedResponse(String runId, String status, List<String> pipelines) {

    public static WorkbenchRunStartedResponse from(WorkbenchRun run) {
        return new WorkbenchRunStartedResponse(run.runId(), run.status().name(), run.pipelineIds());
    }
}
