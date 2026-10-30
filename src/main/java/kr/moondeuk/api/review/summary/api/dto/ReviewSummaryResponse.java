package kr.moondeuk.api.review.summary.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.review.summary.application.dto.ReviewSummary;

import java.util.List;

// 홈 요약(DEV-421) 응답 — 티켓 계약 그대로: today{completed,total}, week[월~일], weekCounts[월~일](DEV-665), streakDays
public record ReviewSummaryResponse(
        Today today,
        @Schema(description = "이번 주(월~일, KST) 일별 복습 수행 여부") List<Boolean> week,
        @Schema(description = "이번 주(월~일, KST) 일별 풀이 수 — 복습 채점·회독 풀이 모두, 같은 퀴즈 재풀이도 1회씩."
                + " 아직 안 온 요일은 0. week[i] == (weekCounts[i] > 0)") List<Integer> weekCounts,
        @Schema(description = "연속 복습 일수 — 오늘 미복습이면 어제까지의 연속을 유지") int streakDays) {

    public record Today(
            @Schema(description = "오늘(KST) 채점 완료한 카드 수") int completed,
            @Schema(description = "오늘 풀어야 할 카드 수(연체 포함, 완료분 포함)") int total) {
    }

    public static ReviewSummaryResponse from(ReviewSummary summary) {
        return new ReviewSummaryResponse(
                new Today(summary.completedToday(), summary.totalToday()),
                summary.week(), summary.weekCounts(), summary.streakDays());
    }
}
