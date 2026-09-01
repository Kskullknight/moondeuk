package kr.moondeuk.api.billing.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

// 처리한 웹훅 이벤트 ID 기록 — PK 충돌이 곧 중복 판정이다.
@Entity
@Table(name = "revenuecat_event")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class RevenueCatEvent {

    @Id
    @Column(name = "event_id")
    private String eventId;

    @Column(name = "received_at", nullable = false)
    private Instant receivedAt;

    public static RevenueCatEvent received(String eventId) {
        RevenueCatEvent event = new RevenueCatEvent();
        event.eventId = eventId;
        event.receivedAt = Instant.now();
        return event;
    }
}
