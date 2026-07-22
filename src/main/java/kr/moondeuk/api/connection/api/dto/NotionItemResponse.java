package kr.moondeuk.api.connection.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.connection.domain.NotionPage;

import java.util.List;

// id는 노션 원본 id 문자열 — 앱이 이 id를 그대로 퀴즈 생성 API에 보낸다
public record NotionItemResponse(
        @Schema(description = "노션 원본 페이지 ID(그대로 퀴즈 생성 API에 전달)")
        String id,
        @Schema(description = "페이지 제목")
        String title,
        @Schema(description = "하위 페이지 목록")
        List<Child> children) {

    public record Child(
            @Schema(description = "노션 원본 페이지 ID")
            String id,
            @Schema(description = "페이지 제목")
            String title) {
    }

    public static NotionItemResponse of(NotionPage root, List<NotionPage> children) {
        return new NotionItemResponse(
                root.getNotionPageId(),
                root.getTitle(),
                children.stream()
                        .map(child -> new Child(child.getNotionPageId(), child.getTitle()))
                        .toList());
    }
}
