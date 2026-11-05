package kr.moondeuk.api.league.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import kr.moondeuk.api.league.application.dto.LeagueSummary;
import kr.moondeuk.api.league.domain.LeagueJoinMode;
import kr.moondeuk.api.league.domain.LeagueStatus;

@Schema(description = "리그 목록 — 노출 규칙(v3)에 맞는 리그, 시작 오름차순. 종료 리그는 내가 참가했고 종료 후 30일 안의 것만")
public record LeaguesResponse(List<Item> leagues) {
    // joinable: 참가 가능 상태이고 아직 참가하지 않음 — 시작 전(PREPARING·UPCOMING), 사용자 리그는 진행 중(RUNNING)도(v3.1).
    // 내 진행(미참가 0): solvedCount·correctCount·totalElapsedMs. myAccuracy = joined 면 correct/totalQuizzes, 아니면 null.
    // myTopPercent = ceil(rank × 100 / 참가자 수), 참가자 2명 미만·미참가 null. 전부 실시간.
    // v3: official·joinMode·creatorNickname·isCreator·inviteCode·importable·importDeadline·importedFolderId.
    // v3.1: startNow — 바로 시작 리그. 생성 중(PREPARING)엔 startsAt = null.
    // previewNicknames — 순위 위에서부터 참가자 닉네임 최대 3개(목록 카드 아바타 묶음).
    public record Item(String leagueId, String title, LeagueStatus status, Instant startsAt, Instant endsAt,
                       int totalQuizzes, long participantCount, boolean joined, boolean joinable, String myNickname,
                       long solvedCount, long correctCount, long totalElapsedMs, Double myAccuracy, Integer myTopPercent,
                       @Schema(description = "운영 리그(관리자 개설) 여부") boolean official,
                       LeagueJoinMode joinMode,
                       @Schema(description = "사용자 리그 개설자의 리그 닉네임. 운영 리그 null") String creatorNickname,
                       @JsonProperty("isCreator") @Schema(description = "내가 연 사용자 리그") boolean isCreator,
                       @Schema(description = "사용자 리그(공개·코드)의 개설자·참가자에게 초대 코드, 그 외 null") String inviteCode,
                       @Schema(description = "참가자 && ENDED && 종료 후 30일 이내") boolean importable,
                       @Schema(description = "endsAt + 30일 — ENDED 참가자에게만, 그 외 null") Instant importDeadline,
                       @Schema(description = "내가 이미 가져갔고 그 폴더가 살아 있으면 폴더 ID") String importedFolderId,
                       @Schema(description = "바로 시작 리그(생성이 끝난 순간 시작). PREPARING 동안 startsAt 은 null") boolean startNow,
                       @Schema(description = "순위 위에서부터 참가자 닉네임 최대 3개, 참가자가 없으면 빈 배열") List<String> previewNicknames) {
        public static Item from(LeagueSummary s) {
            return new Item(s.leagueId(), s.title(), s.status(), s.startsAt(), s.endsAt(), s.totalQuizzes(),
                    s.participantCount(), s.joined(), s.joinable(), s.myNickname(),
                    s.solvedCount(), s.correctCount(), s.totalElapsedMs(), s.myAccuracy(), s.myTopPercent(),
                    s.official(), s.joinMode(), s.creatorNickname(), s.isCreator(), s.inviteCode(), s.importable(),
                    s.importDeadline(), s.importedFolderId(), s.startNow(), s.previewNicknames());
        }
    }

    public static LeaguesResponse from(List<LeagueSummary> summaries) {
        return new LeaguesResponse(summaries.stream().map(Item::from).toList());
    }
}
