package kr.moondeuk.api.review.reviewcard.application;

import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCardState;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewCardServiceTest {

    @Test
    void 폴더의_모든_퀴즈마다_생성_즉시_due인_복습카드를_만든다() {
        // given
        FakeReviewCardRepository repo = new FakeReviewCardRepository();
        ReviewCardService service = new ReviewCardService(repo);
        Instant now = Instant.parse("2026-07-22T00:00:00Z");
        QuizFolder folder = QuizFolder.create("owner-1", SourceType.NOTION, "src-1", "폴더",
                List.of(new QuizCommand("질문1", "정답1", java.util.List.of("정답1", "정답1-b2", "정답1-b3", "정답1-b4")), new QuizCommand("질문2", "정답2", java.util.List.of("정답2", "정답2-b2", "정답2-b3", "정답2-b4")))).folder();

        // when
        List<String> quizIds = folder.getQuizzes().stream().map(Quiz::getId).toList();
        service.initializeCards(quizIds, now);

        // then — 퀴즈 수만큼, 각 quizId로, LEARNING·due=now 카드가 생성된다
        assertThat(repo.saved).hasSize(2);
        assertThat(repo.saved).extracting(ReviewCard::getQuizId)
                .containsExactlyInAnyOrderElementsOf(quizIds);
        assertThat(repo.saved).allSatisfy(card -> {
            assertThat(card.getDueAt()).isEqualTo(now);
            assertThat(card.getState()).isEqualTo(ReviewCardState.LEARNING);
        });
    }

    static class FakeReviewCardRepository implements ReviewCardRepository {
        final List<ReviewCard> saved = new ArrayList<>();

        @Override
        public ReviewCard save(ReviewCard card) {
            saved.add(card);
            return card;
        }

        @Override
        public boolean saveIfDueUnchanged(ReviewCard card, Instant expectedDueAt) {
            boolean matches = findByQuizId(card.getQuizId())
                    .map(c -> c.getDueAt().equals(expectedDueAt))
                    .orElse(false);
            if (matches) {
                saved.add(card);
            }
            return matches;
        }

        @Override
        public Optional<ReviewCard> findByQuizId(String quizId) {
            return saved.stream().filter(c -> c.getQuizId().equals(quizId)).findFirst();
        }

        @Override
        public List<ReviewCard> findAllByQuizIds(List<String> quizIds) {
            return saved.stream().filter(c -> quizIds.contains(c.getQuizId())).toList();
        }
    }
}
