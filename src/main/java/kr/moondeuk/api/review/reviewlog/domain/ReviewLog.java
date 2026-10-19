package kr.moondeuk.api.review.reviewlog.domain;

import lombok.Getter;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

// 한 번의 문제풀이 완료 기록(불변 이력). overdueDays는 원래 due로부터 며칠 밀려 풀었는지이며,
// FSRS 계산 입력이 아니라 분석·표시용 값이다(FSRS의 elapsed_days와는 다른 개념).
// selectedChoice·source(DEV-626)는 리포트용이며 null 허용 — 기존 행과 보내지 않는 클라이언트는 null.
@Getter
public class ReviewLog {

    String id;
    String quizId;
    Grade grade;
    int overdueDays;
    Instant reviewedAt;
    // 고른 보기 원문. null = 모르겠어요 또는 미전송.
    String selectedChoice;
    // 푼 곳(잠금화면·앱). null = 미전송.
    ReviewSource source;

    ReviewLog(String id, String quizId, Grade grade, int overdueDays, Instant reviewedAt,
              String selectedChoice, ReviewSource source) {
        this.id = id;
        this.quizId = quizId;
        this.grade = grade;
        this.overdueDays = overdueDays;
        this.reviewedAt = reviewedAt;
        this.selectedChoice = selectedChoice;
        this.source = source;
    }

    // dueAtBefore = 이 채점 직전 카드의 due(원래 풀어야 했던 시각). 이르게 풀면 overdueDays=0.
    public static ReviewLog of(String quizId, Grade grade, Instant dueAtBefore, Instant reviewedAt) {
        return of(quizId, grade, dueAtBefore, reviewedAt, null, null);
    }

    public static ReviewLog of(String quizId, Grade grade, Instant dueAtBefore, Instant reviewedAt,
                               String selectedChoice, ReviewSource source) {
        long days = Duration.between(dueAtBefore, reviewedAt).toDays();
        int overdueDays = (int) Math.max(0, days);
        return new ReviewLog(UUID.randomUUID().toString(), quizId, grade, overdueDays, reviewedAt,
                selectedChoice, source);
    }

    public static ReviewLog reconstitute(String id, String quizId, Grade grade,
                                         int overdueDays, Instant reviewedAt) {
        return reconstitute(id, quizId, grade, overdueDays, reviewedAt, null, null);
    }

    public static ReviewLog reconstitute(String id, String quizId, Grade grade, int overdueDays,
                                         Instant reviewedAt, String selectedChoice, ReviewSource source) {
        return new ReviewLog(id, quizId, grade, overdueDays, reviewedAt, selectedChoice, source);
    }
}
