package kr.moondeuk.api.announcement.repository;

import kr.moondeuk.api.announcement.domain.Announcement;
import kr.moondeuk.api.announcement.domain.AnnouncementAudience;

import java.time.Instant;
import java.util.List;

public interface AnnouncementStore {

    /** 공지를 등록하고 발급된 id 를 돌려준다. */
    long create(AnnouncementAudience audience, String title, String body, Instant createdAt);

    /** audience 가 맞고 해당 회원이 아직 확인하지 않은 공지 — 발행 순서대로. */
    List<Announcement> findUnacknowledged(String memberId, List<AnnouncementAudience> audiences);

    /** 회원의 확인 이력을 남긴다 — 이미 확인한 id·중복 id 는 건너뛴다(멱등). @return 새로 확인된 건수. */
    int acknowledge(String memberId, List<Long> announcementIds, Instant ackedAt);
}
