package kr.moondeuk.api.credit.application;

import kr.moondeuk.api.credit.domain.CreditBalances;
import kr.moondeuk.api.credit.domain.CreditBucket;
import kr.moondeuk.api.credit.domain.CreditTransaction;
import kr.moondeuk.api.credit.domain.CreditTransactionType;
import kr.moondeuk.api.credit.domain.repository.CreditTransactionRepository;
import kr.moondeuk.api.credit.domain.repository.MemberCreditRepository;
import kr.moondeuk.api.credit.exception.InsufficientCreditException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

// 생성 재화 원장(DEV-518). 잔액은 두 버킷 — SUBSCRIPTION(구독 크레딧)과 PURCHASED(팩·가입·초대: 유효기간 없음).
// 2026-10 개편으로 구독은 무제한 무차감이 되어 SUBSCRIPTION 버킷은 신규 지급이 없다(V15가 잔액을 영구로 이관).
// 버킷 분기 로직은 과거 원장과의 정합을 위해 유지한다 — 전환 후에는 자연히 PURCHASED 로만 흐른다.
// 차감은 구독 크레딧 먼저(약관 제5조의2③), 환불은 차감된 버킷으로 되돌린다.
@Slf4j
@Service
@RequiredArgsConstructor
public class CreditService {

    private static final String JOB_REF_PREFIX = "job:";

    private final MemberCreditRepository creditRepository;
    private final CreditTransactionRepository transactionRepository;

    // 잡 1건의 과금 단위 — 토큰 비례 크레딧(2026-10 개편: 파일당 ⌈토큰÷1만⌉, 환산은 CreditPricing).
    public record JobCharge(String jobId, int credits) {
    }

    // 유효기간 없는 크레딧 적립(가입·초대·팩) — (type, refId, bucket)가 멱등 키. 이벤트 재발행·웹훅 재전송에도
    // 이중 지급되지 않는다.
    @Transactional
    public boolean grant(String memberId, CreditTransactionType type, String refId, int amount) {
        if (!transactionRepository.tryRecord(
                CreditTransaction.of(memberId, amount, type, CreditBucket.PURCHASED, refId))) {
            return false;
        }
        creditRepository.add(memberId, CreditBucket.PURCHASED, amount);
        return true;
    }

    // 회수 — 환불 정산(약관 제5조의4④ ⓑ 확정): 지급 크레딧 전량을 회수한다. spend와 달리 잔액이
    // 부족해도 음수로 내려간다 — 이미 사용한 크레딧의 부족분은 이후 지급(add)이 자연 상쇄한다.
    // 팩으로 지급된 크레딧이므로 PURCHASED 버킷만 대상 — 구독 크레딧은 건드리지 않는다.
    // 멱등 키 덕에 웹훅 재전송에도 이중 회수되지 않는다.
    @Transactional
    public boolean revoke(String memberId, CreditTransactionType type, String refId, int amount) {
        if (!transactionRepository.tryRecord(
                CreditTransaction.of(memberId, -amount, type, CreditBucket.PURCHASED, refId))) {
            return false;
        }
        creditRepository.add(memberId, CreditBucket.PURCHASED, -amount);
        return true;
    }

    // 상한 이내 적립 — 동시 적립이 상한을 넘기지 않게 원자적으로 지급한다(리뷰 I5: 초대자 보상 상한 race).
    // 회원 행을 먼저 X-lock 해 같은 회원의 동시 호출을 직렬화하므로, count 는 앞선 지급의 커밋을 반영한다.
    // 재발행·백필 중복은 grant 의 (type, refId) UNIQUE 가 여전히 막는다. 상한 도달·중복이면 false.
    @Transactional
    public boolean grantWithinCap(String memberId, CreditTransactionType type, String refId, int amount, int cap) {
        creditRepository.lockRow(memberId);
        if (transactionRepository.countByMemberIdAndTypeForUpdate(memberId, type) >= cap) {
            return false;
        }
        return grant(memberId, type, refId, amount);
    }

