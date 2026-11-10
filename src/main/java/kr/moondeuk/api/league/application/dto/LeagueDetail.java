package kr.moondeuk.api.league.application.dto;

import kr.moondeuk.api.league.domain.LeagueRanking.Entry;

// 리그 상세(리그 v2). myRank 는 미참가면 null, winner 는 ENDED 에서만.
public record LeagueDetail(LeagueSummary summary, String folderName, Entry myRank, Entry winner) {
}
