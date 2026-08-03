package kr.moondeuk.api.connection.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.connection.application.dto.NotionPageListing;
import kr.moondeuk.api.connection.domain.SyncStatus;

import java.util.List;

// E2E 계약의 봉투 {status, items, …페이징 메타} — 계층 없는 평탄 목록의 한 페이지를 담는다
public record NotionItemListResponse(
        @Schema(description = "동기화 상태(NEVER_SYNCED/IN_PROGRESS/COMPLETED/FAILED)")
        SyncStatus status,
        @Schema(description = "페이지 목록(제목→노션 ID 순 정렬)")
        List<NotionItemResponse> items,
        @Schema(description = "현재 페이지 번호(0부터)")
        int page,
        @Schema(description = "요청한 페이지 크기")
        int size,
        @Schema(description = "전체 항목 수")
        long totalElements,
        @Schema(description = "다음 페이지 존재 여부")
        boolean hasNext) {

    public static NotionItemListResponse from(NotionPageListing listing) {
        return new NotionItemListResponse(
                listing.syncStatus(),
                listing.pages().getContent().stream().map(NotionItemResponse::from).toList(),
                listing.pages().getNumber(),
                listing.pages().getSize(),
                listing.pages().getTotalElements(),
                listing.pages().hasNext());
    }
}
