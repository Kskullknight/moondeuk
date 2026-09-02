package kr.moondeuk.api.connection.repository;

import kr.moondeuk.api.connection.domain.NotionPage;
import org.springframework.data.domain.Page;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface NotionPageRepository {

    // 재동기화는 한 트랜잭션 안에서 기존 캐시 전체 삭제 후 새로 삽입한다
    void replaceAllForConnection(String connectionId, List<NotionPage> pages);

    // 평탄 목록 한 페이지 — 정렬(제목→노션 ID)은 구현이 책임져 페이지 경계를 결정적으로 만든다
    Page<NotionPage> findByConnectionId(String connectionId, int page, int size);

    Optional<NotionPage> findByConnectionIdAndNotionPageId(String connectionId, String notionPageId);

    // 연동 해제 시 캐시 페이지 전체 삭제
    void deleteAllForConnection(String connectionId);

    // 연동별 캐시 페이지 수 — 목록 응답용 집계 1회(연동 N개에 N번 세지 않는다). 캐시가 없는 연동은 키 자체가 없다
    Map<String, Long> countByConnectionIds(Collection<String> connectionIds);
}
