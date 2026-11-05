package kr.moondeuk.api.league.application.dto;

import java.util.List;
import kr.moondeuk.api.league.domain.LeagueRanking.Entry;
import kr.moondeuk.api.league.domain.LeagueStatus;

// 순위표(리그 v2, 실시간). winner 는 ENDED 에서만, me 는 참가자일 때만. participantCount = entries 수(탈퇴 회원 제외).
public record RankingView(LeagueStatus status, int totalQuizzes, long participantCount, Entry winner, Entry me,
                          List<Entry> entries) {
}
