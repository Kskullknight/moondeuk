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
final class ApnsLiveActivityPayload {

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
        return Map.of("aps", Map.of(
                "timestamp", Instant.now().getEpochSecond(),
                "event", "start",
                "attributes-type", "ReviewActivityAttributes",
                "attributes", Map.of("folderName", "오늘의 복습"),
                "content-state", contentState
        ));
    }
}
