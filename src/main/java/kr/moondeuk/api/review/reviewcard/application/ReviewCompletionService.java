package kr.moondeuk.api.review.reviewcard.application;

import kr.moondeuk.api.review.reviewlog.domain.Grade;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewlog.domain.ReviewLog;
import kr.moondeuk.api.review.reviewlog.domain.ReviewSource;
import kr.moondeuk.api.review.reviewcard.domain.ReviewScheduler;
import kr.moondeuk.api.review.reviewcard.exception.ReviewCardAccessDeniedException;
import kr.moondeuk.api.review.reviewcard.exception.ReviewCardAlreadyReviewedException;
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
// due가 미래인 카드는 이미 채점된 것이므로 재채점을 거부한다(DEV-253) — 낡은 클라이언트
// 큐에서 온 중복 채점이 FSRS 기록을 오염시키는 것을 막는다. 날 단위 스케줄러(ADR 0013)
// 전제이며, 단기 학습 스텝 도입 시 이 기준은 재검토가 필요하다.
// 푸시 발사 예약 갱신(PushRescheduler.reschedule)은 여기서 부르지 않는다 — 호출자(ReviewCardController)가
// 이 트랜잭션이 커밋돼 커넥션을 반납한 뒤 이어서 부른다(DEV-609). 트랜잭션 안에서 부르면 예약 쓰기가
// 두 번째 커넥션을 요구해 풀 교착을 낸다. 다른 경로에서 complete 를 재사용할 때도 같은 순서를 지킬 것.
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
    public void complete(String memberId, String quizId, Grade grade,
                         String selectedChoice, ReviewSource source) {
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
        reviewLogRepository.save(ReviewLog.of(quizId, grade, dueBefore, logInstant(now), selectedChoice, source));
    }

    // 회독 풀이(DEV-640·641 선행): 리포트 "같은 퀴즈로 한 번 더 풀기" 경로.
    // FSRS·review_card는 건드리지 않고 review_log만 남긴다 — due가 미래여도 허용(재채점
    // 거부(DEV-253)는 FSRS 오염 방지 장치라 FSRS를 안 쓰는 이 경로엔 해당 없음).
    // dueAtBefore엔 지금 시각을 넣어 overdueDays=0으로 기록한다(회독 풀이는 연체 개념이 없다).
    @Transactional
    public void attempt(String memberId, String quizId, Grade grade,
                        String selectedChoice, ReviewSource source) {
        QuizReviewAccess access = accessReader.findByQuizId(quizId)
                .orElseThrow(() -> new ReviewCardNotFoundException(quizId));     // 404
        if (!access.ownedBy(memberId)) {
            throw new ReviewCardAccessDeniedException(quizId);                    // 403
        }
        if (!access.available()) {
            throw new ReviewCardNotActiveException(quizId);                       // 409
        }
        Instant now = logInstant(Instant.now());
        reviewLogRepository.save(ReviewLog.of(quizId, grade, now, now, selectedChoice, source));
    }

    // review_log.reviewed_at 은 timestamp(소수초 없음)라 MySQL 이 소수초를 반올림한다 —
    // 올림된 행이 회독 윈도 끝(초 절삭 completedAt)보다 미래가 되지 않게 기록 시각을 초 단위로 내림.
    private static Instant logInstant(Instant now) {
        return now.truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    }
}
