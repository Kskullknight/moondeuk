package kr.moondeuk.api.review.reviewcard.repository;

import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Repository
public class TodayReviewReaderImpl implements TodayReviewReader {

    private final ReviewCardJpaRepository jpa;

    public TodayReviewReaderImpl(ReviewCardJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public List<TodayReviewRow> findDueBefore(String memberId, Instant endExclusive) {
        return enrich(jpa.findDueBefore(memberId, endExclusive));
    }

    @Override
    public List<TodayReviewRow> findDueInFolders(String memberId, List<String> folderIds, Instant nowInclusive) {
        return enrich(jpa.findDueInFolders(memberId, folderIds, nowInclusive));
    }

    @Override
    public List<String> findActiveQuizIds(String memberId) {
        return jpa.findActiveQuizIds(memberId);
    }

    @Override
    public List<TodayReviewRow> findActiveByQuizIds(String memberId, Collection<String> quizIds) {
        if (quizIds.isEmpty()) {
            return List.of();
        }
        return enrich(jpa.findActiveByQuizIds(memberId, quizIds));
    }

    // 보기 목록·누적 정답 횟수를 배치 조회 2번으로 채운다(DEV-412) —
    // JPQL 생성자 투영은 컬렉션·집계를 못 실으므로 여기서 합친다. 카드당 조회(N+1) 금지.
    private List<TodayReviewRow> enrich(List<TodayReviewRow> rows) {
        if (rows.isEmpty()) {
            return rows;
        }
        List<String> quizIds = rows.stream().map(TodayReviewRow::quizId).toList();
        Map<String, List<String>> choicesByQuiz = jpa.findChoicesByQuizIds(quizIds).stream()
                .collect(Collectors.groupingBy(QuizChoiceRow::quizId,
                        Collectors.mapping(QuizChoiceRow::choice, Collectors.toList())));
        Map<String, Long> gradedByQuiz = jpa.countGradedByQuizIds(quizIds).stream()
                .collect(Collectors.toMap(QuizGradedCountRow::quizId, QuizGradedCountRow::gradedCount));
        return rows.stream()
                .map(row -> row.withDetails(
                        choicesByQuiz.getOrDefault(row.quizId(), List.of()),
                        gradedByQuiz.getOrDefault(row.quizId(), 0L)))
                .toList();
    }
}
