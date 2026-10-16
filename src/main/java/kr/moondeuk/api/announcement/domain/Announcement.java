package kr.moondeuk.api.announcement.domain;

import java.time.Instant;

/** 범용 인앱 공지 (DEV-619) — 크레딧 개편·프리미엄 출시 같은 운영 고지 한 건. */
public record Announcement(long id, AnnouncementAudience audience, String title, String body, Instant createdAt) {
}
