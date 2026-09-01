package kr.moondeuk.api.connection.application;

import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.NotionPage;
import kr.moondeuk.api.connection.repository.NotionConnectionRepository;
import kr.moondeuk.api.connection.repository.NotionPageRepository;
import kr.moondeuk.api.connection.exception.ConnectionAccessDeniedException;
import kr.moondeuk.api.connection.exception.ConnectionNotFoundException;
import kr.moondeuk.api.connection.exception.ConnectionRevokedException;
import kr.moondeuk.api.connection.exception.NotionPageIncompleteException;
import kr.moondeuk.api.connection.exception.NotionPageNotFoundException;
import kr.moondeuk.api.connection.exception.NotionUnauthorizedException;
import kr.moondeuk.api.connection.infrastructure.notion.NotionApiClient;
import kr.moondeuk.api.connection.infrastructure.notion.NotionPageMarkdown;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class NotionPageContentReader {
    private final NotionConnectionRepository notionConnectionRepository;
    private final NotionPageRepository notionPageRepository;
    private final NotionApiClient notionApiClient;

    // 소유 검증 후 페이지를 마크다운으로 fetch. 토큰은 밖으로 내보내지 않는다.
    public NotionPageContent fetchPageMarkdown(String memberId, String connectionId, String notionPageId) {
        NotionConnection connection = notionConnectionRepository.findById(connectionId)
                .orElseThrow(() -> new ConnectionNotFoundException(connectionId));
        if (!connection.isOwnedBy(memberId)) throw new ConnectionAccessDeniedException();

        NotionPage page = notionPageRepository.findByConnectionIdAndNotionPageId(connectionId, notionPageId)
                .orElseThrow(() -> new NotionPageNotFoundException(notionPageId));

        try {
            NotionPageMarkdown result = notionApiClient.fetchPageMarkdown(connection.getAccessToken(), notionPageId);
            // 부분 문서를 정상 문서로 저장하지 않는다 — 결손된 채 저장되면 퀴즈까지 그 상태로 만들어진다
            if (!result.isComplete()) {
                throw new NotionPageIncompleteException(notionPageId, result.unresolvedBlocks().stream()
                        .map(NotionPageMarkdown.UnresolvedBlock::notionUrl)
                        .toList());
            }
            return new NotionPageContent(page.getTitle(), result.markdown());
        } catch (NotionUnauthorizedException e) {
            throw new ConnectionRevokedException();
        }
    }

    public record NotionPageContent(String title, String markdown) {

        // <empty-block/>·<unknown/>은 내용이 아니라 자리표시자다.
        // 북마크만 있는 페이지처럼 이것만 남은 문서는 학습할 내용이 없는 빈 페이지로 본다.
        private static final Pattern PLACEHOLDER_TAG = Pattern.compile("<(empty-block|unknown)\\b[^>]*/>");

        public boolean hasNoContent() {
            return PLACEHOLDER_TAG.matcher(markdown).replaceAll("").isBlank();
        }
    }
}
