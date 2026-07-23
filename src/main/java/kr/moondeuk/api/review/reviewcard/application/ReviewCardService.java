package kr.moondeuk.api.review.reviewcard.application;

import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

@Service
public class ReviewCardService {

    private final ReviewCardRepository reviewCardRepository;

    public ReviewCardService(ReviewCardRepository reviewCardRepository) {
        this.reviewCardRepository = reviewCardRepository;
    }

    // 퀴즈 생성 시 각 퀴즈마다 복습 카드를 만든다(피처 1). 카드는 생성 즉시 due(오늘부터 복습 대상).
    // quizId 목록만 받는다 — reviewcard가 quiz 도메인에 의존하지 않게 유지.
    public void initializeCards(List<String> quizIds, Instant now) {
        for (String quizId : quizIds) {
            initializeCard(quizId, now);
        }
    }

    // 퀴즈 수동 추가(FR-QUIZ-08) 등 단건 생성 연계용
    public void initializeCard(String quizId, Instant now) {
        reviewCardRepository.save(ReviewCard.createFor(quizId, now));
    }
}
