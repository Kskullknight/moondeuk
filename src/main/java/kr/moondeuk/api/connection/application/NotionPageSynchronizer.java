package kr.moondeuk.api.connection.application;

import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.NotionPage;
import kr.moondeuk.api.connection.exception.NotionUnauthorizedException;
import kr.moondeuk.api.connection.infrastructure.notion.NotionApiClient;
import kr.moondeuk.api.connection.infrastructure.notion.NotionPageNode;
import kr.moondeuk.api.connection.repository.NotionConnectionRepository;
import kr.moondeuk.api.connection.repository.NotionPageRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@Slf4j
@RequiredArgsConstructor
public class NotionPageSynchronizer {

    private final NotionConnectionRepository connectionRepository;
    private final NotionPageRepository pageRepository;
    private final NotionApiClient notionApiClient;

    // 내부에서 장시간 HTTP 호출을 하므로 트랜잭션을 걸지 않는다. 저장은 각 리포지토리 호출 단위.
    @Async
    public void syncAsync(String connectionId) {
        NotionConnection connection = connectionRepository.findById(connectionId).orElse(null);
        if (connection == null) {
            log.warn("수집 대상 커넥션이 사라졌습니다: {}", connectionId);
            return;
        }
        log.info("노션 페이지 수집을 시작합니다: {}", connectionId);
        try {
            List<NotionPageNode> nodes = notionApiClient.searchAllPages(connection.getAccessToken());

            // 장시간 조회 사이 연동이 해제되었을 수 있다 — 부활 방지 위해 쓰기 직전 재확인
            if (connectionRepository.findById(connectionId).isEmpty()) {
                log.warn("수집 완료 시점에 커넥션이 사라졌습니다 — 저장을 건너뜁니다: {}", connectionId);
                return;
            }

            List<NotionPage> pages = nodes.stream()
                    .map(node -> NotionPage.of(connectionId, node.notionPageId(), node.title()))
                    .toList();
            pageRepository.replaceAllForConnection(connectionId, pages);
            connection.completeSync();
            connectionRepository.save(connection);
            log.info("노션 페이지 수집을 마쳤습니다: {} — {}건 저장", connectionId, pages.size());
        } catch (NotionUnauthorizedException e) {
            log.warn("노션 401 — 연동이 해지된 커넥션입니다: {}", connectionId);
            connection.failSync();
            connectionRepository.save(connection);
        } catch (Exception e) {
            log.error("노션 페이지 수집에 실패했습니다: {}", connectionId, e);
            connection.failSync();
            connectionRepository.save(connection);
        }
    }
}
