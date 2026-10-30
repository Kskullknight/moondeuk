package kr.moondeuk.api.announcement.api.dto;

import java.util.List;

public record AcknowledgeAnnouncementsRequest(List<Long> ids) {
    public AcknowledgeAnnouncementsRequest {
        ids = ids == null ? List.of() : List.copyOf(ids);
    }
}
