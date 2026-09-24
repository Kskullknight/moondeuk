package kr.moondeuk.api.review.reviewcard.application;

import kr.moondeuk.api.review.reviewlog.domain.Grade;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCardState;
import kr.moondeuk.api.review.reviewlog.domain.ReviewLog;
import kr.moondeuk.api.review.reviewcard.domain.ReviewScheduler;
import kr.moondeuk.api.review.reviewcard.exception.ReviewCardAccessDeniedException;
import kr.moondeuk.api.review.reviewcard.exception.ReviewCardNotActiveException;
import kr.moondeuk.api.review.reviewcard.exception.ReviewCardNotFoundException;
import kr.moondeuk.api.review.reviewcard.repository.QuizReviewAccess;
import kr.moondeuk.api.review.reviewcard.repository.QuizReviewAccessReader;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import kr.moondeuk.api.review.reviewlog.repository.ReviewLogRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReviewCompletionServiceTest {

    static final Instant CREATED = Instant.parse("2026-07-20T00:00:00Z");

    FakeAccessReader accessReader;
    FakeReviewCardRepository cardRepository;
    FakeReviewLogRepository logRepository;
    ReviewScheduler scheduler;
    ReviewCompletionService service;

    @BeforeEach
    void setUp() {
        accessReader = new FakeAccessReader();
        cardRepository = new FakeReviewCardRepository();
        logRepository = new FakeReviewLogRepository();
        // FSRS 계산은 여기서 관심사 밖 — 예측 가능한 갱신 카드를 돌려주는 페이크
        scheduler = (card, grade, now) -> ReviewCard.reconstitute(card.getQuizId(),
                5.0, 5.0, ReviewCardState.REVIEW, now.plus(10, ChronoUnit.DAYS), now);
        service = new ReviewCompletionService(accessReader, cardRepository, logRepository, scheduler,
                new NoopPushRescheduler());
    }

    @Test
    void 채점하면_카드가_FSRS로_갱신저장되고_복습로그가_남는다() {
        // given — 내 소유·활성 카드
        accessReader.put("quiz-1", new QuizReviewAccess("member-1", true, true, false));
        cardRepository.save(ReviewCard.createFor("quiz-1", CREATED));

        // when
        service.complete("member-1", "quiz-1", Grade.GOOD);

        // then — 카드는 다음 due로 갱신, 로그 1건 기록
        ReviewCard saved = cardRepository.findByQuizId("quiz-1").orElseThrow();
        assertThat(saved.getState()).isEqualTo(ReviewCardState.REVIEW);
        assertThat(saved.getDueAt()).isAfter(CREATED);
        assertThat(logRepository.saved).hasSize(1);
        ReviewLog log = logRepository.saved.get(0);
        assertThat(log.getQuizId()).isEqualTo("quiz-1");
        assertThat(log.getGrade()).isEqualTo(Grade.GOOD);
        assertThat(log.getOverdueDays()).isGreaterThanOrEqualTo(0);
    }

    @Test
    void 카드가_없으면_ReviewCardNotFoundException을_던진다() {
        // when & then
        assertThatThrownBy(() -> service.complete("member-1", "ghost", Grade.GOOD))
                .isInstanceOf(ReviewCardNotFoundException.class);
    }

    @Test
    void 타인의_카드면_ReviewCardAccessDeniedException을_던지고_아무것도_저장하지_않는다() {
        // given — quiz-1은 member-1 소유
        accessReader.put("quiz-1", new QuizReviewAccess("member-1", true, true, false));
        cardRepository.save(ReviewCard.createFor("quiz-1", CREATED));

        // when & then
        assertThatThrownBy(() -> service.complete("member-2", "quiz-1", Grade.GOOD))
                .isInstanceOf(ReviewCardAccessDeniedException.class);
        assertThat(logRepository.saved).isEmpty();
    }

    @Test
    void 비활성_퀴즈나_삭제된_폴더면_ReviewCardNotActiveException을_던진다() {
        // given — 퀴즈가 비활성
        accessReader.put("quiz-1", new QuizReviewAccess("member-1", false, true, false));
        cardRepository.save(ReviewCard.createFor("quiz-1", CREATED));

        // when & then
        assertThatThrownBy(() -> service.complete("member-1", "quiz-1", Grade.GOOD))
                .isInstanceOf(ReviewCardNotActiveException.class);
        assertThat(logRepository.saved).isEmpty();
    }

    static class FakeAccessReader implements QuizReviewAccessReader {
        final Map<String, QuizReviewAccess> store = new HashMap<>();

        void put(String quizId, QuizReviewAccess access) {
            store.put(quizId, access);
        }

        @Override
        public Optional<QuizReviewAccess> findByQuizId(String quizId) {
            return Optional.ofNullable(store.get(quizId));
        }
    }

    static class FakeReviewCardRepository implements ReviewCardRepository {
        final Map<String, ReviewCard> store = new HashMap<>();

        @Override
        public ReviewCard save(ReviewCard card) {
            store.put(card.getQuizId(), card);
            return card;
        }

        @Override
        public boolean saveIfDueUnchanged(ReviewCard card, Instant expectedDueAt) {
            ReviewCard current = store.get(card.getQuizId());
            if (current == null || !current.getDueAt().equals(expectedDueAt)) {
                return false;
            }
            store.put(card.getQuizId(), card);
            return true;
        }

        @Override
        public Optional<ReviewCard> findByQuizId(String quizId) {
            return Optional.ofNullable(store.get(quizId));
        }

        @Override
        public List<ReviewCard> findAllByQuizIds(List<String> quizIds) {
            return quizIds.stream().map(store::get).filter(java.util.Objects::nonNull).toList();
        }
    }

    static class FakeReviewLogRepository implements ReviewLogRepository {
        final List<ReviewLog> saved = new ArrayList<>();

        @Override
        public ReviewLog save(ReviewLog log) {
            saved.add(log);
            return log;
        }
    }

    static class NoopPushRescheduler implements kr.moondeuk.api.push.application.PushRescheduler {
        @Override public void reschedule(String memberId) { }
        @Override public void scheduleImmediate(String memberId) { }
    }
}
