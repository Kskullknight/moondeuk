package kr.moondeuk.api.billing.application;

import kr.moondeuk.api.credit.application.CreditService;
import kr.moondeuk.api.credit.application.CreditService.JobCharge;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

// 생성 과금의 단일 진입점(2026-10 토큰 비례 개편) — 무료는 파일당 ⌈토큰÷1만⌉크레딧 선차감,
// 프리미엄(구독 활성)은 무차감(무제한). 환불·정산은 선차감된 크레딧 한도 안에서만 움직이므로
// 과금 시점과 정산 시점 사이에 구독 상태가 바뀌어도 이중 환불·과다 환불이 없다.
@Service
@RequiredArgsConstructor
public class GenerationBillingService {

    private final SubscriptionService subscriptionService;
    private final CreditService creditService;

    // 시작 전 과금 — 요청의 모든 잡을 한 트랜잭션에서 선차감한다. 합계가 부족하면 403 INSUFFICIENT_CREDIT 이고
    // 한 건도 차감되지 않는다. 선차감이라 동시 요청에도 잔액 초과 생성이 불가하다.
    @Transactional
    public void charge(String memberId, List<JobCharge> charges) {
        if (subscriptionService.isPremium(memberId)) {
            return;
        }
        creditService.spendForJobs(memberId, charges);
    }

    // 잡 저장 실패 시 과금 취소 — 그 잡의 선차감 전량을 차감된 버킷으로 되돌린다.
    public void cancelCharge(String memberId, String jobId, int credits) {
        creditService.refundJob(memberId, jobId, credits);
    }

    // 잡 종료 시 정산 — 시작 시 잡 전체를 선차감했으므로 실패 파일분 크레딧을 되돌린다(순비용 = 성공 파일).
    // 환불은 잡 ID + 버킷이 멱등 키 — 재기동 복구와 겹쳐 재정산돼도 이중 환불이 없다.
    // 프리미엄 잡은 차감 내역이 없어 자연히 no-op 이다.
    public void settle(String memberId, String jobId, int refundCredits) {
        creditService.refundJob(memberId, jobId, refundCredits);
    }
}
