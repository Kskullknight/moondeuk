package kr.moondeuk.api.league.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import kr.moondeuk.api.league.domain.LeagueRanking.Entry;
import kr.moondeuk.api.league.domain.LeagueRanking.ParticipantStats;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

// 순위(리그 v2) = 정답률 desc → 총 풀이 시간 asc → 참가 시각 asc. 정답률 = 맞힌 수 ÷ 전체 문제 수(안 푼 문제 = 오답). 실시간.
class LeagueRankingTest {

    static final Instant T0 = Instant.parse("2026-10-26T00:00:00Z");
    static final int TOTAL = 10;

    private static ParticipantStats stats(String member, long correct, long solved, long elapsedMs, int joinOrder) {
        return new ParticipantStats(member, "닉-" + member, T0.plusSeconds(joinOrder), correct, solved, elapsedMs);
    }

    @Nested
    class 정렬 {
        @Test
        void 정답률_내림차순_동률은_총_시간_빠른_쪽_그다음_참가순() {
            // given — 8/10 · 6/10(느림) · 6/10(빠름) · 6/10(빠름, 늦게 참가) · 0/10
            List<ParticipantStats> stats = List.of(
                    stats("zero", 0, 0, 0, 0),
                    stats("slow60", 6, 10, 90_000, 1),
                    stats("fastLate60", 6, 10, 30_000, 4),
                    stats("fastEarly60", 6, 10, 30_000, 2),
                    stats("top80", 8, 10, 500_000, 3));

            // when
            List<Entry> ranked = LeagueRanking.rank(stats, TOTAL);

            // then
            assertThat(ranked).extracting(Entry::memberId)
                    .containsExactly("top80", "fastEarly60", "fastLate60", "slow60", "zero");
            assertThat(ranked).extracting(Entry::rank).containsExactly(1, 2, 3, 4, 5);
        }

        @Test
        void 정답률은_맞힌_수_나누기_전체_문제_수이고_안_푼_문제는_오답이다() {
            // given — 3문제 맞히고 2문제만 풀었어도 분모는 전체 10
            List<Entry> ranked = LeagueRanking.rank(List.of(stats("me", 3, 5, 12_000, 0)), TOTAL);

            // when & then
            Entry me = ranked.get(0);
            assertThat(me.accuracy()).isEqualTo(0.3);
            assertThat(me.correct()).isEqualTo(3);
            assertThat(me.solved()).isEqualTo(5);
            assertThat(me.total()).isEqualTo(TOTAL);
            assertThat(me.totalElapsedMs()).isEqualTo(12_000);
            assertThat(me.nickname()).isEqualTo("닉-me");
        }

        @Test
        void 전체_문제_수가_0이면_정답률_0() {
            // given — 운영진이 폴더 문항을 모두 지운 극단
            List<Entry> ranked = LeagueRanking.rank(List.of(stats("a", 0, 0, 0, 0)), 0);

            // when & then
            assertThat(ranked.get(0).accuracy()).isEqualTo(0.0);
            assertThat(ranked.get(0).total()).isZero();
        }

        @Test
        void 참가자가_없으면_빈_순위() {
            // when & then
            assertThat(LeagueRanking.rank(List.of(), TOTAL)).isEmpty();
        }
    }

    @Nested
    class 우승자 {
        @Test
        void 우승자는_1위() {
            // given
            List<Entry> ranked = LeagueRanking.rank(List.of(stats("a", 2, 2, 1_000, 0), stats("b", 2, 2, 500, 1)), TOTAL);

            // when & then — 같은 정답률이면 빠른 b
            assertThat(LeagueRanking.winner(ranked)).map(Entry::memberId).contains("b");
        }

        @Test
        void 참가자_없으면_우승자_없음() {
            // when & then
            assertThat(LeagueRanking.winner(List.of())).isEmpty();
        }
    }

    @Nested
    class 내_위치 {
        @Test
        void 상위_퍼센트는_ceil_rank_곱_100_나누기_n_이고_최소_1() {
            // when & then
            assertThat(LeagueRanking.topPercent(1, 38)).isEqualTo(3);
            assertThat(LeagueRanking.topPercent(5, 9)).isEqualTo(56);
            assertThat(LeagueRanking.topPercent(2, 2)).isEqualTo(100);
            assertThat(LeagueRanking.topPercent(1, 200)).isEqualTo(1);
        }

        @Test
        void 참가자가_2명_미만이면_상위_퍼센트는_null() {
            // when & then
            assertThat(LeagueRanking.topPercent(1, 1)).isNull();
            assertThat(LeagueRanking.topPercent(1, 0)).isNull();
        }

        @Test
        void 내_위치는_전체_참가자_중_내_순번으로_계산한다() {
            // given — a 1.0 · me 0.5 · b 0.2 → 3명 중 2위
            List<Entry> ranked = LeagueRanking.rank(List.of(
                    stats("a", 10, 10, 1, 0), stats("b", 2, 10, 1, 1), stats("me", 5, 7, 1, 2)), TOTAL);

            // when
            LeagueRanking.MyPosition mine = LeagueRanking.position(ranked, "me");

            // then
            assertThat(mine.myAccuracy()).isEqualTo(0.5);
            assertThat(mine.myTopPercent()).isEqualTo(67); // ceil(2 * 100 / 3)
        }

        @Test
        void 미참가면_내_값은_null() {
            // given
            List<Entry> ranked = LeagueRanking.rank(List.of(stats("a", 2, 2, 1, 0), stats("b", 1, 1, 1, 1)), TOTAL);

            // when
            LeagueRanking.MyPosition absent = LeagueRanking.position(ranked, "ghost");

            // then
            assertThat(absent).isEqualTo(LeagueRanking.MyPosition.NONE);
            assertThat(absent.myAccuracy()).isNull();
            assertThat(absent.myTopPercent()).isNull();
        }

        @Test
        void 나_혼자면_정답률은_있고_상위_퍼센트는_null() {
            // given
            List<Entry> ranked = LeagueRanking.rank(List.of(stats("me", 0, 0, 0, 0)), TOTAL);

            // when
            LeagueRanking.MyPosition mine = LeagueRanking.position(ranked, "me");

            // then
            assertThat(mine.myAccuracy()).isEqualTo(0.0);
            assertThat(mine.myTopPercent()).isNull();
        }
    }
}
