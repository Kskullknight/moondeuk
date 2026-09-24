package kr.moondeuk.api.review.reviewcard.application;

import kr.moondeuk.api.review.reviewlog.domain.Grade;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewlog.domain.ReviewLog;
import kr.moondeuk.api.review.reviewcard.domain.ReviewScheduler;
import kr.moondeuk.api.review.reviewcard.exception.ReviewCardAccessDeniedException;
import kr.moondeuk.api.review.reviewcard.exception.ReviewCardAlreadyReviewedException;
import kr.moondeuk.api.review.reviewcard.exception.ReviewCardNotActiveException;
import kr.moondeuk.api.review.reviewcard.exception.ReviewCardNotFoundException;
import kr.moondeuk.api.push.application.PushRescheduler;
import kr.moondeuk.api.review.reviewcard.repository.QuizReviewAccess;
import kr.moondeuk.api.review.reviewcard.repository.QuizReviewAccessReader;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import kr.moondeuk.api.review.reviewlog.repository.ReviewLogRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

// 문제풀이 완료(피처 2): 카드를 FSRS로 갱신하고 복습 로그를 남긴다 — 둘은 한 트랜잭션.
// due가 미래인 카드는 이미 채점된 것이므로 재채점을 거부한다(DEV-253) — 낡은 클라이언트
// 큐에서 온 중복 채점이 FSRS 기록을 오염시키는 것을 막는다. 날 단위 스케줄러(ADR 0013)
// 전제이며, 단기 학습 스텝 도입 시 이 기준은 재검토가 필요하다.
@Service
public class ReviewCompletionService {

    private final QuizReviewAccessReader accessReader;
    private final ReviewCardRepository reviewCardRepository;
    private final ReviewLogRepository reviewLogRepository;
    private final ReviewScheduler reviewScheduler;
    private final PushRescheduler pushRescheduler;

    public ReviewCompletionService(QuizReviewAccessReader accessReader,
                                   ReviewCardRepository reviewCardRepository,
                                   ReviewLogRepository reviewLogRepository,
                                   ReviewScheduler reviewScheduler,
                                   PushRescheduler pushRescheduler) {
        this.accessReader = accessReader;
        this.reviewCardRepository = reviewCardRepository;
        this.reviewLogRepository = reviewLogRepository;
        this.reviewScheduler = reviewScheduler;
        this.pushRescheduler = pushRescheduler;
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
        if (card.getDueAt().isAfter(now)) {
            throw new ReviewCardAlreadyReviewedException(quizId);                 // 409
        }
        Instant dueBefore = card.getDueAt();

        ReviewCard updated = reviewScheduler.review(card, grade, now);
        // 조건부 갱신(DEV-536): 위 due 검사는 읽기라 동시 요청을 못 거른다 — due 가 읽은 값
        // 그대로일 때만 쓰고, 놓쳤으면 다른 요청이 먼저 채점한 것이므로 409 로 거른다.
        if (!reviewCardRepository.saveIfDueUnchanged(updated, dueBefore)) {
            throw new ReviewCardAlreadyReviewedException(quizId);                 // 409
        }
        reviewLogRepository.save(ReviewLog.of(quizId, grade, dueBefore, now));
        pushRescheduler.reschedule(memberId); // 다음 due 발사 예약 갱신 (DEV-528, 실패 삼킴)
    }
}
