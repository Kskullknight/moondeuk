package kr.moondeuk.api.connection.exception;

import java.util.List;
import java.util.Objects;

// 잘리거나 권한이 없어 끝내 채워 넣지 못한 블록이 남은 페이지.
// 결손된 자료를 정상 문서로 저장하면 그 상태로 퀴즈가 만들어지므로 업로드를 막는다.
// 사용자가 손을 쓰려면 블록 ID가 아니라 노션 주소가 필요하므로 함께 실어 보낸다.
public class NotionPageIncompleteException extends RuntimeException {

    private static final int MAX_REPORTED_URLS = 10;

    private final List<String> inaccessibleUrls;
    private final int unresolvedCount;

    public NotionPageIncompleteException(String notionPageId, List<String> notionUrls) {
        super("노션 페이지의 일부 내용을 읽지 못했습니다. 해당 블록을 연결에 추가한 뒤 다시 시도해주세요. pageId=" + notionPageId);
        this.unresolvedCount = notionUrls.size();
        this.inaccessibleUrls = notionUrls.stream()
                .filter(Objects::nonNull)
                .limit(MAX_REPORTED_URLS)
                .toList();
    }

    public List<String> getInaccessibleUrls() {
        return inaccessibleUrls;
    }

    public int getUnresolvedCount() {
        return unresolvedCount;
    }
}
