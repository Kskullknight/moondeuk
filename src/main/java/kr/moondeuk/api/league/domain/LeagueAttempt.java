package kr.moondeuk.api.league.domain;

import java.time.Instant;
import kr.moondeuk.api.league.exception.LeagueInvalidElapsedException;
import lombok.Getter;

// 풀이 기록(리그 v2): (league, member, quiz) 당 한 번 — 중복은 DB PK 가 막고 서비스가 409 로 돌려준다.
// 풀이 시간은 앱이 측정(문제 표시 → 보기 선택, ms)해 보낸다. 서버는 0 미만·null 을 거부하고 상한 초과는 LEAGUE_TIME_LIMIT_MS 로 클램프해 저장한다.
// 문항당 제한 시간은 LEAGUE_TIME_LIMIT_MS — 넘긴 풀이는 정답 보기를 골랐어도 오답이다(앱은 시간 초과·이탈 시 null 보기로 보낸다).
@Getter
public class LeagueAttempt {
    public static final int LEAGUE_TIME_LIMIT_MS = 10_000;

    String leagueId;
    String memberId;
    String quizId;
    String selectedChoice;
    boolean correct;
    int elapsedMs;
    Instant answeredAt;

    LeagueAttempt(String leagueId, String memberId, String quizId, String selectedChoice, boolean correct,
                  int elapsedMs, Instant answeredAt) {
        this.leagueId = leagueId;
        this.memberId = memberId;
        this.quizId = quizId;
        this.selectedChoice = selectedChoice;
        this.correct = correct;
        this.elapsedMs = elapsedMs;
        this.answeredAt = answeredAt;
    }

    public static LeagueAttempt record(String leagueId, String memberId, String quizId, String selectedChoice,
                                       boolean choiceCorrect, Long elapsedMs, Instant now) {
        int elapsed = clampElapsed(elapsedMs);
        boolean inTime = elapsedMs <= LEAGUE_TIME_LIMIT_MS;
        return new LeagueAttempt(leagueId, memberId, quizId, selectedChoice, choiceCorrect && inTime, elapsed, now);
    }

    public static LeagueAttempt reconstitute(String leagueId, String memberId, String quizId, String selectedChoice,
                                             boolean correct, int elapsedMs, Instant answeredAt) {
        return new LeagueAttempt(leagueId, memberId, quizId, selectedChoice, correct, elapsedMs, answeredAt);
    }

    // null·음수 → 400 LEAGUE_INVALID_ELAPSED, 상한 초과 → 상한.
    public static int clampElapsed(Long elapsedMs) {
        if (elapsedMs == null || elapsedMs < 0) {
            throw new LeagueInvalidElapsedException(elapsedMs);
        }
        return (int) Math.min(elapsedMs, LEAGUE_TIME_LIMIT_MS);
    }
}
