package kr.moondeuk.api.review.summary.application;

import kr.moondeuk.api.review.summary.application.dto.ReviewSummary;
import kr.moondeuk.api.review.summary.repository.ReviewSummaryReader;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// 홈 요약(DEV-421): 오늘 완료/전체는 due ∪ 오늘 채점의 합집합(채점하면 due 집합에서 빠지므로),
// 주간·스트릭은 KST 날짜 경계 기준. 스트릭은 오늘 미복습이어도 어제까지의 연속을 유지한다
// (오늘이 아직 안 끝났으므로 0으로 리셋하지 않는다).
class ReviewSummaryServiceTest {

    static final ZoneId KST = ZoneId.of("Asia/Seoul");

    // 2026-08-11(화) 12:00 KST
    static final Instant NOW = Instant.parse("2026-08-11T03:00:00Z");
    static final Instant TODAY_START = Instant.parse("2026-08-10T15:00:00Z"); // 8/11 0시 KST
    static final Instant TOMORROW_START = Instant.parse("2026-08-11T15:00:00Z"); // 8/12 0시 KST

    StubReader reader = new StubReader();
    ReviewSummaryService service = new ReviewSummaryService(reader, Clock.fixed(NOW, KST));

    @Test
    void 오늘_전체는_due와_오늘_채점의_합집합이고_완료는_오늘_채점_수다() {
        // given — q4는 채점돼서 due에서 빠진 카드(일반 경우), q2는 채점 후 재스케줄이 아직 오늘 안이라 due에 남은 카드
        reader.dueQuizIds = List.of("q1", "q2", "q3");
        reader.reviewedQuizIds = List.of("q2", "q4");

        // when
        ReviewSummary summary = service.summary("member-1");

        // then — 전체 = |{q1,q2,q3} ∪ {q2,q4}| = 4, 완료 = 2
        assertThat(summary.completedToday()).isEqualTo(2);
        assertThat(summary.totalToday()).isEqualTo(4);
    }

    @Test
    void 오늘_경계는_KST_자정이다() {
        // when
        service.summary("member-1");

        // then — due 상한 = 내일 0시(KST), 오늘 채점 하한 = 오늘 0시(KST)
        assertThat(reader.dueEnd).isEqualTo(TOMORROW_START);
        assertThat(reader.reviewedQuizIdsSince).isEqualTo(TODAY_START);
    }

    @Test
    void 주간은_월요일_시작_KST_날짜_기준_불리언_7개다() {
        // given — 월 23:59 KST(UTC로는 월 14:59)와 화 00:01 KST(UTC로는 월 15:01): UTC 날짜가 아닌 KST 날짜로 갈라야 한다
        reader.reviewedAt = List.of(
                Instant.parse("2026-08-10T14:59:00Z"), // 월 23:59 KST
                Instant.parse("2026-08-10T15:01:00Z")  // 화 00:01 KST
        );

        // when
        ReviewSummary summary = service.summary("member-1");

        // then
        assertThat(summary.week()).containsExactly(true, true, false, false, false, false, false);
    }

    @Test
    void 요일별_풀이_수는_그날_채점_기록_수이고_같은_퀴즈_재풀이도_센다() {
        // given — 월 KST 3회(같은 퀴즈 재풀이 포함 — 시각만 받으므로 행 수가 곧 풀이 수), 화(오늘) 1회, 지난주 일요일 1회
        reader.reviewedAt = List.of(
                Instant.parse("2026-08-09T15:00:00Z"), // 월 00:00 KST
                Instant.parse("2026-08-10T03:00:00Z"), // 월 12:00 KST
                Instant.parse("2026-08-10T14:59:00Z"), // 월 23:59 KST
                Instant.parse("2026-08-10T15:01:00Z"), // 화 00:01 KST
                Instant.parse("2026-08-09T14:59:00Z")  // 지난주 일 23:59 KST — 이번 주 아님
        );

        // when
        ReviewSummary summary = service.summary("member-1");

        // then — 아직 안 온 수~일은 0
        assertThat(summary.weekCounts()).containsExactly(3, 1, 0, 0, 0, 0, 0);
    }

