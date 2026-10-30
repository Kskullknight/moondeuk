package kr.moondeuk.api.announcement.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import kr.moondeuk.api.announcement.domain.AnnouncementAudience;

public record CreateAnnouncementRequest(
        @NotNull AnnouncementAudience audience,
        @NotBlank String title,
        @NotBlank String body) {
}
