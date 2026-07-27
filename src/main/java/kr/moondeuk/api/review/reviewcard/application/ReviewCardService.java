package kr.moondeuk.api.review.reviewcard.application;

import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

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

    // 퀴즈 응답에 복습 메타(마지막 복습·다음 예정)를 붙이기 위한 조회.
    // 카드가 없는 quizId는 결과 맵에 없다 — 호출부에서 "복습 전"으로 다룬다.
    public Map<String, ReviewCard> findCards(List<String> quizIds) {
        return reviewCardRepository.findAllByQuizIds(quizIds).stream()
                .collect(Collectors.toMap(ReviewCard::getQuizId, Function.identity()));
    }

    public Optional<ReviewCard> findCard(String quizId) {
        return reviewCardRepository.findByQuizId(quizId);
    }
}
