package kr.moondeuk.api.connection.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.connection.application.dto.NotionPageListing;
import kr.moondeuk.api.connection.domain.NotionPage;
import kr.moondeuk.api.connection.domain.SyncStatus;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

// E2E 계약의 봉투 {status, items} — 도메인의 2계층 평면 목록을 여기서 트리로 접는다
public record NotionItemListResponse(
        @Schema(description = "동기화 상태(NEVER_SYNCED/IN_PROGRESS/COMPLETED/FAILED)")
        SyncStatus status,
        @Schema(description = "루트 페이지 트리(각 항목은 하위 자식 목록 포함)")
        List<NotionItemResponse> items) {

    public static NotionItemListResponse from(NotionPageListing listing) {
        Map<String, List<NotionPage>> childrenByParent = listing.pages().stream()
                .filter(page -> !page.isRoot())
                .collect(Collectors.groupingBy(NotionPage::getParentId,
                        LinkedHashMap::new, Collectors.toList()));
        List<NotionItemResponse> items = listing.pages().stream()
                .filter(NotionPage::isRoot)
                .map(root -> NotionItemResponse.of(root,
                        childrenByParent.getOrDefault(root.getNotionPageId(), List.of())))
                .toList();
        return new NotionItemListResponse(listing.syncStatus(), items);
    }
}
