package kr.moondeuk.api.review.reviewcard.repository;

import kr.moondeuk.api.review.quiz.domain.SourceType;

import java.time.Instant;
import java.util.List;

// "오늘·내일 풀 문제" 한 건: 복습 카드(due)와 그 퀴즈 내용(질문·정답·출처)의 조인 결과.
// source* 는 V18 이전 퀴즈면 null(DEV-373).
// choices·gradedCount 는 복습 2단계 전환(DEV-412)용 — 앱이 정답(GOOD) 2회 미만 카드를 객관식으로 낸다(DEV-482).
public record TodayReviewRow(String quizId, String question, String answer, Instant dueAt,
                             String sourceName, SourceType sourceType, boolean example,
                             List<String> choices, long gradedCount) {

    // JPQL 투영용 — 컬렉션(choices)·집계(gradedCount)는 생성자 표현식에 실을 수 없어
    // 기본값으로 두고 TodayReviewReaderImpl 이 배치 조회로 채운다.
    public TodayReviewRow(String quizId, String question, String answer, Instant dueAt,
                          String sourceName, SourceType sourceType, boolean example) {
        this(quizId, question, answer, dueAt, sourceName, sourceType, example, List.of(), 0L);
    }

    TodayReviewRow withDetails(List<String> choices, long gradedCount) {
        return new TodayReviewRow(quizId, question, answer, dueAt, sourceName, sourceType, example,
                choices, gradedCount);
    }
}
