package kr.moondeuk.api.review.workbench.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.review.workbench.application.WorkbenchRunService;
import kr.moondeuk.api.shared.config.DevApi;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

// 개발자 콘솔 페이지 부트스트랩 — 인증 전에 필요한 공개 값만 (구글 웹 클라이언트 ID는 공개 식별자, 등록 파이프라인 목록).
// SecurityConfig에서 permitAll.
@Tag(name = "개발자 콘솔 설정", description = "개발자 콘솔 페이지가 로그인 전에 읽는 공개 설정 (인증 불필요)")
@RestController
@DevApi
@RequestMapping("/api/dev/config")
public class DevConfigController {

    private final WorkbenchRunService workbenchRunService;
    private final String googleClientId;
    private final List<String> summaryModels;
    private final List<String> generationModels;
    private final String defaultGenerationModel;

    public DevConfigController(WorkbenchRunService workbenchRunService,
                               @Value("${app.workbench.google-client-id}") String googleClientId,
                               @Value("${app.workbench.summary-models}") String summaryModels,
                               @Value("${app.workbench.generation-models}") String generationModels,
                               @Value("${app.ai.bedrock.sdk.model-id}") String defaultGenerationModel) {
        this.workbenchRunService = workbenchRunService;
        // 워크벤치는 로컬 오리진이 등록된 웹 클라이언트(kpscrj…)로 고정 — 인증 aud 목록 순서에 의존하지 않는다
        this.googleClientId = googleClientId.trim();
        this.summaryModels = split(summaryModels);
        this.generationModels = split(generationModels);
        this.defaultGenerationModel = defaultGenerationModel;
    }

    private static List<String> split(String csv) {
        return java.util.Arrays.stream(csv.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    @Operation(summary = "개발자 콘솔 설정", description = "구글 웹 클라이언트 ID와 등록된 파이프라인 id 목록. 인증 불필요.")
    @GetMapping
    public DevConfigResponse config() {
        return new DevConfigResponse(googleClientId, workbenchRunService.pipelineIds(), summaryModels,
                generationModels, defaultGenerationModel);
    }

    // summaryModels·generationModels: UI 드롭다운 후보 (프로퍼티). defaultGenerationModel: 프로덕션 생성 모델
    public record DevConfigResponse(String googleClientId, List<String> pipelines, List<String> summaryModels,
                                          List<String> generationModels, String defaultGenerationModel) {
    }
}
