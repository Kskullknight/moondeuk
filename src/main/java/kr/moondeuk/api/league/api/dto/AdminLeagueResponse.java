package kr.moondeuk.api.league.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import kr.moondeuk.api.league.domain.LeagueStatus;

@Schema(description = "Admin 리그 목록 — 종료 포함 전체, 최신순")
public record AdminLeagueResponse(List<Item> leagues) {
    public record Item(String leagueId, String title, String folderId, LeagueStatus status, Instant startsAt,
                       Instant endsAt, long participantCount) {
    }
}
