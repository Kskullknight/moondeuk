package kr.moondeuk.api.connection.application;

import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.NotionPage;
import kr.moondeuk.api.connection.repository.NotionConnectionRepository;
import kr.moondeuk.api.connection.repository.NotionPageRepository;
import kr.moondeuk.api.connection.exception.ConnectionAccessDeniedException;
import kr.moondeuk.api.connection.exception.ConnectionNotFoundException;
import kr.moondeuk.api.connection.exception.ConnectionRevokedException;
import kr.moondeuk.api.connection.exception.NotionPageNotFoundException;
import kr.moondeuk.api.connection.exception.NotionUnauthorizedException;
import kr.moondeuk.api.connection.infrastructure.notion.NotionApiClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class NotionPageReader {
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
            String markdown = notionApiClient.fetchPageMarkdown(connection.getAccessToken(), notionPageId);
            return new NotionPageContent(page.getTitle(), markdown);
        } catch (NotionUnauthorizedException e) {
            throw new ConnectionRevokedException();
        }
    }

    public record NotionPageContent(String title, String markdown) {}
}
