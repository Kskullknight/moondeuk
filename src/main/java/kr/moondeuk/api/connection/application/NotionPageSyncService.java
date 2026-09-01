package kr.moondeuk.api.connection.application;

import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.repository.NotionConnectionRepository;
import kr.moondeuk.api.connection.exception.ConnectionAccessDeniedException;
import kr.moondeuk.api.connection.exception.ConnectionNotFoundException;
import kr.moondeuk.api.connection.exception.ConnectionSyncInProgressException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

// 동기화 진입점 — 심사·마킹(동기) 후 수집을 시작한다. 실제 수집은 NotionPageSynchronizer(@Async)가 맡는데,
// 같은 빈 안에서 부르면 프록시를 타지 않아 @Async가 무시되므로(self-invocation) 빈을 분리했다.
@Service
@RequiredArgsConstructor
public class NotionPageSyncService {

    private final NotionConnectionRepository connectionRepository;
    private final NotionPageSynchronizer synchronizer;

    public void startManualSync(String memberId, String connectionId) {
        NotionConnection connection = connectionRepository.findById(connectionId)
                .orElseThrow(() -> new ConnectionNotFoundException(connectionId));
        if (!connection.isOwnedBy(memberId)) {
            throw new ConnectionAccessDeniedException();
        }
        if (connectionRepository.markSyncing(connectionId) == 0) {
            throw new ConnectionSyncInProgressException();
        }
        synchronizer.syncAsync(connectionId);
    }

    // 연동 직후 자동 수집용 — 이미 수집 중이면 조용히 건너뛴다
    public void startAutoSync(String connectionId) {
        if (connectionRepository.markSyncing(connectionId) == 1) {
            synchronizer.syncAsync(connectionId);
        }
    }
}
