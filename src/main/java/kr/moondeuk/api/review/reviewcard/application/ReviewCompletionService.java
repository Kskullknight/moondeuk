package kr.moondeuk.api.review.reviewcard.application;

import kr.moondeuk.api.review.reviewlog.domain.Grade;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewlog.domain.ReviewLog;
import kr.moondeuk.api.review.reviewcard.domain.ReviewScheduler;
import kr.moondeuk.api.review.reviewcard.exception.ReviewCardAccessDeniedException;
import kr.moondeuk.api.review.reviewcard.exception.ReviewCardNotActiveException;
import kr.moondeuk.api.review.reviewcard.exception.ReviewCardNotFoundException;
import kr.moondeuk.api.review.reviewcard.repository.QuizReviewAccess;
import kr.moondeuk.api.review.reviewcard.repository.QuizReviewAccessReader;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import kr.moondeuk.api.review.reviewlog.repository.ReviewLogRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

// 문제풀이 완료(피처 2): 카드를 FSRS로 갱신하고 복습 로그를 남긴다 — 둘은 한 트랜잭션.
// due 도래 여부와 무관하게 채점을 허용한다(내일 카드를 오늘 미리 풀 수 있음).
@Service
public class ReviewCompletionService {

    private final QuizReviewAccessReader accessReader;
    private final ReviewCardRepository reviewCardRepository;
    private final ReviewLogRepository reviewLogRepository;
    private final ReviewScheduler reviewScheduler;

    public ReviewCompletionService(QuizReviewAccessReader accessReader,
                                   ReviewCardRepository reviewCardRepository,
                                   ReviewLogRepository reviewLogRepository,
                                   ReviewScheduler reviewScheduler) {
        this.accessReader = accessReader;
        this.reviewCardRepository = reviewCardRepository;
        this.reviewLogRepository = reviewLogRepository;
        this.reviewScheduler = reviewScheduler;
    }

    @Transactional
    public void complete(String memberId, String quizId, Grade grade) {
        QuizReviewAccess access = accessReader.findByQuizId(quizId)
                .orElseThrow(() -> new ReviewCardNotFoundException(quizId));     // 404
        if (!access.ownedBy(memberId)) {
            throw new ReviewCardAccessDeniedException(quizId);                    // 403
        }
        if (!access.available()) {
            throw new ReviewCardNotActiveException(quizId);                       // 409
        }

        ReviewCard card = reviewCardRepository.findByQuizId(quizId)
                .orElseThrow(() -> new ReviewCardNotFoundException(quizId));      // 404 (방어적)

        Instant now = Instant.now();
        Instant dueBefore = card.getDueAt();

        ReviewCard updated = reviewScheduler.review(card, grade, now);
        reviewCardRepository.save(updated);
        reviewLogRepository.save(ReviewLog.of(quizId, grade, dueBefore, now));
    }
}
