package kr.moondeuk.api.review.application;

import kr.moondeuk.api.review.domain.Quiz;
import kr.moondeuk.api.review.domain.QuizFolder;
import kr.moondeuk.api.review.domain.ReviewCard;
import kr.moondeuk.api.review.repository.ReviewCardRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;

@Service
public class ReviewCardService {

    private final ReviewCardRepository reviewCardRepository;

    public ReviewCardService(ReviewCardRepository reviewCardRepository) {
        this.reviewCardRepository = reviewCardRepository;
    }

    // 퀴즈 생성 시 각 퀴즈마다 복습 카드를 만든다(피처 1). 카드는 생성 즉시 due(오늘부터 복습 대상).
    public void initializeCards(QuizFolder folder, Instant now) {
        for (Quiz quiz : folder.getQuizzes()) {
            reviewCardRepository.save(ReviewCard.createFor(quiz.getId(), now));
        }
    }
}
