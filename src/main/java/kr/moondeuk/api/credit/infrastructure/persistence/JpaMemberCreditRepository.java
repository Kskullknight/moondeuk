package kr.moondeuk.api.credit.infrastructure.persistence;

import kr.moondeuk.api.credit.domain.CreditBalances;
import kr.moondeuk.api.credit.domain.CreditBucket;
import kr.moondeuk.api.credit.domain.repository.MemberCreditRepository;
import kr.moondeuk.api.credit.infrastructure.persistence.MemberCreditJpaRepository.BalanceRow;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class JpaMemberCreditRepository implements MemberCreditRepository {

    private final MemberCreditJpaRepository jpa;

    @Override
    public CreditBalances balancesOf(String memberId) {
        return jpa.findBalances(memberId).map(JpaMemberCreditRepository::toBalances).orElse(CreditBalances.ZERO);
    }

    @Override
    @Transactional
    public CreditBalances lockBalances(String memberId) {
        jpa.lockRow(memberId);
        return jpa.findBalancesForUpdate(memberId).map(JpaMemberCreditRepository::toBalances)
                .orElse(CreditBalances.ZERO);
    }

    @Override
    @Transactional
    public void add(String memberId, CreditBucket bucket, int amount) {
        if (bucket == CreditBucket.SUBSCRIPTION) {
            jpa.add(memberId, amount, 0);
        } else {
            jpa.add(memberId, 0, amount);
        }
    }

    @Override
    @Transactional
    public boolean trySpend(String memberId, int subscription, int purchased) {
        return jpa.trySpend(memberId, subscription, purchased) > 0;
    }

    @Override
    @Transactional
    public void lockRow(String memberId) {
        jpa.lockRow(memberId);
    }

    private static CreditBalances toBalances(BalanceRow row) {
        return new CreditBalances(row.getSubscriptionBalance(), row.getPurchasedBalance());
    }
}
