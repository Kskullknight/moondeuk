package kr.moondeuk.api.appversion;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "앱 버전", description = "강제 업데이트 판정용 최소 버전 정책")
@RestController
@RequiredArgsConstructor
@EnableConfigurationProperties(AppVersionPolicyProperties.class)
public class AppVersionPolicyController {

    private final AppVersionPolicyProperties properties;

    // 로그인 전에도 불린다(SecurityConfig permitAll) — 차단 대상 앱은 로그인 화면보다 먼저 막아야 한다
    @Operation(summary = "앱 버전 정책 조회",
            description = "플랫폼별 최소 지원 버전을 반환한다. 앱 버전이 minVersion 보다 낮으면 스토어로 보내는 차단 화면을 띄운다. "
                    + "인증 불필요. 설정이 없으면 0.0.0(차단 없음).")
    @GetMapping("/api/app/version-policy")
    public AppVersionPolicyResponse versionPolicy() {
        return AppVersionPolicyResponse.from(properties);
    }
}
