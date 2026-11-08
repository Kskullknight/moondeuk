package kr.moondeuk.api.push.restart.application;

import kr.moondeuk.api.review.reviewcard.repository.TodayReviewRow;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LockscreenRestartCardPickerTest {

    final LockscreenRestartCardPicker picker = new LockscreenRestartCardPicker();

    static TodayReviewRow row(String quizId, boolean example, List<String> choices) {
        return new TodayReviewRow(quizId, "질문", "답", Instant.EPOCH, null, null, example, choices, 0);
    }

    static final List<String> CHOICES = List.of("답", "오답");

    @Test
    void 예시_카드는_고르지_않는다() {
        assertThat(picker.pick(List.of(row("ex", true, CHOICES), row("q1", false, CHOICES))))
                .map(TodayReviewRow::quizId).contains("q1");
    }

    @Test
    void 보기가_없는_카드는_고르지_않는다() {
        assertThat(picker.pick(List.of(row("none", false, List.of()), row("q1", false, CHOICES))))
                .map(TodayReviewRow::quizId).contains("q1");
    }

    @Test
    void 정답이_보기에_없는_카드는_고르지_않는다() {
        assertThat(picker.pick(List.of(row("bad", false, List.of("오답")), row("q1", false, CHOICES))))
                .map(TodayReviewRow::quizId).contains("q1");
    }

    @Test
    void 고를_카드가_없으면_빈값이다() {
        assertThat(picker.pick(List.of(row("ex", true, CHOICES)))).isEmpty();
    }
}
