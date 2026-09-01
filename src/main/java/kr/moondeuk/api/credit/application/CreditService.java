package kr.moondeuk.api.credit.application;

import kr.moondeuk.api.credit.domain.CreditTransaction;
import kr.moondeuk.api.credit.domain.CreditTransactionType;
import kr.moondeuk.api.credit.domain.repository.CreditTransactionRepository;
import kr.moondeuk.api.credit.domain.repository.MemberCreditRepository;
import kr.moondeuk.api.credit.exception.InsufficientCreditException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

// 무료 회원의 생성 재화(잔액·리셋 없음). 구독 회원은 월쿼터(billing)를 쓰고 잔액은 보존된다.
@Service
@RequiredArgsConstructor
public class CreditService {

    private final MemberCreditRepository creditRepository;
    private final CreditTransactionRepository transactionRepository;

    // 적립 — (type, refId)가 멱등 키. 이벤트 재발행·백필(V25) 중복에도 이중 지급되지 않는다.
    @Transactional
    public boolean grant(String memberId, CreditTransactionType type, String refId, int amount) {
        if (!transactionRepository.tryRecord(CreditTransaction.of(memberId, amount, type, refId))) {
            return false;
        }
        creditRepository.add(memberId, amount);
        return true;
    }

    // 회수 — 환불 정산(약관 제5조의4④ ⓑ 확정): 지급 크레딧 전량을 회수한다. spend와 달리 잔액이
    // 부족해도 음수로 내려간다 — 이미 사용한 크레딧의 부족분은 이후 지급(add)이 자연 상쇄한다.
    // (type, refId)가 멱등 키라 웹훅 재전송에도 이중 회수되지 않는다.
    @Transactional
    public boolean revoke(String memberId, CreditTransactionType type, String refId, int amount) {
        if (!transactionRepository.tryRecord(CreditTransaction.of(memberId, -amount, type, refId))) {
            return false;
        }
        creditRepository.add(memberId, -amount);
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

    // 차감 — 조건부 UPDATE라 동시 요청에도 음수 잔액이 나지 않는다. 부족하면 403 사유 예외.
    @Transactional
    public void spend(String memberId, int amount) {
        if (!creditRepository.trySpend(memberId, amount)) {
            throw new InsufficientCreditException(creditRepository.balanceOf(memberId), amount);
        }
        transactionRepository.record(
                CreditTransaction.of(memberId, -amount, CreditTransactionType.GENERATION_SPEND, null));
    }

    // 잡 생성 실패 시 선차감 크레딧 즉시 복구 — 잡 ID가 없으므로 refId null 허용(MySQL UNIQUE는 NULL 중복 허용).
    // settle과 달리 멱등 키를 보장하지 않으므로 호출 측에서 정확히 한 번만 호출해야 한다.
    @Transactional
    public void refundCharge(String memberId, int fileCount) {
        creditRepository.add(memberId, fileCount);
        transactionRepository.record(
                CreditTransaction.of(memberId, fileCount, CreditTransactionType.GENERATION_REFUND, null));
    }

    public int balanceOf(String memberId) {
        return creditRepository.balanceOf(memberId);
    }

    public long grantCount(String memberId, CreditTransactionType type) {
        return transactionRepository.countByMemberIdAndType(memberId, type);
    }

    public List<CreditTransaction> recentTransactions(String memberId, int limit) {
        return transactionRepository.findRecent(memberId, limit);
    }
}
