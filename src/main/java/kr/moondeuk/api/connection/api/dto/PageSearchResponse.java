package kr.moondeuk.api.connection.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.connection.infrastructure.notion.NotionPageNode;

import java.util.List;

public record PageSearchResponse(
        @Schema(description = "검색된 노션 페이지 목록")
        List<PageResponse> pages) {

    public static PageSearchResponse from(List<NotionPageNode> nodes) {
        return new PageSearchResponse(nodes.stream().map(PageResponse::from).toList());
    }
}
