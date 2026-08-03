package kr.moondeuk.api.connection.infrastructure.notion;

import java.util.List;

// 노션이 렌더해 준 페이지 마크다운과, 끝내 채워 넣지 못한 블록 목록.
// 부분 문서를 정상 문서와 구분하지 못하면 결손된 자료로 퀴즈가 만들어지므로 사실을 함께 실어 보낸다.
// 그것을 실패로 볼지 말지는 애플리케이션 레이어(NotionPageReader)가 정한다.
public record NotionPageMarkdown(String markdown, List<UnresolvedBlock> unresolvedBlocks) {

    // notionUrl은 본문의 <unknown url="..."/> 태그에서 그대로 뽑은 값이다.
    // 사용자에게 "이 링크를 연결에 추가하세요"라고 짚어주려면 블록 ID가 아니라 이 주소가 필요하다.
    public record UnresolvedBlock(String blockId, String notionUrl) {
    }

    public static NotionPageMarkdown complete(String markdown) {
        return new NotionPageMarkdown(markdown, List.of());
    }

    public boolean isComplete() {
        return unresolvedBlocks.isEmpty();
    }
}
