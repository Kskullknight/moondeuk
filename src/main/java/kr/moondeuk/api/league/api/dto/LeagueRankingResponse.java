package kr.moondeuk.api.league.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import kr.moondeuk.api.league.application.dto.RankingView;
import kr.moondeuk.api.league.domain.LeagueStatus;

@Schema(description = "리그 순위표 — 조회 시 집계(실시간). 정답률 desc → 총 풀이 시간 asc → 참가순. 정답률 = 맞힌 수 / 전체 문제 수(안 푼 문제 = 오답)")
public record LeagueRankingResponse(LeagueStatus status, int totalQuizzes, long participantCount, RankEntryResponse winner,
                                    RankEntryResponse me, List<RankEntryResponse> entries) {

    public static LeagueRankingResponse from(RankingView view, String memberId) {
        return new LeagueRankingResponse(view.status(), view.totalQuizzes(), view.participantCount(),
                RankEntryResponse.from(view.winner(), memberId), RankEntryResponse.from(view.me(), memberId),
                view.entries().stream().map(e -> RankEntryResponse.from(e, memberId)).toList());
    }
}
