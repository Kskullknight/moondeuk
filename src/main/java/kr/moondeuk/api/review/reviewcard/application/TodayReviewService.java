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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

// 피처 3: 연체 포함, 모레 0시(KST) 전에 풀어야 하는 복습 카드를 조회한다.
// 연체(과거 due)도 잠금화면·오늘의 복습에 실려야 하므로 하한 없이 상한만 둔다(DEV-254).
@Service
public class TodayReviewService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    // 반복 모드(잠금화면 연습 큐, 2026-09-22 설계): limit 은 응답 크기 상한.
    // 문자열인 이유는 컨트롤러 @RequestParam(defaultValue=...) 에 그대로 넘기기 위함(스프링 제약).
    public static final String PRACTICE_DEFAULT_LIMIT = "300";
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

    // 반복 모드(잠금화면 연습 큐, 2026-09-23 최종 리뷰): due 와 무관하게 활성 카드 id 를 먼저 섞고
    // limit 만큼만 잘라, 그 id 들만 2단계로 보강한다(enrich 가 회원 전체 라이브러리를 도는 것을 회피).
    // 앱은 이 큐의 풀이를 서버에 보내지 않는다(FSRS 미반영 — 모의고사와 같은 부류).
    // 1단계(id)엔 보기 조인이 없고 2단계엔 있어 보기가 깨진 퀴즈는 2단계에서 빠질 수 있다 — 그런 id 는 건너뛰므로
    // 결과 건수가 limit(혹은 활성 카드 수)보다 적을 수 있다.
    @Transactional(readOnly = true)
    public List<TodayReviewQuiz> practice(String memberId, int limit) {
        int bounded = Math.max(1, Math.min(limit, PRACTICE_MAX_LIMIT));
        List<String> ids = new ArrayList<>(todayReviewReader.findActiveQuizIds(memberId));
        Collections.shuffle(ids, ThreadLocalRandom.current());
        List<String> picked = ids.subList(0, Math.min(bounded, ids.size()));

        // DB 는 picked 순서를 보장하지 않으므로, 섞인 순서(picked)대로 다시 정렬한다.
        Map<String, TodayReviewRow> rowsByQuizId = new LinkedHashMap<>();
        for (TodayReviewRow row : todayReviewReader.findActiveByQuizIds(memberId, picked)) {
            rowsByQuizId.put(row.quizId(), row);
        }
        return picked.stream()
                .map(rowsByQuizId::get)
                // 1단계(id)엔 보기 조인이 없고 2단계엔 있다 — 보기가 깨진 퀴즈는 2단계에서 빠지므로
                // 건너뛴다(today 와 같은 answer-resolvable 규칙)
                .filter(Objects::nonNull)
                .map(row -> new TodayReviewQuiz(row.quizId(), row.question(), row.answer(), row.dueAt(),
                        row.sourceName(), row.sourceType(), row.example(),
                        row.choices(), row.gradedCount()))
                .toList();
    }
}
