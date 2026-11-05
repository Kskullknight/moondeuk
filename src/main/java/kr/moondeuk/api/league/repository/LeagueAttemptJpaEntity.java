package kr.moondeuk.api.league.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.time.Instant;
import kr.moondeuk.api.league.domain.LeagueAttempt;

// 풀이 기록(DEV-668 v2, V24). 삽입은 네이티브 INSERT IGNORE(한 번만) — 이 엔티티는 읽기 매핑용.
@Entity
@Table(name = "league_attempt")
@IdClass(LeagueAttemptId.class)
class LeagueAttemptJpaEntity {
    @Id
    @Column(name = "league_id", length = 36)
    String leagueId;
    @Id
    @Column(name = "member_id", length = 36)
    String memberId;
    @Id
    @Column(name = "quiz_id", length = 36)
    String quizId;
    @Column(name = "selected_choice", length = 2000)
    String selectedChoice;
    @Column(name = "correct", nullable = false)
    boolean correct;
    @Column(name = "elapsed_ms", nullable = false)
    int elapsedMs;
    @Column(name = "answered_at", nullable = false)
    Instant answeredAt;

    protected LeagueAttemptJpaEntity() {
    }

    LeagueAttempt toAttempt() {
        return LeagueAttempt.reconstitute(leagueId, memberId, quizId, selectedChoice, correct, elapsedMs, answeredAt);
    }
}
