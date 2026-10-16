package kr.moondeuk.api.announcement.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.time.Instant;

/** 공지 확인 이력 (DEV-619) — PK(announcement_id, member_id)로 재확인이 멱등이다 (reminder_log 패턴). */
@Entity
@Table(name = "announcement_ack")
@IdClass(AnnouncementAckId.class)
class AnnouncementAckJpaEntity {

    @Id
    @Column(name = "announcement_id")
    Long announcementId;

    @Id
    @Column(name = "member_id")
    String memberId;

    @Column(name = "acked_at")
    Instant ackedAt;

    protected AnnouncementAckJpaEntity() {
    }

    AnnouncementAckJpaEntity(Long announcementId, String memberId, Instant ackedAt) {
        this.announcementId = announcementId;
        this.memberId = memberId;
        this.ackedAt = ackedAt;
    }
}
