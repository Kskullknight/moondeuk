package kr.moondeuk.api.announcement.repository;

import kr.moondeuk.api.announcement.domain.Announcement;
import kr.moondeuk.api.announcement.domain.AnnouncementAudience;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Repository
public class AnnouncementStoreImpl implements AnnouncementStore {

    private final AnnouncementJpaRepository announcementJpa;
    private final AnnouncementAckJpaRepository ackJpa;

    public AnnouncementStoreImpl(AnnouncementJpaRepository announcementJpa,
                                 AnnouncementAckJpaRepository ackJpa) {
        this.announcementJpa = announcementJpa;
        this.ackJpa = ackJpa;
    }

    @Override
    @Transactional
    public long create(AnnouncementAudience audience, String title, String body, Instant createdAt) {
        return announcementJpa.save(new AnnouncementJpaEntity(audience.name(), title, body, createdAt)).id;
    }

    @Override
    @Transactional(readOnly = true)
    public List<Announcement> findUnacknowledged(String memberId, List<AnnouncementAudience> audiences) {
        List<String> names = audiences.stream().map(Enum::name).toList();
        return announcementJpa.findUnacknowledged(memberId, names).stream()
                .map(e -> new Announcement(e.id, AnnouncementAudience.valueOf(e.audience),
                        e.title, e.body, e.createdAt))
                .toList();
    }

    @Override
    @Transactional
    public int acknowledge(String memberId, List<Long> announcementIds, Instant ackedAt) {
        int acknowledged = 0;
        for (Long id : announcementIds.stream().distinct().toList()) {
            if (!announcementJpa.existsById(id)) {
                continue; // 없는 공지 id — FK 없는 스키마라 쓰레기 행이 남지 않게 걸러낸다
            }
            if (ackJpa.existsById(new AnnouncementAckId(id, memberId))) {
                continue; // 이미 확인 — 멱등
            }
            ackJpa.save(new AnnouncementAckJpaEntity(id, memberId, ackedAt));
            acknowledged++;
        }
        return acknowledged;
    }
}
