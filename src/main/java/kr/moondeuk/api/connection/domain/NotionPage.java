package kr.moondeuk.api.connection.domain;

import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

// 노션 원본의 캐시일 뿐 원본 데이터가 아니다. parentId는 노션 page id 문자열(row UUID 아님).
@Getter
@NoArgsConstructor
public class NotionPage {

    private String id;
    private String connectionId;
    private String notionPageId;
    private String parentId;
    private String title;
    private Instant createdAt;

    public static NotionPage of(String connectionId, String notionPageId, String parentId,
                                String title) {
        NotionPage page = new NotionPage();
        page.id = UUID.randomUUID().toString();
        page.connectionId = connectionId;
        page.notionPageId = notionPageId;
        page.parentId = parentId;
        page.title = title;
        page.createdAt = Instant.now();
        return page;
    }

    // 저장소가 보관된 상태 그대로 되살린다.
    public static NotionPage reconstitute(String id, String connectionId, String notionPageId,
                                          String parentId, String title, Instant createdAt) {
        NotionPage page = new NotionPage();
        page.id = id;
        page.connectionId = connectionId;
        page.notionPageId = notionPageId;
        page.parentId = parentId;
        page.title = title;
        page.createdAt = createdAt;
        return page;
    }

    public boolean isRoot() {
        return parentId == null;
    }
}