    @Test
    void 주간_수행_여부는_요일별_풀이_수가_0보다_큰지와_같다() {
        // given
        reader.reviewedAt = List.of(
                Instant.parse("2026-08-10T03:00:00Z"), // 월
                Instant.parse("2026-08-10T04:00:00Z"), // 월
                Instant.parse("2026-08-11T01:00:00Z")  // 화(오늘)
        );

        // when
        ReviewSummary summary = service.summary("member-1");

        // then
        for (int i = 0; i < 7; i++) {
            assertThat(summary.week().get(i)).isEqualTo(summary.weekCounts().get(i) > 0);
        }
    }

    @Test
    void 스트릭은_오늘부터_소급해_연속_일수를_센다() {
        // given — 일·월·화(오늘) 연속
        reader.reviewedAt = List.of(
                Instant.parse("2026-08-11T01:00:00Z"), // 화(오늘)
                Instant.parse("2026-08-10T03:00:00Z"), // 월
                Instant.parse("2026-08-09T03:00:00Z")  // 일
        );

        // when & then
        assertThat(service.summary("member-1").streakDays()).isEqualTo(3);
    }

    @Test
    void 하루라도_비면_그_이전은_스트릭에_포함하지_않는다() {
        // given — 오늘(화)과 일요일만 복습, 월요일 공백
        reader.reviewedAt = List.of(
                Instant.parse("2026-08-11T01:00:00Z"), // 화(오늘)
                Instant.parse("2026-08-09T03:00:00Z")  // 일
        );

        // when & then
        assertThat(service.summary("member-1").streakDays()).isEqualTo(1);
    }

    @Test
    void 오늘_아직_복습하지_않았으면_어제까지의_스트릭을_유지한다() {
        // given — 일·월 연속, 오늘(화)은 아직
        reader.reviewedAt = List.of(
                Instant.parse("2026-08-10T03:00:00Z"), // 월
                Instant.parse("2026-08-09T03:00:00Z")  // 일
        );

        // when & then
        assertThat(service.summary("member-1").streakDays()).isEqualTo(2);
    }

    @Test
    void 기록이_없으면_모두_0이다() {
        // when
        ReviewSummary summary = service.summary("member-1");

        // then
        assertThat(summary.completedToday()).isZero();
        assertThat(summary.totalToday()).isZero();
        assertThat(summary.week()).containsExactly(false, false, false, false, false, false, false);
        assertThat(summary.weekCounts()).containsExactly(0, 0, 0, 0, 0, 0, 0);
        assertThat(summary.streakDays()).isZero();
    }

    @Test
    void 채점_시각_조회는_1년_이상을_소급한다() {
        // when
        service.summary("member-1");

        // then — 주간(월요일)과 장기 스트릭을 한 번의 조회로 커버
        assertThat(reader.reviewedAtSince)
                .isBeforeOrEqualTo(Instant.parse("2025-08-10T15:00:00Z")); // 1년 전 KST 자정
    }

    static class StubReader implements ReviewSummaryReader {
        List<String> dueQuizIds = List.of();
        List<String> reviewedQuizIds = List.of();
        List<Instant> reviewedAt = List.of();

        Instant dueEnd;
        Instant reviewedQuizIdsSince;
        Instant reviewedAtSince;

        @Override
        public List<String> dueQuizIds(String memberId, Instant endExclusive) {
            this.dueEnd = endExclusive;
            return dueQuizIds;
        }

        @Override
        public List<String> reviewedQuizIds(String memberId, Instant sinceInclusive) {
            this.reviewedQuizIdsSince = sinceInclusive;
            return reviewedQuizIds;
        }

        @Override
        public List<Instant> reviewedAt(String memberId, Instant sinceInclusive) {
            this.reviewedAtSince = sinceInclusive;
            return reviewedAt;
        }
    }
}
