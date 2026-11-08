package kr.moondeuk.api.push.infrastructure.apns;

import kr.moondeuk.api.review.reviewcard.repository.TodayReviewRow;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ApnsLiveActivityPayloadTest {

    static final List<String> CHOICES = List.of("답", "오답1", "오답2", "오답3");
    static final List<String> SHUFFLED = List.of("오답2", "오답1", "답", "오답3");

    static TodayReviewRow card(long gradedCount) {
        return new TodayReviewRow("q1", "질문", "답", Instant.EPOCH, null, null, false, CHOICES, gradedCount);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> aps(Map<String, Object> payload) {
        return (Map<String, Object>) payload.get("aps");
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> state(Map<String, Object> payload) {
        return (Map<String, Object>) aps(payload).get("content-state");
    }

    @Test
    void 재시작_페이로드는_객관식으로_고정한다() {
        Map<String, Object> state = state(ApnsLiveActivityPayload.restartPayload(card(5), "f1", SHUFFLED));

        assertThat(state.get("phase")).isEqualTo("mcqChoices");
        assertThat(state.get("choices")).isEqualTo(SHUFFLED);
    }

    @Test
    void correctIndex는_섞인_보기의_정답_위치다() {
        assertThat(state(ApnsLiveActivityPayload.restartPayload(card(0), "f1", SHUFFLED)).get("correctIndex"))
                .isEqualTo(2);
    }

    @Test
    void 재시작_페이로드에_folderId가_있다() {
        assertThat(state(ApnsLiveActivityPayload.restartPayload(card(0), "f1", SHUFFLED)).get("folderId"))
                .isEqualTo("f1");
    }

    @Test
    void 재시작_페이로드에_alert가_있고_sound가_없다() {
        Map<String, Object> aps = aps(ApnsLiveActivityPayload.restartPayload(card(0), "f1", SHUFFLED));

        assertThat(aps).containsKey("alert").doesNotContainKey("sound");
        assertThat(aps.get("event")).isEqualTo("start");
        assertThat(aps.get("attributes-type")).isEqualTo("ReviewActivityAttributes");
    }

    @Test
    void 기존_startPayload는_바뀌지_않는다() {
        Map<String, Object> state = state(ApnsLiveActivityPayload.startPayload(card(5), 3));

        assertThat(state.get("phase")).isEqualTo("recallQuestion");
        assertThat(state.get("totalCount")).isEqualTo(3);
        assertThat(state).containsKey("promotesOnCorrect").doesNotContainKey("folderId");
    }
}
