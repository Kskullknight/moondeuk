package kr.moondeuk.api.connection.domain.repository;

import kr.moondeuk.api.connection.domain.NotionPage;

import java.util.List;
import java.util.Optional;

public interface NotionPageRepository {

    // 재동기화는 한 트랜잭션 안에서 기존 캐시 전체 삭제 후 새로 삽입한다
    void replaceAllForConnection(String connectionId, List<NotionPage> pages);

    List<NotionPage> findAllByConnectionId(String connectionId);

    Optional<NotionPage> findByConnectionIdAndNotionPageId(String connectionId, String notionPageId);

    // 연동 해제 시 캐시 페이지 전체 삭제
    void deleteAllForConnection(String connectionId);
}
