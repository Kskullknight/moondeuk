package kr.moondeuk.api.league.domain;

import java.time.Instant;
import kr.moondeuk.api.league.exception.LeagueInvalidNicknameException;
import lombok.Getter;

// 리그 참가자(스펙 D7). 닉네임은 리그 안에서만 쓰는 표시 이름 — 회원 모델과 무관, 리그 내 유일(DB UNIQUE).
@Getter
public class LeagueParticipant {
    public static final int NICKNAME_MAX = 30;

    String leagueId;
    String memberId;
    String nickname;
    Instant joinedAt;

    LeagueParticipant(String leagueId, String memberId, String nickname, Instant joinedAt) {
        this.leagueId = leagueId;
        this.memberId = memberId;
        this.nickname = nickname;
        this.joinedAt = joinedAt;
    }

    public static LeagueParticipant join(String leagueId, String memberId, String nickname, Instant now) {
        String trimmed = nickname == null ? "" : nickname.trim();
        if (trimmed.isEmpty() || trimmed.length() > NICKNAME_MAX) {
            throw new LeagueInvalidNicknameException("닉네임은 1~" + NICKNAME_MAX + "자여야 합니다.");
        }
        return new LeagueParticipant(leagueId, memberId, trimmed, now);
    }

    public static LeagueParticipant reconstitute(String leagueId, String memberId, String nickname, Instant joinedAt) {
        return new LeagueParticipant(leagueId, memberId, nickname, joinedAt);
    }
}
