package kr.moondeuk.api.league.repository;

import java.io.Serializable;
import java.util.Objects;

// league_participant 복합 키(league_id, member_id).
class LeagueParticipantId implements Serializable {
    String leagueId;
    String memberId;

    protected LeagueParticipantId() {
    }

    LeagueParticipantId(String leagueId, String memberId) {
        this.leagueId = leagueId;
        this.memberId = memberId;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof LeagueParticipantId other
                && Objects.equals(leagueId, other.leagueId) && Objects.equals(memberId, other.memberId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(leagueId, memberId);
    }
}
