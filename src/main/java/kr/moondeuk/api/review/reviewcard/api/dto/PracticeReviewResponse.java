package kr.moondeuk.api.review.reviewcard.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.reviewcard.application.dto.TodayReviewQuiz;

import java.time.Instant;
import java.util.List;

@Schema(description = "반복 모드 연습 큐 — due 와 무관한 활성 복습 카드 전부(무작위 순서, limit 상한)")
public record PracticeReviewResponse(List<Quiz> quizzes) {

    // 필드는 GET /api/reviews/today 의 Quiz 와 동일 — 앱이 같은 파서·같은 2단계(객관식/회상) 판정을 재사용한다.
    // dueAt 은 참고용(이 큐는 due 를 보지 않는다). 이 큐의 풀이는 서버에 채점을 보내지 않는다(FSRS 미반영).
    public record Quiz(String quizId, String question, String answer, Instant dueAt,
                       String sourceName, SourceType sourceType, boolean example,
                       List<String> choices, long gradedCount) {
    }

    public static PracticeReviewResponse from(List<TodayReviewQuiz> quizzes) {
        return new PracticeReviewResponse(quizzes.stream()
                .map(q -> new Quiz(q.quizId(), q.question(), q.answer(), q.dueAt(),
                        q.sourceName(), q.sourceType(), q.example(), q.choices(), q.gradedCount()))
                .toList());
    }
}
