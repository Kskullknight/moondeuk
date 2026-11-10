package kr.moondeuk.api.league.repository;

import java.io.Serializable;
import java.util.Objects;

// league_attempt 복합 키(league_id, member_id, quiz_id) — 한 문항은 리그당 회원마다 한 번.
class LeagueAttemptId implements Serializable {
    String leagueId;
    String memberId;
    String quizId;

    protected LeagueAttemptId() {
    }

    LeagueAttemptId(String leagueId, String memberId, String quizId) {
        this.leagueId = leagueId;
        this.memberId = memberId;
        this.quizId = quizId;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof LeagueAttemptId other && Objects.equals(leagueId, other.leagueId)
                && Objects.equals(memberId, other.memberId) && Objects.equals(quizId, other.quizId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(leagueId, memberId, quizId);
    }
}
