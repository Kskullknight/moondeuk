package kr.moondeuk.api.push.reminder.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.time.Instant;

/** 리마인더 발송 이력 (DEV-592) — kind 당 1행 upsert, 중복 발송 방지의 근거. */
@Entity
@Table(name = "reminder_log")
@IdClass(ReminderLogId.class)
class ReminderLogJpaEntity {

    @Id
    @Column(name = "member_id")
    String memberId;

    @Id
    @Column(name = "kind")
    String kind;

    @Column(name = "sent_at")
    Instant sentAt;

    protected ReminderLogJpaEntity() {
    }

    ReminderLogJpaEntity(String memberId, String kind, Instant sentAt) {
        this.memberId = memberId;
        this.kind = kind;
        this.sentAt = sentAt;
    }
}
