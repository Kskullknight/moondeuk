package kr.moondeuk.api.push.infrastructure.apns;

import kr.moondeuk.api.review.reviewcard.repository.TodayReviewRow;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * push-to-start 페이로드 (DEV-528) — **iOS `ReviewActivityAttributes.ContentState` 와 계약**.
 * 필드 이름·의미는 moondeuk-ios `LiveActivityManager.contentState(for:index:total:)` 미러이며,
 * 변경 시 DEV-527(iOS 수신 구현)과 함께 맞춘다. 스키마를 이 클래스 한 곳에 격리한다.
 *
 * 문제 유형 규칙(DEV-482 미러): 정답(GOOD) 2회 미만 = 객관식(mcqChoices), 이상 = 회상(recallQuestion).
 * promotesOnCorrect 는 "이번에 맞히면 회상형으로 승격"(GOOD 1회 상태).
 */
public final class ApnsLiveActivityPayload {

    private ApnsLiveActivityPayload() {
    }

    static Map<String, Object> startPayload(TodayReviewRow first, int totalCount) {
        boolean multipleChoice = first.gradedCount() < 2 && !first.choices().isEmpty();
        List<String> choices = multipleChoice ? first.choices() : List.of();
        int answerIndex = choices.indexOf(first.answer());
        Map<String, Object> contentState = new java.util.LinkedHashMap<>();
        contentState.put("question", first.question());
        contentState.put("answer", first.answer());
        contentState.put("phase", multipleChoice ? "mcqChoices" : "recallQuestion");
        contentState.put("choices", choices);
        contentState.put("correctIndex", answerIndex >= 0 ? answerIndex : null); // iOS Optional 미러
        contentState.put("currentIndex", 0);
        contentState.put("totalCount", totalCount);
        contentState.put("quizId", first.quizId());
        contentState.put("promotesOnCorrect", multipleChoice && first.gradedCount() == 1);
        return startMessage(contentState);
    }

    /**
     * 2.0 이상 전용 재시작 페이로드 — 2.0 은 객관식 고정이고(D9) 보기를 풀 때마다 섞는다(DEV-586).
     * startPayload 는 1.x 가 쓰므로 건드리지 않는다.
     */
    public static Map<String, Object> restartPayload(TodayReviewRow card, String folderId,
                                                     List<String> shuffledChoices) {
        Map<String, Object> contentState = new java.util.LinkedHashMap<>();
        contentState.put("question", card.question());
        contentState.put("answer", card.answer());
        contentState.put("phase", "mcqChoices");
        contentState.put("choices", shuffledChoices);
        contentState.put("correctIndex", shuffledChoices.indexOf(card.answer()));
        contentState.put("currentIndex", 0);
        contentState.put("totalCount", 1); // 2.0 앱이 시작하는 카드와 같다
        contentState.put("quizId", card.quizId());
        contentState.put("folderId", folderId);
        return startMessage(contentState);
    }

    private static Map<String, Object> startMessage(Map<String, Object> contentState) {
        // alert 필수: iOS 는 잠금·백그라운드에서 push-to-start 를 받으면 Activity 를 만들되
        // alert 가 없으면 잠금화면에 표시하지 않는다(기기 로그 "Received start without an alert
        // configuration", 실측 2026-09-22). 앱을 안 열어도 새 카드를 띄우는 게 이 기능의 목적이라
        // alert 를 실어 화면에 올린다.
        return Map.of("aps", Map.of(
                "timestamp", Instant.now().getEpochSecond(),
                "event", "start",
                "attributes-type", "ReviewActivityAttributes",
                "attributes", Map.of("folderName", "오늘의 복습"),
                "content-state", contentState,
                "alert", Map.of(
                        "title", "복습할 시간이에요",
                        "body", "오늘의 복습 카드가 준비됐어요")
        ));
    }
}
