package kr.moondeuk.api.review.reviewcard.application;

import kr.moondeuk.api.review.reviewcard.application.dto.TodayReviewQuiz;
import kr.moondeuk.api.review.reviewcard.repository.TodayReviewReader;
import kr.moondeuk.api.review.reviewcard.repository.TodayReviewRow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

// 피처 3: 연체 포함, 모레 0시(KST) 전에 풀어야 하는 복습 카드를 조회한다.
// 연체(과거 due)도 잠금화면·오늘의 복습에 실려야 하므로 하한 없이 상한만 둔다(DEV-254).
@Service
public class TodayReviewService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    // 반복 모드(잠금화면 연습 큐, 2026-09-22 설계): limit 은 응답 크기 상한.
    public static final int PRACTICE_DEFAULT_LIMIT = 300;
    public static final int PRACTICE_MAX_LIMIT = 500;

    private final TodayReviewReader todayReviewReader;

    public TodayReviewService(TodayReviewReader todayReviewReader) {
        this.todayReviewReader = todayReviewReader;
    }

    @Transactional(readOnly = true)
    public List<TodayReviewQuiz> today(String memberId) {
        LocalDate today = LocalDate.now(KST);
        Instant end = today.plusDays(2).atStartOfDay(KST).toInstant(); // 모레 0시(KST), 배타적

        return todayReviewReader.findDueBefore(memberId, end).stream()
                .map(row -> new TodayReviewQuiz(row.quizId(), row.question(), row.answer(), row.dueAt(),
                        row.sourceName(), row.sourceType(), row.example(),
                        row.choices(), row.gradedCount()))
                .toList();
    }

    // 폴더 복습(UC-14): 선택 폴더들에서 due가 지난 카드만 조회한다. today와 달리 연체 포함, 상한 없음.
    @Transactional(readOnly = true)
    public List<TodayReviewQuiz> folderCards(String memberId, List<String> folderIds) {
        return todayReviewReader.findDueInFolders(memberId, folderIds, Instant.now()).stream()
                .map(row -> new TodayReviewQuiz(row.quizId(), row.question(), row.answer(), row.dueAt(),
                        row.sourceName(), row.sourceType(), row.example(),
                        row.choices(), row.gradedCount()))
                .toList();
    }

    // 반복 모드(잠금화면 연습 큐, 2026-09-22 설계): due 와 무관하게 활성 카드 전부를 무작위 순서로.
    // 앱은 이 큐의 풀이를 서버에 보내지 않는다(FSRS 미반영 — 모의고사와 같은 부류).
    @Transactional(readOnly = true)
    public List<TodayReviewQuiz> practice(String memberId, int limit) {
        int bounded = Math.max(1, Math.min(limit, PRACTICE_MAX_LIMIT));
        List<TodayReviewRow> rows = new ArrayList<>(todayReviewReader.findActive(memberId));
        Collections.shuffle(rows);
        return rows.stream()
                .limit(bounded)
                .map(row -> new TodayReviewQuiz(row.quizId(), row.question(), row.answer(), row.dueAt(),
                        row.sourceName(), row.sourceType(), row.example(),
                        row.choices(), row.gradedCount()))
                .toList();
    }
}
