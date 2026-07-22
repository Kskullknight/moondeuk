package kr.moondeuk.api.connection.api.dto;

import kr.moondeuk.api.connection.domain.NotionPage;

import java.util.List;

// id는 노션 원본 id 문자열 — 앱이 이 id를 그대로 퀴즈 생성 API에 보낸다
public record NotionItemResponse(String id, String title, List<Child> children) {

    public record Child(String id, String title) {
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
