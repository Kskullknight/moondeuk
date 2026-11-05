package kr.moondeuk.api.league.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record JoinLeagueRequest(
        @Schema(description = "리그에서 쓸 닉네임(trim 후 1~30자, 리그 내 유일)", example = "문득이") String nickname) {
}
