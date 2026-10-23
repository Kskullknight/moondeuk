package kr.moondeuk.api.review.summary.application;

import kr.moondeuk.api.review.summary.application.dto.ReviewSummary;
import kr.moondeuk.api.review.summary.repository.ReviewSummaryReader;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

// 홈 요약(DEV-421): 오늘 완료/전체 카운트, 주간(월~일) 수행 여부·요일별 풀이 수(DEV-665), 연속 복습 일수.
// 오늘 경계는 KST 자정 — today 큐(모레 0시, 오프라인 프리페치용)와 달리 "오늘" 문구 그대로
// 오늘 due 만 센다. 전체 = due ∪ 오늘 채점(채점하면 due 가 미래로 밀려 due 집합에서 빠지므로 합집합).
// 스트릭은 채점 기록이 있는 날만 잇는다 — due 0개였던 날의 유지는 과거 due 를 복원할 수 없어
// 스냅샷 도입 전까지 지원하지 않는다(티켓 정책 참고).
@Service
public class ReviewSummaryService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    // 스트릭 소급 상한 — 주간(이번 주 월요일)도 같은 조회로 커버한다. 이보다 긴 스트릭은 상한에서 멈춘다.
    private static final int HISTORY_DAYS = 366;

    private final ReviewSummaryReader reviewSummaryReader;
    private final Clock clock;

    public ReviewSummaryService(ReviewSummaryReader reviewSummaryReader, Clock clock) {
        this.reviewSummaryReader = reviewSummaryReader;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public ReviewSummary summary(String memberId) {
        LocalDate today = LocalDate.ofInstant(clock.instant(), KST);
        Instant todayStart = today.atStartOfDay(KST).toInstant();
        Instant tomorrowStart = today.plusDays(1).atStartOfDay(KST).toInstant();

        Set<String> reviewedToday = new HashSet<>(reviewSummaryReader.reviewedQuizIds(memberId, todayStart));
        Set<String> total = new HashSet<>(reviewSummaryReader.dueQuizIds(memberId, tomorrowStart));
        total.addAll(reviewedToday);

        Instant historyStart = today.minusDays(HISTORY_DAYS).atStartOfDay(KST).toInstant();
        // 채점 기록 행 수 = 풀이 수 — 복습 채점·회독 풀이 모두, 같은 퀴즈 재풀이도 1회씩(DEV-665)
        Map<LocalDate, Long> countsByDate = reviewSummaryReader.reviewedAt(memberId, historyStart).stream()
                .collect(Collectors.groupingBy(at -> LocalDate.ofInstant(at, KST), Collectors.counting()));
        List<Integer> weekCounts = weekCounts(today, countsByDate);

        return new ReviewSummary(reviewedToday.size(), total.size(),
                weekCounts.stream().map(count -> count > 0).toList(), weekCounts,
                streakDays(today, countsByDate.keySet()));
    }

    private List<Integer> weekCounts(LocalDate today, Map<LocalDate, Long> countsByDate) {
        LocalDate monday = today.with(DayOfWeek.MONDAY);
        return IntStream.range(0, 7)
                .mapToObj(i -> countsByDate.getOrDefault(monday.plusDays(i), 0L).intValue())
                .toList();
    }

    // 오늘 포함 소급, 하루라도 비면 리셋. 단 오늘은 아직 진행 중이므로
    // 오늘 기록이 없어도 어제까지의 연속을 유지한다(어제부터 소급).
    private int streakDays(LocalDate today, Set<LocalDate> reviewedDates) {
        LocalDate anchor = reviewedDates.contains(today) ? today : today.minusDays(1);
        int streak = 0;
        while (reviewedDates.contains(anchor.minusDays(streak))) {
            streak++;
        }
        return streak;
    }
}
