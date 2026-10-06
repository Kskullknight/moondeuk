package kr.moondeuk.api.push.reminder.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** 리마인더 수신 설정 (DEV-592) — 행이 없으면 수신(기본 ON). */
@Entity
@Table(name = "reminder_setting")
class ReminderSettingJpaEntity {

    @Id
    @Column(name = "member_id")
    String memberId;

    @Column(name = "enabled")
    boolean enabled;

    @Column(name = "updated_at")
    Instant updatedAt;

    protected ReminderSettingJpaEntity() {
    }

    ReminderSettingJpaEntity(String memberId, boolean enabled, Instant updatedAt) {
        this.memberId = memberId;
        this.enabled = enabled;
        this.updatedAt = updatedAt;
    }
}
