package kr.moondeuk.api.connection.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "notion_oauth_state")
class NotionOauthStateJpaEntity {

    @Id
    String state;

    String memberId;

    Instant expiresAt;

    protected NotionOauthStateJpaEntity() {
    }

    NotionOauthStateJpaEntity(String state, String memberId, Instant expiresAt) {
        this.state = state;
        this.memberId = memberId;
        this.expiresAt = expiresAt;
    }
}
