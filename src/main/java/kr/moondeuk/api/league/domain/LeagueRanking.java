package kr.moondeuk.api.league.domain;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

// 순위(리그 v2). 저장하지 않고 조회 시 집계 결과(ParticipantStats)로 매번 계산한다 — 실시간, 하루 경계 없음.
// 정답률 desc → 총 풀이 시간 asc → 참가 시각 asc. 정답률 = 맞힌 수 ÷ 전체 문제 수(안 푼 문제 = 오답). rank 는 1부터 순번.
public final class LeagueRanking {
    private LeagueRanking() {
    }

    public record ParticipantStats(String memberId, String nickname, Instant joinedAt, long correct, long solved,
                                   long totalElapsedMs) {
    }

    public record Entry(int rank, String memberId, String nickname, double accuracy, long correct, long solved, int total,
                        long totalElapsedMs) {
    }

    public static List<Entry> rank(List<ParticipantStats> stats, int totalQuizzes) {
        List<ParticipantStats> sorted = new ArrayList<>(stats);
        sorted.sort(Comparator
                .comparingDouble((ParticipantStats s) -> accuracy(s.correct(), totalQuizzes)).reversed()
                .thenComparingLong(ParticipantStats::totalElapsedMs)
                .thenComparing(ParticipantStats::joinedAt));
        List<Entry> entries = new ArrayList<>(sorted.size());
        for (int i = 0; i < sorted.size(); i++) {
            ParticipantStats s = sorted.get(i);
            entries.add(new Entry(i + 1, s.memberId(), s.nickname(), accuracy(s.correct(), totalQuizzes), s.correct(),
                    s.solved(), totalQuizzes, s.totalElapsedMs()));
        }
        return entries;
    }

    // 전체 문제 수 0(폴더 문항 전부 삭제)이면 0.0 — 응답 accuracy 는 항상 0..1 의 수.
    static double accuracy(long correct, int totalQuizzes) {
        return totalQuizzes == 0 ? 0.0 : correct / (double) totalQuizzes;
    }

    // 우승자 = 1위. 참가자가 없으면 없음. (종료 후에만 노출하는 건 조회 서비스 책임)
    public static Optional<Entry> winner(List<Entry> ranked) {
        return ranked.stream().findFirst();
    }

    // 목록·상세의 "내 위치": myAccuracy = 내 정답률(미참가 null), myTopPercent = ceil(rank×100/n), 참가자 2명 미만·미참가 null.
    public record MyPosition(Double myAccuracy, Integer myTopPercent) {
        public static final MyPosition NONE = new MyPosition(null, null);
    }

    public static MyPosition position(List<Entry> ranked, String memberId) {
        for (Entry e : ranked) {
            if (e.memberId().equals(memberId)) {
                return new MyPosition(e.accuracy(), topPercent(e.rank(), ranked.size()));
            }
        }
        return MyPosition.NONE;
    }

    // 상위 % = ceil(rank × 100 / n), 최소 1. n < 2 면 비교가 성립하지 않아 null.
    public static Integer topPercent(int rank, int n) {
        if (n < 2) {
            return null;
        }
        int percent = (int) Math.ceil(rank * 100.0 / n);
        return Math.max(1, percent);
    }
}
