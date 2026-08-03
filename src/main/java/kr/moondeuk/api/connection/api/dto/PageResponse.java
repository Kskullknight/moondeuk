package kr.moondeuk.api.connection.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.connection.infrastructure.notion.NotionPageNode;

// id는 노션 원본 id 문자열 — 앱이 이 id를 그대로 퀴즈 생성 API에 보낸다. icon은 emoji 없으면 null
public record PageResponse(
        @Schema(description = "노션 원본 페이지 ID")
        String id,
        @Schema(description = "페이지 제목")
        String title,
        @Schema(description = "페이지 아이콘 emoji(없으면 null)", nullable = true)
        String icon) {

    public static PageResponse from(NotionPageNode node) {
        return new PageResponse(node.notionPageId(), node.title(), node.icon());
    }
}
