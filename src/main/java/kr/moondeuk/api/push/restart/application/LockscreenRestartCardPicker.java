package kr.moondeuk.api.push.restart.application;

import kr.moondeuk.api.review.reviewcard.repository.TodayReviewRow;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/** 2.0 카드는 객관식 고정이라 보기와 정답이 온전한 카드만 고른다. */
@Component
public class LockscreenRestartCardPicker {

    public Optional<TodayReviewRow> pick(List<TodayReviewRow> active) {
        List<TodayReviewRow> eligible = active.stream()
                .filter(row -> !row.example() && row.choices().contains(row.answer()))
                .toList();
        if (eligible.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(eligible.get(ThreadLocalRandom.current().nextInt(eligible.size())));
    }
}
