package kr.moondeuk.api.league.application.dto;

import java.time.Instant;
import java.util.List;
import kr.moondeuk.api.league.domain.LeagueJoinMode;
import kr.moondeuk.api.league.domain.LeagueStatus;

// 리그 목록 한 건(리그 v2 + v3 + v3.1). joinable = 참가 가능 상태(시작 전, 사용자 리그는 진행 중도)이고 아직 참가하지 않음.
// 내 진행·위치는 순위 집계(실시간)에서 그대로 읽는다: solvedCount·correctCount·totalElapsedMs 는 미참가 0,
// myAccuracy 는 joined 면 맞힌 수 ÷ 전체 문제 수(아니면 null), myTopPercent 는 참가자 2명 미만·미참가면 null.
// v3: official·joinMode·creatorNickname(사용자 리그 개설자의 리그 닉네임, 운영 리그 null)·isCreator·
// inviteCode(CODE 리그의 개설자에게만)·importable·importDeadline(ENDED 참가자에게만)·importedFolderId(가져간 폴더가 살아 있으면).
// v3.1: startNow(바로 시작 리그) — 생성이 끝나 시작 시각이 확정되기 전엔 startsAt = null.
// previewNicknames: 순위 위에서부터 참가자 닉네임 최대 3개(목록 카드 아바타 묶음), 참가자가 없으면 빈 목록.
public record LeagueSummary(String leagueId, String title, LeagueStatus status, Instant startsAt, Instant endsAt,
                            int totalQuizzes, long participantCount, boolean joined, boolean joinable, String myNickname,
                            long solvedCount, long correctCount, long totalElapsedMs, Double myAccuracy, Integer myTopPercent,
                            boolean official, LeagueJoinMode joinMode, String creatorNickname, boolean isCreator,
                            String inviteCode, boolean importable, Instant importDeadline, String importedFolderId,
                            boolean startNow, List<String> previewNicknames) {
}
