package kr.moondeuk.api.league.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.league.domain.LeagueRanking.Entry;

@Schema(description = "순위 한 줄 — accuracy = correct / total(안 푼 문제 = 오답), total = 폴더 전체 문제 수, me = 요청 회원 본인")
public record RankEntryResponse(int rank, String nickname, double accuracy, long correct, long solved, int total,
                                long totalElapsedMs, boolean me) {
    public static RankEntryResponse from(Entry e, String memberId) {
        return e == null ? null : new RankEntryResponse(e.rank(), e.nickname(), e.accuracy(), e.correct(), e.solved(),
                e.total(), e.totalElapsedMs(), e.memberId().equals(memberId));
    }
}
