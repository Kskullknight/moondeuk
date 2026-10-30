package kr.moondeuk.api.review.workbench.api;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import kr.moondeuk.api.review.workbench.api.dto.RotationDefaultsResponse;
import kr.moondeuk.api.review.workbench.api.dto.RotationRunResponse;
import kr.moondeuk.api.review.workbench.api.dto.RotationRunStartedResponse;
import kr.moondeuk.api.review.workbench.api.dto.StartRotationRunRequest;
import kr.moondeuk.api.review.workbench.application.rotation.RotationRunService;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationOptions;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationPrompts;
import kr.moondeuk.api.shared.config.DevApi;

// 회전 판정 API — 개발자용(/api/dev/rotation, app.dev-api.enabled 게이트). 오류는 공통 핸들러 매핑을 그대로 쓴다
// (IllegalArgumentException 400, ContentAccessDenied/WorkbenchRunAccessDenied 403, ContentNotFound/WorkbenchRunNotFound 404).
@RestController
@DevApi
@RequestMapping("/api/dev/rotation")
public class RotationWorkbenchController implements RotationWorkbenchApi {

    private final RotationRunService service;

    public RotationWorkbenchController(RotationRunService service) {
        this.service = service;
    }

    @Override
    @GetMapping("/defaults")
    public RotationDefaultsResponse defaults(@AuthenticationPrincipal Jwt jwt) {
        return new RotationDefaultsResponse(RotationOptions.defaults(), RotationPrompts.defaults(),
                service.defaultModel(), RotationOptions.MAX_PAGES);
    }

    @Override
    @PostMapping("/runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public RotationRunStartedResponse start(@AuthenticationPrincipal Jwt jwt,
                                            @RequestBody StartRotationRunRequest request) {
        return RotationRunStartedResponse.from(service.start(jwt.getSubject(), request.toCommand()));
    }

    @Override
    @GetMapping("/runs/{runId}")
    public RotationRunResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable String runId) {
        return RotationRunResponse.from(service.get(jwt.getSubject(), runId));
    }

    @Override
    @GetMapping("/runs/{runId}/pages/{page}")
    public ResponseEntity<byte[]> pageImage(@AuthenticationPrincipal Jwt jwt, @PathVariable String runId,
                                            @PathVariable int page) {
        return inline(MediaType.IMAGE_JPEG, service.pageImage(jwt.getSubject(), runId, page));
    }

    @Override
    @GetMapping("/runs/{runId}/original")
    public ResponseEntity<byte[]> originalPdf(@AuthenticationPrincipal Jwt jwt, @PathVariable String runId) {
        return inline(MediaType.APPLICATION_PDF, service.originalPdf(jwt.getSubject(), runId));
    }

    @Override
    @GetMapping("/runs/{runId}/corrected")
    public ResponseEntity<byte[]> correctedPdf(@AuthenticationPrincipal Jwt jwt, @PathVariable String runId) {
        return inline(MediaType.APPLICATION_PDF, service.correctedPdf(jwt.getSubject(), runId));
    }

    // 콘솔이 blob 으로 받아 페이지 안(img·iframe)에 바로 그린다 — 다운로드 대화상자가 뜨지 않게 inline
    private static ResponseEntity<byte[]> inline(MediaType type, byte[] body) {
        return ResponseEntity.ok()
                .contentType(type)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .cacheControl(CacheControl.noStore())
                .body(body);
    }
}
