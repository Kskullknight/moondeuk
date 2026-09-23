package kr.moondeuk.api.billing.application;

import kr.moondeuk.api.credit.application.CreditService;
import kr.moondeuk.api.credit.application.CreditService.JobCharge;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

// 생성 과금의 단일 진입점 — 파일당 1크레딧, 구독 크레딧 먼저·부족분은 유효기간 없는 크레딧에서(약관 제5조의2③).
// 구독 회원과 무료 회원의 차이는 구독 크레딧 잔액이 있느냐뿐이다(DEV-518, 월쿼터 제거).
@Service
@RequiredArgsConstructor
public class GenerationBillingService {

    private final SubscriptionService subscriptionService;
    private final CreditService creditService;

    // 시작 전 과금 — 요청의 모든 잡을 한 트랜잭션에서 선차감한다. 합계가 부족하면 403 INSUFFICIENT_CREDIT 이고
    // 한 건도 차감되지 않는다. 선차감이라 동시 요청에도 잔액 초과 생성이 불가하다.
    // 안전망: 구독이 끝났는데 구독 크레딧이 남아 있으면(만료 웹훅 누락) 차감 전에 그 자리에서 소멸시킨다.
    @Transactional
    public void charge(String memberId, List<JobCharge> charges) {
        if (!subscriptionService.isPremium(memberId)) {
            creditService.expireSubscription(memberId, null);
        }
        creditService.spendForJobs(memberId, charges);
    }

    // 잡 저장 실패 시 과금 취소 — 그 잡의 선차감 전량을 차감된 버킷으로 되돌린다.
    public void cancelCharge(String memberId, String jobId, int fileCount) {
        creditService.refundJob(memberId, jobId, fileCount);
    }

    // 잡 종료 시 정산 — 시작 시 잡 전체를 선차감했으므로 실패 파일분을 되돌린다(순비용 = 성공 파일).
    // 환불은 잡 ID + 버킷이 멱등 키 — 재기동 복구와 겹쳐 재정산돼도 이중 환불이 없다.
    public void settle(String memberId, String jobId, int totalFiles, int succeededFiles) {
        creditService.refundJob(memberId, jobId, totalFiles - succeededFiles);
    }
}
