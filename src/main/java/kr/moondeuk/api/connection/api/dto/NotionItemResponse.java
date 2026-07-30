package kr.moondeuk.api.connection.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.connection.domain.NotionPage;

// id는 노션 원본 id 문자열 — 앱이 이 id를 그대로 퀴즈 생성 API에 보낸다
public record NotionItemResponse(
        @Schema(description = "노션 원본 페이지 ID(그대로 퀴즈 생성 API에 전달)")
        String id,
        @Schema(description = "페이지 제목")
        String title) {

    public static NotionItemResponse from(NotionPage page) {
        return new NotionItemResponse(page.getNotionPageId(), page.getTitle());
    }
}
