package kr.moondeuk.api.connection.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record AuthorizeUrlResponse(
        @Schema(description = "노션 OAuth 인가 URL. 클라이언트는 이 URL로 사용자를 리다이렉트한다.")
        String authorizeUrl) {
}
