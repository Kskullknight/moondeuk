package kr.moondeuk.api.review.workbench.api;

import kr.moondeuk.api.review.workbench.api.dto.StartWorkbenchRunRequest;
import kr.moondeuk.api.review.workbench.api.dto.WorkbenchRunResponse;
import kr.moondeuk.api.review.workbench.api.dto.WorkbenchRunStartedResponse;
import kr.moondeuk.api.review.workbench.application.WorkbenchRunService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/reviews/workbench/runs")
@RequiredArgsConstructor
public class WorkbenchController implements WorkbenchApi {

    private final WorkbenchRunService workbenchRunService;

    @Override
    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public WorkbenchRunStartedResponse start(@AuthenticationPrincipal Jwt jwt,
                                             @RequestBody StartWorkbenchRunRequest request) {
        return WorkbenchRunStartedResponse.from(workbenchRunService.start(jwt.getSubject(), request.fileId(),
                request.pipelines(), request.summaryModelId(), request.totalBudget(), request.options()));
    }

    @Override
    @GetMapping("/{runId}")
    public WorkbenchRunResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable String runId) {
        return WorkbenchRunResponse.from(workbenchRunService.get(jwt.getSubject(), runId));
    }
}
