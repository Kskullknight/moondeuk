package kr.moondeuk.api.review.reviewcard.application;

import kr.moondeuk.api.review.reviewcard.application.dto.TodayReviewQuiz;
import kr.moondeuk.api.review.reviewcard.repository.TodayReviewReader;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

// 피처 3: 오늘·내일 풀어야 하는 복습 카드를 조회한다.
// "오늘/내일"은 KST(Asia/Seoul) 자정 경계로 판정하며, 연체(과거 due) 카드는 제외한다(ADR 0013).
@Service
public class TodayReviewService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final TodayReviewReader todayReviewReader;

    public TodayReviewService(TodayReviewReader todayReviewReader) {
        this.todayReviewReader = todayReviewReader;
    }

    @Transactional(readOnly = true)
    public List<TodayReviewQuiz> today(String memberId) {
        LocalDate today = LocalDate.now(KST);
        Instant start = today.atStartOfDay(KST).toInstant();          // 오늘 0시(KST)
        Instant end = today.plusDays(2).atStartOfDay(KST).toInstant(); // 모레 0시(KST), 배타적

        return todayReviewReader.findDueBetween(memberId, start, end).stream()
                .map(row -> new TodayReviewQuiz(row.quizId(), row.question(), row.answer(), row.dueAt()))
                .toList();
    }

    // 폴더 복습(UC-14): 선택 폴더들에서 due가 지난 카드만 조회한다. today와 달리 연체 포함, 상한 없음.
    @Transactional(readOnly = true)
    public List<TodayReviewQuiz> folderCards(String memberId, List<String> folderIds) {
        return todayReviewReader.findDueInFolders(memberId, folderIds, Instant.now()).stream()
                .map(row -> new TodayReviewQuiz(row.quizId(), row.question(), row.answer(), row.dueAt()))
                .toList();
    }
}
