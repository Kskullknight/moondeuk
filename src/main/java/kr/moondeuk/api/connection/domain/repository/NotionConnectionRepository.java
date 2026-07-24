package kr.moondeuk.api.connection.domain.repository;

import kr.moondeuk.api.connection.domain.NotionConnection;

import java.util.List;
import java.util.Optional;

public interface NotionConnectionRepository {

    NotionConnection save(NotionConnection connection);

    Optional<NotionConnection> findById(String connectionId);

    Optional<NotionConnection> findByMemberIdAndWorkspaceId(String memberId, String workspaceId);

    List<NotionConnection> findAllByMemberId(String memberId);

    // 조건부 UPDATE — 반환 행 수가 0이면 이미 IN_PROGRESS(중복 수집 레이스 방지)
    int markSyncing(String connectionId);

    // 서버 재기동 시 IN_PROGRESS 잔류분 정리
    int markAllSyncingAsFailed();

    void delete(NotionConnection connection);
}
