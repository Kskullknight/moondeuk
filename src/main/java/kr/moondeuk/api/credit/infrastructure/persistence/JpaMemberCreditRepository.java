package kr.moondeuk.api.credit.infrastructure.persistence;

import kr.moondeuk.api.credit.domain.repository.MemberCreditRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class JpaMemberCreditRepository implements MemberCreditRepository {

    private final MemberCreditJpaRepository jpa;

    @Override
    public int balanceOf(String memberId) {
        return jpa.findBalance(memberId).orElse(0);
    }

    @Override
    @Transactional
    public void add(String memberId, int amount) {
        jpa.add(memberId, amount);
    }

    @Override
    @Transactional
    public boolean trySpend(String memberId, int amount) {
        return jpa.trySpend(memberId, amount) > 0;
    }

    @Override
    @Transactional
    public void lockRow(String memberId) {
        jpa.lockRow(memberId);
    }
}
