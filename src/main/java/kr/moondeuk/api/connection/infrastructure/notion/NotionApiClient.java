package kr.moondeuk.api.connection.infrastructure.notion;

import java.util.List;

public interface NotionApiClient {

    NotionWorkspaceInfo exchangeCode(String code);

    // 전체 수집용 — 커서 페이지네이션을 내부에서 전부 따라간다.
    // search 결과의 data_source(데이터베이스)는 직접 질의로 행 페이지까지 확장 수집한다(인덱스 지연 우회).
    List<NotionPageNode> searchAllPages(String accessToken);

    // 검색 프록시용 — 페이지리스트를 반환한다
    List<NotionPageNode> searchPagesByQuery(String accessToken, String query);

    // 노션이 렌더한 페이지 마크다운을 받는다. 잘려 온 블록은 후속 조회로 채워 넣고,
    // 끝내 못 채운 블록은 결과에 함께 실어 보낸다(조용히 부분 문서를 돌려주지 않는다).
    NotionPageMarkdown fetchPageMarkdown(String accessToken, String notionPageId);
}
