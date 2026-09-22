package kr.moondeuk.api.credit.domain.repository;

import kr.moondeuk.api.credit.domain.CreditGrantDetail;
import kr.moondeuk.api.credit.domain.PendingAnnouncement;

import java.time.Instant;
import java.util.List;

public interface CreditGrantDetailRepository {

    void save(CreditGrantDetail detail);

    // display_message 있고 미확인인 증정만(회원 소유). 최신순.
    List<PendingAnnouncement> findPending(String memberId);

    // 회원 소유 + 미확인 행만 스탬프. 스탬프한 건수 반환(멱등: 이미 확인된 건 제외).
    int acknowledge(String memberId, List<Long> ids, Instant now);
}
