package kr.moondeuk.api.review.workbench.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.review.workbench.api.dto.PremiumStatusResponse;
import kr.moondeuk.api.review.workbench.api.dto.PremiumToggleRequest;
import org.springframework.security.oauth2.jwt.Jwt;

// Swagger 문서 전용 인터페이스 — HTTP 매핑·바인딩은 구현체(DevPremiumToggleController)가 담당한다
@Tag(name = "재생성 워크벤치(실험)")
public interface DevPremiumToggleApi {

	@Operation(summary = "프리미엄 상태 조회(dev)", description = "본인 구독 행 기준. 행이 없으면 premium=false.")
	@ApiResponses({@ApiResponse(responseCode = "200", description = "조회 성공", useReturnTypeSchema = true)})
	PremiumStatusResponse status(Jwt jwt);

	@Operation(summary = "프리미엄 토글(dev)",
			description = "enabled=true 면 본인 member_subscription 의 expires_at 을 30일 뒤로, false 면 1초 전으로 둔다. "
					+ "행은 지우지 않고 store=DEV_TOGGLE 로 남는다. 무료 체험 카운터는 건드리지 않는다. "
					+ "app.dev-api.enabled 와 app.dev-api.premium-toggle.enabled 둘 다 켜진 환경"
					+ "(application-dev.properties)에서만 뜬다.")
	@ApiResponses({@ApiResponse(responseCode = "200", description = "토글 후 상태", useReturnTypeSchema = true)})
	PremiumStatusResponse toggle(Jwt jwt, PremiumToggleRequest request);
}
