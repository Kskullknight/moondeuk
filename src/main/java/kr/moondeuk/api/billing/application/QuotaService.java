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

    // 요청 전체를 결제 주기 한도 안에서 원자적으로 예약한다 — 한도 이내면 사용량을 미리 올리고 true.
    // 검사-후-차감을 한 문장으로 합쳐, 동시 요청이 각자 잔여를 읽고 함께 통과해 한도를 넘기던 문제를 막는다(리뷰 F2).
    // 소진(초과)이면 false — 팩 크레딧 폴백(약관 제5조의2③) 대상. 구독 행이 없으면(비정상) false.
    public boolean tryReserve(String memberId, int requestedFileCount) {
        return currentPeriodKey(memberId)
                .map(key -> usageRepository.tryReserve(memberId, key, requestedFileCount, limit()))
                .orElse(false);
    }

    // 예약 해제 — 잡 취소·실패분을 되돌린다. 순소비 = 예약 - 해제 = 성공 파일 수.
    // 정산 시점에 구독이 갱신돼 기간 키가 바뀌면 새 기간에서 해제된다 — 드문 경계이고 0 미만은 리포지토리가 막는다.
    public void release(String memberId, int fileCount) {
        if (fileCount <= 0) {
            return;
        }
        currentPeriodKey(memberId)
                .ifPresent(key -> usageRepository.releaseFileCount(memberId, key, fileCount));
    }

    // 배포 이전 잡(chargeMethod=null) 정산용 — 예약 없이 시작된 잡이라 성공 파일만 적립한다.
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
