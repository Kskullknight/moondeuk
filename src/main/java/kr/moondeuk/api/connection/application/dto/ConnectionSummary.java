package kr.moondeuk.api.connection.application.dto;

import kr.moondeuk.api.connection.domain.NotionConnection;

// 연동 목록 한 줄 — 연동 본체 + 캐시된 페이지 수. 동기화가 끝나기 전엔 0이므로 클라이언트는 syncStatus 를 함께 본다.
public record ConnectionSummary(NotionConnection connection, long pageCount) {
}
