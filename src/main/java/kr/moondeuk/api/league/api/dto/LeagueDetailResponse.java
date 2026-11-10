package kr.moondeuk.api.league.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import kr.moondeuk.api.league.application.dto.LeagueDetail;
import kr.moondeuk.api.league.application.dto.LeagueSummary;
import kr.moondeuk.api.league.domain.LeagueJoinMode;
import kr.moondeuk.api.league.domain.LeagueStatus;

@Schema(description = "리그 상세 — 목록 항목 + 폴더명·내 순위(미참가 null)·우승자(종료 후만)")
public record LeagueDetailResponse(String leagueId, String title, LeagueStatus status, Instant startsAt, Instant endsAt,
                                   int totalQuizzes, long participantCount, boolean joined, boolean joinable,
                                   String myNickname, long solvedCount, long correctCount, long totalElapsedMs,
                                   Double myAccuracy, Integer myTopPercent,
                                   boolean official, LeagueJoinMode joinMode, String creatorNickname,
                                   @JsonProperty("isCreator") boolean isCreator, String inviteCode, boolean importable,
                                   Instant importDeadline, String importedFolderId, boolean startNow,
                                   List<String> previewNicknames,
                                   String folderName, RankEntryResponse myRank, RankEntryResponse winner) {

    public static LeagueDetailResponse from(LeagueDetail d, String memberId) {
        LeagueSummary s = d.summary();
        return new LeagueDetailResponse(s.leagueId(), s.title(), s.status(), s.startsAt(), s.endsAt(), s.totalQuizzes(),
                s.participantCount(), s.joined(), s.joinable(), s.myNickname(),
                s.solvedCount(), s.correctCount(), s.totalElapsedMs(), s.myAccuracy(), s.myTopPercent(),
                s.official(), s.joinMode(), s.creatorNickname(), s.isCreator(), s.inviteCode(), s.importable(),
                s.importDeadline(), s.importedFolderId(), s.startNow(), s.previewNicknames(), d.folderName(),
                RankEntryResponse.from(d.myRank(), memberId), RankEntryResponse.from(d.winner(), memberId));
    }
}
