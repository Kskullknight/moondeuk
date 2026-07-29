package kr.moondeuk.api.connection.domain;

// 노션이 알려준 부모. 판정에 필요한 필드를 해석 없이 그대로 담는다 —
// 타입에 따라 어느 id를 쓰는지는 NotionTreePolicy가 정한다.
public record NotionParent(String type, String pageId, String databaseId) {
}
