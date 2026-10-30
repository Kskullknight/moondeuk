package kr.moondeuk.api.review.summary.application.dto;

import java.util.List;

// 홈 요약(DEV-421): 오늘 완료/전체, 주간(월~일) 수행 여부·요일별 풀이 수(DEV-665), 연속 복습 일수
public record ReviewSummary(int completedToday, int totalToday, List<Boolean> week, List<Integer> weekCounts,
                            int streakDays) {
}
