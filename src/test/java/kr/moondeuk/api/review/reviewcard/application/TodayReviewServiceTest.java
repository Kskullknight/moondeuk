package kr.moondeuk.api.review.reviewcard.application;

import kr.moondeuk.api.review.quiz.domain.SourceType;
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
    void KST_모레0시_상한으로_연체_포함_조회하고_행을_그대로_매핑한다() {
        // given
        CapturingReader reader = new CapturingReader();
        reader.result = List.of(new TodayReviewRow("q1", "질문", "정답",
                Instant.parse("2026-07-23T09:00:00Z"), "공부 노트", SourceType.NOTION, true,
                List.of("정답", "오답1", "오답2", "오답3"), 1L));
        TodayReviewService service = new TodayReviewService(reader);

        // when
        List<TodayReviewQuiz> quizzes = service.today("member-1");

        // then — 행 → DTO 매핑
        assertThat(quizzes).singleElement().satisfies(q -> {
            assertThat(q.quizId()).isEqualTo("q1");
            assertThat(q.question()).isEqualTo("질문");
            assertThat(q.answer()).isEqualTo("정답");
            assertThat(q.dueAt()).isEqualTo(Instant.parse("2026-07-23T09:00:00Z"));
            assertThat(q.sourceName()).isEqualTo("공부 노트");
            assertThat(q.sourceType()).isEqualTo(SourceType.NOTION);
            assertThat(q.example()).isTrue();
            assertThat(q.choices()).containsExactly("정답", "오답1", "오답2", "오답3");
            assertThat(q.gradedCount()).isEqualTo(1L);
        });

        // then — 상한은 KST 자정에 정렬된 모레 0시, 하한 없음(연체 포함)
        assertThat(reader.memberId).isEqualTo("member-1");
        assertThat(reader.end.atZone(KST).toLocalTime()).isEqualTo(LocalTime.MIDNIGHT);
        assertThat(reader.end).isAfter(Instant.now());
        assertThat(Duration.between(Instant.now(), reader.end).toHours()).isLessThanOrEqualTo(48);
    }

    static class CapturingReader implements TodayReviewReader {
        String memberId;
        Instant end;
        List<TodayReviewRow> result = List.of();
        List<TodayReviewRow> activeResult = List.of();
        String activeMemberId;

        @Override
        public List<TodayReviewRow> findDueBefore(String memberId, Instant endExclusive) {
            this.memberId = memberId;
            this.end = endExclusive;
            return result;
        }

        @Override
        public List<TodayReviewRow> findDueInFolders(String memberId, List<String> folderIds, Instant nowInclusive) {
            return List.of();
        }

        @Override
        public List<TodayReviewRow> findActive(String memberId) {
            this.activeMemberId = memberId;
            return activeResult;
        }
    }
}
