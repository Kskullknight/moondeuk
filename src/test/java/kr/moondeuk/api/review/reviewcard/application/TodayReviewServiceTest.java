package kr.moondeuk.api.review.reviewcard.application;

import kr.moondeuk.api.review.reviewcard.application.dto.TodayReviewQuiz;
import kr.moondeuk.api.review.reviewcard.repository.TodayReviewReader;
import kr.moondeuk.api.review.reviewcard.repository.TodayReviewRow;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TodayReviewServiceTest {

    static final ZoneId KST = ZoneId.of("Asia/Seoul");

    @Test
    void KST_오늘0시부터_모레0시_창으로_조회하고_행을_그대로_매핑한다() {
        // given
        CapturingReader reader = new CapturingReader();
        reader.result = List.of(new TodayReviewRow("q1", "질문", "정답",
                Instant.parse("2026-07-23T09:00:00Z")));
        TodayReviewService service = new TodayReviewService(reader);

        // when
        List<TodayReviewQuiz> quizzes = service.today("member-1");

        // then — 행 → DTO 매핑
        assertThat(quizzes).singleElement().satisfies(q -> {
            assertThat(q.quizId()).isEqualTo("q1");
            assertThat(q.question()).isEqualTo("질문");
            assertThat(q.answer()).isEqualTo("정답");
            assertThat(q.dueAt()).isEqualTo(Instant.parse("2026-07-23T09:00:00Z"));
        });

        // then — 조회 창은 KST 자정에 정렬되고 정확히 2일(48h) 폭이다
        assertThat(reader.memberId).isEqualTo("member-1");
        assertThat(reader.start.atZone(KST).toLocalTime()).isEqualTo(LocalTime.MIDNIGHT);
        assertThat(reader.end.atZone(KST).toLocalTime()).isEqualTo(LocalTime.MIDNIGHT);
        assertThat(Duration.between(reader.start, reader.end).toHours()).isEqualTo(48);
    }

    static class CapturingReader implements TodayReviewReader {
        String memberId;
        Instant start;
        Instant end;
        List<TodayReviewRow> result = List.of();

        @Override
        public List<TodayReviewRow> findDueBetween(String memberId, Instant startInclusive, Instant endExclusive) {
            this.memberId = memberId;
            this.start = startInclusive;
            this.end = endExclusive;
            return result;
        }

        @Override
        public List<TodayReviewRow> findDueInFolders(String memberId, List<String> folderIds, Instant nowInclusive) {
            return List.of();
        }
    }
}
