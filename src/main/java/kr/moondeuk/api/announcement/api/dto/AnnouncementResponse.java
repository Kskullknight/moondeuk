package kr.moondeuk.api.announcement.api.dto;

import kr.moondeuk.api.announcement.domain.Announcement;

import java.time.Instant;

public record AnnouncementResponse(long id, String title, String body, Instant createdAt) {

    public static AnnouncementResponse from(Announcement announcement) {
        return new AnnouncementResponse(announcement.id(), announcement.title(),
                announcement.body(), announcement.createdAt());
    }
}
