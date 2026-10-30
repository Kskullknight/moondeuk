package kr.moondeuk.api.review.workbench.api;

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

import kr.moondeuk.api.review.workbench.api.dto.StagedDefaultsResponse;
import kr.moondeuk.api.review.workbench.api.dto.StagedRunResponse;
import kr.moondeuk.api.review.workbench.api.dto.StagedRunStartedResponse;
import kr.moondeuk.api.review.workbench.api.dto.StartStagedRunRequest;
import kr.moondeuk.api.review.generation.application.staged.StagedPromptDefaults;
import kr.moondeuk.api.review.workbench.application.staged.StagedRunService;
import kr.moondeuk.api.shared.config.DevApi;

// 단계 파이프라인 API — 개발자용(/api/dev/staged, app.dev-api.enabled 게이트). 오류는 공통 핸들러 매핑을 그대로 쓴다
// (IllegalArgumentException 400, ContentAccessDenied/WorkbenchRunAccessDenied 403, ContentNotFound/WorkbenchRunNotFound 404).
@RestController
@DevApi
@RequestMapping("/api/dev/staged")
public class StagedPipelineController implements StagedPipelineApi {

    private final StagedRunService service;

    public StagedPipelineController(StagedRunService service) {
        this.service = service;
    }

    @Override
    @GetMapping("/defaults")
    public StagedDefaultsResponse defaults(@AuthenticationPrincipal Jwt jwt) {
        StagedPromptDefaults defaults = service.promptDefaults();
        return new StagedDefaultsResponse(defaults.defaults(), defaults.placeholders(), service.defaultOptions(),
                service.defaultModels());
    }

    @Override
    @PostMapping("/runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public StagedRunStartedResponse start(@AuthenticationPrincipal Jwt jwt,
                                          @RequestBody StartStagedRunRequest request) {
        return StagedRunStartedResponse.from(service.start(jwt.getSubject(), request.toCommand()));
    }

    @Override
    @GetMapping("/runs/{runId}")
    public StagedRunResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable String runId) {
        return StagedRunResponse.from(service.get(jwt.getSubject(), runId));
    }
}
