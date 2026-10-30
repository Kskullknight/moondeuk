package kr.moondeuk.api.announcement.application;

import kr.moondeuk.api.announcement.domain.Announcement;
import kr.moondeuk.api.announcement.domain.AnnouncementAudience;
import kr.moondeuk.api.announcement.repository.AnnouncementStore;
import kr.moondeuk.api.billing.domain.repository.MemberSubscriptionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

/**
 * 범용 인앱 공지 (DEV-619) — 크레딧 개편·프리미엄 출시 고지.
 *
 * <p>PREMIUM audience 는 구독 활성(member_subscription.expires_at > now) 회원에게만 노출한다 —
 * 만료·미구독 회원은 조회 시점 판정으로 절대 보이지 않는다.
 */
@Service
@RequiredArgsConstructor
public class AnnouncementService {

    private final AnnouncementStore announcementStore;
    private final MemberSubscriptionRepository subscriptionRepository;

    public List<Announcement> pending(String memberId) {
        List<AnnouncementAudience> audiences = hasActiveSubscription(memberId)
                ? List.of(AnnouncementAudience.ALL, AnnouncementAudience.PREMIUM)
                : List.of(AnnouncementAudience.ALL);
        return announcementStore.findUnacknowledged(memberId, audiences);
    }

    public long create(AnnouncementAudience audience, String title, String body) {
        return announcementStore.create(audience, title, body, Instant.now());
    }

    /** 멱등 — 이미 확인한 id·중복 id 는 건너뛴다. @return 새로 확인된 건수. */
    public int acknowledge(String memberId, List<Long> ids) {
        return announcementStore.acknowledge(memberId, ids, Instant.now());
    }

    private boolean hasActiveSubscription(String memberId) {
        Instant now = Instant.now();
        return subscriptionRepository.findById(memberId)
                .map(subscription -> subscription.isActiveAt(now))
                .orElse(false);
    }
}
