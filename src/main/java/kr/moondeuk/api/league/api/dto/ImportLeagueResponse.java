package kr.moondeuk.api.league.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record ImportLeagueResponse(
        @Schema(description = "가져온 일반 문제집 ID") String folderId,
        @Schema(description = "이번 호출로 새로 복사했으면 true, 이미 가져간 폴더를 돌려주면 false") boolean created) {
}
