package kr.moondeuk.api.league.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record CreateMemberLeagueResponse(
        String leagueId,
        @Schema(description = "생성 잡 ID — GET /api/reviews/jobs/{jobId} 로 진행률을 볼 수 있다. "
                + "기존 문제집(folder.folderId)으로 열면 없음(리그는 이미 READY)") String jobId,
        @Schema(description = "초대 코드(6자리) — 공개·코드 리그 모두 발급") String inviteCode) {
}
