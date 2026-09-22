package kr.moondeuk.api.push.repository;

import java.time.Instant;
import java.util.List;

public interface PushScheduleStore {

    void upsert(String memberId, Instant nextDueAt);

    void delete(String memberId);

    /** 발사 시각이 지난 예약의 memberId 목록. */
    List<String> findDueMemberIds(Instant now);
}
