package kr.moondeuk.api.announcement.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

interface AnnouncementJpaRepository extends JpaRepository<AnnouncementJpaEntity, Long> {

    /** audience 가 맞고 아직 확인하지 않은 공지 — 발행 순서대로. */
    @Query(value = "SELECT a.* FROM announcement a "
            + "WHERE a.audience IN (:audiences) "
            + "AND NOT EXISTS (SELECT 1 FROM announcement_ack k "
            + "    WHERE k.announcement_id = a.id AND k.member_id = :memberId) "
            + "ORDER BY a.created_at, a.id", nativeQuery = true)
    List<AnnouncementJpaEntity> findUnacknowledged(@Param("memberId") String memberId,
                                                   @Param("audiences") List<String> audiences);
}
