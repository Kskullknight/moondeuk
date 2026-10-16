package kr.moondeuk.api.announcement.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** 인앱 공지 (DEV-619) — 운영자가 등록한 고지 원본. */
@Entity
@Table(name = "announcement")
class AnnouncementJpaEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;

    @Column(name = "audience")
    String audience;

    @Column(name = "title")
    String title;

    @Column(name = "body")
    String body;

    @Column(name = "created_at")
    Instant createdAt;

    protected AnnouncementJpaEntity() {
    }

    AnnouncementJpaEntity(String audience, String title, String body, Instant createdAt) {
        this.audience = audience;
        this.title = title;
        this.body = body;
        this.createdAt = createdAt;
    }
}
