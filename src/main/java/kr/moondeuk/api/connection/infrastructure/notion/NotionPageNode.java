package kr.moondeuk.api.connection.infrastructure.notion;

import kr.moondeuk.api.connection.domain.NotionObjectType;

// 노션 search 응답을 캐시 저장용으로 정규화한 노드. id는 노션 원본 id(DATABASE는 container database id)
// icon은 emoji 타입일 때만 문자열, 그 외(file/external 등)는 null — 검색 응답에서만 쓰고 캐시에는 저장하지 않는다
public record NotionPageNode(String notionPageId, String parentId, NotionObjectType objectType, String title,
                             String icon) {
}
