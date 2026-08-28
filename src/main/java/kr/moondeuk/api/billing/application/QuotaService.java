package kr.moondeuk.api.billing.application;

import kr.moondeuk.api.billing.application.dto.QuotaStatus;
import kr.moondeuk.api.billing.domain.repository.GenerationUsageRepository;
import kr.moondeuk.api.billing.domain.repository.MemberSubscriptionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Optional;

// 구독 회원 전용 결제 주기 파일 한도 — 무료 회원은 크레딧(credit 모듈)으로 게이트된다(DEV-432).
// 한도 단위는 파일(문서) 수 — 원가 계측과 1:1. 적립은 생성에 성공한 파일만 한다.
// 사용량 키는 현재 구독 만료 시각(epoch millis) — 갱신 웹훅이 만료를 옮기는 순간 새 키가 되어
// 미사용 한도는 옛 기간에 남아 소멸하고 한도가 새로 열린다(약관 제5조의2② "결제 주기마다 지급·미사용분 소멸",
// 2026-08-28 사용자 확정: 결제일에 회수 후 갱신).
@Service
@RequiredArgsConstructor
public class QuotaService {

    private final GenerationUsageRepository usageRepository;
    private final MemberSubscriptionRepository subscriptionRepository;
    private final BillingProperties properties;

    // 이번 요청 전체를 결제 주기 한도로 감당할 수 있는지 — 소진 시 팩 크레딧 폴백(약관 제5조의2③) 분기용.
    // 구독 행이 없으면(호출 전제인 isPremium과 어긋나는 비정상 상태) false — 크레딧 선차감이 안전망.
    // 쿼터 초과가 403으로 끝나던 checkGenerationAllowed는 폴백 도입으로 도달 불가가 되어 제거했다.
    public boolean hasCapacity(String memberId, int requestedFileCount) {
        return currentPeriodKey(memberId)
                .map(key -> usedIn(memberId, key) + requestedFileCount <= limit())
                .orElse(false);
    }

    // 정산 시점에 구독이 이미 갱신됐으면 새 기간에 적립된다 — 드문 경계이고 회원에게 불리하지 않아 수용.
    // 정산 전에 구독 행이 사라지는 경우는 없지만, 있어도 적립할 기간이 없으니 조용히 건너뛴다.
    public void recordFilesProcessed(String memberId, int fileCount) {
        currentPeriodKey(memberId)
                .ifPresent(key -> usageRepository.addFileCount(memberId, key, fileCount));
    }

    // 구독 회원 표시용 현황 — 구독 행이 없으면 사용량 0으로 보인다(EntitlementService가 premium일 때만 호출).
    public QuotaStatus premiumStatus(String memberId) {
        int used = currentPeriodKey(memberId)
                .map(key -> usedIn(memberId, key))
                .orElse(0);
        return new QuotaStatus(limit(), used);
    }

    private Optional<String> currentPeriodKey(String memberId) {
        return subscriptionRepository.findById(memberId)
                .map(subscription -> String.valueOf(subscription.getExpiresAt().toEpochMilli()));
    }

    private int usedIn(String memberId, String periodKey) {
        return usageRepository.findFileCount(memberId, periodKey);
    }

    private int limit() {
        return properties.quota().premiumMonthlyFiles();
    }
}
