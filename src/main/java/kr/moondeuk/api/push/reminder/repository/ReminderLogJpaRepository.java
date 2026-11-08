package kr.moondeuk.api.push.reminder.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;

interface ReminderLogJpaRepository extends JpaRepository<ReminderLogJpaEntity, ReminderLogId> {

    void deleteAllByMemberId(String memberId);

    @Modifying
    @Query(value = "INSERT IGNORE INTO reminder_log (member_id, kind, sent_at) VALUES (:memberId, :kind, :now)",
            nativeQuery = true)
    int insertIgnore(@Param("memberId") String memberId, @Param("kind") String kind, @Param("now") Instant now);

    @Modifying
    @Query(value = "UPDATE reminder_log SET sent_at = :now "
            + "WHERE member_id = :memberId AND kind = :kind AND sent_at < :slotStart", nativeQuery = true)
    int advance(@Param("memberId") String memberId, @Param("kind") String kind,
                @Param("slotStart") Instant slotStart, @Param("now") Instant now);
}
