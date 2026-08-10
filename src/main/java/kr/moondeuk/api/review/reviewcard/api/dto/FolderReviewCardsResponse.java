package kr.moondeuk.api.review.reviewcard.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.reviewcard.application.dto.TodayReviewQuiz;

import java.time.Instant;
import java.util.List;

@Schema(description = "선택 폴더들의 due 도래 복습 카드 목록(due 오름차순, 연체 포함)")
public record FolderReviewCardsResponse(List<Quiz> quizzes) {

    // sourceName/sourceType: 생성 원본 소스 스냅샷(DEV-373). 출처 미기록 퀴즈(V18 이전 복수 소스 폴더)는 null.
    // example: 예시 폴더의 카드 — 클라이언트는 잠금화면 큐에서만 제외한다(DEV-394).
    // choices/gradedCount: 복습 2단계 전환 판정 입력(DEV-412) — GET /api/reviews/today 와 동일.
    public record Quiz(String quizId, String question, String answer, Instant dueAt,
                       String sourceName, SourceType sourceType, boolean example,
                       List<String> choices, long gradedCount) {
    }

    public static FolderReviewCardsResponse from(List<TodayReviewQuiz> quizzes) {
        return new FolderReviewCardsResponse(quizzes.stream()
                .map(q -> new Quiz(q.quizId(), q.question(), q.answer(), q.dueAt(),
                        q.sourceName(), q.sourceType(), q.example(), q.choices(), q.gradedCount()))
                .toList());
    }
}
