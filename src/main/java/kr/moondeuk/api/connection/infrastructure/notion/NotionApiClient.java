package kr.moondeuk.api.connection.infrastructure.notion;

import java.util.List;

public interface NotionApiClient {

    NotionWorkspaceInfo exchangeCode(String code);

    // 전체 수집용 — 커서 페이지네이션을 내부에서 전부 따라간다
    List<NotionPageNode> searchAllPages(String accessToken);

    // 검색 프록시용 — 페이지리스트를 반환한다
    List<NotionPageNode> searchPagesByQuery(String accessToken, String query);

    // 페이지 자기 블록만 추출한다 (child_page/child_database 미하강)
    String fetchPageMarkdown(String accessToken, String notionPageId);
}
