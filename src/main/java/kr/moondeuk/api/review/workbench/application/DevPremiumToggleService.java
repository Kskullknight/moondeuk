package kr.moondeuk.api.review.workbench.application;

import java.time.Duration;
import java.time.Instant;

import kr.moondeuk.api.billing.domain.MemberSubscription;
import kr.moondeuk.api.billing.domain.repository.MemberSubscriptionRepository;
import kr.moondeuk.api.review.workbench.api.dto.PremiumStatusResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * dev 전용 프리미엄 토글 — 본인 member_subscription 의 expires_at 만 당기고 미룬다(DEV-634 워크벤치).
 * 행은 지우지 않고 store=DEV_TOGGLE 로 표식을 남긴다. 무료 체험 카운터(report_free_trial)는 건드리지 않는다.
 * 운영 차단: 컨트롤러와 같은 프로퍼티 게이트(app.dev-api.premium-toggle.enabled, 기본 false, application-dev.properties 만 true).
 */
@Service
@ConditionalOnProperty(name = "app.dev-api.premium-toggle.enabled", havingValue = "true")
@RequiredArgsConstructor
public class DevPremiumToggleService {

	static final String ENTITLEMENT = "premium";
	static final String STORE = "DEV_TOGGLE";
	static final String ENVIRONMENT = "LOCAL";
	static final Duration ON_DURATION = Duration.ofDays(30);

	private final MemberSubscriptionRepository subscriptionRepository;

	@Transactional(readOnly = true)
	public PremiumStatusResponse status(String memberId) {
		return subscriptionRepository.findById(memberId)
				.map(this::toResponse)
				.orElse(new PremiumStatusResponse(false, null, null));
	}

	@Transactional
	public PremiumStatusResponse toggle(String memberId, boolean enabled) {
		Instant now = Instant.now();
		Instant expiresAt = enabled ? now.plus(ON_DURATION) : now.minusSeconds(1);
		MemberSubscription subscription = subscriptionRepository.findById(memberId)
				.map(existing -> {
					existing.update(ENTITLEMENT, STORE, ENVIRONMENT, expiresAt);
					return existing;
				})
				.orElseGet(() -> MemberSubscription.of(memberId, ENTITLEMENT, STORE, ENVIRONMENT, expiresAt));
		return toResponse(subscriptionRepository.save(subscription));
	}

	private PremiumStatusResponse toResponse(MemberSubscription subscription) {
		return new PremiumStatusResponse(subscription.isActiveAt(Instant.now()), subscription.getExpiresAt(),
				subscription.getStore());
	}
}
