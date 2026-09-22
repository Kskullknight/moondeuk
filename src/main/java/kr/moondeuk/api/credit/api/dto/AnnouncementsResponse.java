package kr.moondeuk.api.credit.api.dto;

import kr.moondeuk.api.credit.domain.PendingAnnouncement;

import java.util.List;

public record AnnouncementsResponse(List<PendingAnnouncement> pending, int balanceAfter) {
}
