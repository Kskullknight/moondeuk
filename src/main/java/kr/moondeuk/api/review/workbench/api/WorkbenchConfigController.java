package kr.moondeuk.api.review.workbench.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.review.workbench.application.WorkbenchRunService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

// 브라우저 UI 부트스트랩 — 인증 전에 필요한 공개 값만 (구글 웹 클라이언트 ID는 공개 식별자, 등록 파이프라인 목록).
// SecurityConfig에서 permitAll.
@Tag(name = "생성 워크벤치(실험)")
@RestController
@RequestMapping("/api/workbench/config")
public class WorkbenchConfigController {

    private final WorkbenchRunService workbenchRunService;
    private final String googleClientId;

    public WorkbenchConfigController(WorkbenchRunService workbenchRunService,
                                     @Value("${app.auth.google.client-ids}") String googleClientIds) {
        this.workbenchRunService = workbenchRunService;
        // 콤마 구분 목록일 수 있다 — 첫 번째가 웹 클라이언트
        this.googleClientId = googleClientIds.split(",")[0].trim();
    }

    @Operation(summary = "워크벤치 UI 설정", description = "구글 웹 클라이언트 ID와 등록된 파이프라인 id 목록. 인증 불필요.")
    @GetMapping
    public WorkbenchConfigResponse config() {
        return new WorkbenchConfigResponse(googleClientId, workbenchRunService.pipelineIds());
    }

    public record WorkbenchConfigResponse(String googleClientId, List<String> pipelines) {
    }
}
