package kr.moondeuk.api.credit.application;

import kr.moondeuk.api.credit.api.dto.AnnouncementsResponse;
import kr.moondeuk.api.credit.domain.repository.CreditGrantDetailRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Service
@RequiredArgsConstructor
public class CreditAnnouncementService {

    private final CreditGrantDetailRepository detailRepository;
    private final CreditService creditService;

    @Transactional(readOnly = true)
    public AnnouncementsResponse pending(String memberId) {
        return new AnnouncementsResponse(
                detailRepository.findPending(memberId),
                creditService.balances(memberId).purchased());
    }

    // CTA 탭 — 회원 소유·미확인 행만 스탬프. 멱등(이미 확인된 건 0건 반영).
    @Transactional
    public int acknowledge(String memberId, List<Long> ids) {
        return detailRepository.acknowledge(memberId, ids, Instant.now());
    }
}