    // 잡별 선차감 — 구독 크레딧 먼저, 부족분은 유효기간 없는 크레딧에서(약관 제5조의2③). 합계가 부족할 때만
    // 403 사유 예외를 던지고, 그 경우 한 건도 차감하지 않는다(요청 전체가 한 트랜잭션). 회원 행을 먼저 잠가
    // 동시 요청을 직렬화하므로 버킷 배분이 서로 겹치지 않고 잔액 초과 차감도 없다.
    // 잡마다 버킷별 SPEND 행(refId = job:{id})을 남긴다 — 환불이 이 행을 되읽어 왔던 버킷으로 돌려준다.
    @Transactional
    public void spendForJobs(String memberId, List<JobCharge> charges) {
        int requested = charges.stream().mapToInt(JobCharge::credits).sum();
        CreditBalances balances = creditRepository.lockBalances(memberId);
        if (balances.spendable() < requested) {
            throw new InsufficientCreditException(balances.spendable(), requested);
        }
        int fromSubscription = Math.min(balances.subscription(), requested);
        if (!creditRepository.trySpend(memberId, fromSubscription, requested - fromSubscription)) {
            throw new InsufficientCreditException(balances.spendable(), requested);
        }
        int subscriptionLeft = fromSubscription;
        for (JobCharge charge : charges) {
            int subscriptionPart = Math.min(subscriptionLeft, charge.credits());
            subscriptionLeft -= subscriptionPart;
            recordSpend(memberId, charge.jobId(), CreditBucket.SUBSCRIPTION, subscriptionPart);
            recordSpend(memberId, charge.jobId(), CreditBucket.PURCHASED, charge.credits() - subscriptionPart);
        }
    }

    // 잡의 선차감분 중 credits 만큼 환불 — SPEND 행을 되읽어 차감된 버킷으로 돌려준다. 부분 환불은
    // 유효기간 없는 크레딧부터 채운다(성공분이 구독 크레딧을 먼저 쓴 것으로 정산 — 차감 순서와 같은 원칙).
    // (GENERATION_REFUND, job:{id}, bucket)이 멱등 키라 재기동 복구와 겹쳐도 이중 환불되지 않는다.
    // 정산 전에 구독이 갱신됐으면 구독분은 새 기간 잔액에 얹힌다(드문 경계 — 회원에게 유리한 쪽).
    // 프리미엄 잡은 애초에 차감이 없어 SPEND 행이 없다 — 정상 경로라 조용히 끝낸다(무차감 개편, 2026-10).
    @Transactional
    public void refundJob(String memberId, String jobId, int credits) {
        if (credits <= 0) {
            return;
        }
        String refId = JOB_REF_PREFIX + jobId;
        List<CreditTransaction> spends =
                transactionRepository.findAllByTypeAndRefId(CreditTransactionType.GENERATION_SPEND, refId);
        if (spends.isEmpty()) {
            log.info("환불할 차감 내역이 없습니다(프리미엄 무차감 잡이면 정상): member={}, job={}, credits={}",
                    memberId, jobId, credits);
            return;
        }
        int toPurchased = Math.min(credits, spentFrom(spends, CreditBucket.PURCHASED));
        int toSubscription = Math.min(credits - toPurchased, spentFrom(spends, CreditBucket.SUBSCRIPTION));
        refundTo(memberId, refId, CreditBucket.PURCHASED, toPurchased);
        refundTo(memberId, refId, CreditBucket.SUBSCRIPTION, toSubscription);
    }

    public CreditBalances balances(String memberId) {
        return creditRepository.balancesOf(memberId);
    }

    public long grantCount(String memberId, CreditTransactionType type) {
        return transactionRepository.countByMemberIdAndType(memberId, type);
    }

    public List<CreditTransaction> recentTransactions(String memberId, int limit) {
        return transactionRepository.findRecent(memberId, limit);
    }

    private void recordSpend(String memberId, String jobId, CreditBucket bucket, int amount) {
        if (amount > 0) {
            transactionRepository.record(CreditTransaction.of(
                    memberId, -amount, CreditTransactionType.GENERATION_SPEND, bucket, JOB_REF_PREFIX + jobId));
        }
    }

    private void refundTo(String memberId, String refId, CreditBucket bucket, int amount) {
        if (amount > 0 && transactionRepository.tryRecord(CreditTransaction.of(
                memberId, amount, CreditTransactionType.GENERATION_REFUND, bucket, refId))) {
            creditRepository.add(memberId, bucket, amount);
        }
    }

    private static int spentFrom(List<CreditTransaction> spends, CreditBucket bucket) {
        return -spends.stream().filter(spend -> spend.getBucket() == bucket)
                .mapToInt(CreditTransaction::getAmount).sum();
    }
}
