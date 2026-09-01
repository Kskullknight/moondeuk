package kr.moondeuk.api.billing.domain.repository;

import kr.moondeuk.api.billing.domain.MemberSubscription;

import java.util.Optional;

public interface MemberSubscriptionRepository {

    Optional<MemberSubscription> findById(String memberId);

    MemberSubscription save(MemberSubscription subscription);
}
