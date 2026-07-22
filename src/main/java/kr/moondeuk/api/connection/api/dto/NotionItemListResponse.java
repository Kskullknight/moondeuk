package kr.moondeuk.api.connection.api.dto;

import kr.moondeuk.api.connection.application.dto.NotionPageListing;
import kr.moondeuk.api.connection.domain.NotionPage;
import kr.moondeuk.api.connection.domain.SyncStatus;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

// E2E 계약의 봉투 {status, items} — 도메인의 2계층 평면 목록을 여기서 트리로 접는다
public record NotionItemListResponse(SyncStatus status, List<NotionItemResponse> items) {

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
