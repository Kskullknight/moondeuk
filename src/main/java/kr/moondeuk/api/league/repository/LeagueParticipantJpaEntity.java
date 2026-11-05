package kr.moondeuk.api.league.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.time.Instant;
import kr.moondeuk.api.league.domain.LeagueParticipant;

// 리그 참가자(DEV-668, V24). 닉네임은 (league_id, nickname) UNIQUE — collation 이 대소문자를 구분하지 않는다.
@Entity
@Table(name = "league_participant")
@IdClass(LeagueParticipantId.class)
class LeagueParticipantJpaEntity {
    @Id
    @Column(name = "league_id", length = 36)
    String leagueId;
    @Id
    @Column(name = "member_id", length = 36)
    String memberId;
    @Column(name = "nickname", nullable = false, length = 30)
    String nickname;
    @Column(name = "joined_at", nullable = false)
    Instant joinedAt;

    protected LeagueParticipantJpaEntity() {
    }

    static LeagueParticipantJpaEntity from(LeagueParticipant p) {
        LeagueParticipantJpaEntity e = new LeagueParticipantJpaEntity();
        e.leagueId = p.getLeagueId();
        e.memberId = p.getMemberId();
        e.nickname = p.getNickname();
        e.joinedAt = p.getJoinedAt();
        return e;
    }

    LeagueParticipant toParticipant() {
        return LeagueParticipant.reconstitute(leagueId, memberId, nickname, joinedAt);
    }
}
