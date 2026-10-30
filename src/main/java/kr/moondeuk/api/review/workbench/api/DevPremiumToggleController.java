package kr.moondeuk.api.review.workbench.api;

import kr.moondeuk.api.review.workbench.api.dto.PremiumStatusResponse;
import kr.moondeuk.api.review.workbench.api.dto.PremiumToggleRequest;
import kr.moondeuk.api.review.workbench.application.DevPremiumToggleService;
import kr.moondeuk.api.shared.config.DevApi;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * dev 프리미엄 토글 API(/api/dev/workbench/regen/premium) — 재생성 워크벤치가 무료/프리미엄 흐름을 오가며 검증하는 용도.
 * 운영 차단 두 겹: ① @DevApi(app.dev-api.enabled, 운영 기본 false → 404)
 *                 ② app.dev-api.premium-toggle.enabled(기본 false, application-dev.properties 만 true)
 *                    — ①이 운영에 잘못 켜져도 이 빈은 뜨지 않는다.
 */
@RestController
@DevApi
@ConditionalOnProperty(name = "app.dev-api.premium-toggle.enabled", havingValue = "true")
@RequestMapping("/api/dev/workbench/regen/premium")
@RequiredArgsConstructor
public class DevPremiumToggleController implements DevPremiumToggleApi {

	private final DevPremiumToggleService devPremiumToggleService;

	@Override
	@GetMapping
	public PremiumStatusResponse status(@AuthenticationPrincipal Jwt jwt) {
		return devPremiumToggleService.status(jwt.getSubject());
	}

	@Override
	@PutMapping
	public PremiumStatusResponse toggle(@AuthenticationPrincipal Jwt jwt, @RequestBody PremiumToggleRequest request) {
		return devPremiumToggleService.toggle(jwt.getSubject(), request.enabled());
	}
}
