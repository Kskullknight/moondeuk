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
import java.util.stream.IntStream;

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

    private static TodayReviewRow row(String id) {
        return new TodayReviewRow(id, "질문" + id, "정답" + id, Instant.parse("2026-12-01T09:00:00Z"),
                null, null, false, List.of("정답" + id, "b", "c", "d"), 0L);
    }

    @Test
    void practice_는_활성_카드_전부를_섞어서_돌려주고_memberId_를_그대로_전달한다() {
        // given — id 100건. 1/100! 확률로만 우연히 원래 순서와 같아지므로 사실상 셔플을 검증한다.
        List<String> expectedIds = IntStream.range(0, 100).mapToObj(i -> "q" + i).toList();
        CapturingReader reader = new CapturingReader();
        reader.activeResult = expectedIds.stream().map(TodayReviewServiceTest::row).toList();
        TodayReviewService service = new TodayReviewService(reader);

        // when
        List<String> actualIds = service.practice("member-1").stream()
                .map(TodayReviewQuiz::quizId).toList();

        // then — 집합은 같지만 순서는 다르고, 리더에는 memberId 가 그대로 전달된다
        assertThat(reader.activeMemberId).isEqualTo("member-1");
        assertThat(actualIds).containsExactlyInAnyOrderElementsOf(expectedIds)
                .isNotEqualTo(expectedIds);
    }

    @Test
    void practice_는_카드가_없으면_빈_목록() {
        CapturingReader reader = new CapturingReader();
        TodayReviewService service = new TodayReviewService(reader);

        assertThat(service.practice("member-1")).isEmpty();
    }

    @Test
    void practice_는_행을_그대로_매핑한다() {
        CapturingReader reader = new CapturingReader();
        reader.activeResult = List.of(new TodayReviewRow("q1", "질문", "정답",
                Instant.parse("2026-07-23T09:00:00Z"), "공부 노트", SourceType.NOTION, true,
                List.of("정답", "오답1", "오답2", "오답3"), 1L));
        TodayReviewService service = new TodayReviewService(reader);

        List<TodayReviewQuiz> quizzes = service.practice("member-1");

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
    }

    @Test
    void practice_는_카드가_많아도_상한_없이_전부_준다() {
        CapturingReader reader = new CapturingReader();
        List<String> ids = IntStream.range(0, 700).mapToObj(i -> "q" + i).toList();
        reader.activeResult = ids.stream().map(TodayReviewServiceTest::row).toList();
        TodayReviewService service = new TodayReviewService(reader);

        assertThat(service.practice("member-1")).hasSize(700);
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
