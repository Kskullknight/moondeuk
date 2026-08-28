package kr.moondeuk.api.billing.application;

import kr.moondeuk.api.billing.domain.ChargeMethod;
import kr.moondeuk.api.credit.application.CreditService;
import kr.moondeuk.api.credit.domain.CreditTransactionType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

// 생성 과금의 단일 분기점 — 구독: 월쿼터, 무료: 크레딧(파일당 1).
@Service
@RequiredArgsConstructor
public class GenerationBillingService {

    private final SubscriptionService subscriptionService;
    private final QuotaService quotaService;
    private final CreditService creditService;

    // 시작 전 과금 — 구독: 월쿼터가 요청 전체를 감당하면 QUOTA, 소진이면 팩 크레딧으로 폴백(약관 제5조의2③
    // "구독 크레딧이 없을 때 팩 크레딧을 사용"). 폴백 단위는 요청 전체다 — 쿼터 잔여분과 크레딧을 한 요청에서
    // 섞어 쓰지 않는다(과금 방식이 잡 단위 스냅샷이라 분할은 정산 모델 변경이 필요, 잔여 쿼터는 다음 요청에서 쓰인다).
    // 무료: 원자적 선차감. 크레딧 부족은 양쪽 모두 403 INSUFFICIENT_CREDIT — 선차감이라 동시 요청에도 잔액 초과 생성이 불가하다.
    public ChargeMethod charge(String memberId, int fileCount) {
        if (subscriptionService.isPremium(memberId) && quotaService.hasCapacity(memberId, fileCount)) {
            return ChargeMethod.QUOTA;
        }
        creditService.spend(memberId, fileCount);
        return ChargeMethod.CREDIT;
    }

    // 잡 생성 실패 시 과금 취소 — CREDIT이면 선차감된 크레딧을 즉시 복구한다.
    // QUOTA·null은 사전 차감이 없으므로 no-op.
    public void cancelCharge(String memberId, ChargeMethod chargeMethod, int fileCount) {
        if (chargeMethod == ChargeMethod.CREDIT) {
            creditService.refundCharge(memberId, fileCount);
        }
    }

    // 잡 종료 시 정산 — 쿼터: 성공 파일만 적립(종전 동작), 크레딧: 실패 파일 환불(순비용 = 성공 파일).
    // chargeMethod null은 이 배포 이전에 시작된 잡 — 종전 쿼터 동작으로 정산한다.
    // 환불 멱등 키는 잡 ID — 재정산이 일어나도 이중 환불되지 않는다.
    public void settle(String memberId, ChargeMethod chargeMethod, String jobId,
                       int totalFiles, int succeededFiles) {
        if (chargeMethod == ChargeMethod.CREDIT) {
            int failedFiles = totalFiles - succeededFiles;
            if (failedFiles > 0) {
                creditService.grant(memberId, CreditTransactionType.GENERATION_REFUND,
                        "job:" + jobId, failedFiles);
            }
            return;
        }
        if (succeededFiles > 0) {
            quotaService.recordFilesProcessed(memberId, succeededFiles);
        }
    }
}
