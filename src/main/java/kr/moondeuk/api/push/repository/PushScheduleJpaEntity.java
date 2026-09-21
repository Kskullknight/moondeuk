package kr.moondeuk.api.push.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** 유저별 다음 발사 예약 1건(DEV-528) — 채점·생성 때마다 다음 due 로 upsert 된다. */
@Entity
@Table(name = "push_schedule")
class PushScheduleJpaEntity {

    @Id
    @Column(name = "member_id")
    String memberId;

    @Column(name = "next_due_at")
    Instant nextDueAt;

    @Column(name = "updated_at")
    Instant updatedAt;

    protected PushScheduleJpaEntity() {
    }

    PushScheduleJpaEntity(String memberId, Instant nextDueAt, Instant updatedAt) {
        this.memberId = memberId;
        this.nextDueAt = nextDueAt;
        this.updatedAt = updatedAt;
    }
}
